#!/bin/sh
# GEM action: Collect logs. Independent entry point (see wcp-common.sh).
WCP_NAME=collect-logs
WCP_LOGMODE=mutating
case $0 in */*) _wd=${0%/*} ;; *) _wd=. ;; esac
. "$_wd/wcp-common.sh" || exit 1
wcp_open_log
# Copy the add-on logs to the SD (logs/wireless/collect). The runtime script knows its own files.
OUT=$LOGDIR/collect
mkdir -p "$OUT" || { echo "WCP=FAIL cannot create $OUT"; exit 1; }
RC=0
if [ -f "$RT" ]; then
  wcp_run "$SHB" "$RT" collect-logs "$OUT" || RC=1
else
  echo "runtime script not installed: collecting only generic add-on logs"
fi
for _f in /tmp/mibr-addon-wireless.*.log /tmp/wcp* /tmp/mibr-wcp*; do
  [ -f "$_f" ] && cp "$_f" "$OUT/" 2>/dev/null
done
sync
echo "collected into $OUT"
wcp_done "$RC"
