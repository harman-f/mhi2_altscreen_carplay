#!/usr/bin/env bash
# Assemble the SD-card kit of the CarPlay UpMix hook from the module sources and a locally built hook.
#   tools/stage_audio_upmix_kit.sh [OUT_DIR]     default: build/audio-upmix/kit/mibr-audio-upmix  (copy this folder to the SD card root)
# The hook (.so) is not committed; build it first with tools/build_audio_upmix.sh qnx.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="${1:-$ROOT/build/audio-upmix/kit/mibr-audio-upmix}"
SO="$ROOT/build/audio-upmix/qnx/libmhi2_audio_hook.so"
SHA_HELPER="$ROOT/artifacts/mu1440/sha256sum-compat/build-confirmed-current/sha256sum"
[ -f "$SO" ] || { echo "hook not built: $SO (run tools/build_audio_upmix.sh qnx)" >&2; exit 2; }
[ -f "$SHA_HELPER" ] || { echo "missing helper: $SHA_HELPER" >&2; exit 2; }
rm -rf "$OUT"; mkdir -p "$OUT/awk" "$OUT/bin" "$OUT/lib"
cp "$ROOT/modules/audio/runtime/upmix/audio.ksh" "$OUT/audio.ksh"
cp "$ROOT/modules/audio/runtime/upmix/awk/"*.awk "$OUT/awk/"
cp "$SHA_HELPER" "$OUT/bin/sha256sum"
cp "$SO" "$OUT/lib/libmhi2_audio_hook.so"
HASH=$(sha256sum "$SO" | cut -d' ' -f1)
echo "$HASH" > "$OUT/lib/libmhi2_audio_hook.so.sha256"
echo "KIT_STAGED=PASS dir=$OUT hook_sha256=$HASH"
