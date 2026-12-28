#!/usr/bin/env bash
# Puts a signed APK on the update page (gh-pages branch). Usage: tools/publish.sh build/Unfeed-2.apk
# The branch always holds a single commit, so old versions don't pile up in the repository.
set -euo pipefail
APK=$(realpath "${1:?Give the signed APK}")
HERE=$(cd "$(dirname "$0")" && pwd)
REMOTE=$(git -C "$HERE" remote get-url origin)
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
OLD=$(git ls-remote "$REMOTE" refs/heads/gh-pages | cut -f1)
if [ -n "$OLD" ]; then
    git clone -q --depth 1 -b gh-pages "$REMOTE" "$T/old"
    mkdir "$T/site"; cp "$T/old/manifest.json" "$T/site/"   # make_update.py refuses another key or a lower version
fi
python3 "$HERE/updater/make_update.py" "$APK" "$T/site"
cd "$T/site"
git init -q -b gh-pages
git config user.name "$(git -C "$HERE" config user.name)"; git config user.email "$(git -C "$HERE" config user.email)"
git add -A; git commit -q -m "Update page data"
git push -q --force-with-lease=gh-pages:"$OLD" "$REMOTE" gh-pages
echo "Published. The page changes a few minutes after the push."
