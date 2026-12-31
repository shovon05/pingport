# MacDroid Sync (`dndsync`)

Minimal, event-driven, end-to-end encrypted Do Not Disturb sync between one Mac
and one Android phone over direct TCP on the same Wi-Fi.

- **License:** Apache-2.0 (clean-room implementation; see `NOTICE`)
- **Android package:** `com.android.dndsync` (Java, plain Views, `minSdk 34`, `targetSdk 34`)
- **Mac identifier / launchd label:** `com.mac.dndsync` (Swift CLI, macOS 26+)
- **No cloud, no accounts, no Firebase, no analytics, no polling, no wake locks, no held multicast lock.**

> Note on `com.android.dndsync`: the `com.android.*` prefix is conventionally
> reserved for Android system apps and cannot be published on Google Play. Keep
> this for sideloaded personal builds, or change `applicationId` / `namespace`
> before any public store distribution.

> Note on macOS signing: release binaries are **ad-hoc signed, not notarized**
> (no Apple Developer account is required). Review the source or verify the
> SHA-256 checksum before running.

## Architecture

- **Mac (`mac/`)**: Swift command-line tool `dndsync` run by a LaunchAgent.
  Shortcuts Focus automations call `dndsync report on|off`, which talks to the
  agent over a Unix domain socket in a `0700` directory. Incoming changes run
  `shortcuts run "DndSync On"` or `shortcuts run "DndSync Off"`.
- **Android (`android/`)**: `NotificationListenerService` hosts the TCP
  listener, DND observer (`onInterruptionFilterChanged`), and sender.
- **Protocol (`docs/protocol.md`)**: HKDF-SHA256 directional keys, 512-byte max
  framed AES-256-GCM messages with `[version, sender]` AAD, persistent replay
  counters, and `stateVersion` merge (higher wins, tie = DND on).
- **Phase 1 Gate App (`gate-android/`)**: throwaway `com.android.dndsync.gate`
  app to verify HyperOS behavior before daily use.

## Mac Quick Start

1. Create two Shortcuts in Shortcuts.app:
   - `DndSync On` (Set Focus: Do Not Disturb → On)
   - `DndSync Off` (Set Focus: Do Not Disturb → Off)
2. Create two Focus automations (set to **Run Immediately**):
   - Do Not Disturb turned **On** → Run Shell Script: `~/.local/bin/dndsync report on`
   - Do Not Disturb turned **Off** → Run Shell Script: `~/.local/bin/dndsync report off`
3. Install `dndsync`:
   ```sh
   ./install.sh
   ```
   Or build from source:
   ```sh
   cd mac && swift build -c release
   cp .build/release/dndsync ~/.local/bin/dndsync
   dndsync install
   ```
4. Pair:
   ```sh
   dndsync pair
   ```
5. Other commands: `status`, `report on|off`, `pause`, `resume`, `logs`,
   `menubar on|off`, `unpair`, `uninstall`.

## Android Quick Start

1. Open `android/` in Android Studio (JDK 17 or 21, SDK 34) and build/install
   `com.android.dndsync`, or install the signed release APK.
2. Add the **DND Sync** Quick Settings tile (tapping pauses/resumes sync;
   long-press opens Settings).
3. On Settings: grant **Do Not Disturb / Notification Access**, then scan the
   Mac QR code (uses Google code scanner, no camera permission) or paste the
   `dndsync1:...` string.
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
protocol vectors live in `mac/Tests/DndSyncProtocolTests/` and
`android/app/src/test/java/com/android/dndsync/protocol/`.
