#!/bin/ksh
# mibr-wireless.ksh on | off | status | boot | reconcile | start | start-bg | stop | disconnect | forget
#                   | enable | disable | set <opt> <value> | collect-logs <dir> [<mount>] | selftest
# Control script of the optional native wireless CarPlay module (installed with the regular MIBR package).
# Default OFF: without the feature marker nothing runs and nothing is changed (stock behaviour).
#
# RUNTIME: the private payload (daemon, AirPlay hook, patched btstack copy, MANIFEST.sha256) is delivered below
# $ROOT by the private build. Before anything is activated the whole payload is verified against MANIFEST.sha256; every
# doubt (missing manifest or file, hash mismatch, not executable) leaves the unit exactly stock (fail closed).
# Enabling writes the menu switch, the marker and the policy and puts the hook into the LD_PRELOAD entry of the existing
# CarPlay environment array (smartphone_integrator.json; still ten entries) - all of it takes effect at the next restart.
# At boot the module activates only when the hook IS in the preload entry the system started with: the stand-down marker
# /tmp/mibr-wireless.active (libmibr_carplay111) and /tmp/mibr-wireless.env (hook owner mode) are written synchronously,
# the hotspot parameters, mdnsd and the daemon follow in the background (in that order).
# Disabling, or a payload that does not verify, puts the MIBR-only preload value back and never needs the payload.
#
# Two states exist. The MENU SWITCH (config/features/wireless.conf, a "MIBR_WIRELESS/1" file of the broker durable
# switch store: the menu writes it) is the choice of the user. The APPLIED state (marker mibr-wireless.enabled and the
# policy file below $PERSIST) is what btstack, the HMI and the runtime read. "on" / "off" (SSH, emergency stop) set both;
# "reconcile" / "boot" make the applied state follow the menu switch. boot.ksh runs "boot" before the lsd.sh block reads
# the marker, and the btstack wrapper may reconcile before it decides, so a menu change takes effect with the next unit
# restart whichever of the two runs first.
#
# CONTRACT (all the menu and the broker know): the verbs above ("enable" / "disable" are aliases of "on" / "off"), plus the status file /tmp/mibr-wireless.status with
#   state=starting|ready|connected|error|stopped   phase=bluetooth|iap2|wlan|session|   phone=<name>   channel=<n>
#   receiver_pid=<pid>   backend=native   capabilities=<comma list>   last_error=<token>
# written as tmp + rename (the daemon may update it the same way). Capabilities: policy, forget, logs are implemented; disconnect, keys, touchpad, cursor_speed,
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
DAEMON=${WCP_DAEMON:-$BIN/wireless-daemon}
AUTOCONF=${WCP_AUTOCONF:-$BIN/wireless-autoconf}
BDADDR_CACHE=${WCP_BDADDR_FILE:-/tmp/carplay_bdaddr}
AP_LIBS=${WCP_AP_LIBS:-/mnt/app/armle/usr/lib:/mnt/app/eso/lib}
AP_TRIES=${WCP_AP_TRIES:-8}
AP_PAUSE=${WCP_AP_PAUSE:-4}
HOOK=${WCP_HOOK:-$ROOT/lib/libcarplay_hook.so}
BTDIR=${WCP_BTDIR:-$ROOT/btstack}
MANIFEST=${WCP_MANIFEST:-$ROOT/MANIFEST.sha256}
SHA256=${WCP_SHA256:-$MIBR_ROOT/bin/sha256sum}
STOCK_BTSTACK=${WCP_STOCK_BTSTACK:-/eso/bin/apps/btstack}
CARPLAY_LIB=${WCP_CARPLAY_LIB:-/mnt/app/eso/lib/libmibr_carplay111.so}
SI_JSON=${WCP_SI_JSON:-/mnt/system/etc/eso/production/smartphone_integrator.json}
SI_MNT=${WCP_SI_MNT:-/mnt/system}
FEAT=${WCP_FEATURES:-$MIBR_ROOT/config/features}
M_A=${WCP_MARKER:-$FEAT/mibr-wireless.enabled}
SW=${WCP_SWITCH:-$FEAT/wireless.conf}
SW_MAGIC=MIBR_WIRELESS/1
PERSIST=${WCP_PERSIST:-/mnt/persist/mibr/wireless}
PERSIST_MNT=${WCP_PERSIST_MNT:-/mnt/persist}
POLICY=$PERSIST/policy.conf
APENV=$PERSIST/ap.env
IDENT=$PERSIST/identity.bin
PEERDIR=$PERSIST/peers
T=${WCP_TMP:-/tmp}
SHELLX=${WCP_SHELL:-/bin/ksh}
ON=${WCP_ON:-/bin/on}
NOMOUNT=${WCP_NOMOUNT:-0}
KILLWAIT=${WCP_KILLWAIT:-6}
DAEMON_WAIT=${WCP_DAEMON_WAIT:-2}
SELF=$BIN/mibr-wireless.ksh
JARLIST=$ROOT/config/hmi-jars.list
BTSTACK_PATCHED=${WCP_BTSTACK_PATCHED:-$BTDIR/btstack.patched}

LOCK=$T/mibr-wireless.lock
RCLOCK=$T/mibr-wireless.reconcile.lock
STATUSF=${WCP_STATUS_FILE:-$T/mibr-wireless.status}
LOGF=$T/mibr-wireless.log
P_DAEMON=$T/mibr-wireless-daemon.pid
DLOG=$T/mibr-wireless-daemon.log
ACTIVEF=${WCP_ACTIVE_FILE:-$T/mibr-wireless.active}
ENVF=${WCP_ENV_FILE:-$T/mibr-wireless.env}
MDNSD=${WCP_MDNSD:-/mnt/app/armle/usr/sbin/mdnsd}
MDNS_MARK=${WCP_MDNS_MARK:-$T/carplay_mdns_managed}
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

# ---- payload verification (fail closed) ----
# sha_of FILE: the SHA-256 of a file, empty when it cannot be computed.
sha_of(){
    _h=
    [ -f "$1" ] && [ -x "$SHA256" ] || { echo; return 0; }
    set -- $("$SHA256" "$1" 2>/dev/null)
    case "$1" in ""|*[!0-9a-f]*) echo ;; *) [ ${#1} -eq 64 ] && echo "$1" || echo ;; esac
}
# first_token FILE: first word of the first line (the hash in btstack.*.sha256), empty when absent.
first_token(){ _t=; [ -r "$1" ] && read _t _x < "$1"; echo "$_t"; }
# verify_payload: PAYLOAD_ERR empty and rc 0 when everything in MANIFEST.sha256 matches and every required file is
# listed, present and (for the two programs) executable. PAYLOAD_ERR is a plain token for the status file.
REQUIRED="bin/wireless-daemon lib/libcarplay_hook.so btstack/btstack.patched btstack/btstack.stock.sha256 btstack/btstack.patched.sha256"
verify_payload(){
    PAYLOAD_ERR=
    [ -x "$SHA256" ] || { PAYLOAD_ERR=NO_HASH_TOOL; return 1; }
    [ -s "$MANIFEST" ] || { PAYLOAD_ERR=PAYLOAD_MISSING; return 1; }
    _listed=" "
    while IFS= read -r _ml || [ -n "$_ml" ]; do
        case "$_ml" in ""|"#"*) continue ;; esac
        set -- $_ml
        _mh=$1; _mf=$2
        case "$_mf" in "*"*) _mf=${_mf#?} ;; esac
        case "$_mh" in *[!0-9a-f]*) PAYLOAD_ERR=MANIFEST_BAD; return 1 ;; esac
        [ ${#_mh} -eq 64 ] && [ $# -eq 2 ] || { PAYLOAD_ERR=MANIFEST_BAD; return 1; }
        case "$_mf" in /*|*..*|"") PAYLOAD_ERR=MANIFEST_BAD; return 1 ;; esac
        [ -f "$ROOT/$_mf" ] || { PAYLOAD_ERR=PAYLOAD_FILE_MISSING; return 1; }
        [ "$(sha_of "$ROOT/$_mf")" = "$_mh" ] || { PAYLOAD_ERR=PAYLOAD_HASH_MISMATCH; return 1; }
        _listed="$_listed$_mf "
    done < "$MANIFEST"
    for _rq in $REQUIRED; do
        case "$_listed" in *" $_rq "*) ;; *) PAYLOAD_ERR=PAYLOAD_INCOMPLETE; return 1 ;; esac
    done
    # optional payload files (AAC plugin dlopened by the hook, AP autoconf helper): when present they must be listed and verified
    for _of in "$ROOT"/lib/libaac*.so "$AUTOCONF"; do
        [ -e "$_of" ] || continue
        _rel=${_of#"$ROOT"/}
        case "$_listed" in *" $_rel "*) ;; *) PAYLOAD_ERR=PAYLOAD_UNLISTED_FILE; return 1 ;; esac
    done
    [ -x "$DAEMON" ] && [ -x "$BTSTACK_PATCHED" ] || { PAYLOAD_ERR=PAYLOAD_NOT_EXECUTABLE; return 1; }
    [ "$(first_token "$BTDIR/btstack.patched.sha256")" = "$(sha_of "$BTSTACK_PATCHED")" ] || { PAYLOAD_ERR=PATCHED_HASH_MISMATCH; return 1; }
    return 0
}
# stock_btstack_ok: the OEM btstack on the unit is the build the patched copy was made from.
stock_btstack_ok(){
    _sh=$(first_token "$BTDIR/btstack.stock.sha256")
    [ -n "$_sh" ] && [ "$(sha_of "$STOCK_BTSTACK")" = "$_sh" ]
}
payload_present(){ [ -e "$MANIFEST" ] || [ -e "$DAEMON" ] || [ -e "$HOOK" ] || [ -e "$BTSTACK_PATCHED" ]; }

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
# The unit identity (BT address, device id, model, serial, hardware) comes from the autoconf helper through ap.env; the
# defaults below only fill what that file leaves out.
# activate / deactivate: the two RAM files other components read. ACTIVEF is the stand-down marker of libmibr_carplay111;
# ENVF (mode 0644, written by root, tmp + rename) arms the hook in dio_manager: owner mode and the vehicle data switches,
# never any session-integrator key. Removing them is what disarms everything again (stock behaviour).
activate(){
    ( umask 022
      { echo "CARPLAY_DIO_OWNER_MODE=wireless"; echo "IAP2_VEHICLE_STATUS=1"; echo "IAP2_VEHICLE_SPEED=1"; } > "$ENVF.tmp.$$" 2>/dev/null           && mv -f "$ENVF.tmp.$$" "$ENVF" 2>/dev/null ) || { rm -f "$ENVF.tmp.$$" 2>/dev/null; return 1; }
    chmod 644 "$ENVF" 2>/dev/null
    : > "$ACTIVEF" 2>/dev/null && [ -e "$ACTIVEF" ] && [ -e "$ENVF" ]
}
deactivate(){ rm -f "$ACTIVEF" "$ENVF" 2>/dev/null; }

# ---- mdnsd (Bonjour for the car WLAN) ----
# Started only when none is running; its pid goes to MDNS_MARK, which tells the hook not to let dio_manager kill it. Stopped
# again only when this script started it.
mdns_running(){ pidin ar 2>/dev/null | grep '[m]dnsd' >/dev/null 2>&1; }
start_mdnsd(){
    mdns_running && return 0
    [ -x "$MDNSD" ] || return 1
    ( "$MDNSD" </dev/null >>"$DLOG" 2>&1 & echo $! > "$MDNS_MARK.tmp.$$" )
    mv -f "$MDNS_MARK.tmp.$$" "$MDNS_MARK" 2>/dev/null || return 1
    sleep 1
    alive "$MDNS_MARK" || { rm -f "$MDNS_MARK"; return 1; }
    note "mdnsd started by the module"
    return 0
}
stop_mdns(){ [ -e "$MDNS_MARK" ] && stop_pid "$MDNS_MARK" ""; return 0; }
teardown(){ stop_pid "$P_DAEMON" "$DAEMON_NAME"; stop_mdns; deactivate; }

# ---- dio_manager preload: the LD_PRELOAD entry of the existing CarPlay environment array ----
# The array of smartphone_integrator.json (carplay child) has exactly ten entries and stays that way: only the VALUE of its
# LD_PRELOAD entry changes between "<mibr hook>" and "<addon hook>:<mibr hook>" (hook first). The file is read when the
# system starts, so a change takes effect at the next restart. Only these two exact forms are ever converted into each other;
# a stock, missing or foreign file is never touched.
# si_state: wireless | mibr | other
si_state(){
    [ -f "$SI_JSON" ] || { echo other; return 0; }
    if grep -F "\"LD_PRELOAD=$HOOK:$CARPLAY_LIB\"" "$SI_JSON" >/dev/null 2>&1; then echo wireless
    elif grep -F "\"LD_PRELOAD=$CARPLAY_LIB\"" "$SI_JSON" >/dev/null 2>&1; then echo mibr
    else echo other; fi
}
# si_sync wireless|mibr: rewrite the file to the wanted form. rc 0 nothing to do (or not ours to touch), 2 changed (takes
# effect at the next restart), 1 failed (the file is left as it was).
si_sync(){
    _want=$1
    _have=$(si_state)
    [ "$_have" = other ] && { note "si_sync: $SI_JSON is not in a known MIBR form, untouched"; return 0; }
    [ "$_have" = "$_want" ] && return 0
    if [ "$_want" = wireless ]; then _from="\"LD_PRELOAD=$CARPLAY_LIB\""; _to="\"LD_PRELOAD=$HOOK:$CARPLAY_LIB\""
    else _from="\"LD_PRELOAD=$HOOK:$CARPLAY_LIB\""; _to="\"LD_PRELOAD=$CARPLAY_LIB\""; fi
    _new=$T/mibr-wireless.si.new.$$
    awk -v from="$_from" -v to="$_to" '{ p = index($0, from); if (p > 0) { $0 = substr($0, 1, p - 1) to substr($0, p + length(from)); n++ } print }
        END { if (n != 1) exit 1 }' "$SI_JSON" > "$_new" 2>/dev/null || { rm -f "$_new"; note "si_sync: transform failed"; return 1; }
    _sd=${SI_JSON%/*}
    wr_begin "$SI_MNT" "$_sd" || { wr_end; rm -f "$_new"; note "si_sync: $SI_MNT not writable"; return 1; }
    _rc=1
    if cp "$_new" "$SI_JSON.mibr-wl.new" 2>/dev/null && chmod 644 "$SI_JSON.mibr-wl.new" 2>/dev/null && mv -f "$SI_JSON.mibr-wl.new" "$SI_JSON" 2>/dev/null; then _rc=0; fi
    rm -f "$SI_JSON.mibr-wl.new" "$_new" 2>/dev/null
    wr_end
    [ "$_rc" -eq 0 ] && [ "$(si_state)" = "$_want" ] || { note "si_sync: write to $_want failed"; return 1; }
    note "si_sync: preload now $_want (effective at the next restart)"
    return 2
}
# preload_ok: the applied state is on AND the payload verifies: the only case in which the hook may be preloaded.
preload_ok(){ marker_on "$M_A" && verify_payload; }

# ---- hotspot parameters and daemon identity: the payload helper wireless-autoconf ----
# ap_autoconf: the ONE place that invokes the helper. It reads the OEM ConnectionManager / persistence state, verifies it,
# and writes APENV (mode 0600): the complete, sourceable daemon environment (CP_SSID, CP_PASSPHRASE, CP_CHANNEL, CP_BT_MAC,
# CP_IP_ADDRESS, ...). CP_MANUAL=1 in that file is a manual override the helper leaves untouched. It never issues radio
# commands. Its output is discarded: the file content, in particular the passphrase, must never reach a log.
# Exit codes: 0 ok/unchanged, 1 write failed, 2 bad argument, 75 not ready yet, 76 hotspot disabled, 78 records invalid.
ap_autoconf(){
    _ac_extra=
    [ -e "$BDADDR_CACHE" ] || _ac_extra=--install-cache
    ( umask 077; LD_LIBRARY_PATH="$AP_LIBS" "$AUTOCONF" --output "$APENV" $_ac_extra </dev/null >/dev/null 2>&1 )
}
# ap_check: APENV defines what the daemon requires (the file is our own helper's output in a 0700 directory, so it is
# sourced, in a subshell and without any output).
ap_check(){
    [ -r "$APENV" ] || return 1
    ( set -a; . "$APENV" >/dev/null 2>&1 || exit 1; set +a
      [ -n "$CP_SSID" ] && [ ${#CP_PASSPHRASE} -ge 8 ] || exit 1
      case "$CP_CHANNEL" in ""|*[!0-9]*) exit 1 ;; esac
      [ "$CP_CHANNEL" -ge 1 ] && [ "$CP_CHANNEL" -le 13 ] ) 2>/dev/null
}
# wireless_ap_env: AP_ERR stays empty on success. A "not ready" answer (75: configuration, database, uap0 or BT address
# not there yet) is retried with growing pauses (at most AP_TRIES tries, about two minutes) while the marker stays on.
# Needs $PERSIST writable. Errors: AP_CONFIG_MISSING, AP_NOT_READY, AP_DISABLED, AP_CONFIG_INVALID, AP_WRITE_FAILED.
wireless_ap_env(){
    AP_ERR=
    [ -x "$AUTOCONF" ] || { AP_ERR=AP_CONFIG_MISSING; return 1; }
    _try=0
    while :; do
        _try=$((_try+1))
        ap_autoconf; _arc=$?
        case $_arc in
            0) break ;;
            75) [ "$_try" -lt "$AP_TRIES" ] && marker_on "$M_A" || { AP_ERR=AP_NOT_READY; return 1; }
                note "autoconf: not ready (try $_try)"
                sleep $((_try*AP_PAUSE)) ;;
            76) AP_ERR=AP_DISABLED; return 1 ;;
            78) AP_ERR=AP_CONFIG_INVALID; return 1 ;;
            1) AP_ERR=AP_WRITE_FAILED; return 1 ;;
            *) AP_ERR=AP_CONFIG_MISSING; return 1 ;;
        esac
    done
    ap_check || { AP_ERR=AP_CONFIG_INVALID; return 1; }
    return 0
}
start_daemon(){
    alive "$P_DAEMON" "$DAEMON_NAME" && return 0
    rm -f "$P_DAEMON"
    (
        # defaults first, then exactly the helper's environment (set -a ... set +a); the daemon never gets a preload
        export CP_PAIRING_DIR="$PERSIST" CP_DEVICE_ID="${WCP_DEVICE_ID:-MIBR}" CP_MODEL="${WCP_MODEL:-MIB2}" CP_HARDWARE="${WCP_HARDWARE:-MHI2}"
        export CP_POLICY_FILE="$POLICY" CP_STATUS_FILE="$STATUSF"
        set -a; . "$APENV" >/dev/null 2>&1 || exit 1; set +a
        export LD_PRELOAD=
        "$DAEMON" </dev/null >>"$DLOG" 2>&1 &
        echo $! > "$P_DAEMON.tmp.$$"
    )
    mv -f "$P_DAEMON.tmp.$$" "$P_DAEMON" 2>/dev/null || return 1
    _n=0
    while [ "$_n" -lt "$DAEMON_WAIT" ]; do
        alive "$P_DAEMON" "$DAEMON_NAME" || return 1
        sleep 1; _n=$((_n+1))
    done
    alive "$P_DAEMON" "$DAEMON_NAME"
}
# start_runtime: foreground part of start-bg. Render the policy, verify the payload, fetch the hotspot parameters, check
# that the hook is in the preload entry, set the stand-down marker and start the daemon. Any failure leaves the unit stock (deactivate) and an error in the status file.
start_runtime(){
    getlock || { say "WIRELESS=BUSY"; return 0; }
    marker_on "$M_A" || { rm -f "$LOCK"; say "WIRELESS=DISABLED"; return 0; }
    write_status starting bluetooth
    wr_begin "$PERSIST_MNT" "$PERSIST_MNT" || { wr_end; write_status error "" PERSIST_NOT_WRITABLE; rm -f "$LOCK"; return 1; }
    render_policy; _rc=$?
    wr_end
    [ "$_rc" -eq 0 ] || { write_status error "" POLICY_WRITE_FAILED; rm -f "$LOCK"; return 1; }
    note "policy rendered"
    if ! verify_payload; then
        note "payload: $PAYLOAD_ERR (stock behaviour)"
        teardown
        write_status error "" "$PAYLOAD_ERR"
        rm -f "$LOCK"; return 0
    fi
    wr_begin "$PERSIST_MNT" "$PERSIST_MNT" || { wr_end; deactivate; write_status error "" PERSIST_NOT_WRITABLE; rm -f "$LOCK"; return 1; }
    wireless_ap_env; _ar=$?
    wr_end
    if [ "$_ar" -ne 0 ]; then
        note "hotspot parameters: $AP_ERR (stock behaviour, daemon not started)"
        teardown
        write_status error "" "$AP_ERR"
        rm -f "$LOCK"; return 0
    fi
    # the hook must be preloaded for this start (smartphone_integrator.json), else the unit stays as it is
    if [ "$(si_state)" != wireless ]; then
        note "preload entry is not in the wireless form (stock behaviour)"
        teardown
        write_status stopped "" PRELOAD_NOT_ACTIVE
        rm -f "$LOCK"; return 0
    fi
    activate || { teardown; write_status error "" ACTIVE_MARKER_FAILED; rm -f "$LOCK"; return 1; }
    # order: autoconf (above), mdnsd, daemon
    if ! start_mdnsd; then
        note "mdnsd did not start"
        teardown
        write_status error "" MDNSD_START_FAILED
        rm -f "$LOCK"; return 1
    fi
    if ! start_daemon; then
        note "daemon did not start"
        teardown
        write_status error "" DAEMON_START_FAILED
        rm -f "$LOCK"; return 1
    fi
    if stock_btstack_ok; then note "btstack: stock hash matches, patched copy usable"; else note "btstack: stock hash differs, wrapper keeps stock"; fi
    [ -r "$STATUSF" ] || write_status starting bluetooth
    note "runtime started"
    rm -f "$LOCK"
    return 0
}
stop_runtime(){
    stop_pid "$P_DAEMON" "$DAEMON_NAME"
    stop_mdns
    deactivate
    rm -f "$LOCK" 2>/dev/null
    write_status stopped
}

# ---- applied state ----
# do_set on|off: marker, menu switch, policy, jar list. Effective after the next unit restart.
# sync_preload: the preload entry follows the applied state: wireless form only when it is on and the payload verifies,
# the MIBR-only form otherwise (also when the payload is missing or corrupt). SYNC_RC: 0 unchanged, 2 changed, 1 failed.
sync_preload(){
    if preload_ok; then si_sync wireless; SYNC_RC=$?; else si_sync mibr; SYNC_RC=$?; fi
    case $SYNC_RC in 2) say "PRELOAD=CHANGED_RESTART_REQUIRED" ;; 1) say "PRELOAD=SYNC_FAILED" ;; esac
    return 0
}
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
    sync_preload
    note "SET $1"
    say "STATE=$1"
    return 0
}
do_on(){
    do_set on || return $?
    say "WIRELESS=ON"
    say "NOTE=effective after the next unit restart (preload entry, daemon and btstack are set up for the next start); nothing was started now"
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
# boot (called by boot.ksh): reconcile, keep the preload entry in step (never changes this start, only the next one), and
# activate only when the hook IS in the preload entry the system started with: then the stand-down marker is set here,
# synchronously and before dio_manager can run a session, and the daemon follows in the background.
do_boot(){
    _bw=$(si_state)   # what this start was launched with: taken before reconcile may change the entry for the next one
    do_reconcile || note "boot: reconcile failed (stock behaviour stays)"
    if marker_on "$M_A" && verify_payload; then
        si_sync wireless; _sr=$?
        if [ "$_bw" = wireless ] && [ "$_sr" -eq 0 ]; then
            activate || note "boot: could not set the activation files"
            "$SHELLX" "$SELF" start-bg </dev/null >/dev/null 2>&1
        else
            deactivate
            case $_sr in 1) _be=PRELOAD_SYNC_FAILED ;; *) _be=RESTART_REQUIRED ;; esac
            [ "$_bw" = other ] && _be=PRELOAD_NOT_PATCHED
            write_status stopped "" "$_be"
            note "boot: preload not in effect for this start ($_be)"
        fi
    else
        deactivate
        si_sync mibr
        if marker_on "$M_A"; then write_status error "" "${PAYLOAD_ERR:-PAYLOAD_MISSING}"; fi
    fi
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
    if payload_present; then echo "payload=present"; else echo "payload=absent"; fi
    if [ -e "$ACTIVEF" ]; then echo "active=yes"; else echo "active=no"; fi
    _pn=0
    if [ -d "$PEERDIR" ]; then for _f in "$PEERDIR"/*; do [ -f "$_f" ] && _pn=$((_pn+1)); done; fi
    echo "peers=$_pn"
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

# disconnect: end the running session. TODO: needs the daemon's control endpoint; not part of the daemon contract yet.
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
    if payload_present; then
        if verify_payload; then ok "payload manifest and hashes"; else bad "payload: $PAYLOAD_ERR"; fi
        if stock_btstack_ok; then ok "stock btstack matches btstack.stock.sha256"; else bad "stock btstack does not match btstack.stock.sha256"; fi
    else
        echo "info payload not installed (stock behaviour)"
    fi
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
    on|enable) do_on; exit $? ;;
    off|disable) do_off; exit $? ;;
    reconcile) do_reconcile; exit $? ;;
    boot) do_boot; exit $? ;;
    selftest) do_selftest; exit $? ;;
    preload-ok) preload_ok; exit $? ;;
    preload-value) preload_ok && [ -n "$2" ] && { echo "$HOOK:$2"; exit 0; }; exit 1 ;;
    set) do_setopt "$2" "$3"; exit $? ;;
    disconnect) do_disconnect; exit $? ;;
    forget) do_forget "$2"; exit $? ;;
    reset-identity) do_reset_identity; exit $? ;;
    collect-logs) do_collect "$2" "$3"; exit $? ;;
    *) echo "usage: mibr-wireless.ksh on|off|enable|disable|status|boot|reconcile|start|start-bg|stop|selftest|disconnect|forget [<peer>]|reset-identity|preload-ok|preload-value <mibr hook>|set <opt> <value>|collect-logs <dir> [<mount>]"; exit 2 ;;
esac
