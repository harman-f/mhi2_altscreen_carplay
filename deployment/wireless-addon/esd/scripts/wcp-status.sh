#!/bin/sh
# GEM action: Status. Independent entry point (see wcp-common.sh).
WCP_NAME=status
WCP_LOGMODE=readonly
case $0 in */*) _wd=${0%/*} ;; *) _wd=. ;; esac
. "$_wd/wcp-common.sh" || exit 1
wcp_open_log
echo "MIBR wireless add-on: status (read-only)"
RC=0
if [ -f "$RT" ]; then
  wcp_run "$SHB" "$RT" status || RC=1
else
  echo "runtime script not installed ($RT)"
fi
if [ -f "$INST" ]; then
  MIBR_SD_ROOT=$VOLUME
  export MIBR_SD_ROOT
  wcp_run "$SHB" "$INST" --status || RC=1
fi
wcp_done "$RC"
