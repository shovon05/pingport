# Migrating from AMS to PingPort

PingPort is the permanent rebrand of **AMS (Android, Mac Sync)**.

Because the Android `applicationId` and macOS bundle identifier changed, follow
this guide to upgrade safely without losing data or causing port conflicts.

## What Changed

| Component | Legacy (AMS) | Current (PingPort) |
|---|---|---|
| GitHub repository | `shovon05/ams` | `shovon05/pingport` |
| macOS app bundle | `~/Applications/AMS.app` | `~/Applications/PingPort.app` |
| macOS CLI command | `ams` | `pingport` (temporary `ams` symlink kept by `install.sh`) |
| macOS bundle ID / LaunchAgent | `com.mac.ams` | `com.shovon05.pingport` |
| macOS data directory | `~/.local/share/ams/` | `~/.local/share/pingport/` |
| macOS Keychain service | `com.mac.ams` | `com.shovon05.pingport` |
| macOS Shortcuts names | `AMS On` / `AMS Off` | `PingPort On` / `PingPort Off` |
| Android `applicationId` | `com.android.ams` | `com.shovon05.pingport` |
| Android gate app | `com.android.ams.gate` | `com.shovon05.pingport.gate` |
| Pairing URI prefix | `ams1:` | `pingport1:` (`ams1:` still accepted for backward compatibility) |
| Bonjour / NSD service | `_ams._tcp` | `_pingport._tcp` |
| HKDF-SHA256 salt | `ams-v1` | `ams-v1` (preserved for v1 wire compatibility) |

## macOS Migration (Non-Destructive)

1. `pingport install` (and agent startup) automatically checks for legacy data
   and **copies** (never deletes) if the PingPort destination does not exist yet:
   - `~/.local/share/ams/state.json` → `~/.local/share/pingport/state.json` (mode `0600`)
   - Keychain service `com.mac.ams` → `com.shovon05.pingport`
2. If `~/Library/LaunchAgents/com.mac.ams.plist` exists, `pingport install`
   prints a warning and does **not** remove it automatically. Unload it to avoid
   a port `47820` conflict:
   ```sh
   launchctl unload "$HOME/Library/LaunchAgents/com.mac.ams.plist"
   ```
3. `install.sh` creates a temporary compatibility symlink
   `~/.local/bin/ams -> ~/.local/bin/pingport` (only if `~/.local/bin/ams` is
   missing or already a symlink) so existing Shortcuts automations keep working
   during migration.
4. Update your **Shortcuts.app** setup when ready:
   - Rename `AMS On` → `PingPort On` and `AMS Off` → `PingPort Off`.
   - Update Focus automations from `~/.local/bin/ams report on|off` to
     `~/.local/bin/pingport report on|off`.
5. Grant **Notifications** permission to **PingPort** in macOS System Settings
   (the new bundle ID `com.shovon05.pingport` requires its own notification grant).
6. Once you confirm PingPort works, you may optionally remove the legacy
   `com.mac.ams.plist`, `~/.local/share/ams/`, `~/Applications/AMS.app`, and
   `~/.local/bin/ams` symlink by hand.

## Android Migration (`com.android.ams` → `com.shovon05.pingport`)

Android treats a changed `applicationId` as a **completely separate app**:

- Private app data, `SharedPreferences`, and Android Keystore encryption keys
  **cannot** transfer automatically between `com.android.ams` and
  `com.shovon05.pingport`.
- Do **not** uninstall `com.android.ams` until you have confirmed PingPort works.

Steps:

1. Install **PingPort** (`com.shovon05.pingport`) alongside the old app.
2. Open PingPort Settings and grant:
   - **Notification Access** (`ACTION_NOTIFICATION_LISTENER_SETTINGS`)
   - **Do Not Disturb policy access** (`ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS`)
3. Add the **PingPort** Quick Settings tile (and optionally toggle
   **Show in app drawer**).
4. Re-pair with the Mac:
   - On Mac, run `pingport pair`.
   - On Android, scan the QR code or paste the `pingport1:...` string.
5. Verify DND sync (both directions) and notification mirroring/replies.
6. Only after verification, manually uninstall the old **AMS** (`com.android.ams`)
   app and revoke its old notification/DND grants.

### Note on Pairing / Secret Export

PingPort intentionally never exports its Android Keystore-encrypted secret in
cleartext. Because the Mac is the pairing authority, re-pairing with `pingport pair`
takes under a minute and rotates to a fresh 32-byte secret cleanly.
