#!/usr/bin/env bash
# Build / test the MU1440 CarPlay UpMix hook (libmhi2_audio_hook.so).
#   tools/build_audio_upmix.sh host   host unit test (needs gcc, python3, git, network for the pinned upstream fetch)
#   tools/build_audio_upmix.sh qnx    QNX 6.5 ARMv7 cross build inside the pinned toolchain image (needs docker)
# Output: build/audio-upmix/{host,qnx}/ ; the produced .so is NOT committed (see modules/audio/README.md for the SHA-256).
# Environment: HOOK_SO_DEVICE (default MPL5), HOOK_SO_QUALIFIED (default 1).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MOD=modules/audio/source/upmix
B=build/audio-upmix
MODE="${1:-}"
QNX_IMAGE="${QNX_IMAGE:-ghcr.io/harman-f/mhi2-qnx65-armv7@sha256:20d7d2bb16d6718d204afc7714b0e73227651935a9981a8bd2e2087cef48dd0d}"

# Upstream sources used by the hook (LuKa pin); compiled from the patched copy that prepare_upmix.py writes.
AUDIO_SRC=(stereo_upmix soundcheck scene_engine_math scene_clusters scene_engine scene_mask scene_mask_worker spatial_downmix apap_lifecycle apap_crypto)
FRAME_SRC=(iap2_protocol logging state_trace airplay_seams)

prepare() {
  cd "$ROOT"
  bash tools/fetch_audio_upmix_upstream.sh "$B/upstream-src"
  python3 -I "$MOD/prepare_upmix.py" "$B/upstream-src" "$B/gen"
}

case "$MODE" in
host)
  prepare
  O="$B/host"; R="$B/gen/upstream"; mkdir -p "$O"
  SRC=("$MOD/test_upmix_levels.c" "$MOD/nvidia_pcm_sink.c" "$MOD/codec_stub.c" "$MOD/hook_main_audio_only.c")
  for n in "${AUDIO_SRC[@]}"; do SRC+=("$R/hook/audio/$n.c"); done
  SRC+=("$R/hook/framework/iap2_protocol.c" "$R/hook/framework/airplay_seams.c")
  gcc -std=gnu99 -O1 -g -Wall -Wno-unused-function -Wno-unused-variable -Wno-unused-but-set-variable -Wno-unused-parameter \
    -DMHI2_NV_SIX_CHANNEL_QUALIFIED=1 -DMHI2_NV_STOCK_BRIDGE '-DSPA_NV_STOCK_DEVICE="MPL5"' \
    "-DGENERATED_HOOK_C=\"$ROOT/$B/gen/audio_hook_mu1440_nv.c\"" \
    -I"$R/tests/mocks" -I"$R/hook" -I"$R/hook/audio" -I"$R/hook/framework" -I"$MOD" \
    "${SRC[@]}" -lpthread -lm -ldl -o "$O/test_upmix_levels"
  "$O/test_upmix_levels" dio
  "$O/test_upmix_levels" foreign
  echo "UPMIX_HOST_TEST=PASS"
  ;;
qnx)
  cd "$ROOT"; bash tools/fetch_audio_upmix_upstream.sh "$B/upstream-src"
  command -v docker >/dev/null || { echo 'Docker is required for the QNX cross-build.' >&2; exit 2; }
  mkdir -p "$ROOT/$B/qnx"
  DR=$ROOT; DB=$ROOT/$B
  if command -v cygpath >/dev/null 2>&1; then DR=$(cygpath -w "$ROOT"); DB=$(cygpath -w "$ROOT/$B"); fi
  MSYS_NO_PATHCONV=1 docker run --rm --platform=linux/amd64 -v "$DR:/repo:ro" -v "$DB:/b" \
    -e HOOK_SO_DEVICE="${HOOK_SO_DEVICE:-MPL5}" -e HOOK_SO_QUALIFIED="${HOOK_SO_QUALIFIED:-1}" \
    --entrypoint /bin/bash "$QNX_IMAGE" /repo/tools/build_audio_upmix.sh qnx-inner
  ;;
qnx-inner)
  # Runs inside the QNX image: /repo read-only, /b = build output (holds upstream-src, fetched by the wrapper).
  export PATH=/opt/qnx650/host/linux/x86/usr/bin:$PATH
  export QNX_TARGET=/opt/qnx650/target/qnx6 QNX_HOST=/opt/qnx650/host/linux/x86
  Q=${HOOK_SO_QUALIFIED:-1}; DEV=${HOOK_SO_DEVICE:-MPL5}; CC=arm-unknown-nto-qnx6.5.0eabi-gcc
  MOD=/repo/$MOD
  W=/tmp/upmix; rm -rf $W; mkdir -p $W
  [ -d /b/upstream-src/hook ] || { echo "upstream-src missing" >&2; exit 2; }
  python3 -I $MOD/prepare_upmix.py /b/upstream-src $W/gen
  R=$W/gen/upstream; O=$W/out; mkdir -p $O
  FL=(-mfloat-abi=softfp -mfpu=neon -mcpu=cortex-a9 -marm -mno-unaligned-access -O2 -ffp-contract=off -fno-math-errno -std=gnu99 -fPIC -fvisibility=hidden
      -ffunction-sections -fdata-sections -D_QNX_SOURCE -DMHI2_NV_SIX_CHANNEL_QUALIFIED=$Q -DMHI2_NV_STOCK_BRIDGE "-DSPA_NV_STOCK_DEVICE=\"$DEV\""
      -I$R/tests/mocks -I$R/hook -I$R/hook/audio -I$R/hook/framework -I$MOD)
  SRC=($W/gen/audio_hook_mu1440_nv.c $MOD/nvidia_pcm_sink.c $MOD/codec_stub.c $MOD/hook_main_audio_only.c)
  SRC+=($R/hook/audio/apac_codec_loader.c)
  for n in "${AUDIO_SRC[@]}"; do SRC+=($R/hook/audio/$n.c); done
  for n in "${FRAME_SRC[@]}"; do SRC+=($R/hook/framework/$n.c); done
  OBJ=()
  # The 6.5 SDK assembler rejects optional NEON alignment hints ([rN:64]); they are stripped (fixhints.sed).
  for s in "${SRC[@]}"; do
    o=$O/$(basename ${s%.c}).o
    { $CC "${FL[@]}" -S $s -o $o.s 2>$o.log && sed -E -f $MOD/fixhints.sed $o.s > $o.fixed.s && $CC "${FL[@]}" -c $o.fixed.s -o $o 2>>$o.log; } \
      || { echo "COMPILE FAIL $s"; tail -20 $o.log; exit 1; }
    OBJ+=($o)
  done
  $CC "${FL[@]}" -shared -Wl,-soname,libmhi2_audio_hook.so,--gc-sections,--version-script=$MOD/exports.version -o $O/libmhi2_audio_hook.so "${OBJ[@]}" -lm
  arm-unknown-nto-qnx6.5.0eabi-nm -D --defined-only $O/libmhi2_audio_hook.so > $O/defined.txt
  arm-unknown-nto-qnx6.5.0eabi-nm -D --undefined-only $O/libmhi2_audio_hook.so > $O/undefined.txt
  arm-unknown-nto-qnx6.5.0eabi-readelf -d $O/libmhi2_audio_hook.so > $O/dynamic.txt
  arm-unknown-nto-qnx6.5.0eabi-readelf -S $O/libmhi2_audio_hook.so | grep -c INIT_ARRAY > $O/init_array_sections.txt || true
  sha256sum $O/libmhi2_audio_hook.so > $O/libmhi2_audio_hook.so.sha256
  mkdir -p /b/qnx && cp $O/* /b/qnx/ && cp $W/gen/audio_hook_mu1440_nv.c /b/qnx/ 2>/dev/null || true
  cat $O/libmhi2_audio_hook.so.sha256
  ;;
fetch)
  cd "$ROOT"; bash tools/fetch_audio_upmix_upstream.sh "$B/upstream-src"
  ;;
*)
  echo "usage: $0 host|fetch|qnx" >&2; exit 2
  ;;
esac
