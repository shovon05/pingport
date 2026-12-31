import AppKit
import Foundation
import PingPortProtocol

/// Coordinates TCP transport, Bonjour, Unix control socket, Shortcuts runner, Keychain, and pairing window.
final class SyncAgent: @unchecked Sendable {
    private let stateStore = AgentStateStore()
    private let shortcutRunner = ShortcutRunner()
    private let bonjourAdvertiser = BonjourAdvertiser()
    private var notificationMirrorManager: NotificationMirrorManager?
    private var tcpServer: TcpSyncServer?
    private var controlServer: UnixControlSocketServer?
    private var eventMonitor: SystemEventMonitor?
    private var menuBarController: MenuBarController?
    private let sendQueue = DispatchQueue(label: "com.shovon05.pingport.sender")
    private let pairingLock = NSLock()
    private var pendingPairingSecret: Data?
    private var pendingPairingExpiresAt: Date?
    private let statsLock = NSLock()
    private var relayedNotificationCount: Int = 0

    @MainActor
    func runForever() throws {
        try AgentPaths.ensurePrivateDirectories()
        LegacyMigration.migrateStateIfNeeded()
        LegacyMigration.migrateKeychainSecretIfNeeded()
        let initialState = stateStore.snapshot()

        let mirrorManager = NotificationMirrorManager(
            onReply: { [weak self] notificationId, replyText in
                self?.sendNotificationReply(notificationId: notificationId, replyText: replyText)
            },
            onDismiss: { [weak self] notificationId in
                self?.sendNotificationDismiss(notificationId: notificationId)
            }
        )
        mirrorManager.start()
        notificationMirrorManager = mirrorManager

        let tcp = TcpSyncServer(port: initialState.listenPort) { [weak self] frameData, remoteIp in
            self?.handleIncomingFrame(frameData, remoteIp: remoteIp)
        }
        try tcp.start()
        tcpServer = tcp

        let control = UnixControlSocketServer(socketPath: AgentPaths.controlSocketPath) { [weak self] command in
            self?.handleControlCommand(command) ?? "error"
        }
        try control.start()
        controlServer = control

        bonjourAdvertiser.start(port: initialState.listenPort)

        let monitor = SystemEventMonitor { [weak self] reason in
            AgentPaths.appendLog("recovery event: \(reason)")
            self?.sendCurrentStateToPeer(reason: reason)
        }
        monitor.start()
        eventMonitor = monitor

        let app = NSApplication.shared
        app.setActivationPolicy(.prohibited)

        let controller = MenuBarController(
            statusProvider: { [weak self] in
                self?.shortStatusLine() ?? "PingPort"
            },
            detailProvider: { [weak self] in
                self?.menuDetailLine() ?? ""
            },
            isPausedProvider: { [weak self] in
                self?.stateStore.snapshot().isPaused ?? false
            },
            onTogglePause: { [weak self] in
                guard let self else { return }
                let paused = self.stateStore.snapshot().isPaused
                _ = self.handleControlCommand(paused ? "resume" : "pause")
            },
            onOpenLogs: {
                NSWorkspace.shared.open(AgentPaths.logFileUrl)
            },
            onQuit: {
                NSApplication.shared.terminate(nil)
            }
        )
        controller.setEnabled(initialState.isMenuBarEnabled)
        self.menuBarController = controller

        AgentPaths.appendLog("agent started on port \(initialState.listenPort)")
        sendCurrentStateToPeer(reason: "agent-start")
        app.run()
    }

    private func handleControlCommand(_ rawCommand: String) -> String {
        let parts = rawCommand.split(separator: " ").map(String.init)
        guard let verb = parts.first else { return "error: empty command" }

        switch verb {
        case "report":
            guard parts.count == 2, (parts[1] == "on" || parts[1] == "off") else {
                return "error: expected report on|off"
            }
            let reportedIsDndOn = parts[1] == "on"
            if shortcutRunner.echoFilter.shouldIgnoreReport(reportedIsDndOn: reportedIsDndOn) {
                AgentPaths.appendLog("ignored echo report: \(parts[1])")
                return "ok: echo ignored"
            }
            do {
                let updated = try stateStore.update { state -> PersistedAgentState in
                    let next = StateMerger.nextUserState(
                        isDndOn: reportedIsDndOn,
                        highestSeenVersion: state.stateVersion
                    )
                    state.isDndOn = next.isDndOn
                    state.stateVersion = next.stateVersion
                    return state
                }
                AgentPaths.appendLog("local report: dnd=\(updated.isDndOn) v=\(updated.stateVersion)")
                sendCurrentStateToPeer(reason: "user-report")
                refreshMenuBar()
                return "ok"
            } catch {
                return "error: failed to save state"
            }

        case "pair":
            do {
                let secret = try ProtocolKeys.generateRandomBytes(count: ProtocolConstants.secretLength)
                pairingLock.lock()
                pendingPairingSecret = secret
                pendingPairingExpiresAt = Date().addingTimeInterval(ProtocolConstants.pairingWindowSeconds)
                pairingLock.unlock()

                let port = stateStore.snapshot().listenPort
                let host = localBonjourHostname()
                let pairing = try PairingString(secret: secret, host: host, port: port)
                AgentPaths.appendLog("pairing window opened for 120 seconds")
                return "pair:\(pairing.formatted())"
            } catch {
                return "error: failed to start pairing"
            }

        case "unpair":
            KeychainSecretStore.deleteSecret()
            pairingLock.lock()
            pendingPairingSecret = nil
            pendingPairingExpiresAt = nil
            pairingLock.unlock()
            try? stateStore.update { state in
                state.peerHost = nil
                state.outgoingCounter = 0
                state.lastAcceptedCounter = 0
                state.lastSyncResult = "unpaired"
            }
            AgentPaths.appendLog("unpaired and cleared pairing secret")
            refreshMenuBar()
            return "ok"

        case "pause":
            try? stateStore.update { $0.isPaused = true }
            AgentPaths.appendLog("sync paused")
            refreshMenuBar()
            return "ok"

        case "resume":
            try? stateStore.update { $0.isPaused = false }
            AgentPaths.appendLog("sync resumed")
            refreshMenuBar()
            sendCurrentStateToPeer(reason: "resume")
            return "ok"

        case "menubar":
            guard parts.count == 2, (parts[1] == "on" || parts[1] == "off") else {
                return "error: expected menubar on|off"
            }
            let enabled = parts[1] == "on"
            try? stateStore.update { $0.isMenuBarEnabled = enabled }
            Task { @MainActor [weak self] in
                self?.menuBarController?.setEnabled(enabled)
            }
            return "ok"

        case "status":
            return detailedStatus()

        default:
            return "error: unknown command"
        }
    }

    private func handleIncomingFrame(_ frameData: Data, remoteIp: String) -> Data? {
        let current = stateStore.snapshot()
        var decodedMessage: ProtocolMessage?
        var activeKeys: ProtocolKeys?
        var completedNewPairing = false
        var promotedSecret: Data?

        // Try active Keychain secret first.
        if let storedSecret = KeychainSecretStore.loadSecret(),
           let keys = try? ProtocolKeys(pairingSecret: storedSecret),
           let message = try? FrameCodec.decode(
                frameData: frameData,
                expectedSender: ProtocolConstants.senderPhone,
                key: keys.phoneToMacSymmetricKey,
                lastAcceptedCounter: current.lastAcceptedCounter
           ) {
            decodedMessage = message
            activeKeys = keys
        }

        // If no active match, check unexpired 2-minute pairing window candidate.
        if decodedMessage == nil {
            let candidate: Data? = {
                pairingLock.lock()
                defer { pairingLock.unlock() }
                guard let expiresAt = pendingPairingExpiresAt, Date() <= expiresAt else {
                    pendingPairingSecret = nil
                    pendingPairingExpiresAt = nil
                    return nil
                }
                return pendingPairingSecret
            }()

            if let candidate,
               let candidateKeys = try? ProtocolKeys(pairingSecret: candidate),
               let message = try? FrameCodec.decode(
                    frameData: frameData,
                    expectedSender: ProtocolConstants.senderPhone,
                    key: candidateKeys.phoneToMacSymmetricKey,
                    lastAcceptedCounter: 0
               ) {
                decodedMessage = message
                activeKeys = candidateKeys
                completedNewPairing = true
                promotedSecret = candidate
            }
        }

        guard let message = decodedMessage, let keys = activeKeys else {
            // Close silently on invalid length, auth, version, sender, or counter.
            return nil
        }

        if completedNewPairing, let promotedSecret {
            do {
                try KeychainSecretStore.saveSecret(promotedSecret)
            } catch {
                AgentPaths.appendLog("failed to store pairing secret in Keychain")
                return nil
            }
            pairingLock.lock()
            pendingPairingSecret = nil
            pendingPairingExpiresAt = nil
            pairingLock.unlock()
            AgentPaths.appendLog("pairing completed")
        }

        var shouldApplyDnd: Bool?
        let responseCounter: Int64
        let responseState: SyncState

        switch message.type {
        case .notificationPosted:
            do {
                let result = try stateStore.update { state -> (Int64, SyncState, Bool) in
                    if completedNewPairing {
                        state.outgoingCounter = 0
                    }
                    state.lastAcceptedCounter = message.messageCounter
                    if !remoteIp.isEmpty {
                        state.peerHost = remoteIp
                    }
                    state.outgoingCounter += 1
                    return (state.outgoingCounter, state.syncState, state.isPaused)
                }
                responseCounter = result.0
                responseState = result.1
                if !result.2, let notificationId = message.notificationId {
                    statsLock.lock()
                    relayedNotificationCount += 1
                    statsLock.unlock()
                    notificationMirrorManager?.showNotification(
                        notificationId: notificationId,
                        appName: message.appName ?? "",
                        title: message.title ?? "",
                        text: message.text ?? "",
                        hasReplyAction: message.hasReplyAction ?? false
                    )
                }
                shouldApplyDnd = nil
            } catch {
                return nil
            }

        case .notificationRemoved:
            do {
                let result = try stateStore.update { state -> (Int64, SyncState) in
                    if completedNewPairing {
                        state.outgoingCounter = 0
                    }
                    state.lastAcceptedCounter = message.messageCounter
                    if !remoteIp.isEmpty {
                        state.peerHost = remoteIp
                    }
                    state.outgoingCounter += 1
                    return (state.outgoingCounter, state.syncState)
                }
                responseCounter = result.0
                responseState = result.1
                if let notificationId = message.notificationId {
                    notificationMirrorManager?.removeNotification(notificationId: notificationId)
                }
                shouldApplyDnd = nil
            } catch {
                return nil
            }

        case .state, .ack:
            do {
                let result = try stateStore.update { state -> (Bool?, Int64, SyncState) in
                    if completedNewPairing {
                        state.outgoingCounter = 0
                    }
                    state.lastAcceptedCounter = message.messageCounter
                    if !remoteIp.isEmpty {
                        state.peerHost = remoteIp
                    }
                    let merge = StateMerger.merge(
                        current: state.syncState,
                        incoming: SyncState(isDndOn: message.isDndOn, stateVersion: message.stateVersion)
                    )
                    let applyTarget: Bool?
                    if !state.isPaused && merge.didChangeLocalState {
                        state.isDndOn = merge.state.isDndOn
                        state.stateVersion = merge.state.stateVersion
                        applyTarget = merge.state.isDndOn
                    } else if !state.isPaused {
                        state.stateVersion = merge.state.stateVersion
                        applyTarget = nil
                    } else {
                        applyTarget = nil
                    }
                    state.outgoingCounter += 1
                    state.lastSyncIso = Date().ISO8601Format()
                    state.lastSyncResult = "received \(message.type.rawValue)"
                    return (applyTarget, state.outgoingCounter, state.syncState)
                }
                shouldApplyDnd = result.0
                responseCounter = result.1
                responseState = result.2
            } catch {
                return nil
            }

        case .notificationReply, .notificationDismiss:
            // Unexpected direction for Mac receiver; drop silently.
            return nil
        }

        if let shouldApplyDnd {
            shortcutRunner.applyDnd(isDndOn: shouldApplyDnd)
        }
        refreshMenuBar()

        guard let ackMessage = try? ProtocolMessage(
            type: .ack,
            isDndOn: responseState.isDndOn,
            stateVersion: responseState.stateVersion,
            messageCounter: responseCounter
        ) else {
            return nil
        }
        return try? FrameCodec.encode(
            message: ackMessage,
            sender: ProtocolConstants.senderMac,
            key: keys.macToPhoneSymmetricKey
        )
    }

    private func sendNotificationReply(notificationId: String, replyText: String) {
        sendNotificationAction { counter in
            try ProtocolMessage.notificationReply(
                messageCounter: counter,
                notificationId: notificationId,
                replyText: replyText,
                attemptId: UUID().uuidString
            )
        }
    }

    private func sendNotificationDismiss(notificationId: String) {
        sendNotificationAction { counter in
            try ProtocolMessage.notificationDismiss(
                messageCounter: counter,
                notificationId: notificationId
            )
        }
    }

    private func sendNotificationAction(_ builder: @escaping @Sendable (Int64) throws -> ProtocolMessage) {
        sendQueue.async { [weak self] in
            guard let self else { return }
            let snapshot = self.stateStore.snapshot()
            guard !snapshot.isPaused,
                  let peerHost = snapshot.peerHost, !peerHost.isEmpty,
                  let secret = KeychainSecretStore.loadSecret(),
                  let keys = try? ProtocolKeys(pairingSecret: secret) else {
                return
            }
            guard let counter = try? self.stateStore.update({ state -> Int64 in
                state.outgoingCounter += 1
                return state.outgoingCounter
            }),
            let message = try? builder(counter),
            let frame = try? FrameCodec.encode(
                message: message,
                sender: ProtocolConstants.senderMac,
                key: keys.macToPhoneSymmetricKey
            ),
            let ackFrame = TcpSyncClient.exchange(
                host: peerHost,
                port: snapshot.peerPort,
                outgoingFrame: frame
            ) else {
                return
            }
            let latest = self.stateStore.snapshot()
            guard let ack = try? FrameCodec.decode(
                frameData: ackFrame,
                expectedSender: ProtocolConstants.senderPhone,
                key: keys.phoneToMacSymmetricKey,
                lastAcceptedCounter: latest.lastAcceptedCounter
            ) else {
                return
            }
            try? self.stateStore.update { $0.lastAcceptedCounter = ack.messageCounter }
        }
    }

    private func sendCurrentStateToPeer(reason: String) {
        sendQueue.async { [weak self] in
            guard let self else { return }
            let snapshot = self.stateStore.snapshot()
            guard !snapshot.isPaused,
                  let peerHost = snapshot.peerHost, !peerHost.isEmpty,
                  let secret = KeychainSecretStore.loadSecret(),
                  let keys = try? ProtocolKeys(pairingSecret: secret) else {
                return
            }

            // Persist outgoing counter BEFORE sending.
            guard let counterAndState = try? self.stateStore.update({ state -> (Int64, SyncState) in
                state.outgoingCounter += 1
                return (state.outgoingCounter, state.syncState)
            }) else {
                return
            }

            guard let message = try? ProtocolMessage(
                type: .state,
                isDndOn: counterAndState.1.isDndOn,
                stateVersion: counterAndState.1.stateVersion,
                messageCounter: counterAndState.0
            ),
            let frame = try? FrameCodec.encode(
                message: message,
                sender: ProtocolConstants.senderMac,
                key: keys.macToPhoneSymmetricKey
            ) else {
                return
            }

            guard let ackFrame = TcpSyncClient.exchange(
                host: peerHost,
                port: snapshot.peerPort,
                outgoingFrame: frame
            ) else {
                AgentPaths.appendLog("send failed (\(reason)) to peer")
                try? self.stateStore.update { $0.lastSyncResult = "send failed (\(reason))" }
                return
            }

            let latest = self.stateStore.snapshot()
            guard let ack = try? FrameCodec.decode(
                frameData: ackFrame,
                expectedSender: ProtocolConstants.senderPhone,
                key: keys.phoneToMacSymmetricKey,
                lastAcceptedCounter: latest.lastAcceptedCounter
            ) else {
                AgentPaths.appendLog("ack validation failed (\(reason))")
                return
            }

            let applyTarget = try? self.stateStore.update { state -> Bool? in
                state.lastAcceptedCounter = ack.messageCounter
                state.lastSyncIso = Date().ISO8601Format()
                state.lastSyncResult = "synced (\(reason))"
                let merge = StateMerger.merge(
                    current: state.syncState,
                    incoming: SyncState(isDndOn: ack.isDndOn, stateVersion: ack.stateVersion)
                )
                state.stateVersion = merge.state.stateVersion
                if merge.didChangeLocalState {
                    state.isDndOn = merge.state.isDndOn
                    return merge.state.isDndOn
                }
                return nil
            }
            if let applyTarget {
                self.shortcutRunner.applyDnd(isDndOn: applyTarget)
            }
            self.refreshMenuBar()
        }
    }

    private func shortStatusLine() -> String {
        let state = stateStore.snapshot()
        let paired = KeychainSecretStore.loadSecret() != nil
        if !paired { return "Not paired" }
        if state.isPaused { return "Sync paused" }
        return state.isDndOn ? "Active · DND On (last known)" : "Active · DND Off (last known)"
    }

    private func menuDetailLine() -> String {
        statsLock.lock()
        let relayed = relayedNotificationCount
        statsLock.unlock()
        let state = stateStore.snapshot()
        let syncText = state.lastSyncResult ?? "no sync yet"
        return "\(relayed) relayed this session · \(syncText)"
    }

    private func detailedStatus() -> String {
        let state = stateStore.snapshot()
        let isPaired = KeychainSecretStore.loadSecret() != nil
        return [
            "Paired: \(isPaired ? "yes" : "no")",
            "Paused: \(state.isPaused ? "yes" : "no")",
            "Menu bar icon: \(state.isMenuBarEnabled ? "on" : "off")",
            "Listen port: \(state.listenPort)",
            "Last known DND: \(state.isDndOn ? "on" : "off") (v\(state.stateVersion))",
            "Note: macOS has no public API to read current Focus state; value above is last known on disk.",
            "Last sync: \(state.lastSyncIso ?? "never") (\(state.lastSyncResult ?? "none"))"
        ].joined(separator: "\n")
    }

    private func refreshMenuBar() {
        Task { @MainActor [weak self] in
            self?.menuBarController?.refresh()
        }
    }

    private func localBonjourHostname() -> String {
        var buffer = [CChar](repeating: 0, count: 256)
        if gethostname(&buffer, buffer.count) == 0 {
            let utf8Bytes = buffer.prefix { $0 != 0 }.map { UInt8(bitPattern: $0) }
            let name = String(decoding: utf8Bytes, as: UTF8.self)
            if !name.isEmpty {
                return name.hasSuffix(".local") ? name : "\(name).local"
            }
        }
        return "mac.local"
    }
}
