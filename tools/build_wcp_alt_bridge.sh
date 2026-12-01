#!/usr/bin/env bash
# Build the wireless alt-screen bridge for QNX 6.5 ARMv7 (softfp). Run inside the
# pinned QNX 6.5 toolchain image (tools/ci_qnx65_image.sh), like the other build_*.sh.
set -euo pipefail
CC="${CC:-arm-unknown-nto-qnx6.5.0eabi-gcc}"
SRC="${1:-modules/wireless/bridge/mibr_wcp_alt_bridge.c}"
OUT="${2:-build/mibr-wcp-alt-bridge}"
mkdir -p "$(dirname "$OUT")"
"$CC" -include stddef.h -D_QNX_SOURCE \
  -O2 -g -std=gnu99 -Wall -Wextra -Werror \
  -march=armv7-a -mfloat-abi=softfp -mfpu=vfpv3-d16 \
  "$SRC" -lsocket -lc -o "$OUT"
# Developer artifact: intentionally not stripped.
test -s "$OUT"
