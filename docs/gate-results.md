# Phase 1 Feasibility Gate Results

Date created: 2026-12-31
Hardware target: MacBook M4, any Android 8.0+ phone (no root required)
Phones tested so far: OnePlus CPH2719 (Android 16), partial, 2026-12-31

Status values: `PASS` (verified with real output), `FAIL`, `PENDING OWNER TEST`.

## Mac

| Check | Status | Evidence / Notes |
|---|---|---|
| `sw_vers` shows 26 or newer | PASS | `ProductName: macOS`, `ProductVersion: 27.3.1`, `BuildVersion: 26C91` (Swift `6.4.4`, `arm64-apple-macosx27.3.0`) |
| Shortcuts `PingPort On` and `PingPort Off` created (one Set Focus action each) and `shortcuts run` works from Terminal | PENDING OWNER TEST | Not modified automatically to avoid touching local machine |
| Two Focus automations (Do Not Disturb turned on / off) run a shell script appending to a log, set to run without asking | PENDING OWNER TEST | Requires Shortcuts UI setup by owner |
| Log records: Control Center toggle, scheduled Focus, "for 1 hour" expiry, and a `shortcuts run` change | PENDING OWNER TEST | Verify all four triggers appear in the log |

### Owner steps (Mac)

1. In Shortcuts.app, create:
   - `PingPort On` with a single **Set Focus** action: Turn **Do Not Disturb** **On**.
   - `PingPort Off` with a single **Set Focus** action: Turn **Do Not Disturb** **Off**.
2. In Shortcuts.app → Settings → Advanced, allow running scripts if prompted.
3. Create two Personal/Focus Automations:
   - When **Do Not Disturb** is turned **On** → Run Shell Script:
     `printf '%s on\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" >> "$HOME/.local/share/pingport/gate.log"`
   - When **Do Not Disturb** is turned **Off** → Run Shell Script:
     `printf '%s off\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" >> "$HOME/.local/share/pingport/gate.log"`
   - Set both to **Run Immediately** (without asking).
4. Test from Terminal:
   ```sh
   mkdir -p "$HOME/.local/share/pingport"
   shortcuts run "PingPort On"
   shortcuts run "PingPort Off"
   cat "$HOME/.local/share/pingport/gate.log"
   ```
5. Toggle DND from Control Center, a short scheduled Focus, and a timed Focus, and check `gate.log` records every transition.

## Phone (`com.shovon05.pingport.gate`, `targetSdk 34`)

Source code lives in `gate-android/`.

| Check | Status | Evidence / Notes |
|---|---|---|
| `NotificationListenerService` with all notification types disabled via `disabled_filter_types` still receives `onInterruptionFilterChanged` | PASS (OnePlus CPH2719, Android 16) | Callbacks logged for changes made via `adb` and by the app itself |
| App turns DND on, and turns off DND that `adb shell cmd notification set_dnd` turned on | PASS (OnePlus CPH2719, Android 16) | `zen_mode` went 0 → 1 → 0 each time |
| Turn DND on from the phone's own DND tile; app turns it off with `setInterruptionFilter(INTERRUPTION_FILTER_ALL)` | PASS (OnePlus CPH2719, Android 16) | Confirmed by owner using the `GateMainActivity` button |
| Same for scheduled and timed DND | PENDING OWNER TEST | Test button provided in `GateMainActivity` |
| Confirm the phone's DND tile really is Android DND: `adb shell settings get global zen_mode` changes with it | PENDING OWNER TEST | Run before/after tapping the DND tile |
| Fallback only if above fails (rooted phones only): `su -c "cmd notification set_dnd off"` | PENDING OWNER TEST | Not used unless `setInterruptionFilter` fails |
| Listener still reports after removing app from Recents, after reboot, and after 30 min screen off | PENDING OWNER TEST | Check `adb logcat -s PingPortGate` |

### Owner steps (Phone)

1. Build and install `gate-android/` (requires Android SDK 34 + JDK 17 or 21).
2. Enable notification access for **PingPort Gate**.
3. Run:
   ```sh
   adb logcat -c
   adb shell settings get global zen_mode
   # Turn DND on from the phone's DND tile
   adb shell settings get global zen_mode
   adb logcat -d -s PingPortGate
   ```
4. Tap **Turn DND Off (API)** inside `PingPort Gate` and confirm DND turns off. Repeat for scheduled and timed DND.
5. Swipe app from Recents, toggle DND, check logcat. Reboot, toggle DND, check logcat. Leave screen off 30 min, toggle DND, check logcat.
