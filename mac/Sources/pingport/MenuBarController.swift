import AppKit
import Foundation

/// Optional native macOS menu bar item running inside `pingport`. Disabled by default.
/// Uses template SF Symbols so it adapts cleanly to Light and Dark appearances with zero GPU overhead.
@MainActor
final class MenuBarController: NSObject {
    private var statusItem: NSStatusItem?
    private let statusProvider: () -> String
    private let detailProvider: () -> String
    private let isPausedProvider: () -> Bool
    private let onTogglePause: () -> Void
    private let onOpenLogs: () -> Void
    private let onQuit: () -> Void

    init(
        statusProvider: @escaping () -> String,
        detailProvider: @escaping () -> String,
        isPausedProvider: @escaping () -> Bool,
        onTogglePause: @escaping () -> Void,
        onOpenLogs: @escaping () -> Void,
        onQuit: @escaping () -> Void
    ) {
        self.statusProvider = statusProvider
        self.detailProvider = detailProvider
        self.isPausedProvider = isPausedProvider
        self.onTogglePause = onTogglePause
        self.onOpenLogs = onOpenLogs
        self.onQuit = onQuit
    }

    func setEnabled(_ enabled: Bool) {
        if enabled {
            if statusItem != nil { return }
            let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
            if let image = NSImage(
                systemSymbolName: "bell.and.waves.left.and.right",
                accessibilityDescription: "PingPort"
            ) {
                image.isTemplate = true
                item.button?.image = image
            } else {
                item.button?.title = "PP"
            }
            item.menu = buildMenu()
            statusItem = item
        } else if let item = statusItem {
            NSStatusBar.system.removeStatusItem(item)
            statusItem = nil
        }
    }

    func refresh() {
        statusItem?.menu = buildMenu()
    }

    private func buildMenu() -> NSMenu {
        let menu = NSMenu()
        let titleItem = NSMenuItem(title: "PingPort", action: nil, keyEquivalent: "")
        titleItem.isEnabled = false
        menu.addItem(titleItem)

        let statusItemLine = NSMenuItem(title: statusProvider(), action: nil, keyEquivalent: "")
        statusItemLine.isEnabled = false
        menu.addItem(statusItemLine)

        let detailLine = detailProvider()
        if !detailLine.isEmpty {
            let detailItem = NSMenuItem(title: detailLine, action: nil, keyEquivalent: "")
            detailItem.isEnabled = false
            menu.addItem(detailItem)
        }

        menu.addItem(NSMenuItem.separator())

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

    @objc private func handleTogglePause() {
        onTogglePause()
        refresh()
    }

    @objc private func handleOpenLogs() {
        onOpenLogs()
    }

    @objc private func handleQuit() {
        onQuit()
    }
}
