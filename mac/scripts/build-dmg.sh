#!/usr/bin/env bash
set -euo pipefail

APP_PATH="${1:?Usage: build-dmg.sh <path-to-PingPort.app> [output-dmg-path]}"
OUTPUT_DMG="${2:-PingPort-macOS-arm64.dmg}"

if [[ ! -d "${APP_PATH}" ]]; then
  echo "Error: app bundle not found at ${APP_PATH}" >&2
  exit 1
fi

STAGING_DIR="$(mktemp -d)"
cleanup() {
  rm -rf "${STAGING_DIR}"
}
trap cleanup EXIT INT TERM

cp -R "${APP_PATH}" "${STAGING_DIR}/PingPort.app"
ln -s /Applications "${STAGING_DIR}/Applications"

rm -f "${OUTPUT_DMG}"
hdiutil create \
  -volname "PingPort" \
  -srcfolder "${STAGING_DIR}" \
  -ov \
  -format UDZO \
  "${OUTPUT_DMG}"

echo "Built ${OUTPUT_DMG}"
