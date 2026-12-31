#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BINARY_PATH="${1:?Usage: build-app-bundle.sh <path-to-pingport-binary> [output-app-path] [icon-icns-path]}"
OUTPUT_APP="${2:-/Applications/PingPort.app}"
ICON_PATH="${3:-${SCRIPT_DIR}/../Resources/PingPort.icns}"

mkdir -p "${OUTPUT_APP}/Contents/MacOS" "${OUTPUT_APP}/Contents/Resources"
install -m 0755 "${BINARY_PATH}" "${OUTPUT_APP}/Contents/MacOS/pingport"

if [[ -f "${ICON_PATH}" ]]; then
  install -m 0644 "${ICON_PATH}" "${OUTPUT_APP}/Contents/Resources/PingPort.icns"
else
  echo "Warning: icon not found at ${ICON_PATH}; continuing without PingPort.icns." >&2
fi

cat > "${OUTPUT_APP}/Contents/Info.plist" <<'EOF'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleDisplayName</key>
    <string>PingPort</string>
    <key>CFBundleExecutable</key>
    <string>pingport</string>
    <key>CFBundleIconFile</key>
    <string>PingPort</string>
    <key>CFBundleIdentifier</key>
    <string>com.shovon05.pingport</string>
    <key>CFBundleName</key>
    <string>PingPort</string>
    <key>CFBundlePackageType</key>
    <string>APPL</string>
    <key>CFBundleShortVersionString</key>
    <string>1.2.1</string>
    <key>CFBundleVersion</key>
    <string>4</string>
    <key>CFBundleURLTypes</key>
    <array>
        <dict>
            <key>CFBundleURLName</key>
            <string>com.shovon05.pingport.dnd</string>
            <key>CFBundleURLSchemes</key>
            <array>
                <string>pingport</string>
            </array>
        </dict>
    </array>
    <key>LSUIElement</key>
    <true/>
    <key>NSUserNotificationAlertStyle</key>
    <string>banner</string>
    <key>NSHumanReadableCopyright</key>
    <string>Copyright 2026 shovon05. Apache-2.0 License.</string>
</dict>
</plist>
EOF

# Ad-hoc sign the bundle so UserNotifications, URL scheme, and Keychain see a consistent identity.
codesign --force --deep --sign - "${OUTPUT_APP}"
echo "Built ${OUTPUT_APP}"
