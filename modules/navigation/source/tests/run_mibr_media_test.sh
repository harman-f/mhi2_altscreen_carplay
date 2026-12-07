#!/bin/sh
# Host build and run of the helper's call / now-playing / cover tests (Linux host, not the QNX target).
set -eu
HERE="$(cd "$(dirname "$0")/.." && pwd)"
OUT="${TMPDIR:-/tmp}/mibr_media_test.$$"
trap 'rm -rf "$OUT"' 0
mkdir -p "$OUT"
CC="${CC:-cc}"
FLAGS="-std=gnu99 -I$HERE/src/common -I$HERE/third_party"
$CC $FLAGS -w -c "$HERE/src/common/mibr_stb_impl.c" -o "$OUT/stb.o"
$CC $FLAGS -Wall -Wextra -Werror -fsanitize=address,undefined -fno-sanitize-recover=undefined \
  "$HERE/tests/mibr_media_test.c" "$HERE/src/common/mibr_media.c" "$HERE/src/common/mibr_cover.c" \
  "$HERE/src/common/mibr_rgi_wire.c" "$OUT/stb.o" -o "$OUT/test"
"$OUT/test"
