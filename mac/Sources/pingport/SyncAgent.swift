import AppKit
import Foundation
import PingPortProtocol

/// Coordinates TCP transport, Bonjour (advertiser + on-demand resolver), Unix control socket,
/// `pingport://dnd?state=on|off` URL scheme, Shortcuts runner, Keychain, native menu bar item,
/// tabbed Setup/Settings SwiftUI window, and rich notification mirroring.
final class SyncAgent: NSObject, @unchecked Sendable {
    private let stateStore: AgentStateStore = {
        // Must run before the store reads the file, or migrated state would be overwritten.
        LegacyMigration.migrateStateIfNeeded()
        return AgentStateStore()
    }()
    private let shortcutRunner = ShortcutRunner()
    private let bonjourAdvertiser = BonjourAdvertiser()
    private var notificationMirrorManager: NotificationMirrorManager?
    private var tcpServer: TcpSyncServer?
    private var controlServer: UnixControlSocketServer?
    private var eventMonitor: SystemEventMonitor?
    private var menuBarController: MenuBarController?
    private var setupWindowController: SetupWindowController?
    private let sendQueue = DispatchQueue(label: "com.shovon05.pingport.sender")
    private let sendPendingLock = NSLock()
    private var isSendPending = false
    /// Only touched on sendQueue.
    private var pendingRetry: DispatchWorkItem?
    private let pairingLock = NSLock()
    private var pendingPairingSecret: Data?
    private var pendingPairingExpiresAt: Date?
    private let statsLock = NSLock()
    private var relayedNotificationCount: Int = 0
    private var notificationsDenied: Bool = false

    @MainActor
    func runForever(openWindowOnStart: Bool = false) throws {
        try AgentPaths.ensurePrivateDirectories()
        AgentPaths.removeLegacyLogFile()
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
            onCallControl: { [weak self] notificationId, control in
                self?.sendNotificationCallControl(notificationId: notificationId, control: control)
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
            self?.retryFailedApply()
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
        windowController.viewModel.onSetMenuBarEnabled = { [weak self] enabled in
            self?.setMenuBarEnabled(enabled)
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
        windowController.viewModel.onCheckUpdates = { [weak self] force in
            self?.checkForUpdates(force: force)
        }
        windowController.viewModel.onInstallUpdate = { [weak self] update in
            self?.installUpdate(update)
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
                self?.checkForUpdates(force: false)
            },
            onOpenDndSetup: { [weak self] in
                self?.setupWindowController?.show(tab: .dnd, generateQrIfUnpaired: false)
            },
            onOpenNotificationSettings: { [weak self] in
                self?.setupWindowController?.viewModel.openNotificationSettings()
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
        menuBarController = controller

        refreshNotificationAuthorizationFlag()
        AgentPaths.appendLog("agent started on port \(initialState.listenPort) bundled=\(mirrorManager.isBundled)")
        consumePendingReport()
        retryFailedApply()
        sendCurrentStateToPeer(reason: "agent-start")

        installMainMenu()
        app.delegate = self

        let isPaired = KeychainSecretStore.loadSecret() != nil
        if openWindowOnStart || !isPaired {
            refreshSetupWindow()
            windowController.show(tab: .status, generateQrIfUnpaired: !isPaired)
            checkForUpdates(force: false)
        }

        app.run()
    }

    @MainActor
    private func installMainMenu() {
        let mainMenu = NSMenu()

        // App menu: enables Cmd+Q to quit cleanly from the PingPort window.
        let appMenuItem = NSMenuItem()
        let appMenu = NSMenu(title: "PingPort")
        let quitItem = NSMenuItem(
            title: "Quit PingPort",
            action: #selector(NSApplication.terminate(_:)),
            keyEquivalent: "q"
        )
        quitItem.keyEquivalentModifierMask = .command
        appMenu.addItem(quitItem)
        appMenuItem.submenu = appMenu
        mainMenu.addItem(appMenuItem)

        // File menu: enables Cmd+W to close/hide the window while sync keeps running.
        let fileMenuItem = NSMenuItem()
        let fileMenu = NSMenu(title: "File")
        let closeItem = NSMenuItem(
            title: "Close Window",
            action: #selector(NSWindow.performClose(_:)),
            keyEquivalent: "w"
        )
        closeItem.keyEquivalentModifierMask = .command
        fileMenu.addItem(closeItem)
        fileMenuItem.submenu = fileMenu
        mainMenu.addItem(fileMenuItem)

        // Edit menu: enables standard Cmd+C / Cmd+V / Cmd+X / Cmd+A inside text fields.
        let editMenuItem = NSMenuItem()
        let editMenu = NSMenu(title: "Edit")
        editMenu.addItem(NSMenuItem(title: "Cut", action: #selector(NSText.cut(_:)), keyEquivalent: "x"))
        editMenu.addItem(NSMenuItem(title: "Copy", action: #selector(NSText.copy(_:)), keyEquivalent: "c"))
        editMenu.addItem(NSMenuItem(title: "Paste", action: #selector(NSText.paste(_:)), keyEquivalent: "v"))
        editMenu.addItem(NSMenuItem(title: "Select All", action: #selector(NSText.selectAll(_:)), keyEquivalent: "a"))
        editMenuItem.submenu = editMenu
        mainMenu.addItem(editMenuItem)

        NSApplication.shared.mainMenu = mainMenu
    }

    private func openStatusWindow() {
        let isPaired = KeychainSecretStore.loadSecret() != nil
        Task { @MainActor [weak self] in
            self?.refreshSetupWindow()
            self?.setupWindowController?.show(tab: .status, generateQrIfUnpaired: !isPaired)
            self?.checkForUpdates(force: false)
        }
    }

    private func consumePendingReport() {
        guard let data = try? Data(contentsOf: AgentPaths.pendingReportUrl) else { return }
        try? FileManager.default.removeItem(at: AgentPaths.pendingReportUrl)
        let value = String(decoding: data, as: UTF8.self)
        guard value == "on" || value == "off" else { return }
        AgentPaths.appendLog("applying report saved while agent was stopped: \(value)")
        _ = handleControlCommand("report \(value)")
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

    private func setMenuBarEnabled(_ enabled: Bool) {
        try? stateStore.update { $0.isMenuBarEnabled = enabled }
        Task { @MainActor [weak self] in
            self?.menuBarController?.setEnabled(enabled)
        }
    }

    private func checkForUpdates(force: Bool) {
        if force {
            Task { @MainActor [weak self] in
                self?.setupWindowController?.viewModel.isCheckingUpdate = true
                self?.setupWindowController?.viewModel.statusNotice = "Checking GitHub for updates…"
            }
        }
        UpdateChecker.checkForUpdates(force: force) { [weak self] result in
            Task { @MainActor [weak self] in
                guard let vm = self?.setupWindowController?.viewModel else { return }
                vm.isCheckingUpdate = false
                switch result {
                case .success(let update):
                    vm.availableUpdate = update
                    if let update {
                        vm.statusNotice = "Update available: PingPort \(update.version)"
                    } else if force {
                        vm.statusNotice = "You are on the latest version (v\(UpdateChecker.currentVersion))."
                    }
                case .failure(let error):
                    if force {
                        vm.statusNotice = "Update check failed: \(error.localizedDescription)"
                    }
                }
            }
        }
    }

    private func installUpdate(_ update: AvailableUpdate) {
        Task { @MainActor [weak self] in
            self?.setupWindowController?.viewModel.isInstallingUpdate = true
        }
        UpdateChecker.downloadAndInstall(
            update,
            progress: { [weak self] status in
                Task { @MainActor [weak self] in
                    self?.setupWindowController?.viewModel.statusNotice = status
                }
            },
            completion: { [weak self] result in
                Task { @MainActor [weak self] in
                    guard let vm = self?.setupWindowController?.viewModel else { return }
                    vm.isInstallingUpdate = false
                    if case .failure(let error) = result {
                        vm.statusNotice = error.localizedDescription
                    }
                }
            }
        )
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
            isMenuBarEnabled: state.isMenuBarEnabled,
            lastSyncText: state.lastSyncIso ?? "Never",
            relayedCount: relayed,
            isBundled: notificationMirrorManager?.isBundled ?? false,
            shortcutWarning: failedShortcutWarning(state)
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
            // A live report is newer than one saved while the agent was not answering.
            try? FileManager.default.removeItem(at: AgentPaths.pendingReportUrl)
            if !stateStore.snapshot().isDndSyncEnabled {
                return "ok: dnd sync disabled"
            }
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

        // The listener accepts requests only; acks are read by the side that dialed.
        guard let message = decodedMessage, let keys = activeKeys, message.type != .ack else {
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
                    state.acceptRequest(
                        counter: message.messageCounter,
                        remoteIp: remoteIp,
                        isNewPairing: completedNewPairing
                    )
                    if let name = message.deviceName, !name.isEmpty {
                        state.peerName = name
                    }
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
                    state.acceptRequest(
                        counter: message.messageCounter,
                        remoteIp: remoteIp,
                        isNewPairing: completedNewPairing
                    )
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
                    state.acceptRequest(
                        counter: message.messageCounter,
                        remoteIp: remoteIp,
                        isNewPairing: completedNewPairing
                    )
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
                    state.acceptRequest(
                        counter: message.messageCounter,
                        remoteIp: remoteIp,
                        isNewPairing: completedNewPairing
                    )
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

        case .state:
            do {
                let result = try stateStore.update { state -> (Bool?, Int64, SyncState) in
                    state.acceptRequest(
                        counter: message.messageCounter,
                        remoteIp: remoteIp,
                        isNewPairing: completedNewPairing
                    )
                    let activeDnd = !state.isPaused && state.isDndSyncEnabled
                    let incoming = SyncState(isDndOn: message.isDndOn, stateVersion: message.stateVersion)
                    let merge = StateMerger.merge(current: state.syncState, incoming: incoming)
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
                    state.lastSyncIso = Date().ISO8601Format()
                    state.lastSyncResult = "received \(message.type.rawValue)"
                    let reply = StateMerger.ackState(
                        isPaused: !activeDnd,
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

        case .ack, .notificationReply, .notificationAction, .notificationCallControl, .notificationDismiss:
            return nil
        }

        if completedNewPairing {
            // Only now is the phone's address saved.
            sendDeviceInfoToPeer()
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

    private func sendDeviceInfoToPeer() {
        let name = stateStore.snapshot().effectiveDeviceName
        sendFrameAsync { counter in
            try ProtocolMessage.deviceInfo(messageCounter: counter, deviceName: name)
        }
    }

    private func sendNotificationReply(notificationId: String, replyText: String) {
        guard stateStore.snapshot().isNotificationsEnabled else { return }
        // One id for every attempt, so the phone can drop duplicates.
        let attemptId = UUID().uuidString
        sendFrameAsync { counter in
            try ProtocolMessage.notificationReply(
                messageCounter: counter,
                notificationId: notificationId,
                replyText: replyText,
                attemptId: attemptId
            )
        }
    }

    private func sendNotificationAction(notificationId: String, actionIndex: Int) {
        guard stateStore.snapshot().isNotificationsEnabled else { return }
        // One id for every attempt, so the phone can drop duplicates.
        let attemptId = UUID().uuidString
        sendFrameAsync { counter in
            try ProtocolMessage.notificationAction(
                messageCounter: counter,
                notificationId: notificationId,
                actionIndex: actionIndex,
                attemptId: attemptId
            )
        }
    }

    private func sendNotificationCallControl(notificationId: String, control: String) {
        guard stateStore.snapshot().isNotificationsEnabled,
              (control == "hangup" || control == "silence") else {
            return
        }
        let attemptId = UUID().uuidString
        sendFrameAsync { counter in
            try ProtocolMessage.notificationCallControl(
                messageCounter: counter,
                notificationId: notificationId,
                control: control,
                attemptId: attemptId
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

    private enum ExchangeResult {
        case unreachable
        case invalidAck
        case ack(ProtocolMessage)
    }

    /// Runs on sendQueue. Sends one request and authenticates its ack. If the saved address fails,
    /// tries one Bonjour lookup with a fresh frame (the peer may have accepted the first counter),
    /// and remembers the new address only after the ack proves it is our phone.
    private func exchangeVerified(
        snapshot: PersistedAgentState,
        peerHost: String,
        secret: Data,
        keys: ProtocolKeys,
        build: (Int64, SyncState) throws -> ProtocolMessage
    ) -> ExchangeResult {
        func attempt(host: String, port: UInt16) -> Data? {
            // Persist outgoing counter BEFORE sending.
            guard let next = try? stateStore.update({ state -> (Int64, SyncState) in
                state.outgoingCounter += 1
                return (state.outgoingCounter, state.syncState)
            }),
            let message = try? build(next.0, next.1),
            let frame = try? FrameCodec.encode(
                message: message,
                sender: ProtocolConstants.senderMac,
                key: keys.macToPhoneSymmetricKey
            ) else {
                return nil
            }
            return TcpSyncClient.exchange(host: host, port: port, outgoingFrame: frame)
        }

        var discovered: (host: String, port: UInt16)?
        var ackFrame = attempt(host: peerHost, port: snapshot.peerPort)
        if ackFrame == nil, let resolved = BonjourPeerResolver.resolveOnce() {
            discovered = resolved
            ackFrame = attempt(host: resolved.host, port: resolved.port)
        }
        guard let ackFrame else { return .unreachable }

        guard let ack = try? FrameCodec.decode(
            frameData: ackFrame,
            expectedSender: ProtocolConstants.senderPhone,
            key: keys.phoneToMacSymmetricKey,
            lastAcceptedCounter: stateStore.snapshot().effectiveLastAcceptedAckCounter
        ), ack.type == .ack, KeychainSecretStore.loadSecret() == secret else {
            return .invalidAck
        }
        try? stateStore.update { state in
            state.lastAcceptedAckCounter = ack.messageCounter
            if let discovered {
                state.peerHost = discovered.host
                state.peerPort = discovered.port
            }
        }
        return .ack(ack)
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
            _ = self.exchangeVerified(snapshot: snapshot, peerHost: peerHost, secret: secret, keys: keys) { counter, _ in
                try builder(counter)
            }
        }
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
        guard !state.isPaused, state.isDndSyncEnabled, let target = state.failedApplyIsDndOn, target == state.isDndOn else { return }
        applyMacDnd(isDndOn: target)
    }

    private func failedShortcutWarning(_ state: PersistedAgentState) -> String? {
        guard let target = state.failedApplyIsDndOn, target == state.isDndOn else { return nil }
        return "Shortcut \"\(target ? ShortcutRunner.onShortcutName : ShortcutRunner.offShortcutName)\" failed; Mac DND may be wrong"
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
              snapshot.isDndSyncEnabled,
              let peerHost = snapshot.peerHost, !peerHost.isEmpty,
              let secret = KeychainSecretStore.loadSecret(),
              let keys = try? ProtocolKeys(pairingSecret: secret) else {
            return
        }

        let result = exchangeVerified(snapshot: snapshot, peerHost: peerHost, secret: secret, keys: keys) { counter, current in
            try ProtocolMessage(
                type: .state,
                isDndOn: current.isDndOn,
                stateVersion: current.stateVersion,
                messageCounter: counter
            )
        }
        let ack: ProtocolMessage
        switch result {
        case .unreachable:
            AgentPaths.appendLog("send failed (\(reason)) to peer")
            try? stateStore.update { $0.lastSyncResult = "send failed (\(reason))" }
            scheduleRetry(reason: reason, failedAttempt: attempt)
            return
        case .invalidAck:
            AgentPaths.appendLog("ack validation failed (\(reason))")
            return
        case .ack(let message):
            ack = message
        }

        let applyTarget = try? stateStore.update { state -> Bool? in
            state.lastSyncIso = Date().ISO8601Format()
            state.lastSyncResult = "synced (\(reason))"
            // Paused or switched off while the exchange was in flight: ignore the state.
            if state.isPaused || !state.isDndSyncEnabled { return nil }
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
        if !paired { return "Not paired — click Open PingPort" }
        if state.isPaused { return "Sync paused" }
        let peer = state.peerName ?? "phone"
        if !state.isDndSyncEnabled { return "\(peer) · Notifications only" }
        if let warning = failedShortcutWarning(state) { return warning }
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
        let warning = failedShortcutWarning(state).map { ["Warning: \($0). Check that it exists in Shortcuts."] } ?? []
        return ([
            "Version: 1.4.2 (arm64)",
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

extension SyncAgent: NSApplicationDelegate {
    @MainActor
    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        openStatusWindow()
        return true
    }
}
