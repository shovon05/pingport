#!/usr/bin/env bash
set -euo pipefail

REPO="${MACDROID_SYNC_REPO:-shovon05/macdroid-sync}"
VERSION="${1:-latest}"
INSTALL_DIR="${HOME}/.local/bin"
BINARY_NAME="dndsync"

if [[ "$(uname -s)" != "Darwin" || "$(uname -m)" != "arm64" ]]; then
  echo "Error: prebuilt dndsync binaries are for macOS arm64 only." >&2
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

mkdir -p "${INSTALL_DIR}"
install -m 0755 "${TMP_DIR}/${BINARY_NAME}" "${INSTALL_DIR}/${BINARY_NAME}"

# Ad-hoc signed binary (not notarized; no Apple Developer account used).
echo "Installed ${INSTALL_DIR}/${BINARY_NAME} (checksum verified)."
"${INSTALL_DIR}/${BINARY_NAME}" install
