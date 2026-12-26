#!/usr/bin/env bash
# Builds the signed app: VERSION_CODE=2 KEYSTORE_FILE=... KEYSTORE_PASSWORD=... scripts/release.sh
# Then run publish-update.sh to offer it to installed apps.
set -euo pipefail
: "${VERSION_CODE:?}" "${KEYSTORE_FILE:?}" "${KEYSTORE_PASSWORD:?}"
cd "$(dirname "$0")/.."

grep -qx "1.$VERSION_CODE" app/src/main/assets/release-notes.txt || {
  echo "Add what's new in 1.$VERSION_CODE to app/src/main/assets/release-notes.txt first" >&2
  exit 1
}

SHERPA_VERSION=v1.12.33 # must match the Kotlin files in com/k2fsa/sherpa/onnx
libs=app/src/main/jniLibs/arm64-v8a
if [ ! -f "$libs/libsherpa-onnx-jni.so" ]; then
  tmp=$(mktemp -d)
  curl -fsSL "https://github.com/k2-fsa/sherpa-onnx/releases/download/$SHERPA_VERSION/sherpa-onnx-$SHERPA_VERSION-android.tar.bz2" | tar xj -C "$tmp"
  mkdir -p "$libs"
  for lib in libonnxruntime.so libsherpa-onnx-jni.so; do
    cp "$(find "$tmp" -path "*arm64-v8a/$lib" | head -1)" "$libs/"
  done
  rm -rf "$tmp"
fi

"${GRADLE:-./gradlew}" --console=plain testDebugUnitTest :app:assembleRelease
cp app/build/outputs/apk/release/app-release.apk hold-to-talk.apk
echo "Built hold-to-talk.apk (version $VERSION_CODE)"
