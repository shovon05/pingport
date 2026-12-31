import AppKit
import Foundation

/// Native macOS status bar item running inside `PingPort.app` (visible by default).
/// Shows live connection/DND status, a warning row when macOS Notifications are disabled
/// (matching vmd1/gossip's MenuBarView), and quick access to Settings, DND Setup, and QR pairing.
@MainActor
final class MenuBarController: NSObject {
    private var statusItem: NSStatusItem?
    private let statusProvider: () -> String
    private let detailProvider: () -> String
    private let isPausedProvider: () -> Bool
    private let notificationsDeniedProvider: () -> Bool
    private let onMenuWillOpen: () -> Void
    private let onOpenWindow: () -> Void
    private let onOpenDndSetup: () -> Void
    private let onShowPairingQr: () -> Void
    private let onOpenNotificationSettings: () -> Void
    private let onTogglePause: () -> Void
    private let onOpenLogs: () -> Void
    private let onQuit: () -> Void

    init(
        statusProvider: @escaping () -> String,
        detailProvider: @escaping () -> String,
        isPausedProvider: @escaping () -> Bool,
        notificationsDeniedProvider: @escaping () -> Bool,
        onMenuWillOpen: @escaping () -> Void,
        onOpenWindow: @escaping () -> Void,
        onOpenDndSetup: @escaping () -> Void,
        onShowPairingQr: @escaping () -> Void,
        onOpenNotificationSettings: @escaping () -> Void,
        onTogglePause: @escaping () -> Void,
        onOpenLogs: @escaping () -> Void,
        onQuit: @escaping () -> Void
    ) {
        self.statusProvider = statusProvider
        self.detailProvider = detailProvider
        self.isPausedProvider = isPausedProvider
        self.notificationsDeniedProvider = notificationsDeniedProvider
        self.onMenuWillOpen = onMenuWillOpen
        self.onOpenWindow = onOpenWindow
        self.onOpenDndSetup = onOpenDndSetup
        self.onShowPairingQr = onShowPairingQr
        self.onOpenNotificationSettings = onOpenNotificationSettings
        self.onTogglePause = onTogglePause
        self.onOpenLogs = onOpenLogs
        self.onQuit = onQuit
        super.init()
    }

    func setEnabled(_ enabled: Bool) {
        if enabled {
            if statusItem != nil { return }
            let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
            updateSymbol(for: item)
            let menu = buildMenu()
            menu.delegate = self
            item.menu = menu
            statusItem = item
        } else if let item = statusItem {
            NSStatusBar.system.removeStatusItem(item)
            statusItem = nil
        }
    }

    func refresh() {
        guard let item = statusItem else { return }
        updateSymbol(for: item)
        let menu = buildMenu()
        menu.delegate = self
        item.menu = menu
    }

    private func updateSymbol(for item: NSStatusItem) {
        let symbolName = notificationsDeniedProvider()
            ? "bell.slash"
            : (isPausedProvider() ? "bell.and.waves.left.and.right" : "bell.and.waves.left.and.right.fill")
        if let image = NSImage(systemSymbolName: symbolName, accessibilityDescription: "PingPort") {
            image.isTemplate = true
            item.button?.image = image
        } else {
            item.button?.title = "PP"
        }
    }

    private func buildMenu() -> NSMenu {
        let menu = NSMenu()
        let titleItem = NSMenuItem(title: "PingPort", action: nil, keyEquivalent: "")
        titleItem.isEnabled = false
        menu.addItem(titleItem)

        let statusLine = NSMenuItem(title: statusProvider(), action: nil, keyEquivalent: "")
        statusLine.isEnabled = false
        menu.addItem(statusLine)

        let detailLine = detailProvider()
        if !detailLine.isEmpty {
            let detailItem = NSMenuItem(title: detailLine, action: nil, keyEquivalent: "")
            detailItem.isEnabled = false
            menu.addItem(detailItem)
        }

        if notificationsDeniedProvider() {
            menu.addItem(NSMenuItem.separator())
            let warningItem = NSMenuItem(
                title: "Notifications disabled — Open Settings…",
                action: #selector(handleOpenNotificationSettings),
                keyEquivalent: ""
            )
            warningItem.target = self
            let warningAttrs: [NSAttributedString.Key: Any] = [.foregroundColor: NSColor.systemRed]
            warningItem.attributedTitle = NSAttributedString(string: warningItem.title, attributes: warningAttrs)
            menu.addItem(warningItem)
        }

        menu.addItem(NSMenuItem.separator())

        let openItem = NSMenuItem(title: "Open PingPort…", action: #selector(handleOpenWindow), keyEquivalent: ",")
        openItem.target = self
        menu.addItem(openItem)

        let dndItem = NSMenuItem(title: "Do Not Disturb Setup…", action: #selector(handleOpenDndSetup), keyEquivalent: "")
        dndItem.target = self
        menu.addItem(dndItem)

        let qrItem = NSMenuItem(title: "Show Pairing QR…", action: #selector(handleShowPairingQr), keyEquivalent: "")
        qrItem.target = self
        menu.addItem(qrItem)

        let toggleTitle = isPausedProvider() ? "Resume Sync" : "Pause Sync"
        let togglePause = NSMenuItem(title: toggleTitle, action: #selector(handleTogglePause), keyEquivalent: "p")
        togglePause.target = self
        menu.addItem(togglePause)

        let openLogs = NSMenuItem(title: "Open Agent Log", action: #selector(handleOpenLogs), keyEquivalent: "l")
        openLogs.target = self
        menu.addItem(openLogs)

        menu.addItem(NSMenuItem.separator())

        let quitItem = NSMenuItem(title: "Quit PingPort", action: #selector(handleQuit), keyEquivalent: "q")
        quitItem.target = self
        menu.addItem(quitItem)
        return menu
    }

    @objc private func handleOpenWindow() { onOpenWindow() }
    @objc private func handleOpenDndSetup() { onOpenDndSetup() }
    @objc private func handleShowPairingQr() { onShowPairingQr() }
    @objc private func handleOpenNotificationSettings() { onOpenNotificationSettings() }
    @objc private func handleTogglePause() {
        onTogglePause()
        refresh()
    }
    @objc private func handleOpenLogs() { onOpenLogs() }
    @objc private func handleQuit() { onQuit() }
}

extension MenuBarController: NSMenuDelegate {
    func menuWillOpen(_ menu: NSMenu) {
        onMenuWillOpen()
    }
}
