# PingPort

**Private notifications. Unified focus.**

A private, end-to-end encrypted Android-to-macOS notification relay with bidirectional Do Not Disturb synchronization over local Wi-Fi.

[![CI](https://github.com/shovon05/pingport/actions/workflows/ci.yml/badge.svg)](https://github.com/shovon05/pingport/actions/workflows/ci.yml)
[![License: Apache 2.0](https://img.shields.io/badge/license-Apache%202.0-blue)](LICENSE)

## Features

- **Rich Android-to-macOS notification relay:** mirrors Android notifications as native macOS `UserNotifications` banners with app icons, conversation avatars, big pictures (bounded JPEG), live `progress` / `timer` / `call` status, up to 3 notification **Action Buttons**, and up to 3 **Smart Replies**.
- **Inline reply & dismiss sync:** reply directly from macOS notification banners using Android `RemoteInput` (with bounded `attemptId` deduplication for both replies and actions), and dismiss notifications in sync.
- **One-time login code (OTP) copy:** detects keyword-gated 4–8 digit login codes on-device (never auto-pasted) and offers a **Copy code** button that marks the pasteboard item as concealed (`org.nspasteboard.ConcealedType`).
- **Per-app notification filter (no double notifications):** mute specific Android apps (such as Telegram or WhatsApp if already installed on your Mac) from **Home → Forwarded apps**, **Settings → Notifications → Forwarded apps**, or **Settings → Features → Choose forwarded apps**.
- **Bidirectional Do Not Disturb synchronization:** flipping DND/Focus on either device updates the other using logical `stateVersion` ordering (tie = DND on), a 5 s Mac echo settle window, and a 3 s Android cooldown.
- **Per-device feature toggles:** switch **Notification mirroring** and **Do Not Disturb sync** independently on Mac and Android.
- **Zero-Terminal Focus reporting on Mac:** Shortcuts automations simply open `pingport://dnd?state=on` and `pingport://dnd?state=off` (optional CLI `pingport report on|off` remains available).
- **Native UIs:** tabbed SwiftUI Mac app (**Status**, **DND Setup**, **Pairing**) with always-visible menu bar icon, and Day/Night multi-page native Android Views app with HyperOS/POCO battery health guidance and an in-memory **Sent to Mac** log (titles only, zero disk/logcat persistence).
- **Event-driven & lightweight:** zero polling, zero repeating timers, zero wake locks, zero held multicast locks.
- **Local Wi-Fi only & E2E encrypted:** short-lived TCP connections with HKDF-SHA256 directional keys, AES-256-GCM frames with `[version, sender]` AAD, 65502-byte max frame size, persistent replay counters, and a 2-minute pairing window. No cloud, no accounts, no analytics, no Firebase.

## Requirements

- **macOS:** Apple Silicon (`arm64`, e.g. M1–M4), macOS 26+.
- **Android:** `arm64-v8a`, Android 14+ (`minSdk 34`, `targetSdk 34`, tested target: POCO F6 HyperOS).
- Both devices on the same Wi-Fi network.

## Installation Guide

### macOS (Apple Silicon / M4)

**Recommended (DMG installer):**
1. Download `PingPort-macOS-arm64.dmg` from the [latest release](https://github.com/shovon05/pingport/releases/latest).
2. Open the DMG and drag **PingPort.app** into **Applications**.
3. Open **PingPort.app**. Because release binaries are **ad-hoc signed, not notarized**, if macOS blocks first launch run:
   ```sh
   xattr -cr /Applications/PingPort.app
   ```
   or allow it under **System Settings → Privacy & Security → Open Anyway**.
4. Inside **PingPort.app**:
   - Allow **Notifications** in the **Status** tab.
   - Open the **DND Setup** tab and create:
     - Two Focus automations (**Run Immediately**, no Terminal script needed):
       - Focus turned **On** → Open URL: `pingport://dnd?state=on`
       - Focus turned **Off** → Open URL: `pingport://dnd?state=off`
     - Two Shortcuts:
       - `PingPort On` — **Set Focus → Do Not Disturb → On**
       - `PingPort Off` — **Set Focus → Do Not Disturb → Off**
   - Open the **Pairing** tab to show a 2-minute QR code.

**Alternative (CLI installer script with SHA-256 verification):**
```sh
curl -fsSL https://raw.githubusercontent.com/shovon05/pingport/main/install.sh | bash
```

### Android (POCO F6 / `arm64-v8a`)

1. Download and install `pingport-android-arm64-v8a.apk` from the [latest release](https://github.com/shovon05/pingport/releases/latest).
2. Open **PingPort** and grant **Notification access** (on Android 14+/HyperOS this also enables Modes/DND access automatically).
3. Under **Settings → Permissions & battery**, set Battery saver to **No restrictions** and enable **Autostart** on HyperOS/POCO devices so sync stays active with the screen off and after reboot.
4. Optionally enable **Show in app drawer** (uses a disabled-by-default `activity-alias`).
5. Under **Settings → Devices & pairing**, tap **Scan QR code from Mac** (Google code scanner; zero `CAMERA` permission) or paste the `pingport1:...` code.

## Muting Specific Apps (Avoid Double Notifications)

If you already have Telegram, WhatsApp, or another app installed on your Mac:

1. Open **PingPort** on Android.
2. Go to **Home → Forwarded apps**, **Settings → Notifications → Forwarded apps**, or **Settings → Features → Choose forwarded apps**.
3. Search for the app (e.g. **Telegram**) and toggle it **Off**.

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

`pingport open` · `pingport install` · `pingport uninstall` · `pingport pair` · `pingport unpair` · `pingport status` · `pingport report on|off` · `pingport pause` · `pingport resume` · `pingport menubar on|off` · `pingport logs`

## Security & Privacy

- Android permissions: `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_NOTIFICATION_POLICY`, and `POST_NOTIFICATIONS` (used only for the optional local **Send Test Notification** button). No `CAMERA` or `QUERY_ALL_PACKAGES` permission.
- `android:allowBackup="false"`, secrets stored in Android Keystore and macOS Keychain.
- Unauthenticated, malformed, oversized (`>65502` bytes), wrong-version, wrong-sender, or replayed frames close silently with no state change.
- No network data is ever executed by a shell.
- No pairing secrets or tokens are written to logs or Bonjour/NSD records.

## Build & Test

```sh
# macOS (arm64)
cd mac && swift test && swift build -c release --arch arm64

# Android (arm64-v8a)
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
