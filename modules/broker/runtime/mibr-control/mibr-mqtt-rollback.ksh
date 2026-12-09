#!/bin/ksh
# mibr-mqtt-rollback.ksh STEP: three-step way back from the flash mibmqtt (every step on its own, from the least to the most invasive).
#   1  use the SD copy: touch $DIR/bin/USE_SD (the flash copy stays untouched)
#   2  previous version: SD mibmqtt.prev25 becomes mibmqtt again, plus USE_SD
#   3  complete: remove the flash telemetry dir and put the earlier telemetry script back (BACKUP=<dir with mibr-telemetry.ksh>)
# After the file work the supervisor is restarted detached (stop, 3 s, start) unless MQR_NORESTART=1: SSH may run over mibmqtt.
# Shell builtins and cp/mv/rm/touch/mount only. Everything the script writes outside the flash is on the SD.
MIBR_ROOT=${MIBR_ROOT:-/mnt/app/root/mibr}
SDMNT=${MIBR_TELEMETRY_SD:-/fs/sda0}
DIR=$SDMNT/mib-telemetry
S=${MQR_SCRIPT:-$MIBR_ROOT/scripts/mibr-telemetry.ksh}
FLASHDIR=${MQR_FLASHDIR:-$MIBR_ROOT/telemetry}
MNT=${MQR_MOUNT:-/mnt/app}
LOGF=$DIR/flashmove.log
say(){ echo "$1"; echo "$1" >> "$LOGF" 2>/dev/null; }
restart(){
    [ "$MQR_NORESTART" = 1 ] && return 0
    ( ksh "$S" stop; sleep 3; ksh "$S" start ) </dev/null >>"$LOGF" 2>&1 &
}
case "$1" in
1)  mkdir -p "$DIR/bin" 2>/dev/null; : > "$DIR/bin/USE_SD" || { say "ROLLBACK1=FAILED"; exit 1; }
    say "ROLLBACK1=OK USE_SD set, the SD copy runs"; restart ;;
2)  [ -f "$DIR/bin/mibmqtt.prev25" ] || { say "ROLLBACK2=NO_PREV25"; exit 1; }
    mv -f "$DIR/bin/mibmqtt.prev25" "$DIR/bin/mibmqtt" || { say "ROLLBACK2=FAILED"; exit 1; }
    : > "$DIR/bin/USE_SD"; say "ROLLBACK2=OK previous version restored on the SD"; restart ;;
3)  [ -n "$BACKUP" ] && [ -f "$BACKUP/mibr-telemetry.ksh" ] || { say "ROLLBACK3=NO_BACKUP (set BACKUP=<dir with mibr-telemetry.ksh>)"; exit 1; }
    : > "$DIR/bin/USE_SD"
    mount -uw "$MNT" || { say "ROLLBACK3=MOUNT_FAILED"; exit 1; }
    cp "$BACKUP/mibr-telemetry.ksh" "$S.new" && mv -f "$S.new" "$S"; _rc=$?
    rm -rf "$FLASHDIR"; sync
    mount -ur "$MNT"
    [ "$_rc" = 0 ] || { say "ROLLBACK3=SCRIPT_RESTORE_FAILED"; exit 1; }
    say "ROLLBACK3=OK flash copy removed, earlier script restored"; restart ;;
*)  echo "usage: $0 1|2|3"; exit 2 ;;
esac
exit 0
