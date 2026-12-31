import AppKit
import Foundation
import PingPortProtocol

/// Coordinates TCP transport, Bonjour (advertiser + on-demand resolver), Unix control socket,
/// `pingport://dnd?state=on|off` URL scheme, Shortcuts runner, Keychain, native menu bar item,
/// tabbed Setup/Settings SwiftUI window, and rich notification mirroring.
final class SyncAgent: NSObject, @unchecked Sendable {
    private let stateStore = AgentStateStore()
    private let shortcutRunner = ShortcutRunner()
    private let bonjourAdvertiser = BonjourAdvertiser()
    private var notificationMirrorManager: NotificationMirrorManager?
    private var tcpServer: TcpSyncServer?
    private var controlServer: UnixControlSocketServer?
    private var eventMonitor: SystemEventMonitor?
    private var menuBarController: MenuBarController?
    private var setupWindowController: SetupWindowController?
    private let sendQueue = DispatchQueue(label: "com.shovon05.pingport.sender")
    private let pairingLock = NSLock()
    private var pendingPairingSecret: Data?
    private var pendingPairingExpiresAt: Date?
    private let statsLock = NSLock()
    private var relayedNotificationCount: Int = 0
    private var notificationsDenied: Bool = false

    @MainActor
    func runForever(openWindowOnStart: Bool = false) throws {
        try AgentPaths.ensurePrivateDirectories()
        LegacyMigration.migrateStateIfNeeded()
        LegacyMigration.migrateKeychainSecretIfNeeded()
        let initialState = stateStore.snapshot()

        // Register URL event handler BEFORE app.run() so cold-launched pingport://dnd URLs work.
        NSAppleEventManager.shared().setEventHandler(
            self,
            andSelector: #selector(handleGetUrlEvent(_:withReplyEvent:)),
            forEventClass: AEEventClass(kInternetEventClass),
            andEventID: AEEventID(kAEGetURL)
        )

        let mirrorManager = NotificationMirrorManager(
            onReply: { [weak self] notificationId, replyText in
                self?.sendNotificationReply(notificationId: notificationId, replyText: replyText)
            },
            onAction: { [weak self] notificationId, actionIndex in
                self?.sendNotificationAction(notificationId: notificationId, actionIndex: actionIndex)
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
            self?.notificationMirrorManager?.reconcileDismissedNotifications()
            self?.sendCurrentStateToPeer(reason: reason)
        }
        monitor.start()
        eventMonitor = monitor

        let app = NSApplication.shared
        app.setActivationPolicy(.accessory)

        let windowController = SetupWindowController()
        windowController.viewModel.onRefreshRequested = { [weak self] in
            self?.notificationMirrorManager?.reconcileDismissedNotifications()
            self?.refreshSetupWindow()
        }
        windowController.viewModel.onSaveDeviceName = { [weak self] newName in
            self?.updateDeviceName(newName)
        }
        windowController.viewModel.onSetFeatureEnabled = { [weak self] feature, enabled in
            self?.setFeatureEnabled(feature, enabled: enabled)
        }
        windowController.viewModel.onRequestNotifications = { [weak self] in
            guard let agent = self else { return }
            agent.notificationMirrorManager?.requestAuthorizationIfNeeded { _ in
                Task { @MainActor in
                    agent.refreshSetupWindow()
                    agent.refreshMenuBar()
                }
            }
        }
        windowController.viewModel.onGeneratePairing = { [weak self] in
            self?.openPairingWindowAndFormat()
        }
        windowController.viewModel.onTogglePause = { [weak self] in
            guard let self else { return }
            let paused = self.stateStore.snapshot().isPaused
            _ = self.handleControlCommand(paused ? "resume" : "pause")
            self.refreshSetupWindow()
        }
        windowController.viewModel.onUnpair = { [weak self] in
            _ = self?.handleControlCommand("unpair")
            self?.refreshSetupWindow()
        }
        windowController.viewModel.onOpenLogs = {
            NSWorkspace.shared.open(AgentPaths.logFileUrl)
        }
        setupWindowController = windowController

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
            notificationsDeniedProvider: { [weak self] in
                guard let self else { return false }
                self.statsLock.lock()
                defer { self.statsLock.unlock() }
                return self.notificationsDenied
            },
            onMenuWillOpen: { [weak self] in
                self?.notificationMirrorManager?.reconcileDismissedNotifications()
                self?.refreshNotificationAuthorizationFlag()
            },
            onOpenWindow: { [weak self] in
                self?.setupWindowController?.show(tab: .status, generateQrIfUnpaired: true)
            },
            onOpenDndSetup: { [weak self] in
                self?.setupWindowController?.show(tab: .dnd, generateQrIfUnpaired: false)
            },
            onShowPairingQr: { [weak self] in
                self?.setupWindowController?.show(tab: .pairing, generateQrIfUnpaired: false)
                self?.setupWindowController?.viewModel.generateNewQr()
            },
            onOpenNotificationSettings: { [weak self] in
                self?.setupWindowController?.viewModel.openNotificationSettings()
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
        menuBarController = controller

        refreshNotificationAuthorizationFlag()
        AgentPaths.appendLog("agent started on port \(initialState.listenPort) bundled=\(mirrorManager.isBundled)")
        sendCurrentStateToPeer(reason: "agent-start")

        let isPaired = KeychainSecretStore.loadSecret() != nil
        if openWindowOnStart || !isPaired {
            refreshSetupWindow()
            windowController.show(tab: isPaired ? .status : .pairing, generateQrIfUnpaired: !isPaired)
        }

        app.run()
    }

    @objc private func handleGetUrlEvent(_ event: NSAppleEventDescriptor, withReplyEvent replyEvent: NSAppleEventDescriptor) {
        guard let urlString = event.paramDescriptor(forKeyword: AEKeyword(keyDirectObject))?.stringValue,
              let url = URL(string: urlString),
              url.scheme?.lowercased() == "pingport",
              url.host?.lowercased() == "dnd",
              let components = URLComponents(url: url, resolvingAgainstBaseURL: false),
              let stateValue = components.queryItems?.first(where: { $0.name == "state" })?.value?.lowercased(),
              (stateValue == "on" || stateValue == "off") else {
            return
        }
        AgentPaths.appendLog("url report: pingport://dnd?state=\(stateValue)")
        _ = handleControlCommand("report \(stateValue)")
    }

    private func setFeatureEnabled(_ feature: SyncFeature, enabled: Bool) {
        try? stateStore.update { state in
            switch feature {
            case .notifications: state.notificationsEnabled = enabled
            case .dnd: state.dndSyncEnabled = enabled
            }
        }
        AgentPaths.appendLog("feature \(feature.rawValue) enabled=\(enabled)")
        if feature == .dnd && enabled {
            sendCurrentStateToPeer(reason: "dnd-enabled")
        }
        refreshMenuBar()
    }

    private func refreshNotificationAuthorizationFlag() {
        notificationMirrorManager?.checkAuthorizationStatus { [weak self] status in
            guard let self else { return }
            let denied = (status == .denied)
            let allowed = (status == .authorized || status == .provisional)
            self.statsLock.lock()
            let changed = (self.notificationsDenied != denied)
            self.notificationsDenied = denied
            self.statsLock.unlock()
            Task { @MainActor [weak self] in
                self?.setupWindowController?.viewModel.notificationsAllowed = allowed
                self?.setupWindowController?.viewModel.notificationStatusKnown = true
                if changed {
                    self?.menuBarController?.refresh()
                }
            }
        }
    }

    @MainActor
    private func refreshSetupWindow() {
        let state = stateStore.snapshot()
        let isPaired = KeychainSecretStore.loadSecret() != nil
        statsLock.lock()
        let relayed = relayedNotificationCount
        statsLock.unlock()

        setupWindowController?.viewModel.applySnapshot(
            deviceName: state.effectiveDeviceName,
            peerName: state.peerName,
            peerHost: state.peerHost,
            isPaired: isPaired,
            isPaused: state.isPaused,
            isDndOn: state.isDndOn,
            notificationsEnabled: state.isNotificationsEnabled,
            dndSyncEnabled: state.isDndSyncEnabled,
            lastSyncText: state.lastSyncIso ?? "Never",
            relayedCount: relayed,
            isBundled: notificationMirrorManager?.isBundled ?? false
        )

        let shortcuts = ShortcutRunner.shortcutStatus()
        setupWindowController?.viewModel.hasShortcutOn = shortcuts.hasOn
        setupWindowController?.viewModel.hasShortcutOff = shortcuts.hasOff
        refreshNotificationAuthorizationFlag()
    }

    private func updateDeviceName(_ rawName: String) {
        let trimmed = rawName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        let safe = String(trimmed.replacingOccurrences(of: "\0", with: "").prefix(64))
        try? stateStore.update { $0.deviceName = safe }
        sendDeviceInfoToPeer()
        refreshMenuBar()
    }

    private func openPairingWindowAndFormat() -> String? {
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
            return pairing.formatted()
        } catch {
            return nil
        }
    }

    private func handleControlCommand(_ rawCommand: String) -> String {
        let parts = rawCommand.split(separator: " ").map(String.init)
        guard let verb = parts.first else { return "error: empty command" }

        switch verb {
        case "open":
            Task { @MainActor [weak self] in
                self?.refreshSetupWindow()
                self?.setupWindowController?.show(tab: .status, generateQrIfUnpaired: true)
            }
            return "ok"

        case "report":
            guard parts.count == 2, (parts[1] == "on" || parts[1] == "off") else {
                return "error: expected report on|off"
            }
            let reportedIsDndOn = parts[1] == "on"
            if !stateStore.snapshot().isDndSyncEnabled {
                return "ok: dnd sync disabled"
            }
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
                Task { @MainActor [weak self] in self?.refreshSetupWindow() }
                return "ok"
            } catch {
                return "error: failed to save state"
            }

        case "pair":
            guard let formatted = openPairingWindowAndFormat() else {
                return "error: failed to start pairing"
            }
            return "pair:\(formatted)"

        case "unpair":
            KeychainSecretStore.deleteSecret()
            pairingLock.lock()
            pendingPairingSecret = nil
            pendingPairingExpiresAt = nil
            pairingLock.unlock()
            try? stateStore.update { state in
                state.peerHost = nil
                state.peerName = nil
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
            sendDeviceInfoToPeer()
            Task { @MainActor [weak self] in
                self?.setupWindowController?.viewModel.pairingQrImage = nil
                self?.setupWindowController?.viewModel.pairingString = nil
                self?.setupWindowController?.viewModel.selectedTab = .status
                self?.setupWindowController?.viewModel.statusNotice = "Paired successfully!"
                self?.refreshSetupWindow()
            }
        }

        var shouldApplyDnd: Bool?
        let responseCounter: Int64
        let responseState: SyncState

        switch message.type {
        case .deviceInfo:
            do {
                let result = try stateStore.update { state -> (Int64, SyncState) in
                    if completedNewPairing { state.outgoingCounter = 0 }
                    state.lastAcceptedCounter = message.messageCounter
                    if !remoteIp.isEmpty { state.peerHost = remoteIp }
                    if let name = message.deviceName, !name.isEmpty {
                        state.peerName = name
                    }
                    state.outgoingCounter += 1
                    return (state.outgoingCounter, state.syncState)
                }
                responseCounter = result.0
                responseState = result.1
                shouldApplyDnd = nil
                refreshMenuBar()
                Task { @MainActor [weak self] in self?.refreshSetupWindow() }
            } catch {
                return nil
            }

        case .notificationPosted:
            do {
                let result = try stateStore.update { state -> (Int64, SyncState, Bool) in
                    if completedNewPairing { state.outgoingCounter = 0 }
                    state.lastAcceptedCounter = message.messageCounter
                    if !remoteIp.isEmpty { state.peerHost = remoteIp }
                    state.outgoingCounter += 1
                    return (state.outgoingCounter, state.syncState, !state.isPaused && state.isNotificationsEnabled)
                }
                responseCounter = result.0
                responseState = result.1
                if result.2 {
                    statsLock.lock()
                    relayedNotificationCount += 1
                    statsLock.unlock()
                    notificationMirrorManager?.reconcileDismissedNotifications()
                    notificationMirrorManager?.showNotification(message: message)
                }
                shouldApplyDnd = nil
                refreshMenuBar()
            } catch {
                return nil
            }

        case .notificationRemoved:
            do {
                let result = try stateStore.update { state -> (Int64, SyncState) in
                    if completedNewPairing { state.outgoingCounter = 0 }
                    state.lastAcceptedCounter = message.messageCounter
                    if !remoteIp.isEmpty { state.peerHost = remoteIp }
                    state.outgoingCounter += 1
                    return (state.outgoingCounter, state.syncState)
                }
                responseCounter = result.0
                responseState = result.1
                if let notificationId = message.notificationId {
                    notificationMirrorManager?.removeNotification(notificationId: notificationId, timestamp: message.timestamp)
                }
                shouldApplyDnd = nil
            } catch {
                return nil
            }

        case .notificationActive:
            do {
                let result = try stateStore.update { state -> (Int64, SyncState, Bool) in
                    if completedNewPairing { state.outgoingCounter = 0 }
                    state.lastAcceptedCounter = message.messageCounter
                    if !remoteIp.isEmpty { state.peerHost = remoteIp }
                    state.outgoingCounter += 1
                    return (state.outgoingCounter, state.syncState, !state.isPaused && state.isNotificationsEnabled)
                }
                responseCounter = result.0
                responseState = result.1
                if result.2, let ids = message.activeIds {
                    notificationMirrorManager?.applyActiveSnapshot(ids: ids)
                }
                shouldApplyDnd = nil
            } catch {
                return nil
            }

        case .state, .ack:
            do {
                let result = try stateStore.update { state -> (Bool?, Int64, SyncState) in
                    if completedNewPairing { state.outgoingCounter = 0 }
                    state.lastAcceptedCounter = message.messageCounter
                    if !remoteIp.isEmpty { state.peerHost = remoteIp }
                    let activeDnd = !state.isPaused && state.isDndSyncEnabled
                    let merge = StateMerger.merge(
                        current: state.syncState,
                        incoming: SyncState(isDndOn: message.isDndOn, stateVersion: message.stateVersion)
                    )
                    let applyTarget: Bool?
                    if activeDnd && merge.didChangeLocalState {
                        state.isDndOn = merge.state.isDndOn
                        state.stateVersion = merge.state.stateVersion
                        applyTarget = merge.state.isDndOn
                    } else if activeDnd {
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

        case .notificationReply, .notificationAction, .notificationDismiss:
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

    private func sendDeviceInfoToPeer() {
        let name = stateStore.snapshot().effectiveDeviceName
        sendFrameAsync { counter in
            try ProtocolMessage.deviceInfo(messageCounter: counter, deviceName: name)
        }
    }

    private func sendNotificationReply(notificationId: String, replyText: String) {
        guard stateStore.snapshot().isNotificationsEnabled else { return }
        sendFrameAsync { counter in
            try ProtocolMessage.notificationReply(
                messageCounter: counter,
                notificationId: notificationId,
                replyText: replyText,
                attemptId: UUID().uuidString
            )
        }
    }

    private func sendNotificationAction(notificationId: String, actionIndex: Int) {
        guard stateStore.snapshot().isNotificationsEnabled else { return }
        sendFrameAsync { counter in
            try ProtocolMessage.notificationAction(
                messageCounter: counter,
                notificationId: notificationId,
                actionIndex: actionIndex,
                attemptId: UUID().uuidString
            )
        }
    }

    private func sendNotificationDismiss(notificationId: String) {
        guard stateStore.snapshot().isNotificationsEnabled else { return }
        sendFrameAsync { counter in
            try ProtocolMessage.notificationDismiss(
                messageCounter: counter,
                notificationId: notificationId
            )
        }
    }

    private func exchangeWithBonjourFallback(host: String, port: UInt16, frame: Data) -> Data? {
        if let ack = TcpSyncClient.exchange(host: host, port: port, outgoingFrame: frame) {
            return ack
        }
        // On-demand single Bonjour lookup if saved host failed (e.g., DHCP IP change or link-local IPv6).
        guard let resolved = BonjourPeerResolver.resolveOnce() else {
            return nil
        }
        try? stateStore.update {
            $0.peerHost = resolved.host
            $0.peerPort = resolved.port
        }
        return TcpSyncClient.exchange(host: resolved.host, port: resolved.port, outgoingFrame: frame)
    }

    private func sendFrameAsync(_ builder: @escaping @Sendable (Int64) throws -> ProtocolMessage) {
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
            let ackFrame = self.exchangeWithBonjourFallback(
                host: peerHost,
                port: snapshot.peerPort,
                frame: frame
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
                  snapshot.isDndSyncEnabled,
                  let peerHost = snapshot.peerHost, !peerHost.isEmpty,
                  let secret = KeychainSecretStore.loadSecret(),
                  let keys = try? ProtocolKeys(pairingSecret: secret) else {
                return
            }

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

            guard let ackFrame = self.exchangeWithBonjourFallback(
                host: peerHost,
                port: snapshot.peerPort,
                frame: frame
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
        if !paired { return "Not paired — click Open PingPort" }
        if state.isPaused { return "Sync paused" }
        let peer = state.peerName ?? "phone"
        if !state.isDndSyncEnabled { return "\(peer) · Notifications only" }
        return state.isDndOn ? "\(peer) · DND On (last known)" : "\(peer) · DND Off (last known)"
    }

    private func menuDetailLine() -> String {
        statsLock.lock()
        let relayed = relayedNotificationCount
        statsLock.unlock()
        let state = stateStore.snapshot()
        let syncText = state.lastSyncResult ?? "no sync yet"
        return "\(relayed) relayed · \(syncText)"
    }

    private func detailedStatus() -> String {
        let state = stateStore.snapshot()
        let isPaired = KeychainSecretStore.loadSecret() != nil
        return [
            "Version: 1.2.1 (arm64)",
            "Device name: \(state.effectiveDeviceName)",
            "Paired: \(isPaired ? "yes (\(state.peerName ?? "Android phone"))" : "no")",
            "Paused: \(state.isPaused ? "yes" : "no")",
            "Notifications sync: \(state.isNotificationsEnabled ? "on" : "off")",
            "DND sync: \(state.isDndSyncEnabled ? "on" : "off")",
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
