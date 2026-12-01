#!/bin/sh
# GEM action: Emergency off. Independent entry point (see wcp-common.sh).
WCP_NAME=off
WCP_LOGMODE=failsafe
case $0 in */*) _wd=${0%/*} ;; *) _wd=. ;; esac
. "$_wd/wcp-common.sh" || exit 1
wcp_open_log
# Emergency stop: everything off, stock behaviour. It must work with a read-only or missing SD, a
# half-installed add-on and a broken runtime script, so it falls back to disarming the persistent flags itself.
RC=0
if [ -f "$RT" ]; then
  wcp_run "$SHB" "$RT" off
  RC=$?
else
  echo "runtime script not installed: only the persistent flags are checked"
  RC=1
fi
if [ "$RC" -ne 0 ]; then
  echo "runtime off failed or unavailable (rc $RC): disarming the persistent flags directly"
  wcp_run "$SHB" "$RT" stop
  mount -uw "$PERSIST" >/dev/null 2>&1
  rm -f "$PERSIST/btwcp_enable" "$PERSIST/wcp_autostart"
  if [ -e "$PERSIST/btwcp_enable" ] || [ -e "$PERSIST/wcp_autostart" ]; then
    echo "WCP=FAIL cannot remove the persistent enable flags in $PERSIST"
    RC=1
  else
    echo "enable flags removed: the next Bluetooth start runs the stock program"
    RC=0
  fi
  mount -ur "$PERSIST" >/dev/null 2>&1
fi
wcp_done "$RC"
