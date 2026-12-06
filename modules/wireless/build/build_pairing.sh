#!/usr/bin/env bash
# Offline build only; no target or radio access.
set -euo pipefail
OUT=${1:?Usage: build_pairing.sh absolute-output-directory [host|qnx]}
MODE=${2:-host}
ROOT=$(cd "$(dirname "$0")/.." && pwd)
case "$OUT" in /*) ;; *) echo 'Output must be absolute' >&2; exit 2;; esac
mkdir -p "$OUT"
FLAGS=(-std=c99 -Wall -Wextra -Werror -pedantic -O2 -fno-common)
case "$MODE" in
  host) CC=${CC:-cc}; AR=${AR:-ar} ;;
  qnx) CC=${CC:-arm-unknown-nto-qnx6.5.0eabi-gcc}; AR=${AR:-arm-unknown-nto-qnx6.5.0eabi-ar}; FLAGS+=(-march=armv7-a -mfloat-abi=softfp -mfpu=vfpv3-d16) ;;
  *) echo 'Unknown build mode' >&2; exit 2 ;;
esac
P="$ROOT/source/pairing"
"$CC" "${FLAGS[@]}" -I "$P" -c "$P/evo/pair_tlv8.c" -o "$OUT/pair_tlv8.o"
"$CC" "${FLAGS[@]}" -I "$P" -c "$P/wcp_pairing_tlv.c" -o "$OUT/wcp_pairing_tlv.o"
"$AR" rcs "$OUT/libmibr-wireless-pairing.a" "$OUT/pair_tlv8.o" "$OUT/wcp_pairing_tlv.o"
"$CC" "${FLAGS[@]}" -I "$P" "$ROOT/tests/test_pairing_tlv.c" "$OUT/libmibr-wireless-pairing.a" -o "$OUT/wireless-pairing-tlv"
if [[ "$MODE" == host ]]; then "$OUT/wireless-pairing-tlv"; fi
echo "wireless pairing $MODE compile PASS; no authentication or target qualification"
