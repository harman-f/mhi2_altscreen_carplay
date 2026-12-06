#!/bin/ksh
# mibr-wireless.ksh on | off | status | boot | reconcile | start | start-bg | stop | selftest | collect-logs <dir>
#                   (stage A|A2|off: aliases kept for older callers)
# Control script of the optional wireless CarPlay module (installed with the regular MIBR package).
# Default OFF: without the feature marker nothing runs and nothing is changed (stock behaviour).
# Two states exist. The MENU SWITCH (config/features/wireless.conf, a "MIBR_WIRELESS/1" file of the broker durable
# switch store: the menu writes it) is the choice of the user. The APPLIED state (marker mibr-wireless.enabled, the
# Omonob flags below /mnt/persist, config/hmi-jars.list) is what btstack, the HMI and the runtime read.
# "on" / "off" (SSH, emergency stop) set both; "reconcile" / "boot" make the applied state follow the menu switch.
# boot.ksh runs "boot" before the lsd.sh block reads the marker, and the btstack wrapper reconciles before it
# decides, so a menu change takes effect with the next unit restart whichever of the two starts first.
#   on   marker mibr-wireless.enabled=1, btwcp_enable set, the Omonob-style flags wcp_cp_off / wcp_si_off
#        removed (wcp_touch_off too when touch=1), wcp_cp_stage=2 (the video process switches the display itself). With
#        alt111=1 (default, config/wireless.conf) the cluster stream is part of it: wcp_alt_off removed,
#        marker mibr-wireless-alt111.enabled=1, the receiver feeds 127.0.0.1:9997 and the bridge
#        mibr-wcp-alt-bridge forwards it into the existing type-111 pipeline. With alt111=0 wcp_alt_off is set.
#        config/hmi-jars.list (read by the lsd.sh block at HMI start) is generated from the jars that are
#        present; the touch jar replaces the OEM touch class for the whole screen and is listed only with touch=1
#        (default 0: wcp_touch_off stays set), the steering-wheel zoom jar only with cluster_keys=1.
#   off  everything back: markers 0, flags removed, runtime stopped, jar list removed.
# The menu page "Wireless CarPlay (Beta)" owns five more broker switch files next to wireless.conf (same format):
# wireless-alt111.conf (default on), wireless-touch.conf, wireless-keys.conf, wireless-hotspot.conf (default on,
# off = flag wcp_hs_off set: the hotspot is not switched on automatically) and wireless-internet.conf (read by
# mibr-wireless-pf.ksh). They are read after config/wireless.conf and win over it. The runtime publishes its state
# in $TMP/mibr-wireless.status (state, channel, receiver_pid, backend, capabilities, last_error) for the menu.
# CONTRACT (all the menu and the broker know): this script's verbs on|off|status|disconnect|forget|set KEY on|off|
# collect-logs, plus the status file. "backend=" names the implementation behind it (omonob today); "capabilities="
# lists what that backend can do, the menu hides every row whose capability is missing. Everything specific to the
# Omonob receiver (wcp_* flags, UDP 7104, org.omonob.phone.* in the HMI) stays below this line, in this script
# and in the HMI adapter MibrWirelessBackendOmonob; the menu code never names it.
# Effective after the next unit restart (btstack and the HMI read their inputs at boot).
# Only processes that this script started (own pid files) are ever signalled. All paths are fixed on the
# unit and can be overridden for host tests only through WCP_* variables.
ROOT=${WCP_ADDON_ROOT:-/mnt/app/root/mibr/addons/wireless}
MIBR_ROOT=${MIBR_ROOT:-/mnt/app/root/mibr}
BIN=${WCP_BIN:-$ROOT/bin}
CPM=${WCP_CARPLAYMAPS:-/mnt/app/carplaymaps}
RAMDISK=${WCP_RAMDISK:-/ramdisk}
FEAT=${WCP_FEATURES:-$MIBR_ROOT/config/features}
M_A=${WCP_MARKER:-$FEAT/mibr-wireless.enabled}
M_A2=${WCP_MARKER_A2:-$FEAT/mibr-wireless-alt111.enabled}
SW=${WCP_SWITCH:-$FEAT/wireless.conf}
SW_MAGIC=MIBR_WIRELESS/1
PERSIST=${WCP_PERSIST:-/mnt/persist}
OTA=${WCP_OTA:-/mnt/ota}
SHM=${WCP_SHM:-/dev/shmem}
T=${WCP_TMP:-/tmp}
SHELLX=${WCP_SHELL:-/bin/ksh}
ON=${WCP_ON:-/bin/on}
IFCONFIG=${WCP_IFCONFIG:-ifconfig}
DMDT=${WCP_DMDT:-/mnt/app/eso/bin/apps/dmdt}
BRIDGE=${WCP_BRIDGE:-$BIN/mibr-wcp-alt-bridge}
NOMOUNT=${WCP_NOMOUNT:-0}
SETTLE=${WCP_SETTLE:-1}
KILLWAIT=${WCP_KILLWAIT:-6}
SELF=$BIN/mibr-wireless.ksh
CONF=$ROOT/config/wireless.conf
RECENV=$ROOT/config/receiver.env
JARLIST=$ROOT/config/hmi-jars.list
JARDIR=$CPM/jars

LOCK=$T/mibr-wireless.lock
RCLOCK=$T/mibr-wireless.reconcile.lock
STOPREQ=$T/mibr-wireless.stopreq
STATUSF=${WCP_STATUS_FILE:-$T/mibr-wireless.status}
LOGF=$T/mibr-wireless.log
P_VIDEO=$T/mibr-wireless-video.pid
P_RECV=$T/mibr-wireless-receiver.pid
P_BRIDGE=$T/mibr-wireless-bridge.pid
P_CHAN=$T/mibr-wireless-chansync.pid
P_PFW=$T/mibr-wireless-pfwatch.pid
RECV_NAME=wcp_receiver
VIDEO_NAME=wcp_video
BRIDGE_NAME=mibr-wcp-alt-bridge

# Omonob runtime flags below $PERSIST that only this script sets or removes.
FLAGS_ALWAYS_OFF="wcp_cp_off wcp_si_off wcp_touch_off wcp_hs_off"
FLAGS_NEVER_SET="wcp_cp_off wcp_si_off"
# HMI jars in lsd.sh order: touch, phone, SI, CP; the steering-wheel zoom jar only with cluster_keys=1.
TOUCH_JAR=MIBR-WcpTouch-MU1440.jar
HMI_JARS="MIBR-OmonobPhone-MU1440.jar CarPlayWireless-SI.jar CarPlayWireless-CP.jar"
KEYS_JAR=CarPlayClusterControls-MU1440.jar
# ---- backend identity: the only place that says what the current backend can do ----
BACKEND=omonob
BACKEND_CAPS="auto,memory,disconnect,alt111,touch,cluster_keys,hotspot_auto,hotspot_internet,logs"
CTRL_PORT=${WCP_CTRL_PORT:-7104}
VLD=$ROOT/lib:/mnt/app/root/lib-target:/eso/lib:/mnt/app/usr/lib:/mnt/app/armle/lib:/mnt/app/armle/lib/dll:/mnt/app/armle/usr/lib:/lib:/usr/lib

# defaults, overridable by config/wireless.conf (digits only)
WCP_WIDTH=1264; WCP_HEIGHT=640; WCP_WIDTH_MM=210; WCP_HEIGHT_MM=106
WCP_ALT_W=1010; WCP_ALT_H=376; WCP_FPS=30; WCP_VIDEO_FPS=30
UAP_WAIT=300
ALT111=1; CLUSTER_KEYS=0; TOUCH=0; HOTSPOT_AUTO=1; HOTSPOT_INTERNET=0

say(){ echo "$1"; }
note(){ echo "$1" >> "$LOGF" 2>/dev/null; }
rdval(){ _v=; [ -r "$1" ] && read _v < "$1"; echo "$_v"; }
marker_on(){ [ "$(rdval "$1")" = 1 ]; }
numeric(){ case "$1" in ""|*[!0-9]*) return 1 ;; esac; [ ${#1} -le 5 ]; }

load_conf(){
    [ -r "$CONF" ] || return 0
    while IFS= read -r line; do
        case "$line" in ""|"#"*) continue ;; esac
        k=${line%%=*}; v=${line#*=}
        numeric "$v" || { note "conf: ignored $k (not numeric)"; continue; }
        case "$k" in
            WCP_WIDTH) WCP_WIDTH=$v ;;
            WCP_HEIGHT) WCP_HEIGHT=$v ;;
            WCP_WIDTH_MM) WCP_WIDTH_MM=$v ;;
            WCP_HEIGHT_MM) WCP_HEIGHT_MM=$v ;;
            WCP_ALT_W) WCP_ALT_W=$v ;;
            WCP_ALT_H) WCP_ALT_H=$v ;;
            WCP_FPS) WCP_FPS=$v ;;
            WCP_VIDEO_FPS) WCP_VIDEO_FPS=$v ;;
            UAP_WAIT) UAP_WAIT=$v ;;
            alt111) ALT111=$v ;;
            cluster_keys) CLUSTER_KEYS=$v ;;
            touch) TOUCH=$v ;;
            hotspot_internet) HOTSPOT_INTERNET=$v ;;
            *) note "conf: ignored unknown key $k" ;;
        esac
    done < "$CONF"
}
# swfile_value FILE MAGIC: on|off from a broker-format switch file, empty for anything else (missing, damaged, foreign).
swfile_value(){
    _sv=; _sm=; _si=0
    [ -r "$1" ] || return 0
    while IFS= read -r _sl || [ -n "$_sl" ]; do
        _si=$((_si+1))
        case $_si in
            1) _sm=$_sl ;;
            3) case "$_sl" in value=*) _sv=${_sl#value=} ;; esac ;;
        esac
    done < "$1"
    [ "$_sm" = "$2" ] || return 0
    case "$_sv" in on|off) echo "$_sv" ;; esac
}
# load_switches: the menu switch files win over config/wireless.conf.
load_switches(){
    _x=$(swfile_value "$FEAT/wireless-alt111.conf" MIBR_WIRELESS_ALT111/1)
    case "$_x" in on) ALT111=1 ;; off) ALT111=0 ;; esac
    _x=$(swfile_value "$FEAT/wireless-touch.conf" MIBR_WIRELESS_TOUCH/1)
    case "$_x" in on) TOUCH=1 ;; off) TOUCH=0 ;; esac
    _x=$(swfile_value "$FEAT/wireless-keys.conf" MIBR_WIRELESS_KEYS/1)
    case "$_x" in on) CLUSTER_KEYS=1 ;; off) CLUSTER_KEYS=0 ;; esac
    _x=$(swfile_value "$FEAT/wireless-hotspot.conf" MIBR_WIRELESS_HOTSPOT/1)
    case "$_x" in on) HOTSPOT_AUTO=1 ;; off) HOTSPOT_AUTO=0 ;; esac
    _x=$(swfile_value "$FEAT/wireless-internet.conf" MIBR_WIRELESS_INTERNET/1)
    case "$_x" in on) HOTSPOT_INTERNET=1 ;; off) HOTSPOT_INTERNET=0 ;; esac
}
# every user of the configuration reads both layers
load_conf_all(){ load_conf; load_switches; }

# write_status STATE [ERROR]: the menu reads this file (state=starting|ready|connected|error|stopped, channel,
# receiver_pid, last_error); tmp + rename, so a reader never sees half a file. The chansync loop refreshes it
# every few seconds while the runtime lives (ready <-> connected, channel, receiver gone).
write_status(){
    _ws=$1; _we=$2; _wc=; _wp=
    [ -r "$SHM/wcp_chan_stable" ] && read _wc < "$SHM/wcp_chan_stable"
    case "$_wc" in *[!0-9]*) _wc= ;; esac
    if alive "$P_RECV" "$RECV_NAME"; then _wp=$(pid_of "$P_RECV"); fi
    # no new error given: keep the last one (a fresh start clears it)
    if [ -z "$_we" ] && [ "$_ws" != starting ] && [ -r "$STATUSF" ]; then
        while IFS= read -r _wl || [ -n "$_wl" ]; do case "$_wl" in last_error=*) _we=${_wl#last_error=} ;; esac; done < "$STATUSF"
    fi
    { echo "state=$_ws"; echo "channel=$_wc"; echo "receiver_pid=$_wp"; echo "backend=$BACKEND"; echo "capabilities=$BACKEND_CAPS"; echo "last_error=$_we"; } > "$STATUSF.tmp.$$" 2>/dev/null         && mv -f "$STATUSF.tmp.$$" "$STATUSF" 2>/dev/null || rm -f "$STATUSF.tmp.$$" 2>/dev/null
    return 0
}

# ---- mount handling: remount only when a write test fails, restore only what we changed ----
CHANGED=
wtest(){ ( : > "$1/.mibr-wtest.$$" ) 2>/dev/null && { rm -f "$1/.mibr-wtest.$$"; return 0; }; return 1; }
wr_begin(){
    wtest "$2" && return 0
    [ "$NOMOUNT" = 1 ] && return 1
    mount -uw "$1" 2>/dev/null || return 1
    wtest "$2" || { mount -ur "$1" 2>/dev/null; return 1; }
    CHANGED="$CHANGED $1"
    return 0
}
wr_end(){
    for _m in $CHANGED; do sync; mount -ur "$_m" 2>/dev/null || note "WARN could not restore $_m read-only"; done
    CHANGED=
}
put_flag(){ [ -e "$PERSIST/$1" ] || { echo 1 > "$PERSIST/$1" 2>/dev/null; }; [ -e "$PERSIST/$1" ]; }
del_flag(){ rm -f "$PERSIST/$1" 2>/dev/null; [ ! -e "$PERSIST/$1" ]; }
put_marker(){ echo "$2" > "$1.tmp" 2>/dev/null && mv -f "$1.tmp" "$1" 2>/dev/null; }

# sw_read: SW_VAL (on|off) and SW_REV of the menu switch file; anything unexpected reads as off, revision 0.
sw_read(){
    SW_VAL=off; SW_REV=0; _i=0; _m=; _r=; _v=
    [ -r "$SW" ] || return 0
    while IFS= read -r _l || [ -n "$_l" ]; do
        _i=$((_i+1))
        case $_i in
            1) _m=$_l ;;
            2) case "$_l" in revision=*) _r=${_l#revision=} ;; esac ;;
            3) case "$_l" in value=*) _v=${_l#value=} ;; esac ;;
        esac
    done < "$SW"
    [ "$_m" = "$SW_MAGIC" ] || return 0
    case "$_r" in ""|*[!0-9]*) return 0 ;; esac
    [ ${#_r} -le 15 ] || return 0
    SW_REV=$_r
    [ "$_v" = on ] && SW_VAL=on
    return 0
}
# sw_write on|off: same file format and revision rule as the broker (value + revision+1, tmp + rename). The menu
# re-reads the file when it opens; a stale menu write is answered by the broker with STALE_REVISION.
sw_write(){
    sw_read
    [ "$SW_VAL" = "$1" ] && { [ -r "$SW" ] || [ "$SW_FORCE" != 1 ]; } && return 0
    _n=$((SW_REV+1))
    { echo "$SW_MAGIC"; echo "revision=$_n"; echo "value=$1"; } > "$SW.tmp.$$" 2>/dev/null && mv -f "$SW.tmp.$$" "$SW" 2>/dev/null \
        || { rm -f "$SW.tmp.$$" 2>/dev/null; return 1; }
    sw_read
    [ "$SW_VAL" = "$1" ]
}

put_flagval(){ [ "$(rdval "$PERSIST/$1")" = "$2" ] || { echo "$2" > "$PERSIST/$1" 2>/dev/null; }; [ "$(rdval "$PERSIST/$1")" = "$2" ]; }

# stage -> flags (rc 0 when everything is in the wanted state). A and A2 are the two shapes of "on".
flags_for(){
    _rc=0
    case "$1" in
        A|A2)
            put_flag btwcp_enable || _rc=1
            del_flag btwcp_off || _rc=1
            for _f in $FLAGS_NEVER_SET; do del_flag "$_f" || _rc=1; done
            if [ "$TOUCH" = 1 ]; then del_flag wcp_touch_off || _rc=1; else put_flag wcp_touch_off || _rc=1; fi
            put_flagval wcp_cp_stage 2 || _rc=1
            if [ "$HOTSPOT_AUTO" = 1 ]; then del_flag wcp_hs_off || _rc=1; else put_flag wcp_hs_off || _rc=1; fi
            if [ "$1" = A2 ]; then del_flag wcp_alt_off || _rc=1; else put_flag wcp_alt_off || _rc=1; fi ;;
        off)
            del_flag btwcp_enable || _rc=1
            for _f in $FLAGS_ALWAYS_OFF wcp_alt_off wcp_cp_stage; do del_flag "$_f" || _rc=1; done ;;
    esac
    return $_rc
}
flags_ok(){
    case "$1" in
        A|A2)
            [ -e "$PERSIST/btwcp_enable" ] && [ ! -e "$PERSIST/btwcp_off" ] || return 1
            for _f in $FLAGS_NEVER_SET; do [ ! -e "$PERSIST/$_f" ] || return 1; done
            if [ "$TOUCH" = 1 ]; then [ ! -e "$PERSIST/wcp_touch_off" ] || return 1; else [ -e "$PERSIST/wcp_touch_off" ] || return 1; fi
            [ "$(rdval "$PERSIST/wcp_cp_stage")" = 2 ] || return 1
            if [ "$HOTSPOT_AUTO" = 1 ]; then [ ! -e "$PERSIST/wcp_hs_off" ] || return 1; else [ -e "$PERSIST/wcp_hs_off" ] || return 1; fi
            if [ "$1" = A2 ]; then [ ! -e "$PERSIST/wcp_alt_off" ] || return 1; else [ -e "$PERSIST/wcp_alt_off" ] || return 1; fi ;;
    esac
    return 0
}
cur_stage(){
    if ! marker_on "$M_A"; then echo off; return; fi
    if marker_on "$M_A2"; then echo A2; else echo A; fi
}

# jar_names: the jars the current configuration lists, in load order (names only).
jar_names(){
    _all=$HMI_JARS
    [ "$TOUCH" = 1 ] && _all="$TOUCH_JAR $_all"
    [ "$CLUSTER_KEYS" = 1 ] && _all="$_all $KEYS_JAR"
    echo "$_all"
}
# jarlist_ok: the list on disk holds exactly the installed jars the configuration asks for (a changed touch or
# cluster_keys switch regenerates it at the next boot).
jarlist_ok(){
    [ -s "$JARLIST" ] || return 1
    _want=; for _j in $(jar_names); do [ -s "$JARDIR/$_j" ] && _want="$_want $JARDIR/$_j"; done
    _have=
    while IFS= read -r _jl || [ -n "$_jl" ]; do
        case "$_jl" in ""|"#"*) continue ;; esac
        _have="$_have $_jl"
    done < "$JARLIST"
    [ "$_want" = "$_have" ]
}
# gen_jar_list: config/hmi-jars.list = the HMI jars that are present, in load order (one path per line).
JARS_N=0
gen_jar_list(){
    _jl=$JARLIST.tmp
    mkdir -p "$ROOT/config" 2>/dev/null
    { echo "# generated by mibr-wireless.ksh on, do not edit"; } > "$_jl" 2>/dev/null || return 1
    JARS_N=0
    for _j in $(jar_names); do
        if [ -s "$JARDIR/$_j" ]; then echo "$JARDIR/$_j" >> "$_jl"; JARS_N=$((JARS_N+1)); else note "jar $_j not installed: not listed"; fi
    done
    mv -f "$_jl" "$JARLIST" 2>/dev/null || { rm -f "$_jl"; return 1; }
    return 0
}

# ---- process helpers ----
pid_of(){ _p=; [ -s "$1" ] && read _p < "$1"; case "$_p" in ""|*[!0-9]*) echo ;; *) echo "$_p" ;; esac; }
# alive PIDFILE [IMAGE-NAME]: with a name the process table (pidin) must agree when it answers at all.
alive(){
    _p=$(pid_of "$1"); [ -n "$_p" ] || return 1
    kill -0 "$_p" 2>/dev/null || return 1
    [ -n "$2" ] || return 0
    _o=$(pidin -p "$_p" 2>/dev/null)
    [ -z "$_o" ] && return 0
    case "$_o" in *"$2"*) return 0 ;; esac
    return 1
}
stop_pid(){
    _p=$(pid_of "$1")
    if [ -n "$_p" ] && alive "$1" "$2"; then
        kill "$_p" 2>/dev/null
        _n=0
        while [ "$_n" -lt "$KILLWAIT" ] && kill -0 "$_p" 2>/dev/null; do sleep 1; _n=$((_n+1)); done
        if kill -0 "$_p" 2>/dev/null; then kill -9 "$_p" 2>/dev/null; note "KILL -9 $_p ($1)"; fi
    fi
    rm -f "$1" 2>/dev/null
}
getlock(){
    if ( set -C; echo $$ > "$LOCK" ) 2>/dev/null; then return 0; fi
    _p=$(pid_of "$LOCK")
    if [ -n "$_p" ] && kill -0 "$_p" 2>/dev/null; then return 1; fi
    rm -f "$LOCK"
    ( set -C; echo $$ > "$LOCK" ) 2>/dev/null
}
sec(){ sleep "$1"; }

uap0_ready(){
    _o=$("$IFCONFIG" uap0 2>/dev/null)
    case "$_o" in *RUNNING*) ;; *) return 1 ;; esac
    case "$_o" in *"inet 10."*) return 0 ;; esac
    return 1
}

load_receiver_env(){
    [ -r "$RECENV" ] || return 0
    while IFS= read -r line; do
        case "$line" in ""|"#"*) continue ;; esac
        k=${line%%=*}; v=${line#*=}
        case "$k" in WCP_*|V75_*) ;; *) note "receiver.env: ignored $k"; continue ;; esac
        case "$k" in *[!A-Za-z0-9_]*) continue ;; esac
        case "$v" in *[!A-Za-z0-9_./:,=-]*) note "receiver.env: ignored value of $k"; continue ;; esac
        export "$k=$v"
    done < "$RECENV"
}

start_runtime(){
    marker_on "$M_A" || { say "WIRELESS=DISABLED"; return 0; }
    getlock || { say "WIRELESS=BUSY"; return 1; }
    rm -f "$STOPREQ" 2>/dev/null
    STAGE=$(cur_stage)
    if alive "$P_RECV" "$RECV_NAME"; then rm -f "$LOCK"; say "WIRELESS=ALREADY_RUNNING"; return 0; fi
    load_conf_all
    write_status starting
    for _f in wcp_receiver wcp_video_stock libomonob-wireless-maps.so libv75-transport.so wireless-receiver-exec wireless-video-exec; do
        [ -r "$CPM/$_f" ] && [ -s "$CPM/$_f" ] || { rm -f "$LOCK"; say "WIRELESS=MISSING $_f"; note "missing $CPM/$_f"; write_status error "MISSING_$_f"; return 1; }
    done
    for _f in wireless-receiver-exec wireless-video-exec; do
        [ -x "$CPM/$_f" ] || { rm -f "$LOCK"; say "WIRELESS=MISSING $_f (not executable)"; write_status error "NOT_EXECUTABLE_$_f"; return 1; }
    done
    if [ "$STAGE" = A2 ] && [ ! -x "$BRIDGE" ]; then rm -f "$LOCK"; say "WIRELESS=MISSING mibr-wcp-alt-bridge"; write_status error MISSING_BRIDGE; return 1; fi
    if ! flags_ok "$STAGE"; then
        note "flags do not match stage $STAGE: re-applying"
        if wr_begin "$PERSIST" "$PERSIST"; then flags_for "$STAGE"; wr_end; else note "WARN persist not writable"; fi
    fi
    note "START stage=$STAGE"
    rm -f "$SHM/wcp_chan_stable" 2>/dev/null
    "$SHELLX" "$BIN/mibr-wireless-chansync.ksh" watch </dev/null >>"$LOGF" 2>&1 &
    # wait for the hotspot (the phone joins it); stop requests abort the wait
    _n=0
    while ! uap0_ready; do
        if [ -e "$STOPREQ" ]; then note "stop requested during wait"; rm -f "$LOCK"; say "WIRELESS=ABORTED"; write_status stopped; return 1; fi
        if [ "$_n" -ge "$UAP_WAIT" ]; then
            note "uap0 not up after ${UAP_WAIT}s"
            touch "$T/mibr-wireless-chansync.stop" 2>/dev/null
            rm -f "$LOCK"; say "WIRELESS=UAP0_TIMEOUT"; write_status error UAP0_TIMEOUT; return 2
        fi
        sec "${WCP_UAP_NAP:-2}"; _n=$((_n+${WCP_UAP_NAP:-2}))
    done
    note "uap0 up after ${_n}s"
    # stage the executables into tmpfs; the receiver is expected to run from there
    cp -f "$CPM/wcp_receiver" "$SHM/$RECV_NAME" 2>/dev/null && chmod 755 "$SHM/$RECV_NAME" 2>/dev/null
    cp -f "$CPM/wcp_video_stock" "$SHM/$VIDEO_NAME" 2>/dev/null && chmod 755 "$SHM/$VIDEO_NAME" 2>/dev/null
    if [ ! -x "$SHM/$RECV_NAME" ] || [ ! -x "$SHM/$VIDEO_NAME" ]; then
        note "staging into $SHM failed"; rm -f "$LOCK"; say "WIRELESS=STAGE_FAILED"; write_status error STAGE_FAILED; return 1
    fi
    WCP_DATA=${WCP_DATA:-$PERSIST/wcp}
    export WCP_DATA WCP_WIDTH WCP_HEIGHT WCP_WIDTH_MM WCP_HEIGHT_MM WCP_FPS WCP_VIDEO_FPS
    # The vendor launchers verify their inputs, set V75_*/preload variables and exec the real binary; neither
    # calls clearenv, so the variables exported here reach the receiver and video process.
    # video first (the receiver connects to it), then the optional cluster bridge, then the receiver
    ( unset LD_PRELOAD
      export LD_LIBRARY_PATH=$VLD CPMAP_PRIMARY_30FPS=1 WCP_VIDEO_DMDT=1 WCP_VIDEO_RESTORE_CTX=${WCP_VIDEO_RESTORE_CTX:-0}
      exec "$CPM/wireless-video-exec" </dev/null >"$T/mibr-wireless-video.log" 2>&1 ) &
    echo $! > "$P_VIDEO"
    sec "$SETTLE"
    alive "$P_VIDEO" "$VIDEO_NAME" || note "WARN video process not running"
    if [ "$STAGE" = A2 ]; then
        ( unset LD_PRELOAD; exec "$BRIDGE" --in-port 9997 --out-port 19822 --state-prefix "$T/mibr-wcp-alt111" --log "$T/mibr-wcp-alt-bridge.log" </dev/null >>"$T/mibr-wireless-bridge.log" 2>&1 ) &
        echo $! > "$P_BRIDGE"
        sec "$SETTLE"
        alive "$P_BRIDGE" "$BRIDGE_NAME" || note "WARN bridge not running"
    fi
    ( export LD_PRELOAD= LD_LIBRARY_PATH=$VLD WCP_LOG_PATH="$T/mibr-wireless-receiver.log"
      if [ "$STAGE" = A2 ]; then
          export WCP_ALT_FEED_PORT=9997 WCP_ALT_W WCP_ALT_H
      fi
      load_receiver_env
      exec "$CPM/wireless-receiver-exec" </dev/null >"$T/mibr-wireless-receiver.out" 2>&1 ) &
    echo $! > "$P_RECV"
    sec "$SETTLE"
    alive "$P_RECV" "$RECV_NAME" || { note "ERROR receiver not running"; say "WIRELESS=RECEIVER_FAILED"; rm -f "$LOCK"; write_status error RECEIVER_FAILED; return 1; }
    write_status ready
    "$SHELLX" "$BIN/mibr-wireless-pf.ksh" on >>"$LOGF" 2>&1 || note "WARN pf rules not applied (fail closed); pfwatch will retry"
    "$SHELLX" "$BIN/mibr-wireless-pfwatch.ksh" </dev/null >>"$LOGF" 2>&1 &
    rm -f "$LOCK"
    say "WIRELESS=STARTED stage=$STAGE"
    return 0
}

stop_runtime(){
    note "STOP"
    # a start still waiting for the hotspot ends first
    touch "$STOPREQ" 2>/dev/null
    _lp=$(pid_of "$LOCK")
    if [ -n "$_lp" ] && [ "$_lp" != "$$" ] && kill -0 "$_lp" 2>/dev/null; then
        kill "$_lp" 2>/dev/null
        rm -f "$LOCK"
    fi
    touch "$T/mibr-wireless-pfwatch.stop" "$T/mibr-wireless-chansync.stop" 2>/dev/null
    stop_pid "$P_PFW"
    "$SHELLX" "$BIN/mibr-wireless-pf.ksh" off >>"$LOGF" 2>&1 || note "WARN pf off failed"
    _video=0; alive "$P_VIDEO" "$VIDEO_NAME" && _video=1
    stop_pid "$P_RECV" "$RECV_NAME"
    stop_pid "$P_BRIDGE" "$BRIDGE_NAME"
    stop_pid "$P_VIDEO" "$VIDEO_NAME"
    stop_pid "$P_CHAN"
    # per-start scope directories of the receiver launcher (only when no receiver is left)
    if ! alive "$P_RECV" "$RECV_NAME"; then
        for _d in "$RAMDISK"/.v75-native-*; do
            [ -d "$_d" ] && [ ! -h "$_d" ] && rm -rf "$_d" 2>/dev/null
        done
    fi
    if [ "$_video" = 1 ] && [ -x "$DMDT" ]; then
        # the video process switched the display context; give it back
        IPL_CONFIG_DIR=/etc/eso/production LD_LIBRARY_PATH=/mnt/app/eso/lib:/eso/lib:/mnt/app/armle/lib:/armle/lib \
            "$DMDT" sc 0 "${WCP_VIDEO_RESTORE_CTX:-0}" >>"$LOGF" 2>&1 || note "WARN display restore failed"
    fi
    rm -f "$SHM/$RECV_NAME" "$SHM/$VIDEO_NAME" "$SHM/wcp_chan_stable" "$SHM/alt_force_idr" \
        "$SHM/wcp_alt_active" "$SHM/wcp_touch_fg" "$STOPREQ" "$LOCK" 2>/dev/null
    write_status stopped
    say "WIRELESS=STOPPED"
}

# do_set A|A2|off: write markers, flags and the jar list; "on" is A2 (alt111=1) or A (alt111=0).
do_set(){
    case "$1" in A|A2|off) ;; *) say "STAGE=USAGE"; return 2 ;; esac
    if [ ! -d "$FEAT" ]; then
        if wr_begin /mnt/app "$MIBR_ROOT"; then mkdir -p "$FEAT" 2>/dev/null; fi
        wr_end
        [ -d "$FEAT" ] || { say "STAGE=NO_FEATURE_DIR"; return 1; }
    fi
    if [ "$1" = off ]; then stop_runtime >/dev/null; fi
    was=$(cur_stage)
    wr_begin /mnt/app "$FEAT" || { say "STAGE=FEATURE_DIR_NOT_WRITABLE"; return 1; }
    wr_begin "$PERSIST" "$PERSIST" || { wr_end; say "STAGE=PERSIST_NOT_WRITABLE"; return 1; }
    rc=0
    case "$1" in
        A) put_marker "$M_A" 1 && put_marker "$M_A2" 0 || rc=1 ;;
        A2) put_marker "$M_A" 1 && put_marker "$M_A2" 1 || rc=1 ;;
        off) put_marker "$M_A2" 0 && put_marker "$M_A" 0 || rc=1 ;;
    esac
    case "$1" in A|A2) sw_write on || rc=1 ;; off) sw_write off || rc=1 ;; esac
    flags_for "$1" || rc=1
    if [ "$1" = off ]; then rm -f "$JARLIST" 2>/dev/null; else gen_jar_list || rc=1; fi
    wr_end
    sw_read
    _want=on; [ "$1" = off ] && _want=off
    [ "$rc" -eq 0 ] && [ "$(cur_stage)" = "$1" ] && flags_ok "$1" && [ "$SW_VAL" = "$_want" ] || { say "STAGE=FAILED"; return 1; }
    note "STAGE $was -> $1"
    say "STAGE=$1"
    return 0
}

do_on(){
    load_conf_all
    _st=A2; [ "$ALT111" = 1 ] || _st=A
    do_set "$_st" || return $?
    say "WIRELESS=ON touch=$TOUCH alt111=$ALT111 cluster_keys=$CLUSTER_KEYS jars=$JARS_N"
    if [ "$JARS_N" -eq 0 ]; then say "NOTE=no HMI jars installed: touch/phone/SI/CP integration not loaded"; fi
    if alive "$P_RECV" "$RECV_NAME"; then say "NOTE=runtime running: stop and start-bg to apply"; fi
    say "NOTE=effective after the next unit restart (btstack and the HMI read their inputs at boot)"
    return 0
}

do_off(){
    do_set off || return $?
    say "WIRELESS=OFF"
    return 0
}

# stage A|A2|off: aliases of older callers
do_stage(){
    case "$1" in
        A|A2) load_conf_all; do_set "$1" || return $?
              say "NOTE=effective after the next unit restart (btstack and the HMI read their inputs at boot)"
              return 0 ;;
        off) do_off; return $? ;;
        *) say "STAGE=USAGE"; return 2 ;;
    esac
}

# rc_lock: one reconcile at a time (boot.ksh and the btstack wrapper may both run it).
rc_lock(){
    if ( set -C; echo $$ > "$RCLOCK" ) 2>/dev/null; then return 0; fi
    _p=$(pid_of "$RCLOCK")
    if [ -n "$_p" ] && kill -0 "$_p" 2>/dev/null; then return 1; fi
    rm -f "$RCLOCK"
    ( set -C; echo $$ > "$RCLOCK" ) 2>/dev/null
}

# do_reconcile: the applied state (marker, flags, jar list) follows the menu switch. Silent; rc 0 = in step.
do_reconcile(){
    rc_lock || { note "reconcile: busy"; return 0; }
    sw_read
    load_conf_all
    _rc=0
    if [ "$SW_VAL" = on ]; then
        _st=A2; [ "$ALT111" = 1 ] || _st=A
        if [ "$(cur_stage)" = "$_st" ] && flags_ok "$_st" && jarlist_ok; then :
        else note "reconcile: switch on -> $_st"; do_set "$_st" >/dev/null || _rc=1; fi
    else
        if [ "$(cur_stage)" = off ] && [ ! -e "$PERSIST/btwcp_enable" ] && [ ! -e "$JARLIST" ]; then :
        else note "reconcile: switch off -> off"; do_set off >/dev/null || _rc=1; fi
    fi
    rm -f "$RCLOCK"
    return $_rc
}

# boot (called by boot.ksh): reconcile, then start the runtime in the background when the switch is on.
do_boot(){
    do_reconcile || note "boot: reconcile failed (stock behaviour stays)"
    if marker_on "$M_A"; then "$SHELLX" "$SELF" start-bg </dev/null >/dev/null 2>&1; fi
    return 0
}

do_status(){
    load_conf_all
    sw_read
    echo "switch=$SW_VAL revision=$SW_REV"
    if marker_on "$M_A"; then echo "wireless=on stage=$(cur_stage)"; else echo "wireless=off stage=off"; fi
    echo "config touch=$TOUCH alt111=$ALT111 cluster_keys=$CLUSTER_KEYS hotspot_auto=$HOTSPOT_AUTO hotspot_internet=$HOTSPOT_INTERNET"
    if [ -r "$STATUSF" ]; then
        while IFS= read -r _sl || [ -n "$_sl" ]; do echo "status.$_sl"; done < "$STATUSF"
    else
        echo "status.state=none"
    fi
    if [ -r "$JARLIST" ]; then
        while IFS= read -r _jl || [ -n "$_jl" ]; do
            case "$_jl" in ""|"#"*) continue ;; esac
            if [ -r "$_jl" ]; then echo "hmi-jar=${_jl##*/} present"; else echo "hmi-jar=${_jl##*/} MISSING"; fi
        done < "$JARLIST"
    else
        echo "hmi-jars=none (list absent)"
    fi
    echo "marker=$(rdval "$M_A") alt111=$(rdval "$M_A2")"
    for _x in "receiver:$P_RECV:$RECV_NAME" "video:$P_VIDEO:$VIDEO_NAME" "bridge:$P_BRIDGE:$BRIDGE_NAME" "chansync:$P_CHAN:" "pfwatch:$P_PFW:"; do
        _l=${_x%%:*}; _r=${_x#*:}; _pf=${_r%%:*}; _nm=${_r#*:}
        if alive "$_pf" "$_nm"; then echo "$_l=running pid=$(pid_of "$_pf")"; else echo "$_l=stopped"; fi
    done
    if uap0_ready; then echo "uap0=up"; else echo "uap0=down"; fi
    "$SHELLX" "$BIN/mibr-wireless-pf.ksh" status
    for _f in btwcp_enable btwcp_off wcp_cp_off wcp_si_off wcp_touch_off wcp_alt_off wcp_hs_off; do
        if [ -e "$PERSIST/$_f" ]; then echo "flag.$_f=1"; else echo "flag.$_f=0"; fi
    done
    [ -r "$SHM/wcp_chan_stable" ] && echo "chan_stable=$(rdval "$SHM/wcp_chan_stable")"
    if [ -r "$OTA/libbtwcp.so" ]; then echo "libbtwcp=present"; else echo "libbtwcp=missing"; fi
    echo "alt_geometry=${WCP_ALT_W}x${WCP_ALT_H} main_geometry=${WCP_WIDTH}x${WCP_HEIGHT}"
}

# set KEY on|off: the five options of the menu page, written in the broker switch format (same files the menu's broker
# verbs write); effective after the next restart.
do_setopt(){
    case "$1" in
        alt111) _f=wireless-alt111.conf; _mg=MIBR_WIRELESS_ALT111/1 ;;
        touch) _f=wireless-touch.conf; _mg=MIBR_WIRELESS_TOUCH/1 ;;
        cluster_keys) _f=wireless-keys.conf; _mg=MIBR_WIRELESS_KEYS/1 ;;
        hotspot_auto) _f=wireless-hotspot.conf; _mg=MIBR_WIRELESS_HOTSPOT/1 ;;
        hotspot_internet) _f=wireless-internet.conf; _mg=MIBR_WIRELESS_INTERNET/1 ;;
        *) say "SET=USAGE"; return 2 ;;
    esac
    case "$2" in on|off) ;; *) say "SET=USAGE"; return 2 ;; esac
    SW=$FEAT/$_f; SW_MAGIC=$_mg; SW_FORCE=1
    wr_begin /mnt/app "$FEAT" || { say "SET=FEATURE_DIR_NOT_WRITABLE"; return 1; }
    sw_write "$2"; _r=$?
    wr_end
    [ "$_r" -eq 0 ] && { say "SET=OK $1=$2"; return 0; }
    say "SET=FAILED"; return 1
}
# disconnect: end the running session. Backend omonob: "bye" to the receiver control port (the HMI adapter additionally
# blocks the automatic re-entry; this verb is the SSH/script path and needs a shell with /dev/udp).
do_disconnect(){
    alive "$P_RECV" "$RECV_NAME" || { say "DISCONNECT=NOT_RUNNING"; return 1; }
    if ( echo "WCbye" > "/dev/udp/127.0.0.1/$CTRL_PORT" ) 2>/dev/null; then say "DISCONNECT=SENT"; return 0; fi
    say "DISCONNECT=UNSUPPORTED_SHELL"; return 3
}
# forget: remembered phones are a backend feature; omonob has no documented store this script may clear.
do_forget(){ say "FORGET=UNSUPPORTED backend=$BACKEND"; return 3; }

do_selftest(){
    fail=0
    ok(){ echo "ok $1"; }
    bad(){ echo "FAIL $1"; fail=$((fail+1)); }
    for _c in pidin ifconfig grep wc cp mv rm chmod sleep kill; do
        if command -v "$_c" >/dev/null 2>&1; then ok "cmd $_c"; else bad "cmd $_c (not found)"; fi
    done
    if [ -x "$ON" ]; then ok "cmd on"; else echo "warn on missing: start-bg falls back to a plain background job"; fi
    for _f in wcp_receiver wcp_video_stock libomonob-wireless-maps.so libv75-transport.so wireless-receiver-exec wireless-video-exec; do
        if [ -s "$CPM/$_f" ]; then ok "carplaymaps $_f"; else bad "carplaymaps $_f missing"; fi
    done
    for _f in $TOUCH_JAR $HMI_JARS $KEYS_JAR; do
        if [ -s "$JARDIR/$_f" ]; then ok "hmi jar $_f"; else echo "info hmi jar $_f not installed (optional)"; fi
    done
    if [ -s "$OTA/libbtwcp.so" ]; then ok "libbtwcp.so"; else bad "libbtwcp.so missing"; fi
    if [ -x "$BRIDGE" ]; then ok "bridge"; else echo "warn bridge missing (needed when alt111=1)"; fi
    if [ -r "$ROOT/config/stock-btstack.expect" ]; then ok "stock-btstack.expect"; else bad "stock-btstack.expect missing"; fi
    _h=; for _c in "$ROOT/bin/sha256sum" "$MIBR_ROOT/bin/sha256sum"; do [ -x "$_c" ] && { _h=$_c; break; }; done
    MAN=$ROOT/config/opaque.sha256
    if [ -n "$_h" ] && [ -r "$MAN" ]; then
        while read -r _hx _nm; do
            [ -n "$_nm" ] || continue
            _o=$("$_h" "$CPM/$_nm" 2>/dev/null); _a=${_o%% *}
            if [ "$_a" = "$_hx" ]; then ok "sha256 $_nm"; else bad "sha256 $_nm"; fi
        done < "$MAN"
    else
        echo "warn sha256 manifest check skipped (helper or opaque.sha256 missing)"
    fi
    if "$SHELLX" "$BIN/mibr-wireless-pf.ksh" check >/dev/null 2>&1; then ok "pf rule copy builds and passes the syntax check"; else bad "pf check (see $T/mibr-wireless-pf.log)"; fi
    if uap0_ready; then ok "uap0 up"; else echo "info uap0 not up (hotspot off?)"; fi
    if [ "$fail" -eq 0 ]; then echo "SELFTEST=PASS"; return 0; fi
    echo "SELFTEST=FAIL count=$fail"; return 1
}

# collect-logs DIR [MOUNTPOINT]: copies into DIR/mibr-wireless-logs. With a mount point (the SD volume) that volume is
# the one remounted writable and DIR is created below it; restored read-only afterwards.
do_collect(){
    d=$1; m=${2:-$1}
    [ -n "$d" ] || { say "COLLECT=USAGE"; return 2; }
    wr_begin "$m" "$m" || { say "COLLECT=DESTINATION_NOT_WRITABLE"; return 1; }
    [ -d "$d" ] || mkdir -p "$d" 2>/dev/null
    out=$d/mibr-wireless-logs
    mkdir "$out" 2>/dev/null
    [ -d "$out" ] && wtest "$out" || { wr_end; say "COLLECT=DESTINATION_NOT_WRITABLE"; return 1; }
    for _f in "$T"/mibr-wireless*.log "$T"/mibr-wireless-receiver.out "$SHM"/btwcp*.log "$OTA/present_step.log"; do
        [ -f "$_f" ] && cp -f "$_f" "$out/" 2>/dev/null
    done
    do_status > "$out/status.txt" 2>&1
    PFC=${WCP_PFCTL:-/mnt/app/armle/sbin/pfctl}; [ -x "$PFC" ] || PFC=pfctl
    "$PFC" -s rules > "$out/pf-rules.txt" 2>&1
    "$PFC" -s nat > "$out/pf-nat.txt" 2>&1
    "$IFCONFIG" uap0 > "$out/ifconfig-uap0.txt" 2>&1
    # uaputl.cfg holds the hotspot password and is deliberately NOT collected
    sync
    wr_end
    say "COLLECT=OK dir=$out"
    return 0
}

case "$1" in
    start) start_runtime; exit $? ;;
    start-bg)
        marker_on "$M_A" || { say "WIRELESS=DISABLED"; exit 0; }
        if [ -x "$ON" ]; then
            LD_PRELOAD= "$ON" -d "$SHELLX" "$SELF" start </dev/null >>"$LOGF" 2>&1 && { say "WIRELESS=START_BG"; exit 0; }
        fi
        ( LD_PRELOAD= "$SHELLX" "$SELF" start </dev/null >>"$LOGF" 2>&1 & )
        say "WIRELESS=START_BG"; exit 0 ;;
    stop) stop_runtime; exit 0 ;;
    status) do_status; exit 0 ;;
    on) do_on; exit $? ;;
    reconcile) do_reconcile; exit $? ;;
    boot) do_boot; exit $? ;;
    off) do_off; exit $? ;;
    stage) do_stage "$2"; exit $? ;;
    selftest) do_selftest; exit $? ;;
    set) do_setopt "$2" "$3"; exit $? ;;
    disconnect) do_disconnect; exit $? ;;
    forget) do_forget; exit $? ;;
    collect-logs) do_collect "$2" "$3"; exit $? ;;
    *) echo "usage: mibr-wireless.ksh on|off|status|boot|reconcile|start|start-bg|stop|selftest|disconnect|forget|set <key> on|off|collect-logs <dir> [<mount>]"; exit 2 ;;
esac
