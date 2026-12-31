#!/usr/bin/env bash
set -euo pipefail

# Complete, non-destructive macOS uninstaller for PingPort (and legacy AMS leftovers).
# Safe to run via:
#   curl -fsSL https://raw.githubusercontent.com/shovon05/pingport/main/uninstall.sh | bash
# Touches only PingPort (com.shovon05.pingport) and legacy AMS (com.mac.ams) artifacts.

USER_UID="$(id -u)"
USER_HOME="${HOME}"

LABELS=(
  "com.shovon05.pingport"
  "com.mac.ams"
)

APP_PATHS=(
  "/Applications/PingPort.app"
  "${USER_HOME}/Applications/PingPort.app"
)

LSREGISTER="/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister"

echo "Uninstalling PingPort completely..."

# 1. Stop and unload LaunchAgents (PingPort + legacy AMS).
for label in "${LABELS[@]}"; do
  plist="${USER_HOME}/Library/LaunchAgents/${label}.plist"
  launchctl bootout "gui/${USER_UID}/${label}" 2>/dev/null || true
  if [[ -f "${plist}" ]]; then
    launchctl unload "${plist}" 2>/dev/null || true
    rm -f "${plist}"
  fi
done

# 2. Stop any running PingPort app/agent processes cleanly (TERM, then KILL if needed).
pkill -TERM -f '/PingPort\.app/Contents/MacOS/pingport' 2>/dev/null || true
pkill -TERM -x 'pingport' 2>/dev/null || true
sleep 0.5
pkill -KILL -f '/PingPort\.app/Contents/MacOS/pingport' 2>/dev/null || true
pkill -KILL -x 'pingport' 2>/dev/null || true

# 3. Unregister app bundles (including the pingport:// URL scheme) from LaunchServices before deleting.
if [[ -x "${LSREGISTER}" ]]; then
  for app in "${APP_PATHS[@]}"; do
    if [[ -d "${app}" ]]; then
      "${LSREGISTER}" -u "${app}" 2>/dev/null || true
    fi
  done
fi

# 4. Reset macOS TCC special permissions granted to PingPort / legacy AMS.
for label in "${LABELS[@]}"; do
  tccutil reset All "${label}" 2>/dev/null || true
done

# 5. Remove app bundles.
for app in "${APP_PATHS[@]}"; do
  if [[ -e "${app}" ]]; then
    rm -rf "${app}"
  fi
done

# 6. Remove CLI binaries / symlinks (only if pointing to pingport or exact bare binary names).
rm -f "${USER_HOME}/.local/bin/pingport"
rm -f "/opt/homebrew/bin/pingport" 2>/dev/null || true
rm -f "/usr/local/bin/pingport" 2>/dev/null || true
if [[ -L "${USER_HOME}/.local/bin/ams" ]]; then
  target="$(readlink "${USER_HOME}/.local/bin/ams" 2>/dev/null || true)"
  if [[ "${target}" == *pingport* || "${target}" == *ams* ]]; then
    rm -f "${USER_HOME}/.local/bin/ams"
  fi
fi

# 7. Delete private state, Unix control socket, and rotating agent logs.
rm -rf "${USER_HOME}/.local/share/pingport"
rm -rf "${USER_HOME}/.local/share/ams"

# 8. Delete Keychain pairing secrets (repeat in case duplicate entries exist).
for service in "${LABELS[@]}"; do
  while security delete-generic-password -s "${service}" -a "pairing-secret" >/dev/null 2>&1; do
    :
  done
done

# 9. Delete macOS Preferences, Caches, Saved State, HTTPStorages, Containers, and Logs.
for label in "${LABELS[@]}"; do
  defaults delete "${label}" >/dev/null 2>&1 || true
  rm -f "${USER_HOME}/Library/Preferences/${label}.plist"
  rm -f "${USER_HOME}/Library/Preferences/${label}.plist.lockfile"
  rm -rf "${USER_HOME}/Library/Caches/${label}"
  rm -rf "${USER_HOME}/Library/Saved Application State/${label}.savedState"
  rm -rf "${USER_HOME}/Library/HTTPStorages/${label}"
  rm -rf "${USER_HOME}/Library/HTTPStorages/${label}.binarycookies"
  rm -rf "${USER_HOME}/Library/WebKit/${label}"
  rm -rf "${USER_HOME}/Library/Application Support/${label}"
  rm -rf "${USER_HOME}/Library/Application Scripts/${label}"
  rm -rf "${USER_HOME}/Library/Containers/${label}"
  rm -rf "${USER_HOME}/Library/Logs/${label}"
done

rm -rf "${USER_HOME}/Library/Application Support/PingPort"
rm -rf "${USER_HOME}/Library/Logs/PingPort"
rm -f "${USER_HOME}/Library/Logs/DiagnosticReports/pingport"* 2>/dev/null || true
rm -f "${USER_HOME}/Library/Logs/DiagnosticReports/PingPort"* 2>/dev/null || true

# 10. Clean up PingPort crash/temp staging files owned by this user if any exist.
rm -rf "${TMPDIR:-/tmp}/PingPort"* "${TMPDIR:-/tmp}/pingport"* 2>/dev/null || true

# 11. Refresh shared prefs cache daemon so deleted plists stay gone.
killall cfprefsd 2>/dev/null || true

echo ""
echo "PingPort has been completely removed from this Mac."
echo "Final optional cleanup (macOS protects these from scripts):"
echo "  1. Shortcuts app: delete \"PingPort On\", \"PingPort Off\", and the two Focus automations."
echo "  2. System Settings -> Notifications: if PingPort still appears, it disappears after logout/reboot."
