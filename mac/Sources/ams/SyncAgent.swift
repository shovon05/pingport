import AppKit
import Foundation
import AMSProtocol

/// Coordinates TCP transport, Bonjour, Unix control socket, Shortcuts runner, Keychain, and pairing window.
final class SyncAgent: @unchecked Sendable {
    private let stateStore = AgentStateStore()
    private let shortcutRunner = ShortcutRunner()
    private let bonjourAdvertiser = BonjourAdvertiser()
    private var tcpServer: TcpSyncServer?
    private var controlServer: UnixControlSocketServer?
    private var eventMonitor: SystemEventMonitor?
    private var menuBarController: MenuBarController?
    private let sendQueue = DispatchQueue(label: "com.mac.ams.sender")
    private let sendPendingLock = NSLock()
    private var isSendPending = false
    /// Only touched on sendQueue.
    private var pendingRetry: DispatchWorkItem?
    private let pairingLock = NSLock()
    private var pendingPairingSecret: Data?
    private var pendingPairingExpiresAt: Date?

    @MainActor
    func runForever() throws {
        try AgentPaths.ensurePrivateDirectories()
        let initialState = stateStore.snapshot()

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
            self?.retryFailedApply()
            self?.sendCurrentStateToPeer(reason: reason)
        }
        monitor.start()
        eventMonitor = monitor

        let app = NSApplication.shared
        app.setActivationPolicy(.prohibited)

        let controller = MenuBarController(
            statusProvider: { [weak self] in
                self?.shortStatusLine() ?? "AMS (Android, Mac Sync)"
            },
            onTogglePause: { [weak self] in
                guard let self else { return }
                let paused = self.stateStore.snapshot().isPaused
                _ = self.handleControlCommand(paused ? "resume" : "pause")
            },
            onQuit: {
                NSApplication.shared.terminate(nil)
            }
        )
        controller.setEnabled(initialState.isMenuBarEnabled)
        self.menuBarController = controller

        AgentPaths.appendLog("agent started on port \(initialState.listenPort)")
        consumePendingReport()
        retryFailedApply()
        sendCurrentStateToPeer(reason: "agent-start")
        app.run()
    }

    private func consumePendingReport() {
        guard let data = try? Data(contentsOf: AgentPaths.pendingReportUrl) else { return }
        try? FileManager.default.removeItem(at: AgentPaths.pendingReportUrl)
        let value = String(decoding: data, as: UTF8.self)
        guard value == "on" || value == "off" else { return }
        AgentPaths.appendLog("applying report saved while agent was stopped: \(value)")
        _ = handleControlCommand("report \(value)")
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
            // A live report is newer than one saved while the agent was not answering.
            try? FileManager.default.removeItem(at: AgentPaths.pendingReportUrl)
            if shortcutRunner.echoFilter.shouldIgnoreReport(reportedIsDndOn: reportedIsDndOn) {
                AgentPaths.appendLog("ignored echo report: \(parts[1])")
                return "ok: echo ignored"
            }
            do {
                let changed = try stateStore.update { state -> PersistedAgentState? in
                    // A report shows the Mac's real DND value, so nothing is outstanding.
                    state.failedApplyIsDndOn = nil
                    guard let next = StateMerger.localChange(
                        current: state.syncState,
                        observedIsDndOn: reportedIsDndOn
                    ) else {
                        return nil
                    }
                    state.isDndOn = next.isDndOn
                    state.stateVersion = next.stateVersion
                    return state
                }
                guard let updated = changed else {
                    AgentPaths.appendLog("report matches known state: \(parts[1])")
                    return "ok: unchanged"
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
                state.lastAcceptedAckCounter = 0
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
            retryFailedApply()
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

        guard let message = decodedMessage, let keys = activeKeys, message.type == .state else {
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

        do {
            let result = try stateStore.update { state -> (Bool?, Int64, SyncState) in
                state.lastAcceptedAckCounter = completedNewPairing ? 0 : state.effectiveLastAcceptedAckCounter
                state.lastAcceptedCounter = message.messageCounter
                if !remoteIp.isEmpty {
                    state.peerHost = remoteIp
                }
                let incoming = SyncState(isDndOn: message.isDndOn, stateVersion: message.stateVersion)
                let merge = StateMerger.merge(current: state.syncState, incoming: incoming)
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
                state.lastSyncIso = ISO8601DateFormatter().string(from: Date())
                state.lastSyncResult = "received \(message.type.rawValue)"
                let reply = StateMerger.ackState(
                    isPaused: state.isPaused,
                    current: state.syncState,
                    incoming: incoming
                )
                return (applyTarget, state.outgoingCounter, reply)
            }
            shouldApplyDnd = result.0
            responseCounter = result.1
            responseState = result.2
        } catch {
            return nil
        }

        if let shouldApplyDnd {
            applyMacDnd(isDndOn: shouldApplyDnd)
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

    /// Runs the shortcut and remembers a failure so status can show it and it can be retried.
    private func applyMacDnd(isDndOn: Bool) {
        shortcutRunner.applyDnd(isDndOn: isDndOn) { [weak self] succeeded in
            guard let self else { return }
            try? self.stateStore.update { state in
                // Ignore the outcome if DND has changed again in the meantime.
                guard state.isDndOn == isDndOn else { return }
                state.failedApplyIsDndOn = succeeded ? nil : isDndOn
            }
            self.refreshMenuBar()
        }
    }

    /// Called on start, resume, wake, and network changes; never on a timer.
    private func retryFailedApply() {
        let state = stateStore.snapshot()
        guard !state.isPaused, let target = state.failedApplyIsDndOn, target == state.isDndOn else { return }
        applyMacDnd(isDndOn: target)
    }

    private func failedShortcutWarning(_ state: PersistedAgentState) -> String? {
        guard let target = state.failedApplyIsDndOn, target == state.isDndOn else { return nil }
        return "Shortcut \"AMS \(target ? "On" : "Off")\" failed; Mac DND may be wrong"
    }

    private func sendCurrentStateToPeer(reason: String) {
        // Each send reads the latest state, so one queued send covers any number of requests.
        sendPendingLock.lock()
        let alreadyPending = isSendPending
        isSendPending = true
        sendPendingLock.unlock()
        if alreadyPending { return }

        sendQueue.async { [weak self] in
            guard let self else { return }
            self.sendPendingLock.lock()
            self.isSendPending = false
            self.sendPendingLock.unlock()
            self.performSend(reason: reason, attempt: 0)
        }
    }

    /// Runs on sendQueue. Retries a bounded number of times if the peer cannot be reached.
    private func performSend(reason: String, attempt: Int) {
        pendingRetry?.cancel()
        pendingRetry = nil
        let snapshot = stateStore.snapshot()
        guard !snapshot.isPaused,
              let peerHost = snapshot.peerHost, !peerHost.isEmpty,
              let secret = KeychainSecretStore.loadSecret(),
              let keys = try? ProtocolKeys(pairingSecret: secret) else {
            return
        }

        // Persist outgoing counter BEFORE sending.
        guard let counterAndState = try? stateStore.update({ state -> (Int64, SyncState) in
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
            try? stateStore.update { $0.lastSyncResult = "send failed (\(reason))" }
            scheduleRetry(reason: reason, failedAttempt: attempt)
            return
        }

        let latest = stateStore.snapshot()
        guard let ack = try? FrameCodec.decode(
            frameData: ackFrame,
            expectedSender: ProtocolConstants.senderPhone,
            key: keys.phoneToMacSymmetricKey,
            lastAcceptedCounter: latest.effectiveLastAcceptedAckCounter
        ), ack.type == .ack, KeychainSecretStore.loadSecret() == secret else {
            AgentPaths.appendLog("ack validation failed (\(reason))")
            return
        }

        let applyTarget = try? stateStore.update { state -> Bool? in
            state.lastAcceptedAckCounter = ack.messageCounter
            state.lastSyncIso = ISO8601DateFormatter().string(from: Date())
            state.lastSyncResult = "synced (\(reason))"
            // Paused while the exchange was in flight: accept the counter, ignore the state.
            if state.isPaused { return nil }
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
            applyMacDnd(isDndOn: applyTarget)
        }
        if attempt > 0 {
            AgentPaths.appendLog("send succeeded on retry \(attempt) (\(reason))")
        }
        refreshMenuBar()
    }

    private func scheduleRetry(reason: String, failedAttempt: Int) {
        let delays = ProtocolConstants.sendRetryDelaysSeconds
        guard failedAttempt < delays.count else { return }
        let retry = DispatchWorkItem { [weak self] in
            self?.performSend(reason: reason, attempt: failedAttempt + 1)
        }
        pendingRetry = retry
        sendQueue.asyncAfter(deadline: .now() + .seconds(delays[failedAttempt]), execute: retry)
    }

    private func shortStatusLine() -> String {
        let state = stateStore.snapshot()
        let paired = KeychainSecretStore.loadSecret() != nil
        if !paired { return "Not paired" }
        if state.isPaused { return "Paused" }
        if let warning = failedShortcutWarning(state) { return warning }
        return state.isDndOn ? "Paired · Last known DND: On" : "Paired · Last known DND: Off"
    }

    private func detailedStatus() -> String {
        let state = stateStore.snapshot()
        let isPaired = KeychainSecretStore.loadSecret() != nil
        let warning = failedShortcutWarning(state).map { ["Warning: \($0). Check that it exists in Shortcuts."] } ?? []
        return ([
            "Paired: \(isPaired ? "yes" : "no")",
            "Paused: \(state.isPaused ? "yes" : "no")",
            "Menu bar icon: \(state.isMenuBarEnabled ? "on" : "off")",
            "Listen port: \(state.listenPort)",
            "Last known DND: \(state.isDndOn ? "on" : "off") (v\(state.stateVersion))",
            "Note: macOS has no public API to read current Focus state; value above is last known on disk.",
            "Last sync: \(state.lastSyncIso ?? "never") (\(state.lastSyncResult ?? "none"))"
        ] + warning).joined(separator: "\n")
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
