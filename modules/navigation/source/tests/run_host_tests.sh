#!/bin/sh
# Host tests for the route guidance sources (wireless sink reader, guidance snapshot path).
#   ./run_host_tests.sh      (needs a host C compiler: cc)
set -eu
HERE="$(cd "$(dirname "$0")" && pwd)"
S="$HERE/.."
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' 0
cc -std=gnu99 -Wall -Wextra -Werror -Wno-unused-function -DENABLE_LOGGING=0 \
  -I"$S/src/common" -I"$S/third_party/luka-rgd" -I"$S/third_party/luka-rgd/framework" \
  "$HERE/rgi_sink_test.c" "$S/src/common/mibr_rgi_sink.c" "$S/src/common/mibr_rgi_guidance.c" \
  "$S/third_party/luka-rgd/routeguidance/rgd_tlv.c" -o "$OUT/rgi_sink_test"
"$OUT/rgi_sink_test"
