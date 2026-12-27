#!/usr/bin/env bash
# Offers hold-to-talk.apk (built by release.sh) to installed apps: VERSION_CODE=3 scripts/publish-update.sh
# PERCENT=10 offers it to 10 of every 100 phones first. scripts/rollout.sh changes that later, or stops it.
# The `updates` branch always holds a single commit, so old downloads don't pile up in the repository.
set -euo pipefail
: "${VERSION_CODE:?}"
percent=${PERCENT:-100}
[[ "$percent" =~ ^[0-9]+$ && "$percent" -le 100 ]] || { echo "PERCENT must be 0 to 100" >&2; exit 1; }
cd "$(dirname "$0")/.."
apk="$PWD/hold-to-talk.apk"
remote=$(git remote get-url origin)
raw=https://raw.githubusercontent.com/NMcG46/android-voice-keyboard/updates
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT

cp "$apk" "$out/hold-to-talk-$VERSION_CODE.apk"
cp "$apk" "$out/hold-to-talk.apk"
sha=$(sha256sum "$apk" | cut -d' ' -f1)

# Phones on the version that is out now only need what changed. Without python3 and bsdiff4 they get the whole app.
patch=
if python3 -c 'import bsdiff4' 2>/dev/null || pip install -q bsdiff4 2>/dev/null; then
  from=$(curl -fsSL "$raw/latest.json" | python3 -c 'import json,sys; print(json.load(sys.stdin)["versionCode"])' || true)
  was=$(mktemp)
  if [ -n "$from" ] && [ "$from" -lt "$VERSION_CODE" ] && curl -fsSL "$raw/hold-to-talk-$from.apk" -o "$was" &&
    python3 -c 'import bsdiff4,sys; o,n,p=sys.argv[1:]; bsdiff4.file_diff(o,n,p); assert bsdiff4.patch(open(o,"rb").read(),open(p,"rb").read())==open(n,"rb").read()' \
      "$was" "$apk" "$out/from-$from-to-$VERSION_CODE.patch"; then
    patch=$(printf ',"patchFrom":%d,"patchUrl":"%s/from-%d-to-%d.patch"' "$from" "$raw" "$from" "$VERSION_CODE")
    echo "Update from $from: $(du -h "$out/from-$from-to-$VERSION_CODE.patch" | cut -f1) instead of $(du -h "$apk" | cut -f1)"
  else
    rm -f "$out"/*.patch
  fi
  rm -f "$was"
fi
profile=
if [ -f hold-to-talk.dm ] && [ ! hold-to-talk.dm -ot hold-to-talk.apk ]; then
  cp hold-to-talk.dm "$out/hold-to-talk-$VERSION_CODE.dm"
  profile=$(printf ',"profileUrl":"%s/hold-to-talk-%d.dm"' "$raw" "$VERSION_CODE")
fi
printf '{"versionCode":%d,"apkUrl":"%s/hold-to-talk-%d.apk","sha256":"%s"%s%s,"percent":%d}\n' \
  "$VERSION_CODE" "$raw" "$VERSION_CODE" "$sha" "$patch" "$profile" "$percent" > "$out/latest.json"

git -C "$out" init -q -b updates
git -C "$out" add .
git -C "$out" -c user.name="$(git config user.name)" -c user.email="$(git config user.email)" \
  commit -qm "Version 1.$VERSION_CODE"
git -C "$out" push -qf "$remote" updates
echo "Published version $VERSION_CODE"
