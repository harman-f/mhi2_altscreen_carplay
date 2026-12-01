#!/bin/sh
# Shared bootstrap of the wireless add-on GEM/ESD scripts. Sourced, never run.
# Every ESD entry point sources this file first and must work as the FIRST action after a boot:
# nothing here depends on an earlier menu action (mounts, log directory, environment).
#
# Caller sets before sourcing:
#   WCP_NAME     short action name (log file name)
#   WCP_LOGMODE  readonly  = a failed SD log falls back to /tmp (explicit, not durable evidence)
#                mutating  = the SD log must be proven writable before anything changes
#                failsafe  = like readonly (emergency stop must never be blocked by the SD)
#
# Only shell builtins and tools that exist on the MU1440 (cat cp mv rm mkdir ls grep mount sync sleep touch)
# plus the SD-hosted helper $CARD/esd/bin/tee when present.

PATH=/proc/boot:/bin:/usr/bin:/usr/sbin:/sbin:/mnt/app/armle/bin:/mnt/app/armle/sbin:/mnt/app/armle/usr/bin:/mnt/app/armle/usr/sbin
LD_LIBRARY_PATH=/lib:/eso/lib:/mnt/app/usr/lib:/mnt/app/armle/lib:/mnt/app/armle/lib/dll:/mnt/app/armle/usr/lib
export PATH LD_LIBRARY_PATH
unset LD_PRELOAD
GEM=1
export GEM

case ${WCP_SDIR:-} in
  '') case $0 in */*) _wd=${0%/*} ;; *) _wd=. ;; esac
      WCP_SDIR=$(cd "$_wd" 2>/dev/null && pwd) || { echo "WCP=FAIL cannot resolve the script directory"; exit 1; } ;;
esac
# <card>/esd/scripts -> <card>/esd -> <card>
ESD=${WCP_SDIR%/*}
CARD=${WCP_CARD:-${ESD%/*}}
VOLUME=${WCP_VOLUME:-/fs/sda0}
TEE=$ESD/bin/tee
LOGDIR=$ESD/logs/wireless
LOG=
LOG_DURABLE=0

# add-on locations (unit side) and SD side
RT=${WCP_RT:-/mnt/app/root/mibr/addons/wireless/bin/mibr-wireless.ksh}
PERSIST=${WCP_PERSIST:-/mnt/persist}
INST=$ESD/mibr-pkg/installer/mibr-addon-wireless.ksh
ADDON_DIR=$ESD/wireless-addon
ADDON_MANIFEST=$ESD/wireless-opaque.manifest
if [ -x /bin/ksh ]; then SHB=/bin/ksh; else SHB=sh; fi

wcp_say(){ echo "$*"; }

# wcp_sd_writable: remount the SD read-write and prove it with a real write/read/remove test.
wcp_sd_writable(){
  mount -uw "$VOLUME" >/dev/null 2>&1
  mkdir -p "$LOGDIR" 2>/dev/null || return 1
  _t=$LOGDIR/.write-test.$$
  echo probe > "$_t" 2>/dev/null || return 1
  [ -f "$_t" ] || return 1
  [ "$(cat "$_t" 2>/dev/null)" = probe ] || { rm -f "$_t"; return 1; }
  rm -f "$_t" 2>/dev/null
  return 0
}

# wcp_open_log: choose the log; mutating actions stop here when the SD cannot hold it.
wcp_open_log(){
  if wcp_sd_writable; then
    LOG=$LOGDIR/$WCP_NAME.log
    LOG_DURABLE=1
  elif [ "${WCP_LOGMODE:-readonly}" = mutating ]; then
    echo "WCP=FAIL the SD card is not writable: no log can be kept, nothing was changed"
    exit 1
  else
    LOG=/tmp/wcp-$WCP_NAME.log
    echo "WCP=WARN SD not writable: log only in $LOG (not durable evidence)"
  fi
  echo "=== $WCP_NAME pid $$ ===" >> "$LOG" 2>/dev/null
  echo "log: $LOG"
}

# wcp_run CMD ...: run CMD, show and log its output (tee when present), return CMD's exit code.
wcp_run(){
  _rcf=/tmp/wcp-$WCP_NAME.rc.$$
  rm -f "$_rcf"
  if [ -x "$TEE" ]; then
    { "$@" 2>&1; echo $? > "$_rcf"; } | "$TEE" -a "$LOG"
  else
    { "$@" 2>&1; echo $? > "$_rcf"; } > "$LOG.run" 2>&1
    cat "$LOG.run"
    cat "$LOG.run" >> "$LOG" 2>/dev/null
    rm -f "$LOG.run"
  fi
  _rc=$(cat "$_rcf" 2>/dev/null)
  rm -f "$_rcf"
  case $_rc in ''|*[!0-9]*) _rc=1 ;; esac
  return "$_rc"
}

# wcp_need_rt: the runtime script exists only after the add-on was installed.
wcp_need_rt(){
  if [ ! -f "$RT" ]; then
    echo "WCP=NOT_INSTALLED the add-on runtime is not installed ($RT); run 'Add-on Install' first"
    exit 1
  fi
}

# wcp_need_installer: the extracted MIBR package and the add-on files must be on this SD.
wcp_need_installer(){
  if [ ! -f "$INST" ] || [ ! -d "$ADDON_DIR" ]; then
    echo "WCP=FAIL add-on installer or files missing on the SD ($INST, $ADDON_DIR)"
    exit 1
  fi
}

# wcp_stage_apply NAME: select the stage (runtime: "stage A|A2"). The stage only writes marker and flags;
# a running receiver/bridge is restarted at once (stop + start-bg), otherwise the new stage is picked up at
# the next Bluetooth start (btstack wrapper), i.e. after a reboot.
wcp_stage_apply(){
  wcp_run "$SHB" "$RT" stage "$1" || return 1
  _st=$("$SHB" "$RT" status 2>/dev/null)
  case $_st in
    *receiver=running*)
      echo "runtime is running: restarting it for stage $1"
      wcp_run "$SHB" "$RT" stop || return 1
      wcp_run "$SHB" "$RT" start-bg || return 1 ;;
    *) echo "WCP=NOTE stage $1 is effective after the next restart of the unit (Bluetooth start)" ;;
  esac
  return 0
}

# wcp_installer MODE: the add-on installer from the SD with its own SD defaults.
wcp_installer(){
  MIBR_SD_ROOT=$VOLUME
  export MIBR_SD_ROOT
  wcp_run "$SHB" "$INST" "$1" --addon "$ADDON_DIR" --manifest "$ADDON_MANIFEST"
}

# wcp_done RC: final line and exit code of the menu action.
wcp_done(){
  if [ "$1" -eq 0 ]; then echo "WCP=OK $WCP_NAME"; else echo "WCP=FAIL $WCP_NAME rc=$1 (log: $LOG)"; fi
  [ "$LOG_DURABLE" = 1 ] && sync
  exit "$1"
}
