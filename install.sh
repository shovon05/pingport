#!/usr/bin/env bash
set -euo pipefail

REPO="${PINGPORT_REPO:-shovon05/pingport}"
VERSION="${1:-latest}"
INSTALL_DIR="${HOME}/.local/bin"
APP_BUNDLE="${HOME}/Applications/PingPort.app"
BINARY_NAME="pingport"
LEGACY_LINK="${INSTALL_DIR}/ams"

if [[ "$(uname -s)" != "Darwin" || "$(uname -m)" != "arm64" ]]; then
  echo "Error: prebuilt pingport binaries are for macOS arm64 only." >&2
  exit 1
fi

if [[ "${VERSION}" == "latest" ]]; then
  BASE_URL="https://github.com/${REPO}/releases/latest/download"
else
  BASE_URL="https://github.com/${REPO}/releases/download/${VERSION}"
fi

TMP_DIR="$(mktemp -d)"
cleanup() {
  rm -rf "${TMP_DIR}"
}
trap cleanup EXIT INT TERM

echo "Downloading ${BINARY_NAME} from ${BASE_URL}..."
curl -fsSL "${BASE_URL}/${BINARY_NAME}-darwin-arm64" -o "${TMP_DIR}/${BINARY_NAME}"
curl -fsSL "${BASE_URL}/${BINARY_NAME}-darwin-arm64.sha256" -o "${TMP_DIR}/${BINARY_NAME}.sha256"

EXPECTED_SHA="$(awk '{print $1}' "${TMP_DIR}/${BINARY_NAME}.sha256")"
ACTUAL_SHA="$(shasum -a 256 "${TMP_DIR}/${BINARY_NAME}" | awk '{print $1}')"

if [[ "${EXPECTED_SHA}" != "${ACTUAL_SHA}" ]]; then
  echo "Error: SHA-256 checksum mismatch for ${BINARY_NAME}!" >&2
  exit 1
fi

mkdir -p "${APP_BUNDLE}/Contents/MacOS" "${APP_BUNDLE}/Contents/Resources"
install -m 0755 "${TMP_DIR}/${BINARY_NAME}" "${APP_BUNDLE}/Contents/MacOS/${BINARY_NAME}"

ICON_INSTALLED="false"
if curl -fsSL "${BASE_URL}/PingPort.icns" -o "${TMP_DIR}/PingPort.icns" 2>/dev/null \
  && curl -fsSL "${BASE_URL}/PingPort.icns.sha256" -o "${TMP_DIR}/PingPort.icns.sha256" 2>/dev/null; then
  EXPECTED_ICON_SHA="$(awk '{print $1}' "${TMP_DIR}/PingPort.icns.sha256")"
  ACTUAL_ICON_SHA="$(shasum -a 256 "${TMP_DIR}/PingPort.icns" | awk '{print $1}')"
  if [[ "${EXPECTED_ICON_SHA}" == "${ACTUAL_ICON_SHA}" ]]; then
    install -m 0644 "${TMP_DIR}/PingPort.icns" "${APP_BUNDLE}/Contents/Resources/PingPort.icns"
    ICON_INSTALLED="true"
  fi
fi

SCRIPT_DIR=""
if [[ -n "${BASH_SOURCE[0]:-}" && -f "${BASH_SOURCE[0]}" ]]; then
  SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
fi
if [[ "${ICON_INSTALLED}" == "false" && -n "${SCRIPT_DIR}" && -f "${SCRIPT_DIR}/mac/Resources/PingPort.icns" ]]; then
  install -m 0644 "${SCRIPT_DIR}/mac/Resources/PingPort.icns" "${APP_BUNDLE}/Contents/Resources/PingPort.icns"
fi

cat > "${APP_BUNDLE}/Contents/Info.plist" <<'EOF'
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
    <string>1.4.2</string>
    <key>CFBundleVersion</key>
    <string>9</string>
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

codesign --force --deep --sign - "${APP_BUNDLE}"

mkdir -p "${INSTALL_DIR}"
ln -sf "${APP_BUNDLE}/Contents/MacOS/${BINARY_NAME}" "${INSTALL_DIR}/${BINARY_NAME}"

if [[ ! -e "${LEGACY_LINK}" || -L "${LEGACY_LINK}" ]]; then
  ln -sf "${INSTALL_DIR}/${BINARY_NAME}" "${LEGACY_LINK}"
fi

# Run install from the canonical bundle executable path (not the symlink)
# so macOS UserNotifications sees com.shovon05.pingport properly.
"${APP_BUNDLE}/Contents/MacOS/${BINARY_NAME}" install
open -a "${APP_BUNDLE}" || true
echo "Installed ${APP_BUNDLE} and started PingPort."
