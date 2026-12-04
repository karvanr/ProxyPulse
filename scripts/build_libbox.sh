#!/usr/bin/env bash
# Reproducible local build of libbox.aar for ProxyPulse.
# Mirrors the pinned toolchain of .github/workflows/android-ci.yml (build-libbox job).
#
# Requirements:
#   - Go 1.23.x (sing-box 1.11 requires >= 1.23.1)
#   - OpenJDK 17 (checked by the official build_libbox script)
#   - Android SDK with licenses accepted (ANDROID_HOME) and NDK 28.0.13004108
#     (install with: sdkmanager "ndk;28.0.13004108" "platforms;android-34")
#
# Output: app/libs/libbox.aar (git-ignored; picked up by app/build.gradle.kts)
set -euo pipefail

SINGBOX_REF="v1.11.4"
GOMOBILE_VERSION="v0.1.4"
NDK_VERSION="28.0.13004108"

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BUILD_DIR="${ROOT_DIR}/.libbox-build"
SRC_DIR="${BUILD_DIR}/sing-box"

command -v go >/dev/null 2>&1 || { echo "ERROR: Go 1.23.x is required." >&2; exit 1; }
command -v git >/dev/null 2>&1 || { echo "ERROR: git is required." >&2; exit 1; }
command -v java >/dev/null 2>&1 || { echo "ERROR: OpenJDK 17 is required." >&2; exit 1; }

if ! java --version 2>&1 | head -n1 | grep -q "openjdk 17"; then
  echo "ERROR: java must be OpenJDK 17 (official build_libbox requirement)." >&2
  exit 1
fi

if [[ -z "${ANDROID_HOME:-}" ]]; then
  echo "ERROR: ANDROID_HOME must point to an Android SDK with accepted licenses." >&2
  exit 1
fi
if [[ ! -f "${ANDROID_HOME}/ndk/${NDK_VERSION}/source.properties" ]]; then
  echo "ERROR: NDK ${NDK_VERSION} not found. Install it with:" >&2
  echo "  sdkmanager \"ndk;${NDK_VERSION}\" \"platforms;android-34\"" >&2
  exit 1
fi

mkdir -p "${BUILD_DIR}"
if [[ ! -d "${SRC_DIR}/.git" ]]; then
  git clone --depth 1 --branch "${SINGBOX_REF}" \
    https://github.com/SagerNet/sing-box.git "${SRC_DIR}"
else
  git -C "${SRC_DIR}" fetch --depth 1 origin "refs/tags/${SINGBOX_REF}:refs/tags/${SINGBOX_REF}" || true
  git -C "${SRC_DIR}" checkout --detach "${SINGBOX_REF}"
fi

# sing-box uses the SagerNet fork of gomobile, NOT golang/mobile.
go install -v "github.com/sagernet/gomobile/cmd/gomobile@${GOMOBILE_VERSION}"
go install -v "github.com/sagernet/gomobile/cmd/gobind@${GOMOBILE_VERSION}"
export PATH="$(go env GOPATH)/bin:${PATH}"

# Official build path (Makefile lib_android). Builds all four Android ABIs:
# arm, arm64, 386, amd64 -> armeabi-v7a, arm64-v8a, x86, x86_64.
(
  cd "${SRC_DIR}"
  go run ./cmd/internal/build_libbox -target android
)

mkdir -p "${ROOT_DIR}/app/libs"
cp "${SRC_DIR}/libbox.aar" "${ROOT_DIR}/app/libs/libbox.aar"
echo "libbox.aar (${SINGBOX_REF}) installed at app/libs/libbox.aar"