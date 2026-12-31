# AMS (Android, Mac Sync) (`ams`)

Minimal, event-driven, end-to-end encrypted Do Not Disturb sync between one Mac
and one Android phone over direct TCP on the same Wi-Fi.

- **License:** Apache-2.0 (clean-room implementation; see `NOTICE`)
- **Android package:** `com.android.ams` (Java, plain Views, `minSdk 34`, `targetSdk 34`)
- **Mac identifier / launchd label:** `com.mac.ams` (Swift CLI, macOS 26+)
- **No cloud, no accounts, no Firebase, no analytics, no polling, no wake locks, no held multicast lock.**

> Note on `com.android.ams`: the `com.android.*` prefix is conventionally
> reserved for Android system apps and cannot be published on Google Play. Keep
> this for sideloaded personal builds, or change `applicationId` / `namespace`
> before any public store distribution.

> Note on macOS signing: release binaries are **ad-hoc signed, not notarized**
> (no Apple Developer account is required). Review the source or verify the
> SHA-256 checksum before running.

## Architecture

- **Mac (`mac/`)**: Swift command-line tool `ams` run by a LaunchAgent inside a
  tiny background `AMS.app` bundle (`LSUIElement = true`, no Dock icon, so
  macOS `UserNotifications` popups and inline replies work natively while
  keeping the exact CLI workflow). Shortcuts Focus automations call
  `ams report on|off`, which talks to the agent over a Unix domain socket in a
  `0700` directory. Incoming DND changes run `shortcuts run "AMS On"` or
  `shortcuts run "AMS Off"` with a 5 s post-Shortcut echo settle window.
- **Android (`android/`)**: `NotificationListenerService` hosts the TCP
  listener, DND observer (`onInterruptionFilterChanged` with a 3 s cooldown),
  notification forwarder (with `RemoteInput` inline reply and dismiss sync),
  and sender.
- **Protocol (`docs/protocol.md`)**: HKDF-SHA256 directional keys, 4096-byte max
  framed AES-256-GCM messages with `[version, sender]` AAD, persistent replay
  counters, and `stateVersion` merge (higher wins, tie = DND on).
- **Phase 1 Gate App (`gate-android/`)**: throwaway `com.android.ams.gate`
  app to verify HyperOS behavior before daily use.

## Mac Quick Start

1. Create two Shortcuts in Shortcuts.app:
   - `AMS On` (Set Focus: Do Not Disturb → On)
   - `AMS Off` (Set Focus: Do Not Disturb → Off)
2. Create two Focus automations (set to **Run Immediately**):
   - Do Not Disturb turned **On** → Run Shell Script: `~/.local/bin/ams report on`
   - Do Not Disturb turned **Off** → Run Shell Script: `~/.local/bin/ams report off`
3. Install `ams`:
   ```sh
   ./install.sh
   ```
   Or build from source:
   ```sh
   cd mac && swift build -c release
   cp .build/release/ams ~/.local/bin/ams
   ams install
   ```
4. Pair:
   ```sh
   ams pair
   ```
5. Other commands: `status`, `report on|off`, `pause`, `resume`, `logs`,
   `menubar on|off`, `unpair`, `uninstall`.

## Android Quick Start

1. Open `android/` in Android Studio (JDK 17 or 21, SDK 34) and build/install
   `com.android.ams`, or install the signed release APK.
2. Add the **AMS** Quick Settings tile (tapping pauses/resumes sync;
   long-press opens Settings).
3. On Settings: grant **Do Not Disturb / Notification Access**, then scan the
   Mac QR code (uses Google code scanner, no camera permission) or paste the
   `ams1:...` string.
4. Optionally enable **Show in app drawer** (uses a disabled-by-default
   `activity-alias` so disabling it never leaves a placeholder icon).

## Timed DND

v1 syncs the on and off moments. If the device that started a timer is
unreachable when it expires, the other stays on until they reconnect.

## Docs

- [Protocol Specification](docs/protocol.md)
- [Phase 1 Gate Results](docs/gate-results.md)
- [Power Measurements](docs/power.md)

## Security & Verification Status

See `docs/gate-results.md` and `docs/power.md`. Unit tests for the shared
protocol vectors live in `mac/Tests/AMSProtocolTests/` and
`android/app/src/test/java/com/android/ams/protocol/`.
