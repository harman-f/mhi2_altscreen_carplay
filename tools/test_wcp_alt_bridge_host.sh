#!/usr/bin/env bash
# Host-only regression for mibr-wcp-alt-bridge (fake receiver + fake remux) and the
# supervisor source selection. Needs a POSIX C compiler (CC, default cc) and python3.
set -euo pipefail
export PYTHONDONTWRITEBYTECODE=1
CC=${CC:-cc}
OUT=${WCP_HOST_OUT:-build/wcp-host}
SRC=modules/wireless/bridge/mibr_wcp_alt_bridge.c
mkdir -p "$OUT"
CFLAGS=(-std=c99 -O1 -g -Wall -Wextra -Werror -pedantic)
# Some container kernels make ASan crash-loop at start-up under full ASLR; pin it if allowed.
RUN=()
if command -v setarch >/dev/null 2>&1 && setarch "$(uname -m)" -R true 2>/dev/null; then
  RUN=(setarch "$(uname -m)" -R)
fi
TMO=()
command -v timeout >/dev/null 2>&1 && TMO=(timeout 20)
SAN=()
if printf 'int main(void){return 0;}\n' | "$CC" -fsanitize=address,undefined -x c - -o "$OUT/san_probe" 2>/dev/null \
   && "${TMO[@]}" "${RUN[@]}" "$OUT/san_probe" 2>/dev/null; then
  SAN=(-fsanitize=address,undefined -fno-sanitize-recover=undefined -fno-omit-frame-pointer)
  echo "WCP_BRIDGE_SANITIZERS=address,undefined"
else
  RUN=()
  echo "WCP_BRIDGE_SANITIZERS=unavailable"
fi
"$CC" "${CFLAGS[@]}" "${SAN[@]}" "$SRC" -o "$OUT/mibr-wcp-alt-bridge"
PY=python3
command -v python3 >/dev/null 2>&1 || PY=python
"${RUN[@]}" "$PY" -B tests/wcp_alt_bridge_integration.py "$OUT/mibr-wcp-alt-bridge"
bash tests/wcp_alt_supervisor_source_host.sh
echo 'WCP_ALT_BRIDGE_HOST=PASS host_only=1'
