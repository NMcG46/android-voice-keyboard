#!/usr/bin/env bash
# Offers hold-to-talk.apk (built by release.sh) to installed apps: VERSION_CODE=3 scripts/publish-update.sh
# The `updates` branch always holds a single commit, so old downloads don't pile up in the repository.
set -euo pipefail
: "${VERSION_CODE:?}"
cd "$(dirname "$0")/.."
apk="$PWD/hold-to-talk.apk"
remote=$(git remote get-url origin)
raw=https://raw.githubusercontent.com/NMcG46/android-voice-keyboard/updates
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT

cp "$apk" "$out/hold-to-talk-$VERSION_CODE.apk"
cp "$apk" "$out/hold-to-talk.apk"
sha=$(sha256sum "$apk" | cut -d' ' -f1)
printf '{"versionCode":%d,"apkUrl":"%s/hold-to-talk-%d.apk","sha256":"%s"}\n' \
  "$VERSION_CODE" "$raw" "$VERSION_CODE" "$sha" > "$out/latest.json"

git -C "$out" init -q -b updates
git -C "$out" add .
git -C "$out" -c user.name="$(git config user.name)" -c user.email="$(git config user.email)" \
  commit -qm "Version 1.$VERSION_CODE"
git -C "$out" push -qf "$remote" updates
echo "Published version $VERSION_CODE"
