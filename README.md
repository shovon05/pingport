# PingPort

**Private notifications. Unified focus.**

A private, end-to-end encrypted Android-to-macOS notification relay with bidirectional Do Not Disturb synchronization over local Wi-Fi.

[![CI](https://github.com/shovon05/pingport/actions/workflows/ci.yml/badge.svg)](https://github.com/shovon05/pingport/actions/workflows/ci.yml)
[![License: Apache 2.0](https://img.shields.io/badge/license-Apache%202.0-blue)](LICENSE)

## Features

- **Rich Android-to-macOS notification relay:** mirrors Android notifications as native macOS `UserNotifications` banners with app icons, conversation avatars, big pictures (bounded JPEG), live `progress` / `timer` / `call` status, prioritized **Reply**, **Mark as read**, and **Mute** actions (up to 3 extra buttons + inline reply), and up to 3 **Smart Replies**.
- **Inline reply & dismiss sync:** reply directly from macOS notification banners using Android `RemoteInput` (with bounded `attemptId` deduplication for both replies and actions), and dismiss notifications in sync.
- **One-time login code (OTP) copy:** detects keyword-gated 4–8 digit login codes on-device (never auto-pasted) and offers a **Copy code** button that marks the pasteboard item as concealed (`org.nspasteboard.ConcealedType`).
- **Per-app & smart per-type notification filter (no double notifications):** mute specific Android apps or choose only the categories each app uses (**Alerts & other**, **Progress & timers**, plus **Messages & chats** / **Calls** for chat/calling apps or apps that emit them — with a **Show all 4 types** override) under **Settings → Notifications → Forwarded apps**.
- **Incoming call handling (no answer on Mac):** incoming call notifications offer **Hang Up**, **Silence Ring**, and an informational **Pick up on phone** action (Mac never answers calls; protocol strictly rejects `"answer"`).
- **Bidirectional Do Not Disturb synchronization:** flipping DND/Focus on either device updates the other using logical `stateVersion` ordering (tie = DND on) and a 5 s Mac echo settle window.
- **Per-device feature toggles:** switch **Notification mirroring** and **Do Not Disturb sync** independently on Mac and Android, and toggle the Mac **menu bar icon** on or off inside the **Status** tab.
- **Zero-Terminal Focus reporting on Mac:** Shortcuts automations simply open `pingport://dnd?state=on` and `pingport://dnd?state=off`, guided by copy-paste Shortcuts AI / Siri prompts and collapsed manual steps (optional CLI `pingport report on|off` remains available).
- **Native Material You & macOS UIs:** streamlined 2-tab SwiftUI Mac app (**Status** with unified pairing & inline rename, **DND Setup**) with a crisp monochrome template menu bar glyph, and a wallpaper-adaptive Material 3 Android app with smooth transitions, Android 14+ predictive back, subtle haptics, and zero Notification Log (**Home**, **Devices & Pairing**, **Notifications** with **Forwarded apps**, **Features**, **Permissions & Battery**, **About & Updates**).
- **Event-driven GitHub Releases updater:** checks on window/Home open (max once per 6 h, zero polling timers) or manually. Mac downloads `PingPort-macOS-arm64.dmg` + `.sha256`, verifies SHA-256, replaces `PingPort.app`, and relaunches; Android opens the verified GitHub Release APK URL in the browser (no `REQUEST_INSTALL_PACKAGES` permission).
- **Event-driven & lightweight:** zero polling, zero repeating timers, zero wake locks, zero held multicast locks.
- **Local Wi-Fi only & E2E encrypted:** short-lived TCP connections with HKDF-SHA256 directional keys, AES-256-GCM frames with `[version, sender]` AAD, 65502-byte max frame size, persistent replay counters, and a 2-minute pairing window. No cloud, no accounts, no analytics, no Firebase.

## Requirements

- **macOS:** Apple Silicon (`arm64`, e.g. M1–M4), macOS 26+.
- **Android:** any phone with Android 8.0+ (`minSdk 26`, `targetSdk 34`).
- Both devices on the same Wi-Fi network.

## Installation Guide

### macOS (Apple Silicon / M4)

**Recommended (Homebrew — zero `xattr` hassle):**
```sh
brew install --cask shovon05/tap/pingport
```
To update later:
```sh
brew upgrade --cask pingport
```

**Alternative (DMG installer):**
1. Download `PingPort-macOS-arm64.dmg` from the [latest release](https://github.com/shovon05/pingport/releases/latest).
2. Open the DMG and drag **PingPort.app** into **Applications**.
3. Open **PingPort.app**. Because release binaries are **ad-hoc signed, not notarized**, if macOS blocks first launch run:
   ```sh
   xattr -cr /Applications/PingPort.app
   ```
   *(Future updates via **Status → Check Updates → Update Now** clear quarantine automatically and never trigger Keychain password prompts.)*
4. Inside **PingPort.app**:
   - Open the **Status** tab to allow **Notifications**, rename **This Mac**, toggle the **menu bar icon**, and expand **Pair a new device** for a 2-minute QR code.
   - Open the **DND Setup** tab for one-click copy-paste Shortcuts AI / Siri prompts (or collapsed manual steps) to bridge Do Not Disturb:
     - Two Focus automations (**Run Immediately**):
       - Focus turned **On** → Open URL: `pingport://dnd?state=on`
       - Focus turned **Off** → Open URL: `pingport://dnd?state=off`
     - Two Shortcuts:
       - `PingPort On` — **Set Focus → Do Not Disturb → On**
       - `PingPort Off` — **Set Focus → Do Not Disturb → Off**

**Alternative (CLI installer script with SHA-256 verification):**
```sh
curl -fsSL https://raw.githubusercontent.com/shovon05/pingport/main/install.sh | bash
```

### Android

1. Download and install `pingport-android-arm64-v8a.apk` from the [latest release](https://github.com/shovon05/pingport/releases/latest).
2. Open **PingPort** and grant **Notification access** (on Android 14+/HyperOS this also enables Modes/DND access automatically).
3. Under **Settings → Permissions & battery**, set Battery saver to **No restrictions** and enable **Autostart** on HyperOS/POCO devices so sync stays active with the screen off and after reboot.
4. Optionally enable **Show in app drawer** (uses a disabled-by-default `activity-alias`).
5. Under **Settings → Devices & pairing**, tap **Scan QR code from Mac** (lightweight in-app portrait QR scanner; `CAMERA` requested only when scanning) or paste the `pingport1:...` code.

## Muting Specific Apps or Notification Types (Avoid Double Notifications)

If you already have Telegram, WhatsApp, or another app installed on your Mac:

1. Open **PingPort** on Android.
2. Go to **Settings → Notifications → Forwarded apps**.
3. Search for the app (e.g. **WhatsApp** or **Telegram**), toggle it **Off** completely, or tap to expand and pick exact types (**Messages & chats**, **Calls**, **Alerts & other**, **Progress & timers**).

Blocked package names are stored locally on your phone only and take effect immediately.

## Uninstallation Guide (macOS — Complete Clean Removal)

To remove PingPort completely — leaving no app bundle, LaunchAgent, CLI links, logs, state, Unix socket, Keychain secret, caches, preferences, URL-scheme registration, TCC permissions, or legacy AMS leftovers — paste and run this single command in Terminal:

```sh
curl -fsSL https://raw.githubusercontent.com/shovon05/pingport/main/uninstall.sh | bash
```

What [uninstall.sh](uninstall.sh) removes safely (touching only `com.shovon05.pingport` and legacy `com.mac.ams`):
- Stops and removes LaunchAgents (`com.shovon05.pingport`, `com.mac.ams`) and running `PingPort.app` / `pingport` processes.
- Unregisters `PingPort.app` and the `pingport://` URL scheme via `lsregister -u`.
- Resets all macOS TCC special permissions via `tccutil reset All` for `com.shovon05.pingport` and `com.mac.ams`.
- Deletes `/Applications/PingPort.app`, `~/Applications/PingPort.app`, `~/.local/bin/pingport`, `/opt/homebrew/bin/pingport`, `/usr/local/bin/pingport`, and any `~/.local/bin/ams` symlink pointing to PingPort/AMS.
- Deletes `~/.local/share/pingport` and `~/.local/share/ams` (`state.json`, `agent.log`, `run/control.sock`).
- Deletes Keychain `pairing-secret` entries for `com.shovon05.pingport` and `com.mac.ams`.
- Deletes Preferences, Caches, Saved Application State, HTTPStorages, WebKit data, Application Support, Application Scripts, Containers, Logs, DiagnosticReports, and `$TMPDIR/PingPort*` files, then refreshes `cfprefsd`.

macOS protects two user-owned items from shell scripts, so remove them manually if you want a spotless slate:
1. **Shortcuts app:** delete `"PingPort On"`, `"PingPort Off"`, and the two Focus automations.
2. **System Settings → Notifications:** if PingPort still appears in the list, it clears after logout/reboot.

## CLI Commands (macOS)

`pingport open` · `pingport install` · `pingport uninstall` · `pingport pair` · `pingport unpair` · `pingport status` · `pingport report on|off` · `pingport pause` · `pingport resume` · `pingport menubar on|off`

## Security & Privacy

- Android permissions: `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_NOTIFICATION_POLICY`, `POST_NOTIFICATIONS` (optional local test banner), and `CAMERA` (requested at runtime only when scanning the Mac's QR code inside the app). No `QUERY_ALL_PACKAGES` or `REQUEST_INSTALL_PACKAGES` permission.
- `android:allowBackup="false"`, secrets stored in Android Keystore and `~/.local/share/pingport/pairing-secret` (`0600` file inside `0700` dir on macOS — zero Keychain prompts across updates).
- Zero activity or notification logs stored on either device.
- Unauthenticated, malformed, oversized (`>65502` bytes), wrong-version, wrong-sender, or replayed frames close silently with no state change.
- No network data is ever executed by a shell.
- No pairing secrets or tokens are written to logs or Bonjour/NSD records.

## Build & Test

```sh
# macOS (arm64)
cd mac && swift test && swift build -c release --arch arm64

# Android
cd android && gradle testDebugUnitTest assembleDebug

# Phase 1 gate app
cd gate-android && gradle assembleDebug
```

## Docs

- [Protocol Specification](docs/protocol.md)
- [Migration from AMS](docs/migration-from-ams.md)
- [Phase 1 Gate Results](docs/gate-results.md)
- [Power Measurements](docs/power.md)
- [Brand Kit](branding/PingPort-brand-kit/README.md)

## License & Attribution

Apache-2.0 — see [LICENSE](LICENSE) and [NOTICE](NOTICE). Selected notification mirroring and DND sync design patterns were adapted from [vmd1/gossip](https://github.com/vmd1/gossip) (Apache-2.0).
