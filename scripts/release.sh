#!/usr/bin/env bash
# Builds the signed app: VERSION_CODE=2 KEYSTORE_FILE=... KEYSTORE_PASSWORD=... scripts/release.sh
# Then run publish-update.sh to offer it to installed apps.
set -euo pipefail
: "${VERSION_CODE:?}" "${KEYSTORE_FILE:?}" "${KEYSTORE_PASSWORD:?}" "${KLIPY_KEY:?without it the GIF button is missing}"
cd "$(dirname "$0")/.."

grep -qx "1.$VERSION_CODE" app/src/main/assets/release-notes.txt || {
  echo "Add what's new in 1.$VERSION_CODE to app/src/main/assets/release-notes.txt first" >&2
  exit 1
}

SHERPA_VERSION=v1.12.33 # must match the Kotlin files in com/k2fsa/sherpa/onnx
libs=app/src/main/jniLibs/arm64-v8a
if [ ! -f "$libs/libsherpa-onnx-jni.so" ] || [ -f "$libs/libonnxruntime.so" ]; then
  tmp=$(mktemp -d)
  curl -fsSL "https://github.com/k2-fsa/sherpa-onnx/releases/download/$SHERPA_VERSION/sherpa-onnx-$SHERPA_VERSION-android-static-link-onnxruntime.tar.bz2" | tar xj -C "$tmp"
  mkdir -p "$libs"
  # This build carries its engine inside one file and leaves out the parts it never uses.
  cp "$(find "$tmp" -path "*arm64-v8a/libsherpa-onnx-jni.so" | head -1)" "$libs/"
  rm -f "$libs/libonnxruntime.so"
  rm -rf "$tmp"
fi

"${GRADLE:-./gradlew}" --console=plain testDebugUnitTest :app:assembleRelease
cp app/build/outputs/apk/release/app-release.apk hold-to-talk.apk

# Android only updates an app that is signed with the same key. With another one, people would have to
# uninstall first, and lose everything.
key=18f82ade8c5963c855e49c838d1a09ecb12ddd6d08c574cce01c2288c03f6df0
"$(ls -d "${ANDROID_HOME:?}"/build-tools/*/apksigner | sort -V | tail -1)" verify --print-certs hold-to-talk.apk | grep -q "SHA-256 digest: $key" || {
  rm -f hold-to-talk.apk
  echo "This is not signed with the app's own key, so no phone could update to it" >&2
  exit 1
}
cp app/build/outputs/apk/release/baselineProfiles/0/app-release.dm hold-to-talk.dm
echo "Built hold-to-talk.apk (version $VERSION_CODE)"
