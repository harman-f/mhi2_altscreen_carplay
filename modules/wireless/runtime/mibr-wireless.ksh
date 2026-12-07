#!/bin/ksh
# mibr-wireless.ksh on | off | status | boot | reconcile | start | start-bg | stop | disconnect | forget
#                   | set <opt> <value> | collect-logs <dir> [<mount>] | selftest
# Control script of the optional native wireless CarPlay module (installed with the regular MIBR package).
# Default OFF: without the feature marker nothing runs and nothing is changed (stock behaviour).
#
# STATE OF THIS SCRIPT: skeleton. The menu contract (verbs, status file, switch files, policy file, forget, logs) is
# implemented; the runtime itself (patched btstack, wireless daemon, hook preload) is a set of clearly marked TODOs in
# start_runtime. "capabilities=" in the status file lists only what is implemented, the menu hides every other row.
#
# Two states exist. The MENU SWITCH (config/features/wireless.conf, a "MIBR_WIRELESS/1" file of the broker durable
# switch store: the menu writes it) is the choice of the user. The APPLIED state (marker mibr-wireless.enabled and the
# policy file below $PERSIST) is what btstack, the HMI and the runtime read. "on" / "off" (SSH, emergency stop) set both;
# "reconcile" / "boot" make the applied state follow the menu switch. boot.ksh runs "boot" before the lsd.sh block reads
# the marker, and the btstack wrapper may reconcile before it decides, so a menu change takes effect with the next unit
# restart whichever of the two runs first.
#
# CONTRACT (all the menu and the broker know): the verbs above, plus the status file /tmp/mibr-wireless.status with
#   state=starting|ready|connected|error|stopped   phase=bluetooth|iap2|wlan|session|   phone=<name>   channel=<n>
#   receiver_pid=<pid>   backend=native   capabilities=<comma list>   last_error=<token>
# written as tmp + rename. Capabilities: policy, forget, logs are implemented; disconnect, keys, touchpad, cursor_speed,
# hotspot_internet are reserved for the runtime and are reported only once it does them.
#
# OPTIONS (menu pages "Verbindung", "Bedienung", "Netzwerk", "Diagnose") are broker switch files next to wireless.conf
# (same format); "set <opt> <value>" writes them for SSH use:
#   usb on|off (default on)       auto on|off (default on)      keys on|off (default on)
#   padmode cursor|dpad (cursor)  speed veryslow|slow|normal|fast (normal)
#   internet on|off (default off) debug off|normal|intense (off)
# They are rendered into $PERSIST/policy.conf (keys of the CarPlay settings model: last_used, wireless_carplay,
# usb_carplay, auto_connect, console_keys, touchpad_mode, cursor_speed, wifi_internet, debug_level) every time the
# module is switched on or started. last_used is owned by the daemon and survives a re-render.
#
# PERSISTENT STATE: $PERSIST = /mnt/persist/mibr/wireless (small files only; backups and logs never go to internal flash):
# policy.conf (menu policy, rendered here; last_used=bt:<MAC> belongs to the daemon), identity.bin (accessory pairing
# identity) and peers/peer-<hex40> (one file per paired iPhone, several supported, priority last used), both owned by the
# hook. The directory is created here as root, mode 0700 (the hook only tightens it). "forget" deletes peers/peer-* (all or
# one) and clears last_used; identity.bin is deleted only by the explicit "reset-identity". identity.bin and peers/ are
# never copied into logs. Only the files named here are written or removed.
# Only processes that this script started (own pid files) are ever signalled. All paths are fixed on the unit and can be
# overridden for host tests only through WCP_* variables.
ROOT=${WCP_ADDON_ROOT:-/mnt/app/root/mibr/addons/wireless}
MIBR_ROOT=${MIBR_ROOT:-/mnt/app/root/mibr}
BIN=${WCP_BIN:-$ROOT/bin}
FEAT=${WCP_FEATURES:-$MIBR_ROOT/config/features}
M_A=${WCP_MARKER:-$FEAT/mibr-wireless.enabled}
SW=${WCP_SWITCH:-$FEAT/wireless.conf}
SW_MAGIC=MIBR_WIRELESS/1
PERSIST=${WCP_PERSIST:-/mnt/persist/mibr/wireless}
PERSIST_MNT=${WCP_PERSIST_MNT:-/mnt/persist}
POLICY=$PERSIST/policy.conf
IDENT=$PERSIST/identity.bin
PEERDIR=$PERSIST/peers
T=${WCP_TMP:-/tmp}
SHELLX=${WCP_SHELL:-/bin/ksh}
ON=${WCP_ON:-/bin/on}
NOMOUNT=${WCP_NOMOUNT:-0}
KILLWAIT=${WCP_KILLWAIT:-6}
SELF=$BIN/mibr-wireless.ksh
JARLIST=$ROOT/config/hmi-jars.list
BTSTACK_PATCHED=${WCP_BTSTACK_PATCHED:-$BIN/btstack-wireless}

LOCK=$T/mibr-wireless.lock
RCLOCK=$T/mibr-wireless.reconcile.lock
STATUSF=${WCP_STATUS_FILE:-$T/mibr-wireless.status}
LOGF=$T/mibr-wireless.log
P_DAEMON=$T/mibr-wireless-daemon.pid
DAEMON_NAME=mibr-wireless-daemon

# ---- backend identity: the only place that says what this implementation can do ----
BACKEND=native
BACKEND_CAPS="policy,forget,logs"

say(){ echo "$1"; }
note(){ echo "$1" >> "$LOGF" 2>/dev/null; }
rdval(){ _v=; [ -r "$1" ] && read _v < "$1"; echo "$_v"; }
marker_on(){ [ "$(rdval "$1")" = 1 ]; }

# ---- option table: name, switch file, magic, allowed values, default ----
# opt_def NAME sets OPT_FILE OPT_MAGIC OPT_ALLOWED OPT_DEFAULT; returns 1 for an unknown option.
opt_def(){
    case "$1" in
        usb) OPT_FILE=wireless-usb.conf; OPT_MAGIC=MIBR_WIRELESS_USB/1; OPT_ALLOWED="on off"; OPT_DEFAULT=on ;;
        auto) OPT_FILE=wireless-auto.conf; OPT_MAGIC=MIBR_WIRELESS_AUTO/1; OPT_ALLOWED="on off"; OPT_DEFAULT=on ;;
        keys) OPT_FILE=wireless-keys.conf; OPT_MAGIC=MIBR_WIRELESS_KEYS/1; OPT_ALLOWED="on off"; OPT_DEFAULT=on ;;
        padmode) OPT_FILE=wireless-padmode.conf; OPT_MAGIC=MIBR_WIRELESS_PADMODE/1; OPT_ALLOWED="cursor dpad"; OPT_DEFAULT=cursor ;;
        speed) OPT_FILE=wireless-speed.conf; OPT_MAGIC=MIBR_WIRELESS_SPEED/1; OPT_ALLOWED="veryslow slow normal fast"; OPT_DEFAULT=normal ;;
        internet) OPT_FILE=wireless-internet.conf; OPT_MAGIC=MIBR_WIRELESS_INTERNET/1; OPT_ALLOWED="on off"; OPT_DEFAULT=off ;;
        debug) OPT_FILE=wireless-debug.conf; OPT_MAGIC=MIBR_WIRELESS_DEBUG/1; OPT_ALLOWED="off normal intense"; OPT_DEFAULT=off ;;
        *) return 1 ;;
    esac
    return 0
}
allowed_value(){
    for _a in $OPT_ALLOWED; do [ "$_a" = "$1" ] && return 0; done
    return 1
}
# swfile_value FILE MAGIC: the value of a broker-format switch file, empty for anything else (missing, damaged, foreign).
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
    case "$_sv" in ""|*[!a-z]*) return 0 ;; esac
    [ ${#_sv} -le 10 ] || return 0
    echo "$_sv"
}
# opt_get NAME: the effective value (file value if valid, else the default).
opt_get(){
    opt_def "$1" || return 1
    _ov=$(swfile_value "$FEAT/$OPT_FILE" "$OPT_MAGIC")
    if [ -n "$_ov" ] && allowed_value "$_ov"; then echo "$_ov"; else echo "$OPT_DEFAULT"; fi
}

# write_status STATE [PHASE] [ERROR] [PHONE] [CHANNEL]: the menu reads this file; tmp + rename, so a reader never sees half
# a file. Values are plain tokens (the phone name is the daemon's to write; the menu bounds and strips it).
write_status(){
    _ws=$1; _wph=$2; _we=$3; _wn=$4; _wc=$5; _wp=
    if alive "$P_DAEMON" "$DAEMON_NAME"; then _wp=$(pid_of "$P_DAEMON"); fi
    { echo "state=$_ws"; echo "phase=$_wph"; echo "phone=$_wn"; echo "channel=$_wc"; echo "receiver_pid=$_wp"
      echo "backend=$BACKEND"; echo "capabilities=$BACKEND_CAPS"; echo "last_error=$_we"; } > "$STATUSF.tmp.$$" 2>/dev/null \
        && mv -f "$STATUSF.tmp.$$" "$STATUSF" 2>/dev/null || rm -f "$STATUSF.tmp.$$" 2>/dev/null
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
put_marker(){ echo "$2" > "$1.tmp" 2>/dev/null && mv -f "$1.tmp" "$1" 2>/dev/null; }

# sw_read: SW_VAL (on|off) and SW_REV of the file SW; anything unexpected reads as off, revision 0.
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
# sw_write VALUE: same file format and revision rule as the broker (value + revision+1, tmp + rename). The menu
# re-reads the file when it opens; a stale menu write is answered by the broker with STALE_REVISION. The caller sets
# SW / SW_MAGIC and checks the value; after the write the file itself is read back.
sw_write(){
    _cur=$(swfile_value "$SW" "$SW_MAGIC")
    sw_read
    [ "$_cur" = "$1" ] && return 0
    _n=$((SW_REV+1))
    { echo "$SW_MAGIC"; echo "revision=$_n"; echo "value=$1"; } > "$SW.tmp.$$" 2>/dev/null && mv -f "$SW.tmp.$$" "$SW" 2>/dev/null \
        || { rm -f "$SW.tmp.$$" 2>/dev/null; return 1; }
    [ "$(swfile_value "$SW" "$SW_MAGIC")" = "$1" ]
}

# ---- processes ----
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

# ---- policy file ----
policy_get(){
    _pv=
    [ -r "$POLICY" ] || { echo; return 0; }
    while IFS= read -r _pl || [ -n "$_pl" ]; do
        case "$_pl" in "$1="*) _pv=${_pl#*=} ;; esac
    done < "$POLICY"
    echo "$_pv"
}
b01(){ if [ "$1" = on ]; then echo 1; else echo 0; fi; }
# render_policy: policy.conf from the option files and the menu switch. last_used is carried over unchanged (the
# daemon owns it); anything but plain token characters in it is dropped. Needs $PERSIST writable (caller: wr_begin).
render_policy(){
    _last=$(policy_get last_used)
    case "$_last" in *[!A-Za-z0-9_.:-]*) _last= ;; esac
    [ ${#_last} -le 64 ] || _last=
    sw_read
    _sp=$(opt_get speed); case "$_sp" in veryslow) _si=0 ;; slow) _si=1 ;; fast) _si=3 ;; *) _si=2 ;; esac
    _dg=$(opt_get debug); case "$_dg" in normal) _di=1 ;; intense) _di=2 ;; *) _di=0 ;; esac
    mkdir -p "$PERSIST" "$PEERDIR" 2>/dev/null
    [ -d "$PEERDIR" ] || return 1
    chmod 700 "$PERSIST" 2>/dev/null
    { echo "# rendered by mibr-wireless.ksh from the menu options; last_used belongs to the daemon"
      echo "last_used=$_last"
      echo "wireless_carplay=$(b01 "$SW_VAL")"
      echo "usb_carplay=$(b01 "$(opt_get usb)")"
      echo "auto_connect=$(b01 "$(opt_get auto)")"
      echo "console_keys=$(b01 "$(opt_get keys)")"
      echo "touchpad_mode=$(opt_get padmode)"
      echo "cursor_speed=$_si"
      echo "wifi_internet=$(b01 "$(opt_get internet)")"
      echo "debug_level=$_di"; } > "$POLICY.tmp.$$" 2>/dev/null && mv -f "$POLICY.tmp.$$" "$POLICY" 2>/dev/null \
        || { rm -f "$POLICY.tmp.$$" 2>/dev/null; return 1; }
    return 0
}

# ---- runtime ----
# start_runtime: foreground part of start-bg. START ORDER (each step is a TODO; the skeleton stops after the policy):
#   1. btstack: the connectivity.json variant row points the "btstack" service at mibr-wireless-btstack.ksh, which execs
#      the patched copy $BTSTACK_PATCHED when the module is armed and the stock program otherwise.
#      TODO: build and ship the patched btstack copy; until it exists the wrapper always runs the stock btstack.
#   2. wireless daemon (iAP2 / WLAN / session handling; writes phase, phone, channel into the status file and owns
#      last_used, identity.bin and peers/). TODO: not shipped yet.
#   3. hook preload for the HMI side (touchpad, console keys, cursor), listed in config/hmi-jars.list for the lsd.sh
#      block. TODO: not shipped yet; the jar list stays absent.
start_runtime(){
    getlock || { say "WIRELESS=BUSY"; return 0; }
    marker_on "$M_A" || { rm -f "$LOCK"; say "WIRELESS=DISABLED"; return 0; }
    write_status starting bluetooth
    wr_begin "$PERSIST_MNT" "$PERSIST_MNT" || { wr_end; write_status error "" PERSIST_NOT_WRITABLE; rm -f "$LOCK"; return 1; }
    render_policy; _rc=$?
    wr_end
    [ "$_rc" -eq 0 ] || { write_status error "" POLICY_WRITE_FAILED; rm -f "$LOCK"; return 1; }
    note "policy rendered"
    # TODO(1): verify the patched btstack copy ($BTSTACK_PATCHED) against its stock-build expectation here.
    # TODO(2): start the wireless daemon detached with an empty LD_PRELOAD, record $P_DAEMON, wait for its first status.
    # TODO(3): generate $JARLIST from the hook jars that are present.
    write_status error "" RUNTIME_NOT_IMPLEMENTED
    note "start: runtime not implemented (skeleton), policy only"
    rm -f "$LOCK"
    return 0
}
stop_runtime(){
    stop_pid "$P_DAEMON" "$DAEMON_NAME"
    rm -f "$LOCK" 2>/dev/null
    write_status stopped
}

# ---- applied state ----
# do_set on|off: marker, menu switch, policy, jar list. Effective after the next unit restart.
do_set(){
    if [ ! -d "$FEAT" ]; then
        if wr_begin /mnt/app "$MIBR_ROOT"; then mkdir -p "$FEAT" 2>/dev/null; fi
        wr_end
        [ -d "$FEAT" ] || { say "STATE=NO_FEATURE_DIR"; return 1; }
    fi
    if [ "$1" = off ]; then stop_runtime >/dev/null; _mv=0; else _mv=1; fi
    wr_begin /mnt/app "$FEAT" || { say "STATE=FEATURE_DIR_NOT_WRITABLE"; return 1; }
    rc=0
    put_marker "$M_A" $_mv || rc=1
    sw_write "$1" || rc=1
    if [ "$1" = off ]; then rm -f "$JARLIST" 2>/dev/null; fi
    wr_end
    if [ "$1" = on ]; then
        if wr_begin "$PERSIST_MNT" "$PERSIST_MNT"; then render_policy || rc=1; else rc=1; fi
        wr_end
    fi
    sw_read
    [ "$rc" -eq 0 ] && [ "$SW_VAL" = "$1" ] && [ "$(rdval "$M_A")" = "$_mv" ] || { say "STATE=FAILED"; return 1; }
    note "SET $1"
    say "STATE=$1"
    return 0
}
do_on(){
    do_set on || return $?
    say "WIRELESS=ON"
    say "NOTE=skeleton: policy is written, the wireless runtime is not implemented yet"
    say "NOTE=effective after the next unit restart (btstack and the HMI read their inputs at boot)"
    return 0
}
do_off(){
    do_set off || return $?
    say "WIRELESS=OFF"
    return 0
}

# rc_lock: one reconcile at a time (boot.ksh and the btstack wrapper may both run it).
rc_lock(){
    if ( set -C; echo $$ > "$RCLOCK" ) 2>/dev/null; then return 0; fi
    _p=$(pid_of "$RCLOCK")
    if [ -n "$_p" ] && kill -0 "$_p" 2>/dev/null; then return 1; fi
    rm -f "$RCLOCK"
    ( set -C; echo $$ > "$RCLOCK" ) 2>/dev/null
}
# do_reconcile: the applied state (marker, policy, jar list) follows the menu switch. Silent; rc 0 = in step.
do_reconcile(){
    rc_lock || { note "reconcile: busy"; return 0; }
    sw_read
    _rc=0
    if [ "$SW_VAL" = on ]; then
        if marker_on "$M_A" && [ -r "$POLICY" ]; then :
        else note "reconcile: switch on"; do_set on >/dev/null || _rc=1; fi
    else
        if [ "$(rdval "$M_A")" != 1 ] && [ ! -e "$JARLIST" ]; then :
        else note "reconcile: switch off"; do_set off >/dev/null || _rc=1; fi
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
    sw_read
    echo "switch=$SW_VAL revision=$SW_REV"
    if marker_on "$M_A"; then echo "wireless=on"; else echo "wireless=off"; fi
    echo "backend=$BACKEND capabilities=$BACKEND_CAPS"
    for _o in usb auto keys padmode speed internet debug; do echo "option.$_o=$(opt_get $_o)"; done
    if [ -r "$STATUSF" ]; then
        while IFS= read -r _sl || [ -n "$_sl" ]; do echo "status.$_sl"; done < "$STATUSF"
    else
        echo "status.state=none"
    fi
    if [ -r "$POLICY" ]; then
        while IFS= read -r _pl || [ -n "$_pl" ]; do
            case "$_pl" in ""|"#"*) continue ;; esac
            echo "policy.$_pl"
        done < "$POLICY"
    else
        echo "policy=absent"
    fi
    if alive "$P_DAEMON" "$DAEMON_NAME"; then echo "daemon=running pid=$(pid_of "$P_DAEMON")"; else echo "daemon=stopped"; fi
    if [ -x "$BTSTACK_PATCHED" ]; then echo "btstack-patched=present"; else echo "btstack-patched=missing"; fi
    if [ -r "$JARLIST" ]; then echo "hmi-jars=listed"; else echo "hmi-jars=none"; fi
    return 0
}

# set OPT VALUE: an option of the menu pages, written in the broker switch format (the same files the menu's broker verbs
# write); effective when the module starts.
do_setopt(){
    opt_def "$1" || { say "SET=USAGE"; return 2; }
    allowed_value "$2" || { say "SET=USAGE"; return 2; }
    SW=$FEAT/$OPT_FILE; SW_MAGIC=$OPT_MAGIC
    wr_begin /mnt/app "$FEAT" || { say "SET=FEATURE_DIR_NOT_WRITABLE"; return 1; }
    sw_write "$2"; _r=$?
    wr_end
    [ "$_r" -eq 0 ] && { say "SET=OK $1=$2"; return 0; }
    say "SET=FAILED"; return 1
}

# disconnect: end the running session. TODO: needs the daemon's control endpoint; none exists in the skeleton.
do_disconnect(){
    alive "$P_DAEMON" "$DAEMON_NAME" || { say "DISCONNECT=NOT_RUNNING"; return 1; }
    say "DISCONNECT=UNSUPPORTED"; return 3
}
# forget [peer-<hex40>]: remove one paired iPhone or, without an argument, all peers/peer-* files, and clear last_used (for
# one peer: always, the daemon re-picks the most recent remaining one). identity.bin (the accessory identity) is kept. A
# running daemon re-reads the files at its next start.
do_forget(){
    _one=$1
    if [ -n "$_one" ]; then
        case "$_one" in peer-*) _hx=${_one#peer-} ;; *) _hx=x ;; esac
        case "$_hx" in *[!0-9a-f]*) say "FORGET=USAGE"; return 2 ;; esac
        [ ${#_hx} -eq 40 ] || { say "FORGET=USAGE"; return 2; }
    fi
    wr_begin "$PERSIST_MNT" "$PERSIST_MNT" || { wr_end; say "FORGET=PERSIST_NOT_WRITABLE"; return 1; }
    _fr=0
    if [ -n "$_one" ]; then
        rm -f "$PEERDIR/$_one" 2>/dev/null
        [ -e "$PEERDIR/$_one" ] && _fr=1
    elif [ -d "$PEERDIR" ]; then
        for _f in "$PEERDIR"/peer-*; do
            [ -f "$_f" ] || continue
            rm -f "$_f" 2>/dev/null
            [ -e "$_f" ] && _fr=1
        done
    fi
    if [ -r "$POLICY" ]; then
        { while IFS= read -r _pl || [ -n "$_pl" ]; do
              case "$_pl" in last_used=*) echo "last_used=" ;; *) echo "$_pl" ;; esac
          done < "$POLICY"; } > "$POLICY.tmp.$$" 2>/dev/null && mv -f "$POLICY.tmp.$$" "$POLICY" 2>/dev/null || _fr=1
    fi
    wr_end
    if [ "$_fr" -eq 0 ]; then note "FORGET done"; say "FORGET=OK"; return 0; fi
    say "FORGET=FAILED"; return 1
}
# reset-identity: delete the accessory identity (explicit, optional; every paired iPhone must pair again) and all peers.
do_reset_identity(){
    wr_begin "$PERSIST_MNT" "$PERSIST_MNT" || { wr_end; say "RESET_IDENTITY=PERSIST_NOT_WRITABLE"; return 1; }
    rm -f "$IDENT" 2>/dev/null
    _ri=0; [ -e "$IDENT" ] && _ri=1
    wr_end
    [ "$_ri" -eq 0 ] || { say "RESET_IDENTITY=FAILED"; return 1; }
    do_forget >/dev/null || return 1
    note "RESET_IDENTITY done"; say "RESET_IDENTITY=OK"; return 0
}

do_selftest(){
    fail=0
    ok(){ echo "ok $1"; }
    bad(){ echo "FAIL $1"; fail=$((fail+1)); }
    for _c in pidin grep wc cp mv rm mkdir chmod sleep kill mount sync; do
        if command -v "$_c" >/dev/null 2>&1; then ok "cmd $_c"; else bad "cmd $_c (not found)"; fi
    done
    if [ -x "$ON" ]; then ok "cmd on"; else echo "warn on missing: start-bg falls back to a plain background job"; fi
    if [ -d "$PERSIST_MNT" ]; then ok "persist mount point"; else bad "persist mount point missing"; fi
    if [ -x "$BTSTACK_PATCHED" ]; then ok "patched btstack"; else echo "info patched btstack not installed (skeleton)"; fi
    if [ "$fail" -eq 0 ]; then echo "SELFTEST=PASS"; return 0; fi
    echo "SELFTEST=FAIL count=$fail"; return 1
}

# collect-logs DIR [MOUNTPOINT]: copies into DIR/mibr-wireless-logs. With a mount point (the SD volume) that volume is
# the one remounted writable and DIR is created below it; restored read-only afterwards. identity.bin and peers/ are deliberately
# NOT collected.
do_collect(){
    d=$1; m=${2:-$1}
    [ -n "$d" ] || { say "COLLECT=USAGE"; return 2; }
    wr_begin "$m" "$m" || { wr_end; say "COLLECT=DESTINATION_NOT_WRITABLE"; return 1; }
    [ -d "$d" ] || mkdir -p "$d" 2>/dev/null
    out=$d/mibr-wireless-logs
    mkdir "$out" 2>/dev/null
    [ -d "$out" ] && wtest "$out" || { wr_end; say "COLLECT=DESTINATION_NOT_WRITABLE"; return 1; }
    for _f in "$T"/mibr-wireless*.log "$STATUSF"; do
        [ -f "$_f" ] && cp -f "$_f" "$out/" 2>/dev/null
    done
    [ -f "$POLICY" ] && cp -f "$POLICY" "$out/policy.conf.txt" 2>/dev/null
    do_status > "$out/status.txt" 2>&1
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
    off) do_off; exit $? ;;
    reconcile) do_reconcile; exit $? ;;
    boot) do_boot; exit $? ;;
    selftest) do_selftest; exit $? ;;
    set) do_setopt "$2" "$3"; exit $? ;;
    disconnect) do_disconnect; exit $? ;;
    forget) do_forget "$2"; exit $? ;;
    reset-identity) do_reset_identity; exit $? ;;
    collect-logs) do_collect "$2" "$3"; exit $? ;;
    *) echo "usage: mibr-wireless.ksh on|off|status|boot|reconcile|start|start-bg|stop|selftest|disconnect|forget [<peer>]|reset-identity|set <opt> <value>|collect-logs <dir> [<mount>]"; exit 2 ;;
esac
