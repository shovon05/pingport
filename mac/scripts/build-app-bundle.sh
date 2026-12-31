#!/usr/bin/env bash
set -euo pipefail

BINARY_PATH="${1:?Usage: build-app-bundle.sh <path-to-ams-binary> [output-app-path]}"
OUTPUT_APP="${2:-${HOME}/Applications/AMS.app}"

mkdir -p "${OUTPUT_APP}/Contents/MacOS"
install -m 0755 "${BINARY_PATH}" "${OUTPUT_APP}/Contents/MacOS/ams"

cat > "${OUTPUT_APP}/Contents/Info.plist" <<'EOF'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleExecutable</key>
    <string>ams</string>
    <key>CFBundleIdentifier</key>
    <string>com.mac.ams</string>
    <key>CFBundleName</key>
    <string>AMS</string>
    <key>CFBundlePackageType</key>
    <string>APPL</string>
    <key>CFBundleShortVersionString</key>
    <string>1.0.0</string>
    <key>CFBundleVersion</key>
    <string>1</string>
    <key>LSUIElement</key>
    <true/>
    <key>NSUserNotificationAlertStyle</key>
    <string>banner</string>
</dict>
</plist>
EOF

# Ad-hoc sign the bundle so UserNotifications and Keychain see a consistent identity.
codesign --force --deep --sign - "${OUTPUT_APP}"
echo "Built ${OUTPUT_APP}"
