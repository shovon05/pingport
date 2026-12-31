#!/usr/bin/env bash
set -euo pipefail

REPO="${AMS_REPO:-shovon05/ams}"
VERSION="${1:-latest}"
INSTALL_DIR="${HOME}/.local/bin"
APP_BUNDLE="${HOME}/Applications/AMS.app"
BINARY_NAME="ams"

if [[ "$(uname -s)" != "Darwin" || "$(uname -m)" != "arm64" ]]; then
  echo "Error: prebuilt ams binaries are for macOS arm64 only." >&2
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
  echo "Error: SHA-256 checksum mismatch!" >&2
  echo "  expected: ${EXPECTED_SHA}" >&2
  echo "  actual:   ${ACTUAL_SHA}" >&2
  exit 1
fi

# Package into a minimal LSUIElement .app bundle (no Dock icon) so macOS
# UserNotifications popups and inline replies work natively.
mkdir -p "${APP_BUNDLE}/Contents/MacOS"
install -m 0755 "${TMP_DIR}/${BINARY_NAME}" "${APP_BUNDLE}/Contents/MacOS/${BINARY_NAME}"
cat > "${APP_BUNDLE}/Contents/Info.plist" <<'EOF'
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

# Ad-hoc signed bundle (not notarized; no Apple Developer account used).
codesign --force --deep --sign - "${APP_BUNDLE}"

mkdir -p "${INSTALL_DIR}"
ln -sf "${APP_BUNDLE}/Contents/MacOS/${BINARY_NAME}" "${INSTALL_DIR}/${BINARY_NAME}"

echo "Installed ${APP_BUNDLE} and linked ${INSTALL_DIR}/${BINARY_NAME} (checksum verified)."
"${INSTALL_DIR}/${BINARY_NAME}" install
