import AppKit
import Foundation
import Observation
import PingPortProtocol
import SwiftUI
import UserNotifications

enum SetupTab: String, CaseIterable, Identifiable {
    case status = "Status"
    case dnd = "DND Setup"
    case pairing = "Pairing"

    var id: String { rawValue }
}

@MainActor
@Observable
final class SetupViewModel {
    var selectedTab: SetupTab = .status
    var deviceName: String = ""
    var peerName: String?
    var peerHost: String?
    var isPaired: Bool = false
    var isPaused: Bool = false
    var isDndOn: Bool = false
    var notificationsEnabled: Bool = true
    var dndSyncEnabled: Bool = true
    var lastSyncText: String = "Never"
    var relayedCount: Int = 0
    var notificationsAllowed: Bool = false
    var notificationStatusKnown: Bool = false
    var isBundled: Bool = false
    var hasShortcutOn: Bool = false
    var hasShortcutOff: Bool = false
    var pairingString: String?
    var pairingQrImage: NSImage?
    var statusNotice: String?

    var onRefreshRequested: (() -> Void)?
    var onSaveDeviceName: ((String) -> Void)?
    var onSetFeatureEnabled: ((SyncFeature, Bool) -> Void)?
    var onRequestNotifications: (() -> Void)?
    var onGeneratePairing: (() -> String?)?
    var onTogglePause: (() -> Void)?
    var onUnpair: (() -> Void)?
    var onOpenLogs: (() -> Void)?

    func applySnapshot(
        deviceName: String,
        peerName: String?,
        peerHost: String?,
        isPaired: Bool,
        isPaused: Bool,
        isDndOn: Bool,
        notificationsEnabled: Bool,
        dndSyncEnabled: Bool,
        lastSyncText: String,
        relayedCount: Int,
        isBundled: Bool
    ) {
        self.deviceName = deviceName
        self.peerName = peerName
        self.peerHost = peerHost
        self.isPaired = isPaired
        self.isPaused = isPaused
        self.isDndOn = isDndOn
        self.notificationsEnabled = notificationsEnabled
        self.dndSyncEnabled = dndSyncEnabled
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
        } else if let fallback = URL(string: "x-apple.systempreferences:com.apple.preference.notifications") {
            NSWorkspace.shared.open(fallback)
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
        VStack(spacing: 0) {
            headerSection
                .padding(.horizontal, 20)
                .padding(.top, 18)
                .padding(.bottom, 12)

            Picker("", selection: $viewModel.selectedTab) {
                ForEach(SetupTab.allCases) { tab in
                    Text(tab.rawValue).tag(tab)
                }
            }
            .pickerStyle(.segmented)
            .labelsHidden()
            .padding(.horizontal, 20)
            .padding(.bottom, 12)

            Divider()

            ScrollView {
                Group {
                    switch viewModel.selectedTab {
                    case .status:
                        statusTab
                    case .dnd:
                        dndSetupTab
                    case .pairing:
                        pairingTab
                    }
                }
                .padding(20)
                .transition(.opacity)
                .animation(.default, value: viewModel.selectedTab)
            }

            if let notice = viewModel.statusNotice, !notice.isEmpty {
                Divider()
                HStack {
                    Text(notice)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    Spacer()
                    Button("Dismiss") {
                        viewModel.statusNotice = nil
                    }
                    .buttonStyle(.borderless)
                    .font(.caption)
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
            }
        }
        .frame(minWidth: 460, idealWidth: 480, minHeight: 560, idealHeight: 620)
        .background(Color(nsColor: .windowBackgroundColor))
    }

    private var headerSection: some View {
        HStack(spacing: 12) {
            Image(nsImage: NSApplication.shared.applicationIconImage)
                .resizable()
                .aspectRatio(contentMode: .fit)
                .frame(width: 44, height: 44)
                .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))

            VStack(alignment: .leading, spacing: 2) {
                Text("PingPort")
                    .font(.title2.weight(.semibold))
                Text("Private notifications. Unified focus.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            Spacer()

            HStack(spacing: 6) {
                Circle()
                    .fill(statusDotColor)
                    .frame(width: 8, height: 8)
                Text(statusBadgeText)
                    .font(.caption.weight(.medium))
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 5)
            .background(Color.secondary.opacity(0.12), in: Capsule())
        }
    }

    private var statusDotColor: Color {
        if !viewModel.isPaired { return .orange }
        if viewModel.isPaused { return .yellow }
        return .green
    }

    private var statusBadgeText: String {
        if !viewModel.isPaired { return "Not paired" }
        if viewModel.isPaused { return "Paused" }
        return "Paired"
    }

    // MARK: - Status Tab

    private var statusTab: some View {
        VStack(alignment: .leading, spacing: 14) {
            if !viewModel.isBundled || (viewModel.notificationStatusKnown && !viewModel.notificationsAllowed) {
                notificationWarningCard
            }

            GroupBox("Trusted Device") {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 10) {
                        Image(systemName: "iphone")
                            .font(.title3)
                            .foregroundStyle(viewModel.isPaired ? Color.accentColor : .secondary)
                            .frame(width: 24)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(viewModel.isPaired ? (viewModel.peerName ?? "Connected Android Phone") : "No phone paired yet")
                                .font(.subheadline.weight(.medium))
                            Text(
                                viewModel.isPaired
                                    ? (viewModel.peerHost.map { "Direct Wi-Fi · \($0)" } ?? "Waiting for next phone message")
                                    : "Open the Pairing tab to scan the QR code from your phone."
                            )
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        }
                        Spacer()
                        if !viewModel.isPaired {
                            Button("Pair…") {
                                viewModel.selectedTab = .pairing
                                if viewModel.pairingQrImage == nil {
                                    viewModel.generateNewQr()
                                }
                            }
                            .buttonStyle(.borderedProminent)
                        }
                    }

                    Divider()

                    HStack(spacing: 8) {
                        Text("This Mac")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        TextField("Mac name", text: $viewModel.deviceName)
                            .textFieldStyle(.roundedBorder)
                        Button("Save") {
                            viewModel.onSaveDeviceName?(viewModel.deviceName)
                            viewModel.statusNotice = "Saved Mac name."
                        }
                        .buttonStyle(.bordered)
                    }
                }
                .padding(.top, 4)
            }

            GroupBox("Features") {
                VStack(alignment: .leading, spacing: 10) {
                    Toggle(isOn: Binding(
                        get: { viewModel.notificationsEnabled },
                        set: { value in
                            viewModel.notificationsEnabled = value
                            viewModel.onSetFeatureEnabled?(.notifications, value)
                        }
                    )) {
                        VStack(alignment: .leading, spacing: 1) {
                            Text(SyncFeature.notifications.title)
                                .font(.subheadline.weight(.medium))
                            Text(SyncFeature.notifications.detail)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }

                    Divider()

                    Toggle(isOn: Binding(
                        get: { viewModel.dndSyncEnabled },
                        set: { value in
                            viewModel.dndSyncEnabled = value
                            viewModel.onSetFeatureEnabled?(.dnd, value)
                        }
                    )) {
                        VStack(alignment: .leading, spacing: 1) {
                            Text(SyncFeature.dnd.title)
                                .font(.subheadline.weight(.medium))
                            Text(SyncFeature.dnd.detail)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }
                }
                .padding(.top, 4)
            }

            GroupBox("Sync Summary") {
                VStack(alignment: .leading, spacing: 8) {
                    HStack {
                        Text("Last known DND")
                            .font(.subheadline)
                        Spacer()
                        Text(viewModel.isDndOn ? "On" : "Off")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(viewModel.isDndOn ? Color.accentColor : .secondary)
                    }
                    HStack {
                        Text("Notifications relayed (this session)")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        Spacer()
                        Text("\(viewModel.relayedCount)")
                            .font(.caption.weight(.medium))
                    }
                    HStack {
                        Text("DND Shortcuts")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        Spacer()
                        Text(
                            (viewModel.hasShortcutOn && viewModel.hasShortcutOff)
                                ? "Ready"
                                : "Setup needed"
                        )
                        .font(.caption.weight(.medium))
                        .foregroundStyle(
                            (viewModel.hasShortcutOn && viewModel.hasShortcutOff) ? Color.green : Color.orange
                        )
                    }
                    Text("Last sync: \(viewModel.lastSyncText)")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    Text("Note: macOS has no public API to read Focus state; DND value is last known on disk.")
                        .font(.caption2)
                        .foregroundStyle(.tertiary)

                    Divider()

                    HStack(spacing: 8) {
                        Button(viewModel.isPaused ? "Resume Sync" : "Pause Sync") {
                            viewModel.onTogglePause?()
                        }
                        .buttonStyle(.bordered)

                        Button("Open Log") {
                            viewModel.onOpenLogs?()
                        }
                        .buttonStyle(.bordered)

                        Button("Refresh") {
                            viewModel.onRefreshRequested?()
                        }
                        .buttonStyle(.borderless)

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

            Text("PingPort 1.2.2 (arm64 · Apple Silicon)")
                .font(.caption2)
                .foregroundStyle(.tertiary)
                .frame(maxWidth: .infinity, alignment: .center)
        }
    }

    private var notificationWarningCard: some View {
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill")
                .foregroundStyle(.red)
            VStack(alignment: .leading, spacing: 4) {
                Text(!viewModel.isBundled ? "Running outside PingPort.app" : "Notifications are disabled for PingPort")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.red)
                Text(
                    !viewModel.isBundled
                        ? "Open /Applications/PingPort.app so macOS can show banners, OTP Copy buttons, and inline Reply."
                        : "Mirrored notifications fail silently until allowed in System Settings."
                )
                .font(.caption)
                .foregroundStyle(.secondary)
                if viewModel.isBundled {
                    HStack(spacing: 8) {
                        Button("Allow") {
                            viewModel.onRequestNotifications?()
                        }
                        .buttonStyle(.borderedProminent)
                        Button("Open Notification Settings…") {
                            viewModel.openNotificationSettings()
                        }
                        .buttonStyle(.bordered)
                    }
                    .padding(.top, 2)
                }
            }
            Spacer()
        }
        .padding(12)
        .background(Color.red.opacity(0.1), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
    }

    // MARK: - DND Setup Tab (simplified with copy-paste Shortcuts prompts)

    private var dndSetupTab: some View {
        VStack(alignment: .leading, spacing: 14) {
            GroupBox("Shortcuts Status") {
                VStack(alignment: .leading, spacing: 8) {
                    shortcutStatusRow(name: "PingPort On", ready: viewModel.hasShortcutOn)
                    shortcutStatusRow(name: "PingPort Off", ready: viewModel.hasShortcutOff)

                    HStack(spacing: 8) {
                        Button("Open Shortcuts") {
                            viewModel.openShortcutsApp()
                        }
                        .buttonStyle(.borderedProminent)
                        Button("Refresh") {
                            viewModel.onRefreshRequested?()
                        }
                        .buttonStyle(.bordered)
                    }
                    .padding(.top, 2)
                }
                .padding(.top, 4)
            }

            GroupBox("Quick Setup Prompts (Paste in Shortcuts AI / Siri)") {
                VStack(alignment: .leading, spacing: 10) {
                    promptCard(
                        title: "1. Shortcut: PingPort On",
                        prompt: "Create a shortcut named \"PingPort On\" that turns Do Not Disturb on until turned off."
                    )
                    promptCard(
                        title: "2. Shortcut: PingPort Off",
                        prompt: "Create a shortcut named \"PingPort Off\" that turns Do Not Disturb off."
                    )
                    promptCard(
                        title: "3. Automation: When DND Turns On",
                        prompt: "Create an automation that runs immediately when Do Not Disturb turns on and opens URL pingport://dnd?state=on"
                    )
                    promptCard(
                        title: "4. Automation: When DND Turns Off",
                        prompt: "Create an automation that runs immediately when Do Not Disturb turns off and opens URL pingport://dnd?state=off"
                    )
                }
                .padding(.top, 4)
            }

            DisclosureGroup("Manual steps & CLI alternative") {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Automations (choose Run Immediately):")
                        .font(.caption.weight(.medium))
                        .foregroundStyle(.secondary)
                    copyRow("pingport://dnd?state=on", notice: "Copied: pingport://dnd?state=on")
                    copyRow("pingport://dnd?state=off", notice: "Copied: pingport://dnd?state=off")

                    Text("Shortcuts (single Set Focus action):")
                        .font(.caption.weight(.medium))
                        .foregroundStyle(.secondary)
                        .padding(.top, 4)
                    copyRow("PingPort On", notice: "Copied: PingPort On")
                    copyRow("PingPort Off", notice: "Copied: PingPort Off")

                    Text("Optional Run Shell Script fallback:")
                        .font(.caption.weight(.medium))
                        .foregroundStyle(.secondary)
                        .padding(.top, 4)
                    copyRow("/Applications/PingPort.app/Contents/MacOS/pingport report on", notice: "Copied CLI report on")
                    copyRow("/Applications/PingPort.app/Contents/MacOS/pingport report off", notice: "Copied CLI report off")
                }
                .padding(.top, 8)
            }
            .font(.subheadline)
            .foregroundStyle(.secondary)
        }
    }

    private func promptCard(title: String, prompt: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(title)
                    .font(.caption.weight(.semibold))
                Spacer()
                Button("Copy Prompt") {
                    viewModel.copyToClipboard(prompt, notice: "Copied prompt: \(title)")
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
            }
            Text(prompt)
                .font(.caption)
                .foregroundStyle(.secondary)
                .textSelection(.enabled)
        }
        .padding(10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.secondary.opacity(0.08), in: RoundedRectangle(cornerRadius: 8, style: .continuous))
    }

    private func copyRow(_ value: String, notice: String) -> some View {
        HStack {
            Text(value)
                .font(.system(.caption, design: .monospaced))
                .textSelection(.enabled)
                .lineLimit(1)
                .truncationMode(.middle)
            Spacer()
            Button("Copy") {
                viewModel.copyToClipboard(value, notice: notice)
            }
            .buttonStyle(.bordered)
            .controlSize(.small)
        }
        .padding(8)
        .background(Color.secondary.opacity(0.1), in: RoundedRectangle(cornerRadius: 8, style: .continuous))
    }

    private func shortcutStatusRow(name: String, ready: Bool) -> some View {
        HStack(spacing: 8) {
            Circle()
                .fill(ready ? Color.green : Color.orange)
                .frame(width: 8, height: 8)
            Text(name)
                .font(.subheadline.weight(.medium))
            Spacer()
            Text(ready ? "Ready" : "Missing")
                .font(.caption.weight(.medium))
                .foregroundStyle(ready ? Color.green : Color.orange)
        }
    }

    // MARK: - Pairing Tab

    private var pairingTab: some View {
        VStack(spacing: 14) {
            Text(viewModel.isPaired ? "Pair a Replacement Phone" : "Scan with PingPort on Android")
                .font(.headline)

            if let qrImage = viewModel.pairingQrImage {
                Image(nsImage: qrImage)
                    .interpolation(.none)
                    .resizable()
                    .aspectRatio(contentMode: .fit)
                    .frame(width: 240, height: 240)
                    .padding(16)
                    .background(Color.white, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                Text("Valid for 2 minutes. Keep the pairing code private.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            } else {
                Text("Generate a fresh QR code to pair over local Wi-Fi with end-to-end encryption.")
                    .font(.callout)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .padding(.vertical, 28)
            }

            HStack(spacing: 10) {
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
    }
}

@MainActor
final class SetupWindowController: NSObject, NSWindowDelegate {
    let viewModel = SetupViewModel()
    private var window: NSWindow?

    func show(tab: SetupTab = .status, generateQrIfUnpaired: Bool = false) {
        if window == nil {
            let hostingView = NSHostingView(rootView: SetupWindowView(viewModel: viewModel))
            let newWindow = NSWindow(
                contentRect: NSRect(x: 0, y: 0, width: 480, height: 620),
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

        viewModel.selectedTab = tab
        viewModel.onRefreshRequested?()
        if generateQrIfUnpaired && !viewModel.isPaired && viewModel.pairingQrImage == nil {
            viewModel.selectedTab = .pairing
            viewModel.generateNewQr()
        }

        NSApplication.shared.setActivationPolicy(.regular)
        window?.makeKeyAndOrderFront(nil)
        NSApplication.shared.activate(ignoringOtherApps: true)
    }

    func windowWillClose(_ notification: Notification) {
        // Return to lightweight menu-bar mode with zero Dock clutter.
        NSApplication.shared.setActivationPolicy(.accessory)
    }
}
