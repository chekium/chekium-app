#!/usr/bin/env bash
# Copies the open part of this repository into a checkout of github.com/chekium/chekium-app.
# Usage: mobile/tools/export-open.sh <path to the chekium-app checkout>
#
# Only files committed at HEAD are taken, so nothing untracked can leave with them: keys,
# google-services.json, builds. The checkout is emptied first (its .git stays), so a file
# removed here disappears there too. Nothing is committed or pushed: look at `git status`
# in the checkout and do that yourself.
set -euo pipefail

repo="$(cd "$(dirname "$0")/../.." && pwd)"
out="${1:?usage: export-open.sh <path to the chekium-app checkout>}"
[ -d "$out/.git" ] || { echo "$out is not a git checkout"; exit 1; }
out="$(cd "$out" && pwd)"
[ "$out" != "$repo" ] || { echo "the target is this repository"; exit 1; }

# What is open. Paths stay as they are here, so the app's tests run unchanged.
paths=(
  mobile
  app/static/cards.js
  app/static/phone.js
  app/static/push.js
  app/static/scan.js
  app/static/qr-signin.js
  app/static/bridge/chekium-bridge.mjs
)
# Inside those, what is not: store listings with notes for reviewers, and the sources of
# the two top-level files below.
closed=(mobile/store mobile/open)

find "$out" -mindepth 1 -depth ! -path "$out/.git" ! -path "$out/.git/*" -delete
git -C "$repo" archive HEAD "${paths[@]}" | tar -x -C "$out"
for p in "${closed[@]}"; do
  [ -e "$out/$p" ] && find "$out/$p" -depth -delete
done
git -C "$repo" show HEAD:mobile/open/README.md > "$out/README.md"
git -C "$repo" show HEAD:mobile/open/LICENSE > "$out/LICENSE"

# A last look for what must never be published. A match stops the export.
bad="$(cd "$out" && find . -path ./.git -prune -o -type f \( -name 'google-services.json' -o -name '*.p8' -o -name '*.p12' \
  -o -name '*.jks' -o -name '*.keystore' -o -name '*.mobileprovision' -o -name '.env' -o -name '*.env' -o -name 'local.properties' \) -print)"
keys="$(cd "$out" && grep -rIl --exclude-dir=.git -E 'BEGIN [A-Z ]*PRIVATE KEY|AIza[0-9A-Za-z_-]{30,}' . || true)"
if [ -n "$bad$keys" ]; then
  echo "Not exported: these must not be published:"; echo "$bad"; echo "$keys"
  exit 1
fi

echo "Copied from $(git -C "$repo" rev-parse --short HEAD): $(cd "$out" && find . -path ./.git -prune -o -type f -print | wc -l | tr -d ' ') files"
