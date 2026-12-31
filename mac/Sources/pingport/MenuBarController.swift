import AppKit
import Foundation

/// Optional status item running inside the same `pingport` binary. Disabled by default.
@MainActor
final class MenuBarController: NSObject {
    private var statusItem: NSStatusItem?
    private let statusProvider: () -> String
    private let onTogglePause: () -> Void
    private let onQuit: () -> Void

    init(
        statusProvider: @escaping () -> String,
        onTogglePause: @escaping () -> Void,
        onQuit: @escaping () -> Void
    ) {
        self.statusProvider = statusProvider
        self.onTogglePause = onTogglePause
        self.onQuit = onQuit
    }

    func setEnabled(_ enabled: Bool) {
        if enabled {
            if statusItem != nil { return }
            let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
            item.button?.title = "☾"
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
        let statusLine = NSMenuItem(title: statusProvider(), action: nil, keyEquivalent: "")
        statusLine.isEnabled = false
        menu.addItem(statusLine)
        menu.addItem(NSMenuItem.separator())

        let togglePause = NSMenuItem(title: "Pause / Resume Sync", action: #selector(handleTogglePause), keyEquivalent: "")
        togglePause.target = self
        menu.addItem(togglePause)

        let quitItem = NSMenuItem(title: "Quit", action: #selector(handleQuit), keyEquivalent: "q")
        quitItem.target = self
        menu.addItem(quitItem)
        return menu
    }

    @objc private func handleTogglePause() {
        onTogglePause()
        refresh()
    }

    @objc private func handleQuit() {
        onQuit()
    }
}
