import AppKit
import Foundation
import Observation
import PingPortProtocol
import SwiftUI
@preconcurrency import UserNotifications

enum SetupTab: String, CaseIterable, Identifiable {
    case status = "Status"
    case dnd = "DND Setup"

    var id: String { rawValue }
}

@MainActor
@Observable
final class SetupViewModel {
    var selectedTab: SetupTab = .status
    var deviceName: String = ""
    var editableDeviceName: String = ""
    var isEditingDeviceName: Bool = false
    var isPairingExpanded: Bool = false
    var peerName: String?
    var peerHost: String?
    var isPaired: Bool = false
    var isPaused: Bool = false
    var isDndOn: Bool = false
    var notificationsEnabled: Bool = true
    var dndSyncEnabled: Bool = true
    var isMenuBarEnabled: Bool = true
    var lastSyncText: String = "Never"
    var relayedCount: Int = 0
    var notificationsAllowed: Bool = false
    var notificationStatusKnown: Bool = false
    var isBundled: Bool = false
    var hasShortcutOn: Bool = false
    var hasShortcutOff: Bool = false
    var shortcutWarning: String?
    var pairingString: String?
    var pairingQrImage: NSImage?
    var statusNotice: String?

    var availableUpdate: AvailableUpdate?
    var isCheckingUpdate: Bool = false
    var isInstallingUpdate: Bool = false

    var onRefreshRequested: (() -> Void)?
    var onSaveDeviceName: ((String) -> Void)?
    var onSetFeatureEnabled: ((SyncFeature, Bool) -> Void)?
    var onSetMenuBarEnabled: ((Bool) -> Void)?
    var onRequestNotifications: (() -> Void)?
    var onGeneratePairing: (() -> String?)?
    var onTogglePause: (() -> Void)?
    var onUnpair: (() -> Void)?
    var onOpenLogs: (() -> Void)?
    var onCheckUpdates: ((Bool) -> Void)?
    var onInstallUpdate: ((AvailableUpdate) -> Void)?

    func applySnapshot(
        deviceName: String,
        peerName: String?,
        peerHost: String?,
        isPaired: Bool,
        isPaused: Bool,
        isDndOn: Bool,
        notificationsEnabled: Bool,
        dndSyncEnabled: Bool,
        isMenuBarEnabled: Bool,
        lastSyncText: String,
        relayedCount: Int,
        isBundled: Bool,
        shortcutWarning: String?
    ) {
        self.deviceName = deviceName
        if !isEditingDeviceName {
            self.editableDeviceName = deviceName
        }
        self.peerName = peerName
        self.peerHost = peerHost
        self.isPaired = isPaired
        if !isPaired {
            self.isPairingExpanded = true
        }
        self.isPaused = isPaused
        self.isDndOn = isDndOn
        self.notificationsEnabled = notificationsEnabled
        self.dndSyncEnabled = dndSyncEnabled
        self.isMenuBarEnabled = isMenuBarEnabled
        self.lastSyncText = lastSyncText
        self.relayedCount = relayedCount
        self.isBundled = isBundled
        self.shortcutWarning = shortcutWarning
    }

    func generateNewQr() {
        guard let raw = onGeneratePairing?() else {
            statusNotice = "Could not start pairing."
            return
        }
        pairingString = raw
        pairingQrImage = TerminalQrCode.renderImage(text: raw, scale: 8)
        isPairingExpanded = true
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
        .frame(minWidth: 460, idealWidth: 480, minHeight: 580, idealHeight: 650)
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

    // MARK: - Status Tab (Merged Status + Pairing)

    private var statusTab: some View {
        VStack(alignment: .leading, spacing: 14) {
            if let update = viewModel.availableUpdate {
                updateBannerCard(update)
            }

            if !viewModel.isBundled || (viewModel.notificationStatusKnown && !viewModel.notificationsAllowed) {
                notificationWarningCard
            }

            if let warning = viewModel.shortcutWarning {
                shortcutWarningCard(warning)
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
                                    : "Expand Pair a Device below to scan the QR code."
                            )
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        }
                        Spacer()
                        if viewModel.isPaired {
                            Button("Unpair", role: .destructive) {
                                viewModel.onUnpair?()
                            }
                            .buttonStyle(.bordered)
                            .controlSize(.small)
                        }
                    }

                    Divider()

                    // Mac name displayed cleanly with a pencil button for inline editing.
                    HStack(spacing: 8) {
                        Text("This Mac")
                            .font(.caption)
                            .foregroundStyle(.secondary)

                        if viewModel.isEditingDeviceName {
                            TextField("Mac name", text: $viewModel.editableDeviceName)
                                .textFieldStyle(.roundedBorder)
                                .onSubmit { commitDeviceNameEdit() }
                            Button("Save") {
                                commitDeviceNameEdit()
                            }
                            .buttonStyle(.borderedProminent)
                            .controlSize(.small)
                            Button("Cancel") {
                                viewModel.editableDeviceName = viewModel.deviceName
                                viewModel.isEditingDeviceName = false
                            }
                            .buttonStyle(.bordered)
                            .controlSize(.small)
                        } else {
                            Text(viewModel.deviceName)
                                .font(.subheadline.weight(.medium))
                            Spacer()
                            Button {
                                viewModel.editableDeviceName = viewModel.deviceName
                                viewModel.isEditingDeviceName = true
                            } label: {
                                Image(systemName: "pencil")
                            }
                            .buttonStyle(.borderless)
                            .help("Rename this Mac")
                        }
                    }

                    Divider()

                    // Pairing merged cleanly right inside Status.
                    DisclosureGroup(
                        viewModel.isPaired ? "Pair a new device" : "Pair your Android phone",
                        isExpanded: $viewModel.isPairingExpanded
                    ) {
                        VStack(spacing: 10) {
                            Text("1. Click Generate QR below.\n2. On Android PingPort, open Settings → Devices & Pairing → Scan QR code.")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                                .frame(maxWidth: .infinity, alignment: .leading)

                            if let qrImage = viewModel.pairingQrImage {
                                Image(nsImage: qrImage)
                                    .interpolation(.none)
                                    .resizable()
                                    .aspectRatio(contentMode: .fit)
                                    .frame(width: 210, height: 210)
                                    .padding(14)
                                    .background(Color.white, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                                Text("Valid for 2 minutes. Keep this code private.")
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                            }

                            HStack(spacing: 8) {
                                Button(viewModel.pairingQrImage == nil ? "Generate QR Code" : "Refresh QR Code") {
                                    viewModel.generateNewQr()
                                }
                                .buttonStyle(.borderedProminent)
                                .controlSize(.small)

                                if let pairingString = viewModel.pairingString {
                                    Button("Copy Code") {
                                        viewModel.copyToClipboard(pairingString, notice: "Pairing code copied (keep private).")
                                    }
                                    .buttonStyle(.bordered)
                                    .controlSize(.small)
                                }
                            }
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.top, 8)
                    }
                    .font(.subheadline.weight(.medium))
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
                        VStack(alignment: .leading, spacing: 2) {
                            Text(SyncFeature.notifications.title)
                                .font(.subheadline.weight(.medium))
                            Text("Mirrors phone notifications over local encrypted Wi-Fi with icons, OTP copy, smart replies, inline reply, and incoming call Hang Up / Silence Ring.")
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
                        VStack(alignment: .leading, spacing: 2) {
                            Text(SyncFeature.dnd.title)
                                .font(.subheadline.weight(.medium))
                            Text("Keeps Focus / Do Not Disturb matched both ways using logical versioning (tie = DND on) with echo guards so toggles never loop.")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }

                    Divider()

                    Toggle(isOn: Binding(
                        get: { viewModel.isMenuBarEnabled },
                        set: { value in
                            viewModel.isMenuBarEnabled = value
                            viewModel.onSetMenuBarEnabled?(value)
                            viewModel.statusNotice = value
                                ? "Menu bar icon shown."
                                : "Menu bar icon hidden. Open PingPort from Applications anytime."
                        }
                    )) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Show menu bar icon")
                                .font(.subheadline.weight(.medium))
                            Text("Keep the PingPort icon visible in the top macOS status bar for quick pause and status.")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }
                }
                .padding(.top, 4)
            }

            // Compact 2x2 Sync Summary
            GroupBox("Sync Summary") {
                VStack(alignment: .leading, spacing: 10) {
                    LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 8) {
                        summaryTile(title: "Last known DND", value: viewModel.isDndOn ? "On" : "Off", tint: viewModel.isDndOn ? .accentColor : .secondary)
                        summaryTile(title: "Relayed", value: "\(viewModel.relayedCount)", tint: .primary)
                        summaryTile(
                            title: "Shortcuts",
                            value: (viewModel.hasShortcutOn && viewModel.hasShortcutOff) ? "Ready" : "Setup needed",
                            tint: (viewModel.hasShortcutOn && viewModel.hasShortcutOff) ? .green : .orange
                        )
                        summaryTile(
                            title: "Sync",
                            value: viewModel.isPaused ? "Paused" : "Active",
                            tint: viewModel.isPaused ? .orange : .green
                        )
                    }

                    Text("Last sync: \(viewModel.lastSyncText)  ·  macOS Focus value is last known on disk.")
                        .font(.caption2)
                        .foregroundStyle(.secondary)

                    HStack(spacing: 8) {
                        Button(viewModel.isPaused ? "Resume" : "Pause") {
                            viewModel.onTogglePause?()
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)

                        Button("Log") {
                            viewModel.onOpenLogs?()
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)

                        Button(viewModel.isCheckingUpdate ? "Checking…" : "Check Updates") {
                            viewModel.onCheckUpdates?(true)
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                        .disabled(viewModel.isCheckingUpdate)

                        Spacer()

                        Button("Refresh") {
                            viewModel.onRefreshRequested?()
                        }
                        .buttonStyle(.borderless)
                        .controlSize(.small)
                    }
                }
                .padding(.top, 4)
            }

            HStack(spacing: 6) {
                Spacer()
                Text("PingPort \(UpdateChecker.currentVersion) (arm64 · Apple Silicon) ·")
                    .font(.caption2)
                    .foregroundStyle(.tertiary)
                Link("GitHub", destination: UpdateChecker.repositoryUrl)
                    .font(.caption2.weight(.medium))
                Spacer()
            }
        }
    }

    private func commitDeviceNameEdit() {
        let trimmed = viewModel.editableDeviceName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        viewModel.deviceName = trimmed
        viewModel.isEditingDeviceName = false
        viewModel.onSaveDeviceName?(trimmed)
        viewModel.statusNotice = "Saved Mac name."
    }

    private func summaryTile(title: String, value: String, tint: Color) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
                .font(.caption2)
                .foregroundStyle(.secondary)
            Text(value)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(tint)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 10)
        .padding(.vertical, 7)
        .background(Color.secondary.opacity(0.08), in: RoundedRectangle(cornerRadius: 8, style: .continuous))
    }

    private func updateBannerCard(_ update: AvailableUpdate) -> some View {
        HStack(alignment: .center, spacing: 10) {
            Image(systemName: "arrow.down.circle.fill")
                .font(.title3)
                .foregroundStyle(Color.accentColor)
            VStack(alignment: .leading, spacing: 2) {
                Text("PingPort \(update.version) is available")
                    .font(.subheadline.weight(.semibold))
                Text("Verified with SHA-256 from GitHub Releases.")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }
            Spacer()
            Button(viewModel.isInstallingUpdate ? "Updating…" : "Update Now") {
                viewModel.onInstallUpdate?(update)
            }
            .buttonStyle(.borderedProminent)
            .controlSize(.small)
            .disabled(viewModel.isInstallingUpdate)
        }
        .padding(12)
        .background(Color.accentColor.opacity(0.1), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
    }

    private func shortcutWarningCard(_ warning: String) -> some View {
        HStack(spacing: 8) {
            Image(systemName: "exclamationmark.circle.fill")
                .foregroundStyle(.orange)
            Text(warning)
                .font(.caption)
            Spacer()
            Button("Open DND Setup") {
                viewModel.selectedTab = .dnd
            }
            .buttonStyle(.bordered)
            .controlSize(.small)
        }
        .padding(10)
        .background(Color.orange.opacity(0.1), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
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
                        ? "Open /Applications/PingPort.app so macOS can show banners, OTP Copy buttons, call controls, and inline Reply."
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
                        Button("Open Settings…") {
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

    // MARK: - DND Setup Tab (Simplified, Zero Confusing CLI)

    private var dndSetupTab: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("Apple does not let macOS apps read or switch Focus directly. Set these four items once in Apple's Shortcuts app so DND stays matched both ways.")
                .font(.callout)
                .foregroundStyle(.secondary)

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
                        title: "1. Shortcut: PingPort On (Phone → Mac)",
                        prompt: "Create a shortcut named \"PingPort On\" that turns Do Not Disturb on until turned off."
                    )
                    promptCard(
                        title: "2. Shortcut: PingPort Off (Phone → Mac)",
                        prompt: "Create a shortcut named \"PingPort Off\" that turns Do Not Disturb off."
                    )
                    promptCard(
                        title: "3. Automation: When DND Turns On (Mac → Phone)",
                        prompt: "Create an automation that runs immediately when Do Not Disturb turns on and opens URL pingport://dnd?state=on"
                    )
                    promptCard(
                        title: "4. Automation: When DND Turns Off (Mac → Phone)",
                        prompt: "Create an automation that runs immediately when Do Not Disturb turns off and opens URL pingport://dnd?state=off"
                    )
                }
                .padding(.top, 4)
            }

            DisclosureGroup("Manual steps (no AI)") {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Automations tab → + → Do Not Disturb → Run Immediately → Open URL:")
                        .font(.caption.weight(.medium))
                        .foregroundStyle(.secondary)
                    copyRow("pingport://dnd?state=on", notice: "Copied: pingport://dnd?state=on")
                    copyRow("pingport://dnd?state=off", notice: "Copied: pingport://dnd?state=off")

                    Text("All Shortcuts → + → single Set Focus action named exactly:")
                        .font(.caption.weight(.medium))
                        .foregroundStyle(.secondary)
                        .padding(.top, 4)
                    copyRow("PingPort On", notice: "Copied: PingPort On")
                    copyRow("PingPort Off", notice: "Copied: PingPort Off")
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
                    viewModel.copyToClipboard(prompt, notice: "Copied: \(title)")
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
}

@MainActor
final class SetupWindowController: NSObject, NSWindowDelegate {
    let viewModel = SetupViewModel()
    private var window: NSWindow?

    func show(tab: SetupTab = .status, generateQrIfUnpaired: Bool = false) {
        if window == nil {
            let hostingView = NSHostingView(rootView: SetupWindowView(viewModel: viewModel))
            let newWindow = NSWindow(
                contentRect: NSRect(x: 0, y: 0, width: 480, height: 650),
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
        if generateQrIfUnpaired && !viewModel.isPaired {
            viewModel.isPairingExpanded = true
            if viewModel.pairingQrImage == nil {
                viewModel.generateNewQr()
            }
        }

        NSApplication.shared.setActivationPolicy(.regular)
        window?.makeKeyAndOrderFront(nil)
        NSApplication.shared.activate(ignoringOtherApps: true)
    }

    func windowWillClose(_ notification: Notification) {
        // Return to lightweight background mode with zero Dock clutter.
        NSApplication.shared.setActivationPolicy(.accessory)
    }
}
