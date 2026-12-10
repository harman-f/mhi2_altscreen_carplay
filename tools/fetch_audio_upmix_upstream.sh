#!/usr/bin/env bash
# Fetch the pinned LuKa hook tree (hook/, tests/mocks/) for the CarPlay UpMix module into $1 (default build/audio-upmix/upstream-src).
# Network access is needed; nothing fetched is committed to this repository. The commit is pinned in UPSTREAM.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
. "$ROOT/modules/audio/source/upmix/UPSTREAM.lock"
G() { git -c safe.directory="*" -c core.autocrlf=false "$@"; }
DEST="${1:-$ROOT/build/audio-upmix/upstream-src}"
if [ -d "$DEST/.git" ] && [ "$(G -C "$DEST" rev-parse HEAD 2>/dev/null)" = "$LUKA_COMMIT" ]; then
  echo "UPSTREAM_FETCH=PRESENT commit=$LUKA_COMMIT dest=$DEST"; exit 0
fi
rm -rf "$DEST"; mkdir -p "$DEST"
G -C "$DEST" init -q
G -C "$DEST" remote add origin "$LUKA_URL"
G -C "$DEST" fetch -q --depth 1 origin "$LUKA_COMMIT"
G -C "$DEST" checkout -q FETCH_HEAD -- $LUKA_PATHS
[ "$(G -C "$DEST" rev-parse FETCH_HEAD)" = "$LUKA_COMMIT" ] || { echo "pinned commit mismatch" >&2; exit 1; }
G -C "$DEST" update-ref HEAD FETCH_HEAD
echo "UPSTREAM_FETCH=PASS commit=$LUKA_COMMIT dest=$DEST"
