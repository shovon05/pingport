# PingPort

**Private notifications. Unified focus.**

A private, end-to-end encrypted Android-to-macOS notification relay with bidirectional Do Not Disturb synchronization over local Wi-Fi.

[![CI](https://github.com/shovon05/pingport/actions/workflows/ci.yml/badge.svg)](https://github.com/shovon05/pingport/actions/workflows/ci.yml)
[![License: Apache 2.0](https://img.shields.io/badge/license-Apache%202.0-blue)](LICENSE)

## Features

- **Android-to-macOS notification relay:** mirrors Android status-bar notifications (skipping ongoing, group-summary, and own-app items) as native macOS `UserNotifications` banners.
- **Inline replies & dismiss sync:** reply directly from macOS notification banners using Android `RemoteInput` (with a bounded duplicate-reply guard), and dismiss notifications in sync with `.customDismissAction`.
- **Bidirectional Do Not Disturb synchronization:** flipping DND/Focus on either device updates the other using logical `stateVersion` ordering (tie = DND on), a 5 s Mac post-Shortcut echo settle window, and a 3 s Android cooldown.
- **Local Wi-Fi only:** direct short-lived TCP connections (connect → 1 encrypted frame → 1 ack → close). No cloud relay, no accounts, no analytics, no Firebase.
- **End-to-end encrypted:** HKDF-SHA256 directional keys, AES-256-GCM frames with `[version, sender]` AAD, 4096-byte max frame size, persistent replay counters, and a 2-minute pairing window.
- **Event-driven & lightweight:** zero polling, zero repeating timers, zero wake locks, and zero held multicast locks.

## Architecture

- **Mac (`mac/`):** Swift CLI executable (`pingport`) run by a LaunchAgent (`com.shovon05.pingport`) inside a minimal background `PingPort.app` bundle (`LSUIElement = true`, no Dock icon, with `PingPort.icns`) so macOS `UserNotifications` popups and inline replies work natively. Shortcuts Focus automations call `pingport report on|off` over a `0600` Unix domain socket inside a `0700` directory. Optional menu bar item: `pingport menubar on|off` (off by default).
- **Android (`android/`):** Plain Java & Android Views (`minSdk 34`, `targetSdk 34`, `com.shovon05.pingport`). `PingPortListenerService` hosts the TCP server, observes DND changes, mirrors notifications, handles `RemoteInput` replies, and sends updates. Quick Settings tile pauses/resumes sync only. App drawer icon uses a disabled-by-default `.LauncherAlias`.
- **Protocol (`docs/protocol.md`):** Pairing prefix `pingport1:` (accepts legacy `ams1:` for backward compatibility), HKDF-SHA256 salt `ams-v1` (preserved for v1 wire compatibility), Bonjour/NSD `_pingport._tcp` with no secrets in TXT records.
- **Phase 1 Gate App (`gate-android/`):** Throwaway `com.shovon05.pingport.gate` app to verify HyperOS behavior before daily use.

## Requirements

- **macOS:** macOS 26+ (Apple Silicon), Shortcuts.app, optional Xcode for `swift test` locally.
- **Android:** Android 14+ (`minSdk 34`, `targetSdk 34`). Release APK signing requires JDK 17/21 and Android SDK 34.
- Both devices on the same Wi-Fi network.

## macOS Setup

1. Create two Shortcuts in **Shortcuts.app**:
   - `PingPort On` — Set Focus: **Do Not Disturb** → **On**
   - `PingPort Off` — Set Focus: **Do Not Disturb** → **Off**
2. Create two Focus automations set to **Run Immediately**:
   - Do Not Disturb turned **On** → Run Shell Script: `~/.local/bin/pingport report on`
   - Do Not Disturb turned **Off** → Run Shell Script: `~/.local/bin/pingport report off`
3. Install PingPort:
   ```sh
   curl -fsSL https://raw.githubusercontent.com/shovon05/pingport/main/install.sh | bash
   ```
   Or build from source:
   ```sh
   cd mac && swift build -c release --arch arm64
   ./scripts/build-app-bundle.sh .build/arm64-apple-macosx/release/pingport ~/Applications/PingPort.app
   mkdir -p ~/.local/bin
   ln -sf ~/Applications/PingPort.app/Contents/MacOS/pingport ~/.local/bin/pingport
   pingport install
   ```
4. Allow **Notifications** for **PingPort** in macOS System Settings when prompted.

> macOS release binaries are **ad-hoc signed, not notarized** (no Apple Developer account is used). `install.sh` verifies SHA-256 checksums before installing.

## Android Setup

1. Install the signed `pingport-android.apk` release asset (or build `android/` with Android Studio / Gradle).
2. Add the **PingPort** Quick Settings tile (tap pauses/resumes sync; long-press opens Settings).
3. In Settings, grant **Notification Access** and **Do Not Disturb policy access**.
4. Optionally enable **Show in app drawer** (uses a disabled-by-default `activity-alias`).

## Pairing

1. On Mac, run:
   ```sh
   pingport pair
   ```
   A QR code and `pingport1:...` string are printed. The pairing window stays open for **2 minutes**.
2. On Android Settings, tap **Scan pairing QR code** (Google code scanner; zero `CAMERA` permission) or paste the `pingport1:...` string (legacy `ams1:...` strings are also accepted for backward compatibility).
3. The first valid encrypted message completes pairing.

## CLI Commands (macOS)

`pingport install` · `pingport uninstall` · `pingport pair` · `pingport unpair` · `pingport status` · `pingport report on|off` · `pingport pause` · `pingport resume` · `pingport menubar on|off` · `pingport logs`

## Security & Privacy

- Only three Android permissions: `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_NOTIFICATION_POLICY`.
- `android:allowBackup="false"`, secrets encrypted in Android Keystore and macOS Keychain.
- Unauthenticated, malformed, oversized (`>4096` bytes), wrong-version, wrong-sender, or replayed frames close silently with no state change.
- No network data is ever executed by a shell.
- No pairing secrets or tokens are written to logs or Bonjour/NSD records.

## Troubleshooting

- **Notifications do not pop up on Mac:** make sure the LaunchAgent runs `~/Applications/PingPort.app/Contents/MacOS/pingport run` (not a bare unbundled binary) and that PingPort is allowed in System Settings → Notifications.
- **Port conflict after upgrading from AMS:** unload the legacy `com.mac.ams` LaunchAgent as described in [Migration from AMS](docs/migration-from-ams.md).
- **DND echoes or loops:** confirm Shortcuts automations are set to **Run Immediately** and named `PingPort On` / `PingPort Off`.
- **Android Local Network / NSD issues:** ensure both devices are on the same Wi-Fi subnet without AP isolation.

## Build & Test

```sh
# macOS
cd mac && swift test && swift build -c release --arch arm64

# Android
cd android && gradle testDebugUnitTest assembleDebug

# Phase 1 gate app
cd gate-android && gradle assembleDebug
```

## Migration from AMS

See [docs/migration-from-ams.md](docs/migration-from-ams.md) for non-destructive macOS migration steps, the `com.android.ams` → `com.shovon05.pingport` Android app-identity change, Shortcuts updates, and temporary `ams` CLI alias details.

## Docs

- [Protocol Specification](docs/protocol.md)
- [Migration from AMS](docs/migration-from-ams.md)
- [Phase 1 Gate Results](docs/gate-results.md)
- [Power Measurements](docs/power.md)
- [Brand Kit](branding/PingPort-brand-kit/README.md)

## License

Apache-2.0 — see [LICENSE](LICENSE) and [NOTICE](NOTICE).
