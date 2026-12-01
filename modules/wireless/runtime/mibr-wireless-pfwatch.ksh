#!/bin/ksh
# Re-applies the uap0 pass rules after the OEM connection manager reloaded its stock pf file.
# Every WCP_PFWATCH_TICK seconds (default 3): when the live ruleset lacks our rule, run
# mibr-wireless-pf.ksh on. Ends when the feature marker is not 1, the stop file exists or an
# off-switch file exists. Single instance (pid file with noclobber).
T=${WCP_TMP:-/tmp}
MIBR_ROOT=${MIBR_ROOT:-/mnt/app/root/mibr}
ROOT=${WCP_ADDON_ROOT:-/mnt/app/root/mibr/addons/wireless}
BIN=${WCP_BIN:-$ROOT/bin}
MARKER=${WCP_MARKER:-$MIBR_ROOT/config/features/mibr-wireless.enabled}
PERSIST=${WCP_PERSIST:-/mnt/persist}
PFCTL=${WCP_PFCTL:-/mnt/app/armle/sbin/pfctl}
[ -x "$PFCTL" ] || PFCTL=pfctl
SHELLX=${WCP_SHELL:-/bin/ksh}
TICK=${WCP_PFWATCH_TICK:-3}
MAXTICKS=${WCP_PFWATCH_MAXTICKS:-0}
PID=$T/mibr-wireless-pfwatch.pid
STOP=$T/mibr-wireless-pfwatch.stop
OFFF=$T/mibr-wireless-pfwatch.off
LOG=$T/mibr-wireless-pfwatch.log
MARK='from (uap0:network) to (uap0) port = 5000'

note(){ echo "$1" >> "$LOG" 2>/dev/null; }
if ( set -C; echo $$ > "$PID" ) 2>/dev/null; then :; else
    p=; read p < "$PID" 2>/dev/null
    if [ -n "$p" ] && kill -0 "$p" 2>/dev/null; then echo PFWATCH=ALREADY_RUNNING; exit 0; fi
    rm -f "$PID"
    ( set -C; echo $$ > "$PID" ) 2>/dev/null || { echo PFWATCH=LOCK_FAILED; exit 1; }
fi
trap 'rm -f "$PID"; exit 0' 1 2 15
rm -f "$STOP" 2>/dev/null
note "START pid=$$"
n=0; fixes=0
while :; do
    [ -e "$STOP" ] && { note "stop file"; break; }
    v=; [ -r "$MARKER" ] && read v < "$MARKER"
    [ "$v" = 1 ] || { note "feature off"; break; }
    if [ -e "$OFFF" ] || [ -e "$PERSIST/wcp_pfwatch_off" ]; then note "off switch"; break; fi
    rules=$("$PFCTL" -s rules 2>/dev/null)
    if [ -n "$rules" ]; then
        case "$rules" in
            *"$MARK"*) ;;
            *)
                fixes=$((fixes+1))
                r=$("$SHELLX" "$BIN/mibr-wireless-pf.ksh" on 2>&1)
                if [ "$fixes" -le 20 ] || [ $((fixes % 100)) -eq 0 ]; then note "REAPPLY #$fixes $r"; fi
                ;;
        esac
    fi
    n=$((n+1))
    if [ "$MAXTICKS" -gt 0 ] && [ "$n" -ge "$MAXTICKS" ]; then break; fi
    sleep "$TICK"
done
rm -f "$PID"
note STOPPED
exit 0
