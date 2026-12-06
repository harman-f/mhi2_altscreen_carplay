#!/bin/ksh
# mibr-wireless-chansync.ksh once | watch
# The hotspot (uap0) shares the radio with mlan0 and follows its channel, so the static Channel=
# in /tmp/uaputl.cfg goes stale. The Bluetooth interposer reads that file to tell the phone which
# channel to join. This script rewrites ONLY the Channel= value in that file to the live uap0 channel
# (no uaputl, no driver access, no other file; the password line is never read out or logged).
# watch also publishes $SHM/wcp_chan_stable once the channel has been unchanged for STABLE ticks and
# the uplink is associated or absent, or SETTLE_MAX ticks have passed. It runs until the feature marker
# is not 1 or the stop file appears (no iteration limit). Single instance.
T=${WCP_TMP:-/tmp}
SHM=${WCP_SHM:-/dev/shmem}
MIBR_ROOT=${MIBR_ROOT:-/mnt/app/root/mibr}
MARKER=${WCP_MARKER:-$MIBR_ROOT/config/features/mibr-wireless.enabled}
CFG=${WCP_UAPUTL_CFG:-/tmp/uaputl.cfg}
IFCONFIG=${WCP_IFCONFIG:-ifconfig}
STABLE=$SHM/wcp_chan_stable
STABLE_TICKS=${WCP_CHAN_STABLE_TICKS:-5}
SETTLE_MAX=${WCP_CHAN_SETTLE_MAX_TICKS:-23}
NAP=${WCP_CHANSYNC_NAP:-2}
MAXTICKS=${WCP_CHANSYNC_MAXTICKS:-0}
STATUSF=${WCP_STATUS_FILE:-$T/mibr-wireless.status}
P_RECV=$T/mibr-wireless-receiver.pid
SESSION=${WCP_SESSION_FILE:-$SHM/wcp_cp_session}
PID=$T/mibr-wireless-chansync.pid
STOP=$T/mibr-wireless-chansync.stop
LOG=$T/mibr-wireless-chansync.log
set -f

note(){ echo "$1" >> "$LOG" 2>/dev/null; }

live_chan(){
    out=$("$IFCONFIG" uap0 2>/dev/null)
    prev=
    for w in $out; do
        if [ "$prev" = chan ]; then
            d=${w%%[!0-9]*}
            case "$d" in ""|*[!0-9]*) ;; *) echo "$d"; return 0 ;; esac
        fi
        prev=$w
    done
    return 1
}

uplink(){
    m=$("$IFCONFIG" mlan0 2>/dev/null)
    case "$m" in
        *"status: active"*) echo active ;;
        *RUNNING*) echo idle ;;
        *) echo down ;;
    esac
}

# status_tick CHANNEL: refreshes $STATUSF (written by mibr-wireless.ksh) while the runtime lives: ready <-> connected
# (the receiver's session marker exists), the live channel, and error=RECEIVER_EXITED when the receiver is gone.
# starting/ready/connected only; error and stopped are never touched. tmp + rename, one write per tick (0.5 Hz).
status_tick(){
    [ -f "$STATUSF" ] || return 0
    st=; er=; bk=; cp=
    while IFS= read -r l || [ -n "$l" ]; do
        case "$l" in state=*) st=${l#state=} ;; last_error=*) er=${l#last_error=} ;; backend=*) bk=${l#backend=} ;; capabilities=*) cp=${l#capabilities=} ;; esac
    done < "$STATUSF"
    case "$st" in starting|ready|connected) ;; *) return 0 ;; esac
    rp=; [ -s "$P_RECV" ] && read rp < "$P_RECV"
    case "$rp" in ""|*[!0-9]*) rp= ;; esac
    ns=$st
    if [ "$st" != starting ]; then
        if [ -n "$rp" ] && kill -0 "$rp" 2>/dev/null; then
            if [ -e "$SESSION" ]; then ns=connected; else ns=ready; fi
        else ns=error; er=RECEIVER_EXITED; rp=; fi
    fi
    { echo "state=$ns"; echo "channel=$1"; echo "receiver_pid=$rp"; echo "backend=$bk"; echo "capabilities=$cp"; echo "last_error=$er"; } > "$STATUSF.c.$$" 2>/dev/null         && mv -f "$STATUSF.c.$$" "$STATUSF" 2>/dev/null || rm -f "$STATUSF.c.$$" 2>/dev/null
    return 0
}

# Replace the number of the first Channel= line (comment lines are skipped), keep every other line.
sync_once(){
    [ -f "$CFG" ] || return 1
    rc=$(live_chan) || return 1
    [ -n "$rc" ] || return 1
    NEW=$CFG.mibr.$$
    : > "$NEW" 2>/dev/null || return 1
    n0=0; n1=0; hit=0; cur=
    while IFS= read -r line; do
        n0=$((n0+1))
        case "$line" in
            "#"*) ;;
            *Channel=*)
                if [ "$hit" -eq 0 ]; then
                    pre=${line%%Channel=*}
                    post=${line#*Channel=}
                    cur=${post%%[!0-9]*}
                    rest=${post#"$cur"}
                    if [ -n "$cur" ]; then
                        line="${pre}Channel=${rc}${rest}"
                        hit=1
                    fi
                fi ;;
        esac
        echo "$line" >> "$NEW" || { rm -f "$NEW"; return 1; }
        n1=$((n1+1))
    done < "$CFG"
    if [ "$hit" -ne 1 ] || [ "$n0" -ne "$n1" ]; then rm -f "$NEW"; return 1; fi
    if [ "$cur" = "$rc" ]; then rm -f "$NEW"; echo "already $rc"; return 0; fi
    mv -f "$NEW" "$CFG" 2>/dev/null || { rm -f "$NEW"; return 1; }
    note "channel $cur -> $rc"
    echo "synced $cur -> $rc"
    return 0
}

case "${1:-once}" in
    once) sync_once; exit $? ;;
    watch) ;;
    *) echo "usage: mibr-wireless-chansync.ksh once|watch"; exit 2 ;;
esac

if ( set -C; echo $$ > "$PID" ) 2>/dev/null; then :; else
    p=; read p < "$PID" 2>/dev/null
    if [ -n "$p" ] && kill -0 "$p" 2>/dev/null; then echo CHANSYNC=ALREADY_RUNNING; exit 0; fi
    rm -f "$PID"
    ( set -C; echo $$ > "$PID" ) 2>/dev/null || { echo CHANSYNC=LOCK_FAILED; exit 1; }
fi
trap 'rm -f "$PID"; exit 0' 1 2 15
rm -f "$STOP" "$STABLE" 2>/dev/null
note "START pid=$$"
n=0; seen=0; same=0; last=
while :; do
    [ -e "$STOP" ] && break
    v=; [ -r "$MARKER" ] && read v < "$MARKER"
    [ "$v" = 1 ] || break
    sync_once >/dev/null 2>&1
    c=$(live_chan)
    status_tick "$c"
    if [ -n "$c" ]; then
        seen=$((seen+1))
        if [ "$c" = "$last" ]; then same=$((same+1)); else
            if [ -n "$last" ] && [ -f "$STABLE" ]; then
                rm -f "$STABLE"
                note "channel moved $last -> $c after settle"
            fi
            same=0; last=$c
        fi
        if [ ! -f "$STABLE" ] && [ "$same" -ge "$STABLE_TICKS" ]; then
            u=$(uplink)
            if [ "$u" != idle ] || [ "$seen" -ge "$SETTLE_MAX" ]; then
                echo "$c" > "$STABLE" 2>/dev/null
                note "settled on $c (uplink $u)"
            fi
        fi
    else
        seen=0; same=0; last=
    fi
    n=$((n+1))
    if [ "$MAXTICKS" -gt 0 ] && [ "$n" -ge "$MAXTICKS" ]; then break; fi
    sleep "$NAP"
done
rm -f "$PID"
note STOPPED
exit 0
