#!/usr/bin/env bash
# Changes how many phones get the version that is out now: scripts/rollout.sh 50
# 0 stops it. Phones that have it already keep it, because Android never goes back to an older version, so a
# broken release also needs a fixed one with a higher number. Versions before 1.38 don't know about this.
set -euo pipefail
percent=${1:?how many of every 100 phones}
[[ "$percent" =~ ^[0-9]+$ && "$percent" -le 100 ]] || { echo "Give a number from 0 to 100" >&2; exit 1; }
cd "$(dirname "$0")/.."
remote=$(git remote get-url origin)
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
git clone -q --depth 1 -b updates "$remote" "$out"
python3 - "$out/latest.json" "$percent" <<'PY'
import json, sys
path, percent = sys.argv[1], int(sys.argv[2])
release = json.load(open(path))
release["percent"] = percent
open(path, "w").write(json.dumps(release, separators=(",", ":")) + "\n")
print(f"Version 1.{release['versionCode']} now goes to {percent} of every 100 phones")
PY
git -C "$out" -c user.name="$(git config user.name)" -c user.email="$(git config user.email)" commit -qa --amend --no-edit
# Fails if someone published in the meantime.
git -C "$out" push -q --force-with-lease origin updates
