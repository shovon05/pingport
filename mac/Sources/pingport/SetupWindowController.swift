import AppKit
import Foundation
import Observation
import SwiftUI
import UserNotifications

@MainActor
@Observable
final class SetupViewModel {
    var deviceName: String = ""
    var peerName: String?
    var isPaired: Bool = false
    var isPaused: Bool = false
    var isDndOn: Bool = false
    var lastSyncText: String = "Never"
    var relayedCount: Int = 0
    var notificationsAllowed: Bool = false
    var isBundled: Bool = false
    var hasShortcutOn: Bool = false
    var hasShortcutOff: Bool = false
    var pairingString: String?
    var pairingQrImage: NSImage?
    var statusNotice: String?

    var onRefreshRequested: (() -> Void)?
    var onSaveDeviceName: ((String) -> Void)?
    var onRequestNotifications: (() -> Void)?
    var onGeneratePairing: (() -> String?)?
    var onTogglePause: (() -> Void)?
    var onUnpair: (() -> Void)?
    var onOpenLogs: (() -> Void)?

    func applySnapshot(
        deviceName: String,
        peerName: String?,
        isPaired: Bool,
        isPaused: Bool,
        isDndOn: Bool,
        lastSyncText: String,
        relayedCount: Int,
        isBundled: Bool
    ) {
        self.deviceName = deviceName
        self.peerName = peerName
        self.isPaired = isPaired
        self.isPaused = isPaused
        self.isDndOn = isDndOn
        self.lastSyncText = lastSyncText
        self.relayedCount = relayedCount
        self.isBundled = isBundled
    }

    func generateNewQr() {
        guard let raw = onGeneratePairing?() else {
            statusNotice = "Could not start pairing."
            return
        }
        pairingString = raw
        pairingQrImage = TerminalQrCode.renderImage(text: raw, scale: 8)
        statusNotice = "QR valid for 2 minutes. Scan from PingPort on Android."
    }

    func copyToClipboard(_ value: String, notice: String) {
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(value, forType: .string)
        statusNotice = notice
    }

    func openNotificationSettings() {
        if let url = URL(string: "x-apple.systempreferences:com.apple.Notifications-Settings.extension") {
            NSWorkspace.shared.open(url)
        }
    }

    func openShortcutsApp() {
        let url = URL(fileURLWithPath: "/System/Applications/Shortcuts.app")
        NSWorkspace.shared.open(url)
    }
}

private struct SetupWindowView: View {
    @Bindable var viewModel: SetupViewModel

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                headerSection
                deviceSection
                checklistSection
                pairingSection
                controlsSection

                if let notice = viewModel.statusNotice, !notice.isEmpty {
                    Text(notice)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .padding(.horizontal, 4)
                }
            }
            .padding(20)
        }
        .frame(minWidth: 440, idealWidth: 460, minHeight: 620)
        .background(Color(nsColor: .windowBackgroundColor))
    }

    private var headerSection: some View {
        HStack(spacing: 12) {
            Image(nsImage: NSApplication.shared.applicationIconImage)
                .resizable()
                .aspectRatio(contentMode: .fit)
                .frame(width: 48, height: 48)
                .clipShape(RoundedRectangle(cornerRadius: 11, style: .continuous))

            VStack(alignment: .leading, spacing: 2) {
                Text("PingPort")
                    .font(.title2.weight(.semibold))
                Text("Private notifications. Unified focus.")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            }

            Spacer()

            Text(viewModel.isPaired ? "Paired" : "Not Paired")
                .font(.caption.weight(.semibold))
                .padding(.horizontal, 10)
                .padding(.vertical, 4)
                .background(
                    viewModel.isPaired ? Color.teal.opacity(0.16) : Color.orange.opacity(0.16),
                    in: Capsule()
                )
                .foregroundStyle(viewModel.isPaired ? Color.teal : Color.orange)
        }
    }

    private var deviceSection: some View {
        GroupBox("Device Identity") {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 8) {
                    TextField("This Mac's name", text: $viewModel.deviceName)
                        .textFieldStyle(.roundedBorder)
                    Button("Save") {
                        viewModel.onSaveDeviceName?(viewModel.deviceName)
                        viewModel.statusNotice = "Saved Mac name."
                    }
                    .buttonStyle(.bordered)
                }
                HStack {
                    Text("Paired phone:")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    Text(viewModel.isPaired ? (viewModel.peerName ?? "Connected Android phone") : "None yet")
                        .font(.caption.weight(.medium))
                    Spacer()
                    Text("\(viewModel.relayedCount) relayed")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
            .padding(.top, 4)
        }
    }

    private var checklistSection: some View {
        GroupBox("Setup Checklist") {
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    statusDot(ok: viewModel.isBundled && viewModel.notificationsAllowed)
                    VStack(alignment: .leading, spacing: 1) {
                        Text("macOS Notifications")
                            .font(.subheadline.weight(.medium))
                        Text(
                            !viewModel.isBundled
                                ? "Open /Applications/PingPort.app (not raw CLI)"
                                : (viewModel.notificationsAllowed ? "Allowed" : "Permission needed for popups & inline reply")
                        )
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    }
                    Spacer()
                    if viewModel.isBundled && !viewModel.notificationsAllowed {
                        Button("Allow") {
                            viewModel.onRequestNotifications?()
                        }
                        .buttonStyle(.borderedProminent)
                        Button("Settings") {
                            viewModel.openNotificationSettings()
                        }
                        .buttonStyle(.bordered)
                    }
                }

                Divider()

                HStack {
                    statusDot(ok: viewModel.hasShortcutOn && viewModel.hasShortcutOff)
                    VStack(alignment: .leading, spacing: 1) {
                        Text("DND Sync Shortcuts")
                            .font(.subheadline.weight(.medium))
                        Text(
                            "PingPort On: \(viewModel.hasShortcutOn ? "ready" : "missing")  ·  PingPort Off: \(viewModel.hasShortcutOff ? "ready" : "missing")"
                        )
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button("Open Shortcuts") {
                        viewModel.openShortcutsApp()
                    }
                    .buttonStyle(.bordered)
                }

                Text("Create two Focus automations set to Run Immediately:")
                    .font(.caption)
                    .foregroundStyle(.secondary)

                HStack(spacing: 8) {
                    Button("Copy On Script") {
                        viewModel.copyToClipboard(
                            "~/.local/bin/pingport report on",
                            notice: "Copied: ~/.local/bin/pingport report on"
                        )
                    }
                    .buttonStyle(.bordered)
                    Button("Copy Off Script") {
                        viewModel.copyToClipboard(
                            "~/.local/bin/pingport report off",
                            notice: "Copied: ~/.local/bin/pingport report off"
                        )
                    }
                    .buttonStyle(.bordered)
                    Spacer()
                    Button("Refresh") {
                        viewModel.onRefreshRequested?()
                    }
                    .buttonStyle(.borderless)
                }
            }
            .padding(.top, 4)
        }
    }

    private var pairingSection: some View {
        GroupBox("Pair with Android") {
            VStack(spacing: 10) {
                if let qrImage = viewModel.pairingQrImage {
                    Image(nsImage: qrImage)
                        .interpolation(.none)
                        .resizable()
                        .aspectRatio(contentMode: .fit)
                        .frame(width: 196, height: 196)
                        .padding(10)
                        .background(Color.white, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                } else {
                    Text("Click Generate QR to show a 2-minute pairing code.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 16)
                }

                HStack(spacing: 8) {
                    Button(viewModel.pairingQrImage == nil ? "Generate QR Code" : "Refresh QR Code") {
                        viewModel.generateNewQr()
                    }
                    .buttonStyle(.borderedProminent)

                    if let pairingString = viewModel.pairingString {
                        Button("Copy Code") {
                            viewModel.copyToClipboard(pairingString, notice: "Pairing code copied (keep private).")
                        }
                        .buttonStyle(.bordered)
                    }
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.top, 4)
        }
    }

    private var controlsSection: some View {
        GroupBox("Status & Controls") {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text("Last known DND: \(viewModel.isDndOn ? "On" : "Off")")
                        .font(.subheadline)
                    Spacer()
                    Text(viewModel.isPaused ? "Paused" : "Active")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(viewModel.isPaused ? Color.orange : Color.accentColor)
                }
                Text("Last sync: \(viewModel.lastSyncText)")
                    .font(.caption)
                    .foregroundStyle(.secondary)

                HStack(spacing: 8) {
                    Button(viewModel.isPaused ? "Resume Sync" : "Pause Sync") {
                        viewModel.onTogglePause?()
                    }
                    .buttonStyle(.bordered)

                    Button("Open Log") {
                        viewModel.onOpenLogs?()
                    }
                    .buttonStyle(.bordered)

                    Spacer()

                    if viewModel.isPaired {
                        Button("Unpair", role: .destructive) {
                            viewModel.onUnpair?()
                        }
                        .buttonStyle(.bordered)
                    }
                }
            }
            .padding(.top, 4)
        }
    }

    private func statusDot(ok: Bool) -> some View {
        Circle()
            .fill(ok ? Color.teal : Color.orange)
            .frame(width: 9, height: 9)
    }
}

@MainActor
final class SetupWindowController: NSObject, NSWindowDelegate {
    let viewModel = SetupViewModel()
    private var window: NSWindow?

    func show(generateQrIfUnpaired: Bool = false) {
        if window == nil {
            let hostingView = NSHostingView(rootView: SetupWindowView(viewModel: viewModel))
            let newWindow = NSWindow(
                contentRect: NSRect(x: 0, y: 0, width: 460, height: 640),
                styleMask: [.titled, .closable, .miniaturizable, .resizable],
                backing: .buffered,
                defer: false
            )
            newWindow.title = "PingPort"
            newWindow.contentView = hostingView
            newWindow.isReleasedWhenClosed = false
            newWindow.center()
            newWindow.delegate = self
            window = newWindow
        }

        viewModel.onRefreshRequested?()
        if generateQrIfUnpaired && !viewModel.isPaired && viewModel.pairingQrImage == nil {
            viewModel.generateNewQr()
        }

        NSApplication.shared.setActivationPolicy(.regular)
        window?.makeKeyAndOrderFront(nil)
        NSApplication.shared.activate(ignoringOtherApps: true)
    }

    func windowWillClose(_ notification: Notification) {
        // Return to invisible background menu-bar mode when the window is closed.
        NSApplication.shared.setActivationPolicy(.accessory)
    }
}
