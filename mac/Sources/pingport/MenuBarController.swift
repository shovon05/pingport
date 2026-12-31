import AppKit
import Foundation

/// Native macOS status bar item running inside `PingPort.app`.
/// Draws the crisp monochrome PingPort S-curve + two-node template glyph matching the
/// official system icon (white in dark menu bar, black in light menu bar).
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
        self.onOpenNotificationSettings = onOpenNotificationSettings
        self.onTogglePause = onTogglePause
        self.onOpenLogs = onOpenLogs
        self.onQuit = onQuit
        super.init()
    }

    func setEnabled(_ enabled: Bool) {
        if enabled {
            if statusItem != nil {
                refresh()
                return
            }
            let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
            updateSymbol(for: item)
            if let button = item.button {
                button.target = self
                button.action = #selector(handleStatusItemClick(_:))
                button.sendAction(on: [.leftMouseUp, .rightMouseUp])
            }
            statusItem = item
        } else if let item = statusItem {
            NSStatusBar.system.removeStatusItem(item)
            statusItem = nil
        }
    }

    func refresh() {
        guard let item = statusItem else { return }
        updateSymbol(for: item)
    }

    private func updateSymbol(for item: NSStatusItem) {
        if notificationsDeniedProvider(),
           let warningImage = NSImage(systemSymbolName: "bell.slash", accessibilityDescription: "PingPort notifications disabled") {
            warningImage.isTemplate = true
            item.button?.image = warningImage
            item.button?.appearsDisabled = false
            return
        }
        let templateImage = Self.makePingPortTemplateGlyph(size: 18)
        item.button?.image = templateImage
        item.button?.appearsDisabled = isPausedProvider()
    }

    /// Vector-drawn monochrome template mark matching the PingPort icon concept.
    static func makePingPortTemplateGlyph(size: CGFloat) -> NSImage {
        let image = NSImage(size: NSSize(width: size, height: size), flipped: true) { rect in
            let s = min(rect.width, rect.height)
            let ox = (rect.width - s) * 0.5
            let oy = (rect.height - s) * 0.5
            let p0 = NSPoint(x: ox + 0.24 * s, y: oy + 0.72 * s)
            let p1 = NSPoint(x: ox + 0.54 * s, y: oy + 0.71 * s)
            let p2 = NSPoint(x: ox + 0.46 * s, y: oy + 0.29 * s)
            let p3 = NSPoint(x: ox + 0.76 * s, y: oy + 0.28 * s)

            NSColor.black.setStroke()
            NSColor.black.setFill()

            let curve = NSBezierPath()
            curve.move(to: p0)
            curve.curve(to: p3, controlPoint1: p1, controlPoint2: p2)
            curve.lineWidth = max(1.6, 0.095 * s)
            curve.lineCapStyle = .round
            curve.stroke()

            let leftRadius = 0.165 * s
            let leftDot = NSBezierPath(ovalIn: NSRect(
                x: p0.x - leftRadius,
                y: p0.y - leftRadius,
                width: leftRadius * 2,
                height: leftRadius * 2
            ))
            leftDot.fill()

            let rightRadius = 0.165 * s
            let rightDot = NSBezierPath(ovalIn: NSRect(
                x: p3.x - rightRadius,
                y: p3.y - rightRadius,
                width: rightRadius * 2,
                height: rightRadius * 2
            ))
            rightDot.fill()
            return true
        }
        image.isTemplate = true
        image.accessibilityDescription = "PingPort"
        return image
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
            warningItem.attributedTitle = NSAttributedString(
                string: warningItem.title,
                attributes: [.foregroundColor: NSColor.systemRed]
            )
            menu.addItem(warningItem)
        }

        menu.addItem(NSMenuItem.separator())

        let openItem = NSMenuItem(title: "Open PingPort…", action: #selector(handleOpenWindow), keyEquivalent: ",")
        openItem.target = self
        menu.addItem(openItem)

        let dndItem = NSMenuItem(title: "DND Setup…", action: #selector(handleOpenDndSetup), keyEquivalent: "")
        dndItem.target = self
        menu.addItem(dndItem)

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

    @objc private func handleStatusItemClick(_ sender: NSStatusBarButton) {
        let event = NSApp.currentEvent
        let isRightClick = event?.type == .rightMouseUp
            || (event?.modifierFlags.contains(.control) == true)
        if isRightClick, let item = statusItem {
            onMenuWillOpen()
            let menu = buildMenu()
            menu.delegate = self
            item.menu = menu
            item.button?.performClick(nil)
            item.menu = nil
            return
        }
        onMenuWillOpen()
        onOpenWindow()
    }

    @objc private func handleOpenWindow() { onOpenWindow() }
    @objc private func handleOpenDndSetup() { onOpenDndSetup() }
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
