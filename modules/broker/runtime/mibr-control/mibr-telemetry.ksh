#!/bin/ksh
# mibr-telemetry.ksh start | stop | status | apply     (r17, menu row "Telemetrie (MQTT)" under Erweitert)
# Runs the in-car telemetry service "mibmqtt" from the SD card. Nothing large lives on the unit flash:
#   binary  /fs/sda0/mib-telemetry/bin/mibmqtt        (copied to the SD card separately, not part of this package)
#   config  /fs/sda0/mib-telemetry/telemetry.json
#   logs    /fs/sda0/mib-telemetry/logs/run.log       (rotated to run.log.1 at start when larger than 1 MB)
# The durable switch is config/features/telemetry.conf (broker TELEMETRY_GET/SET, missing or damaged = off).
#   start   no-op unless the switch is on and binary + config exist; remounts the SD card writable (the tailnet
#           state lives there), proves it with a write test, then starts the worker detached with "on -d".
#           Idempotent: a running service is reported, never started twice.
#   The detached worker is a small supervisor: when mibmqtt exits while the switch is still on and no stop was
#   requested (marker /tmp/mibr-telemetry.stop) it restarts it after 10 s, 30 s, 60 s, then every 120 s, logging every
#   restart; after 10 consecutive crashes within 30 min it gives up and status reports MIBR_TELEMETRY=FAILED.
#   The supervisor also proves the SD card writable before every (re)start and every 5 minutes (remount + log when not).
#   stop    sets the stop marker, then SIGTERM, up to 15 s wait, SIGKILL fallback; the SD card goes read-only again only when no other MIBR
#           component (SD logs switch, cockpit supervisor) may still write there.
#   status  one line MIBR_TELEMETRY=RUNNING pid=<n> | STOPPED | DISABLED | NO_SD (+ "mibmqtt status" when running).
#   options a RAM request /tmp/mibr-traffic-options.new (built by the HMI, in-car traffic limits) is copied to the SD card options.conf by the
#           worker, which then restarts mibmqtt at once (no crash counting).
#   apply   what the broker runs after the menu toggled the switch (TELEMETRY_APPLY): start or stop in the
#           background, returns at once.
# First-script-after-boot safe: nothing here depends on another script having run. Never blocks the HMI:
# every failure ends in a result word and a line in /tmp/mibr-telemetry.log, the exit code is 0.
PATH=$PATH:/proc/boot:/bin:/usr/bin:/mnt/app/armle/bin:/mnt/app/armle/usr/bin
MIBR_ROOT=${MIBR_ROOT:-/mnt/app/root/mibr}
SW=${MIBR_TELEMETRY_SWITCH:-$MIBR_ROOT/config/features/telemetry.conf}
SDLOGSW=${MIBR_TELEMETRY_SDLOG_SWITCH:-$MIBR_ROOT/config/features/sd-log.conf}
SDMNT=${MIBR_TELEMETRY_SD:-/fs/sda0}
DIR=$SDMNT/mib-telemetry
BIN_SD=$DIR/bin/mibmqtt
# beta9: the program runs from the unit (flash, next to scripts/ and config/); data, keys, state and logs stay on the SD.
# The marker $DIR/bin/USE_SD, or a missing / not executable flash binary, selects the SD copy (rollback step 1).
BIN_FLASH=${MIBR_TELEMETRY_BIN_FLASH:-${MIBR_ROOT:-/mnt/app/root/mibr}/telemetry/bin/mibmqtt}
if [ -x "$BIN_FLASH" ] && [ ! -e "$DIR/bin/USE_SD" ]; then BIN=$BIN_FLASH; else BIN=$BIN_SD; fi
CFG=$DIR/telemetry.json
LOGDIR=$DIR/logs
RUNLOG=$LOGDIR/run.log
PIDF=${MIBR_TELEMETRY_PID:-/tmp/mibr-telemetry.pid}
LOCK=${MIBR_TELEMETRY_LOCK:-/tmp/mibr-telemetry.lock}
LOG=${MIBR_TELEMETRY_LOG:-/tmp/mibr-telemetry.log}
STATF=${MIBR_TELEMETRY_STATUS:-/tmp/mibr-telemetry.status}
STOPF=${MIBR_TELEMETRY_STOPFILE:-/tmp/mibr-telemetry.stop}
CHILD=${MIBR_TELEMETRY_CHILD:-/tmp/mibr-telemetry.child}
STATEF=${MIBR_TELEMETRY_STATE:-/tmp/mibr-telemetry.state}
B1=${MIBR_TELEMETRY_B1:-10}
B2=${MIBR_TELEMETRY_B2:-30}
B3=${MIBR_TELEMETRY_B3:-60}
B4=${MIBR_TELEMETRY_B4:-120}
MAX_CRASH=${MIBR_TELEMETRY_MAX_CRASH:-10}
CRASH_WINDOW=${MIBR_TELEMETRY_CRASH_WINDOW:-1800}
PARITY_PID=${MIBR_TELEMETRY_PARITY_PID:-/tmp/mibr-parity-drive-supervisor.pid}
ON=${MIBR_TELEMETRY_ON:-on}
SHELLX=${MIBR_TELEMETRY_SHELL:-/bin/ksh}
NOMOUNT=${MIBR_TELEMETRY_NOMOUNT:-0}
STOP_WAIT=${MIBR_TELEMETRY_STOP_WAIT:-15}
START_WAIT=${MIBR_TELEMETRY_START_WAIT:-8}
SETTLE=${MIBR_TELEMETRY_SETTLE:-2}
SD_CHECK=${MIBR_TELEMETRY_SD_CHECK:-300}
LOG_MAX=1048576
# In-car menu: traffic limits. The HMI builds the whole options.conf (crc32 line included) into this RAM file; the worker copies
# it to the SD card (remounted writable first) and restarts mibmqtt, which reads options.conf only at its start.
OPTNEW=${MIBR_TELEMETRY_OPTNEW:-/tmp/mibr-traffic-options.new}
OPTF=${MIBR_TELEMETRY_OPTIONS:-$SDMNT/mibr-config/options.conf}
# Debounce: the request is applied only after it stayed unchanged for this many seconds (several menu changes = one mibmqtt restart).
OPTDEBOUNCE=${MIBR_TELEMETRY_OPTION_DEBOUNCE:-10}
case "$0" in /*) SELF=$0 ;; *) SELF=$PWD/$0 ;; esac
# Options applier (validation and receipt /tmp/mibr-options.ack): without the library the supervisor behaves as before.
OPTLIB=${MIBR_OPTIONS_LIB:-${SELF%/*}/mibr-options.lib.sh}
OPTLIB_OK=0
# Connect module hook: runs after every successful options write, only when the module installed its script.
CONNECT_APPLY=${MIBR_CONNECT_APPLY:-$MIBR_ROOT/modules/connect/bin/connect-apply.ksh}
# beta10.3: the status file of the module lives in RAM and is gone after every boot, and the module's hosts guard may report error=bind
# (connectsrv not listening yet). While the module is installed the worker rewrites the status when it is missing and retries
# "apply nowait" while it says error=bind (bounded: one try per CONNECT_TICK seconds, logged only when the state changes).
CONNECT_TICK=${MIBR_CONNECT_TICK:-30}
CONNECT_STATUS=${MIBR_CONNECT_STATUS:-/tmp/mibr-connect.status}
ct_last=
if [ -r "$OPTLIB" ]; then OPTLIB_DIR=${OPTLIB%/*}; . "$OPTLIB" && OPTLIB_OK=1; fi

note(){ echo "$$ $1" >> "$LOG" 2>/dev/null; }
say(){ echo "$1"; }

# Switch file: "MIBR_TELEMETRY/1", "revision=N", "value=on|off". Anything else means off.
switch_on(){
    [ -r "$SW" ] || return 1
    first=1; v=
    while IFS= read -r l; do
        if [ "$first" = 1 ]; then first=0; [ "$l" = "MIBR_TELEMETRY/1" ] || return 1; fi
        case "$l" in value=*) v=${l#value=} ;; esac
    done < "$SW"
    [ "$v" = on ]
}
sdlog_on(){
    [ -r "$SDLOGSW" ] || return 1
    while IFS= read -r l; do [ "$l" = "value=on" ] && return 0; done < "$SDLOGSW"
    return 1
}
# Change signature of the request file: its whole content joined into one string (shell builtins only; no cksum/awk/date on the target).
optsig(){ osg=; while IFS= read -r ol; do osg="$osg$ol|"; done < "$OPTNEW" 2>/dev/null; }
# Pending options request from the menu: only a MIBR_OPTIONS/1 file is taken; a wrong one is dropped, a failed SD write keeps it.
apply_options(){
    [ -s "$OPTNEW" ] || return 1
    first=; read first < "$OPTNEW"
    [ -n "$MIBR_CR" ] && first=${first%"$MIBR_CR"}
    if [ "$first" != "MIBR_OPTIONS/1" ]; then
        note "OPTIONS_REQUEST_INVALID"; rm -f "$OPTNEW"
        if [ "$OPTLIB_OK" = 1 ]; then OPT_CRC=; OPT_KEYS=; OPT_BAD="header,"; opts_ack REJECTED; fi
        return 1
    fi
    if [ "$OPTLIB_OK" = 1 ] && ! opts_validate "$OPTNEW"; then
        note "OPTIONS_REQUEST_REJECTED bad=${OPT_BAD%,}"; rm -f "$OPTNEW"; opts_ack REJECTED; return 1
    fi
    if ! sd_assure; then [ "$OPTLIB_OK" = 1 ] && opts_ack SD_FAIL; return 1; fi
    mkdir -p "${OPTF%/*}" 2>/dev/null
    if cp "$OPTNEW" "$OPTF.tmp" 2>/dev/null && mv -f "$OPTF.tmp" "$OPTF" 2>/dev/null; then
        rm -f "$OPTNEW"
        note "OPTIONS_WRITTEN"
        [ "$OPTLIB_OK" = 1 ] && opts_ack OK
        if [ -f "$CONNECT_APPLY" ]; then "$SHELLX" "$CONNECT_APPLY" apply >/dev/null 2>&1 || note "CONNECT_APPLY_FAILED"; fi
        return 0
    fi
    rm -f "$OPTF.tmp" 2>/dev/null
    note "OPTIONS_WRITE_FAILED"
    [ "$OPTLIB_OK" = 1 ] && opts_ack SD_FAIL
    return 1
}
connect_tick(){
    [ -f "$CONNECT_APPLY" ] || return 0
    if [ ! -f "$CONNECT_STATUS" ]; then
        "$SHELLX" "$CONNECT_APPLY" status >/dev/null 2>&1 || note "CONNECT_STATUS_FAILED"
        [ "$ct_last" = status ] || note "CONNECT_STATUS_REWRITTEN"
        ct_last=status
    fi
    cte=; cth=
    if [ -r "$CONNECT_STATUS" ]; then
        while IFS= read -r ctl; do case "$ctl" in error=*) cte=${ctl#error=} ;; hosts=*) cth=${ctl#hosts=} ;; esac; done < "$CONNECT_STATUS"
    fi
    # boot race: retry while the listener is missing (error=bind) AND while the redirect is wanted but its line is not set (hosts=pending,
    # for example the listener came up between two apply runs); "apply nowait" sets the line only if the listener is up. One try per CONNECT_TICK.
    if [ "$cte" = bind ] || [ "$cth" = pending ]; then
        [ "$ct_last" = bind ] || note "CONNECT_BIND_RETRY (error=${cte:-none} hosts=${cth:-?})"
        ct_last=bind
        "$SHELLX" "$CONNECT_APPLY" apply nowait >/dev/null 2>&1 || note "CONNECT_APPLY_FAILED"
    elif [ "$ct_last" = bind ]; then
        note "CONNECT_BIND_OK (error=${cte:-none} hosts=${cth:-?})"; ct_last=
    fi
    return 0
}
files_ok(){ [ -d "$SDMNT" ] && [ -f "$BIN" ] && [ -f "$CFG" ]; }
alive(){
    p=; [ -s "$PIDF" ] && read p < "$PIDF"
    case "$p" in ''|*[!0-9]*) return 1 ;; esac
    kill -0 "$p" 2>/dev/null
}
pid_of(){ p=; [ -s "$PIDF" ] && read p < "$PIDF"; echo "$p"; }
running_line(){ say "MIBR_TELEMETRY=RUNNING pid=$(pid_of)"; }

# /tmp is RAM without mkdir/rmdir: the lock is a pid file created with noclobber (as mibr-engine.ksh).
getlock(){
    try=0
    while :; do
        if ( set -C; echo $$ > "$LOCK" ) 2>/dev/null; then return 0; fi
        lp=; read lp < "$LOCK" 2>/dev/null
        if [ -n "$lp" ] && ! kill -0 "$lp" 2>/dev/null; then rm -f "$LOCK"; continue; fi
        try=$((try+1))
        [ "$try" -lt 25 ] || return 1
        sleep 1
    done
}
unlock(){ rm -f "$LOCK" 2>/dev/null; }

# The SD card must be writable for the tailnet state: remount it and prove it with a real write test.
sd_rw(){
    [ "$NOMOUNT" = 1 ] || mount -uw "$SDMNT" 2>/dev/null || { note "SD_REMOUNT_FAILED"; return 1; }
    mkdir -p "$LOGDIR" 2>/dev/null || { note "SD_MKDIR_FAILED"; return 1; }
    t=$LOGDIR/.write-test-telemetry.$$
    ( : > "$t" ) 2>/dev/null || { note "SD_WRITE_TEST_FAILED"; return 1; }
    [ -f "$t" ] || { note "SD_WRITE_TEST_FAILED"; return 1; }
    rm -f "$t" 2>/dev/null
    return 0
}
# Supervisor: other SD users (the cockpit supervisor) call "mount -ur" when they end. Before every (re)start and every
# SD_CHECK seconds while running prove the card is writable; only when the write test fails remount it and log it.
sd_assure(){
    wt=$LOGDIR/.write-test-telemetry.w$$
    if ( : > "$wt" ) 2>/dev/null && [ -f "$wt" ]; then rm -f "$wt" 2>/dev/null; return 0; fi
    [ "$NOMOUNT" = 1 ] || mount -uw "$SDMNT" 2>/dev/null
    mkdir -p "$LOGDIR" 2>/dev/null
    if ( : > "$wt" ) 2>/dev/null && [ -f "$wt" ]; then rm -f "$wt" 2>/dev/null; note "SD_REMOUNTED (was not writable)"; return 0; fi
    note "SD_REASSERT_FAILED"
    return 1
}
# Back to read-only only when nobody else may write: the SD log switch is off and the cockpit supervisor is not
# running. Unsure (or a failed remount) leaves it writable; the next SD-using action remounts itself anyway.
sd_ro(){
    [ "$NOMOUNT" = 1 ] && return 0
    sdlog_on && { note "SD_LEFT_RW sd_log=on"; return 0; }
    if [ -s "$PARITY_PID" ]; then
        sp=; read sp < "$PARITY_PID"
        [ -n "$sp" ] && kill -0 "$sp" 2>/dev/null && { note "SD_LEFT_RW supervisor=$sp"; return 0; }
    fi
    sync
    mount -ur "$SDMNT" 2>/dev/null || note "SD_RO_RESTORE_FAILED"
}
rotate_log(){
    [ -f "$RUNLOG" ] || return 0
    sz=$(ls -l "$RUNLOG" 2>/dev/null) || return 0
    set -- $sz
    case "$5" in ''|*[!0-9]*) return 0 ;; esac
    [ "$5" -gt "$LOG_MAX" ] && mv -f "$RUNLOG" "$RUNLOG.1" 2>/dev/null
    return 0
}

do_start(){
    switch_on || { say "MIBR_TELEMETRY=DISABLED"; return 0; }
    files_ok || { note "START_NO_FILES sd=$SDMNT"; say "MIBR_TELEMETRY=NO_SD"; return 0; }
    if alive; then running_line; return 0; fi
    getlock || { note "START_BUSY"; say "MIBR_TELEMETRY=BUSY"; return 0; }
    if alive; then unlock; running_line; return 0; fi
    rm -f "$PIDF" "$CHILD" "$STOPF" "$STATEF" 2>/dev/null
    if ! sd_rw; then unlock; say "MIBR_TELEMETRY=NO_SD"; return 0; fi
    rotate_log
    echo "START $SELF bin=$BIN" >> "$RUNLOG" 2>/dev/null
    "$ON" -d -f mmx "$SHELLX" "$SELF" _worker >>"$LOG" 2>&1 || "$ON" -d "$SHELLX" "$SELF" _worker >>"$LOG" 2>&1 || {
        note "START_DETACH_FAILED"; unlock; say "MIBR_TELEMETRY=START_FAILED"; return 0; }
    i=0
    while [ "$i" -lt "$START_WAIT" ]; do
        alive && break
        sleep 1; i=$((i+1))
    done
    if alive; then
        sleep "$SETTLE"
        alive || { note "START_DIED_AT_ONCE (see $RUNLOG)"; rm -f "$PIDF"; unlock; say "MIBR_TELEMETRY=START_FAILED"; return 0; }
        note "STARTED pid=$(pid_of)"
        unlock; running_line; return 0
    fi
    note "START_NOT_ALIVE (see $RUNLOG)"
    rm -f "$PIDF" 2>/dev/null
    unlock
    say "MIBR_TELEMETRY=START_FAILED"
    return 0
}

# The detached worker = supervisor. Records its own pid (what "alive" means), runs mibmqtt as its child (pid in
# $CHILD) with all descriptors but 0-2 closed and restarts it after a crash. Marker or SIGTERM ends it.
wstop=0; cp=
worker_term(){ wstop=1; [ -n "$cp" ] && kill -TERM "$cp" 2>/dev/null; }
backoff_for(){
    case "$1" in 1) bo=$B1 ;; 2) bo=$B2 ;; 3) bo=$B3 ;; *) bo=$B4 ;; esac
}
do_worker(){
    echo $$ > "$PIDF" || exit 1
    unset LD_PRELOAD
    trap worker_term TERM INT HUP
    crashes=0; win=0
    while :; do
        [ "$wstop" = 0 ] && [ ! -e "$STOPF" ] || break
        switch_on || { note "WORKER_SWITCH_OFF"; break; }
        sd_assure
        "$BIN" run -config "$CFG" </dev/null >>"$RUNLOG" 2>&1 3>&- 4>&- 5>&- 6>&- 7>&- 8>&- 9>&- &
        cp=$!
        echo "$cp" > "$CHILD" 2>/dev/null
        nextchk=$((SECONDS + SD_CHECK)); ctnext=$((SECONDS + 10))
        reload=0; optlast=; optsince=$SECONDS
        # poll instead of "wait": a trapped TERM then never leaves the child behind, and the SD card is re-checked
        while kill -0 "$cp" 2>/dev/null; do
            sleep 1
            if [ -s "$OPTNEW" ]; then
                optsig; sg=$osg
                if [ "$sg" != "$optlast" ]; then
                    optlast=$sg; optsince=$SECONDS
                elif [ "$reload" = 0 ] && [ $((SECONDS - optsince)) -ge "$OPTDEBOUNCE" ] && apply_options; then
                    optlast=
                    note "OPTIONS_RELOAD mibmqtt pid=$cp"
                    reload=1
                    kill -TERM "$cp" 2>/dev/null
                fi
            else
                optlast=
            fi
            if [ "$SECONDS" -ge "$nextchk" ]; then sd_assure; nextchk=$((SECONDS + SD_CHECK)); fi
            if [ "$SECONDS" -ge "$ctnext" ]; then connect_tick; ctnext=$((SECONDS + CONNECT_TICK)); fi
        done
        wait "$cp"
        rc=$?
        cp=
        rm -f "$CHILD" 2>/dev/null
        if [ "$wstop" = 1 ] || [ -e "$STOPF" ]; then break; fi
        if ! switch_on; then note "WORKER_SWITCH_OFF"; break; fi
        # requested restart (new options): start again at once, not a crash
        if [ "$reload" = 1 ]; then reload=0; continue; fi
        now=$SECONDS
        if [ "$crashes" -eq 0 ] || [ $((now - win)) -gt "$CRASH_WINDOW" ]; then crashes=0; win=$now; fi
        crashes=$((crashes+1))
        if [ "$crashes" -ge "$MAX_CRASH" ]; then
            note "GAVE_UP after $crashes crashes within ${CRASH_WINDOW}s (last rc=$rc)"
            echo "MIBR_TELEMETRY=FAILED" > "$STATEF" 2>/dev/null
            echo "GAVE_UP crashes=$crashes" >> "$RUNLOG" 2>/dev/null
            break
        fi
        backoff_for "$crashes"
        note "RESTART mibmqtt rc=$rc crash=$crashes in ${bo}s"
        w=0
        while [ "$w" -lt "$bo" ] && [ "$wstop" = 0 ] && [ ! -e "$STOPF" ]; do sleep 1; w=$((w+1)); done
    done
    rm -f "$PIDF" "$CHILD" 2>/dev/null
    exit 0
}

do_stop(){
    : > "$STOPF" 2>/dev/null
    getlock || note "STOP_BUSY_CONTINUING"
    c=; [ -s "$CHILD" ] && read c < "$CHILD"
    if alive; then
        p=$(pid_of)
        kill -TERM "$p" 2>/dev/null
        [ -n "$c" ] && kill -TERM "$c" 2>/dev/null
        i=0
        while [ "$i" -lt "$STOP_WAIT" ] && { kill -0 "$p" 2>/dev/null || { [ -n "$c" ] && kill -0 "$c" 2>/dev/null; }; }; do sleep 1; i=$((i+1)); done
        if kill -0 "$p" 2>/dev/null || { [ -n "$c" ] && kill -0 "$c" 2>/dev/null; }; then
            note "STOP_KILL pid=$p child=$c after ${STOP_WAIT}s"
            kill -KILL "$p" 2>/dev/null
            [ -n "$c" ] && kill -KILL "$c" 2>/dev/null
            sleep 1
        fi
        note "STOPPED pid=$p"
    fi
    rm -f "$PIDF" "$CHILD" 2>/dev/null
    if [ -d "$SDMNT" ]; then sd_ro; fi
    unlock
    say "MIBR_TELEMETRY=STOPPED"
    return 0
}

do_status(){
    if alive; then
        running_line
        if [ -f "$BIN" ] && [ -f "$CFG" ]; then
            rm -f "$STATF" 2>/dev/null
            "$BIN" status -config "$CFG" >"$STATF" 2>&1 </dev/null &
            sp=$!
            i=0
            while [ "$i" -lt 5 ] && kill -0 "$sp" 2>/dev/null; do sleep 1; i=$((i+1)); done
            kill -0 "$sp" 2>/dev/null && kill -KILL "$sp" 2>/dev/null
            n=0
            while IFS= read -r l && [ "$n" -lt 10 ]; do say "$l"; n=$((n+1)); done < "$STATF"
            rm -f "$STATF" 2>/dev/null
        fi
        return 0
    fi
    if ! switch_on; then say "MIBR_TELEMETRY=DISABLED"; return 0; fi
    if ! files_ok; then say "MIBR_TELEMETRY=NO_SD"; return 0; fi
    if [ -s "$STATEF" ]; then read sl < "$STATEF"; [ "$sl" = "MIBR_TELEMETRY=FAILED" ] && { say "$sl"; return 0; }; fi
    say "MIBR_TELEMETRY=STOPPED"
    return 0
}

# Broker TELEMETRY_APPLY: the switch was stored already; act on it without keeping the broker waiting.
do_apply(){
    if switch_on; then
        say "MIBR_TELEMETRY_APPLY=START"
        "$SHELLX" "$SELF" start >>"$LOG" 2>&1 </dev/null &
    else
        say "MIBR_TELEMETRY_APPLY=STOP"
        "$SHELLX" "$SELF" stop >>"$LOG" 2>&1 </dev/null &
    fi
    return 0
}

case "$1" in
    start) do_start ;;
    stop) do_stop ;;
    status) do_status ;;
    apply) do_apply ;;
    _worker) do_worker ;;
    *) say "MIBR_TELEMETRY=USAGE"; exit 2 ;;
esac
exit 0
