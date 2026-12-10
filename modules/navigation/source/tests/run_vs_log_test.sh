#!/bin/sh
# Host test of the VehicleStatus/Power log parser and the guidance snapshot lines.
set -eu
HERE="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' 0
CC="${CC:-cc}"
FLAGS="-std=c99 -D_DEFAULT_SOURCE -Wall -Wextra -Werror -I$HERE/src/common -I$HERE/third_party/luka-rgd -I$HERE/third_party/luka-rgd/framework"
# helper and wire: compile check only (the helper needs the QNX iap2 client library to link)
"$CC" $FLAGS -c "$HERE/src/common/mibr_rgi_wire.c" -o "$OUT/wire.o"
"$CC" $FLAGS -c "$HERE/src/helper/mibr_rgi.c" -o "$OUT/helper.o"
"$CC" $FLAGS "$HERE/tests/mibr_vs_log_test.c" "$HERE/src/common/mibr_vs_log.c" \
  "$HERE/src/common/mibr_rgi_guidance.c" -o "$OUT/vs_log_test"
"$OUT/vs_log_test"
