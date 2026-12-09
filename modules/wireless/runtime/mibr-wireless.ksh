#!/bin/ksh
# mibr-wireless.ksh on | off | remove | status | boot | reconcile | start | start-bg | stop | pf-watch | disconnect | forget
#                   | enable | disable | set <opt> <value> | collect-logs <dir> [<mount>] | selftest
# Control script of the optional native wireless CarPlay module (installed with the regular MIBR package).
# Default OFF: without the feature marker nothing runs and nothing is changed (stock behaviour).
#
# RUNTIME: the private payload (the wireless DIO owner chain with its control program wireless-dio-ctl, the daemon, the
# autoconf helper, the AirPlay hook, a patched btstack copy, MANIFEST.sha256) is delivered below $ROOT by the private build.
# Before anything is started the whole payload is verified against MANIFEST.sha256; every doubt (missing manifest or file,
# hash mismatch, not executable) leaves the unit exactly stock (fail closed). The shell runtime only verifies, gets the
# hotspot parameters (wireless-autoconf) and hands over to "wireless-dio-ctl start"; the payload chain runs its OWN
# dio_manager with the hook preloaded, starts mdnsd and the daemon, and yields to any foreign (SI/USB) dio_manager. The
# SI configuration (smartphone_integrator.json) and the MIBR carplay hook are not touched by this module.
# SI MODE (default when available): when the payload carries the patched smartphone_integrator below si/ and the launcher
# wrapper mibr-wireless-si.ksh decides "armed" (see there), the unit's own smartphone_integrator launches the wireless
# carplay child (dio_manager with the wireless hook), so NO standalone dio_manager is started: only the daemon and the
# mDNS runtime run ("wireless-dio-ctl start --si"). Whenever the wrapper says "stock" (feature off, hash differences, files
# missing) the standalone owner chain is the fallback. Both read the same decision ("mibr-wireless-si.ksh --decide").
# "enable" takes
# effect at once (detached worker); disabling stops the chain with "wireless-dio-ctl stop" (SIGTERM only) and needs no payload.
#
# Two states exist. The MENU SWITCH (config/features/wireless.conf, a "MIBR_WIRELESS/1" file of the broker durable
# switch store: the menu writes it) is the choice of the user. The APPLIED state (marker mibr-wireless.enabled and the
# policy file below $PERSIST) is what btstack, the HMI and the runtime read. "on" / "off" (SSH, emergency stop) set both;
# "reconcile" / "boot" make the applied state follow the menu switch. boot.ksh runs "boot" before the lsd.sh block reads
# the marker, and the btstack wrapper may reconcile before it decides, so a menu change takes effect with the next unit
# restart whichever of the two runs first.
#
# CONTRACT (all the menu and the broker know): the verbs above ("enable" / "disable" are aliases of "on" / "off"), plus the status file /tmp/mibr-wireless.status with
#   state=starting|ready|connected|error|stopped   phase=bluetooth|iap2|wlan|session|streaming|   phone=<name>   channel=<n>
#   receiver_pid=<pid>   backend=native   capabilities=<comma list>   last_error=<token>
# written as tmp + rename (the daemon may update it the same way). Capabilities: policy, forget, logs are implemented; disconnect, keys, touchpad, cursor_speed,
# hotspot_internet are reserved for the runtime and are reported only once it does them.
#
# OPTIONS (menu pages "Verbindung", "Bedienung", "Netzwerk", "Diagnose") are broker switch files next to wireless.conf
# (same format); "set <opt> <value>" writes them for SSH use:
#   usb on|off (default on)       auto on|off (default on)      keys on|off (default on)
#   padmode cursor|dpad (cursor)  speed veryslow|slow|normal|fast (normal)
#   internet on|off (default off) debug off|normal|intense (off)
#   follow on|off (default on): the car hotspot (uap0) follows the channel of the WLAN client (mlan0), see "uAP follows the
#   client channel" below; policy key wifi_follow_client
#   rearm on|off (default on): which patched smartphone_integrator the SI mode uses, with (on) or without (off) the stock USB
#   re-arm behaviour; policy key si_usb_rearm, read by mibr-wireless-si.ksh (effective with the next SI start)
#   altscreen on|off (default off): request the cockpit AltScreen (CarPlay card in the Virtual Cockpit) for the WIRELESS session;
#   policy key wireless_altscreen. Only a request: the shell renders it, the payload (SI adapter / hook) decides whether it
#   can honour it. Off = the wireless child is configured exactly as before (staged enablement, see
#   docs/installation/WIRELESS_ALTSCREEN_STAGES.md). SSH only (no menu row yet)
#   fps 30|60 (default 30): the frame-rate ceiling (maxFPS) the WIRELESS session advertises to the phone for the main display
#   and the cockpit AltScreen. The shell writes CP_WIRELESS_FPS=<n> into $HOOK_ENV (RAM, 0600, only while the runtime runs);
#   the wireless hook applies it to every display of the /info answer (hook/wireless/advertisement.c). With altscreen on the same
#   file carries CP_WIRELESS_ALT=1 (experimental wireless cockpit stream; absent = off, the default). Effective with the
#   next phone connection; "set fps" while the runtime runs rewrites the file at once. Not part of policy.conf.
#   hookmode hybrid|gate (default hybrid): which hook/library pair wireless-dio-start.sh preloads into the wireless dio_manager.
#   hybrid = lib/libcarplay_hook.so + lib/libmibr_carplay111-wl.so (seam-only library, beta10); gate = lib/libcarplay_hook.gate.so +
#   lib/libmibr_carplay111-wl.gate.so (beta9 gate-trampoline hook with the inline altScreen library). All four files are rows of
#   MANIFEST.sha256, so verify_payload covers the pair that is not selected too. Takes effect with the next dio_manager start.
#   zoom on|off (default off): stage 3. Only with altscreen on: arms the alt library's rotary-zoom opt-in marker
#   ($ZOOM_MARK, RAM) while the runtime runs and removes it again on stop; policy key wireless_zoom. The marker is global to
#   the alt library (a wired session sees it too while it exists); the shell removes it only when this script created it.
#   lteopen on|off (default on): "Internet via LTE for nav/Earth". While LTE (ecm0) is the uplink the OEM pf anchors mmi_data /
#   dns_data block new outbound connections on ecm0 except short windows, so map tiles and the tailnet do not load. On: the pf
#   transform also inserts the line  anchor "mibr_uplink"  before the first "anchor dns_data" line of the live profile and the
#   rules (DNS, HTTP/HTTPS, WireGuard/STUN ports, out on ecm0, keep state) are loaded into that anchor, RAM only, see "packet
#   filter" below. Independent of the wireless switch: the pf-watch watcher also runs for this option alone.
#   wlansim on|off (default off): "WLAN alongside SIM". While the SIM link (ecm0, real IPv4) is up the OEM removes the home network from
#   wpa_supplicant. On: per pf-watch tick the first network block of /ramdisk/wpa_supplicant.conf is added with wpa_cli (ssid is logged,
#   the psk never), dhcp.client -i mlan0 -R -n gives mlan0 an address (default route and resolver stay), and the anchor mibr_wlan
#   (reference inserted by the pf transform, -v wlan=1) holds  pass out quick on ecm0 route-to (mlan0 GW) from (mlan0) to any keep state.
#   When ecm0 loses its address, the option goes off, or the module stops, network/dhcp client/anchor are removed again. RAM state only
#   ($T, $PF_DIR); uap0 is never touched. See wlan_tick.
#   ViewAreas, display scaling and the KEY40/44 view daemon need no switch: they read the shared MIBR config and state files.
# They are rendered into $PERSIST/policy.conf (keys of the CarPlay settings model: last_used, wireless_carplay,
# usb_carplay, auto_connect, console_keys, touchpad_mode, cursor_speed, wifi_internet, wifi_follow_client, debug_level) every time the
# module is switched on or started. last_used and known= are owned by the daemon and survive a re-render (forget clears both).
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
DIOCTL=${WCP_DIOCTL:-$BIN/wireless-dio-ctl}
BDADDR_CACHE=${WCP_BDADDR_FILE:-/tmp/carplay_bdaddr}
AP_LIBS=${WCP_AP_LIBS:-/mnt/app/armle/usr/lib:/mnt/app/eso/lib}
AP_TRIES=${WCP_AP_TRIES:-8}
AP_PAUSE=${WCP_AP_PAUSE:-4}
HOOK=${WCP_HOOK:-$ROOT/lib/libcarplay_hook.so}
BTDIR=${WCP_BTDIR:-$ROOT/btstack}
MANIFEST=${WCP_MANIFEST:-$ROOT/MANIFEST.sha256}
SHA256=${WCP_SHA256:-$MIBR_ROOT/bin/sha256sum}
STOCK_BTSTACK=${WCP_STOCK_BTSTACK:-/eso/bin/apps/btstack}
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
SELF=$BIN/mibr-wireless.ksh
JARLIST=$ROOT/config/hmi-jars.list
BTSTACK_PATCHED=${WCP_BTSTACK_PATCHED:-$BTDIR/btstack.patched}
SIWRAP=${WCP_SI_WRAPPER:-$BIN/mibr-wireless-si.ksh}
SIDIR=${WCP_SI_DIR:-$ROOT/si}
STOCK_SI=${WCP_STOCK_SI:-/mnt/app/eso/bin/apps/smartphone_integrator}
RGI=${WCP_RGI:-$MIBR_ROOT/bin/mibr-rgi}
RGI_ENABLE=${WCP_RGI_ENABLE:-$FEAT/rgi.on}
PFCTL=${WCP_PFCTL:-/mnt/app/armle/sbin/pfctl}
WIFI_MARKER=${WCP_WIFI_MARKER:-$T/carplay_wifi_control.pending}
UAPUTL=${WCP_UAPUTL:-/mnt/app/armle/sbin/uaputl}
IFCONFIG=${WCP_IFCONFIG:-ifconfig}
UAPSAVED=${WCP_UAP_SAVED:-$T/mibr-wireless-uap.saved}
AWKBIN=${WCP_AWK:-/mnt/app/armle/usr/bin/awk}
PF_AWK=${WCP_PF_AWK:-$BIN/mibr-wireless-pf.awk}
PF_ETC=${WCP_PF_ETC:-/etc}
PF_DIR=${WCP_PF_DIR:-${WCP_TMP:-/ramdisk}/mibr-wireless-pf}   # /tmp is /dev/shmem on MU1440: no subdirectories
PF_RULE_PROBE=224.0.0.251
PF_UP_ANCHOR=mibr_uplink
PF_UP_RULES=$PF_DIR/mibr_uplink.rules
PF_WL_ANCHOR=mibr_wlan
PF_WL_RULES=$PF_DIR/mibr_wlan.rules
WPA_CLI=${WCP_WPA_CLI:-wpa_cli}                       # option wlansim: the unit's wpa_supplicant client (output lines carry a "HH:MM:SS.mmm: " prefix)
DHCPC=${WCP_DHCP_CLIENT:-dhcp.client}
NETSTAT=${WCP_NETSTAT:-netstat}
WPA_CONF=${WCP_WPA_CONF:-/ramdisk/wpa_supplicant.conf}   # OEM-written, read only (first network block)
PFW_INT=${WCP_PFW_INTERVAL:-20}
SW_INT=${WCP_STATUS_INTERVAL:-5}                      # status refresh step of the watcher (the menu trusts a file only while it is younger than 20 s)
DIOLOG=${WCP_DIO_LOG:-$T/mibr-wireless-dio.log}       # log of the payload chain (the daemon writes its session lines here), RAM
PEERNAMES=${WCP_PEER_NAMES:-$PERSIST/wireless_peer_names.conf}   # daemon: bt:<MAC><TAB><phone name>
HOOK_ENV=${WCP_HOOK_ENV:-/tmp/mibr-wireless.env}   # read by the wireless hook (whitelisted names only), always RAM, not $T
ZOOM_MARK=${WCP_ZOOM_MARK:-/tmp/mibr-alt111-zoom-v1.enabled}    # opt-in marker of libmibr_carplay111 (always RAM, not $T)

LOCK=$T/mibr-wireless.lock
RCLOCK=$T/mibr-wireless.reconcile.lock
STATUSF=${WCP_STATUS_FILE:-$T/mibr-wireless.status}
G2STATUS=${WCP_G2_STATUS:-$T/mibr-alt111-gen2.status}   # altScreen library status (see status_sync)
LOGF=$T/mibr-wireless.log
DIOPID=${WCP_DIO_PID:-$T/mibr-wireless-dio.pid}
RGIPID=${WCP_RGI_PID:-$T/mibr-wireless-rgi.pid}
PFWPID=${WCP_PFW_PID:-$T/mibr-wireless-pfwatch.pid}
SWPID=${WCP_SW_PID:-$T/mibr-wireless-statuswatch.pid}   # beta8: own status writer, independent of the pf-watch loop
PFAPPLIED=$T/mibr-wireless-pf.applied
WLSID=$T/mibr-wireless-wlansim.id                       # wpa_supplicant network id added by this script (RAM)
WLSDHCP=$T/mibr-wireless-wlansim-dhcp.pid               # our dhcp.client (RAM)
ZOOMFLAG=$T/mibr-wireless-zoom.armed     # exists only while THIS script created $ZOOM_MARK
FPSFLAG=$T/mibr-wireless-fps.armed       # exists only while THIS script created $HOOK_ENV
DIOWAIT=${WCP_DIO_STOP_WAIT:-40}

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
        lteopen) OPT_FILE=wireless-lteopen.conf; OPT_MAGIC=MIBR_WIRELESS_LTEOPEN/1; OPT_ALLOWED="on off"; OPT_DEFAULT=on ;;
        wlansim) OPT_FILE=wireless-wlansim.conf; OPT_MAGIC=MIBR_WIRELESS_WLANSIM/1; OPT_ALLOWED="on off"; OPT_DEFAULT=off ;;
        follow) OPT_FILE=wireless-follow.conf; OPT_MAGIC=MIBR_WIRELESS_FOLLOW/1; OPT_ALLOWED="on off"; OPT_DEFAULT=on ;;
        rearm) OPT_FILE=wireless-rearm.conf; OPT_MAGIC=MIBR_WIRELESS_REARM/1; OPT_ALLOWED="on off"; OPT_DEFAULT=on ;;
        altscreen) OPT_FILE=wireless-altscreen.conf; OPT_MAGIC=MIBR_WIRELESS_ALTSCREEN/1; OPT_ALLOWED="on off"; OPT_DEFAULT=off ;;
        fps) OPT_FILE=wireless-fps.conf; OPT_MAGIC=MIBR_WIRELESS_FPS/1; OPT_ALLOWED="30 60"; OPT_DEFAULT=30 ;;
        zoom) OPT_FILE=wireless-zoom.conf; OPT_MAGIC=MIBR_WIRELESS_ZOOM/1; OPT_ALLOWED="on off"; OPT_DEFAULT=off ;;
        hookmode) OPT_FILE=wireless-hookmode.conf; OPT_MAGIC=MIBR_WIRELESS_HOOKMODE/1; OPT_ALLOWED="hybrid gate"; OPT_DEFAULT=hybrid ;;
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
    case "$_sv" in ""|*[!a-z0-9]*) return 0 ;; esac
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
    if alive "$DIOPID"; then _wp=$(pid_of "$DIOPID"); fi
    { echo "state=$_ws"; echo "phase=$_wph"; echo "phone=$_wn"; echo "channel=$_wc"; echo "receiver_pid=$_wp"
      echo "backend=$BACKEND"; echo "capabilities=$BACKEND_CAPS"; echo "last_error=$_we"; } > "$STATUSF.tmp.$$" 2>/dev/null \
        && { mv -f "$STATUSF.tmp.$$" "$STATUSF" 2>/dev/null || { cat "$STATUSF.tmp.$$" > "$STATUSF" 2>/dev/null; rm -f "$STATUSF.tmp.$$" 2>/dev/null; }; } || rm -f "$STATUSF.tmp.$$" 2>/dev/null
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
put_marker(){ echo "$2" > "$1.tmp" 2>/dev/null && { mv -f "$1.tmp" "$1" 2>/dev/null || { cat "$1.tmp" > "$1" 2>/dev/null; rm -f "$1.tmp"; }; }; }   # MMX /tmp is /dev/shmem: no rename there, copy in place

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
REQUIRED="bin/wireless-dio-ctl bin/wireless-daemon bin/wireless-autoconf lib/libcarplay_hook.so btstack/btstack.patched btstack/btstack.stock.sha256 btstack/btstack.patched.sha256"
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
    # every file the payload put into bin/ and lib/ (programs, scripts, the optional AAC plugin) must be listed and verified;
    # the shell runtime of this repository (mibr-wireless*.ksh, mibr-wireless-pf.awk) is not payload
    for _of in "$ROOT"/bin/* "$ROOT"/lib/*; do
        [ -f "$_of" ] || continue
        _rel=${_of#"$ROOT"/}
        case "$_rel" in bin/mibr-wireless*.ksh|bin/mibr-wireless-pf.awk) continue ;; esac
        case "$_listed" in *" $_rel "*) ;; *) PAYLOAD_ERR=PAYLOAD_UNLISTED_FILE; return 1 ;; esac
    done
    # the same for the optional SI payload (si/, si/norearm/): everything there is listed and verified
    for _of in "$ROOT"/si/* "$ROOT"/si/norearm/*; do
        [ -f "$_of" ] || continue
        _rel=${_of#"$ROOT"/}
        case "$_listed" in *" $_rel "*) ;; *) PAYLOAD_ERR=PAYLOAD_UNLISTED_FILE; return 1 ;; esac
    done
    [ -x "$DIOCTL" ] && [ -x "$DAEMON" ] && [ -x "$AUTOCONF" ] && [ -x "$BTSTACK_PATCHED" ] || { PAYLOAD_ERR=PAYLOAD_NOT_EXECUTABLE; return 1; }
    [ "$(first_token "$BTDIR/btstack.patched.sha256")" = "$(sha_of "$BTSTACK_PATCHED")" ] || { PAYLOAD_ERR=PATCHED_HASH_MISMATCH; return 1; }
    return 0
}
# stock_btstack_ok: the OEM btstack on the unit is the build the patched copy was made from.
stock_btstack_ok(){
    _sh=$(first_token "$BTDIR/btstack.stock.sha256")
    [ -n "$_sh" ] && [ "$(sha_of "$STOCK_BTSTACK")" = "$_sh" ]
}
payload_present(){ [ -e "$MANIFEST" ] || [ -e "$DAEMON" ] || [ -e "$HOOK" ] || [ -e "$BTSTACK_PATCHED" ]; }
# stock_si_ok: the OEM smartphone_integrator on the unit is the build the patched copies were made from (needs si/si.stock.sha256).
stock_si_ok(){
    _sh=$(first_token "$SIDIR/si.stock.sha256")
    [ -n "$_sh" ] && [ "$(sha_of "$STOCK_SI")" = "$_sh" ]
}
# ---- SI mode decision: the wrapper is the single source of truth ----
# si_decide: SI_MODE=armed|stock, SI_WHY (the wrapper's word); returns 0 when armed. No wrapper = stock (standalone chain).
si_decide(){
    SI_MODE=stock; SI_WHY=no-wrapper
    [ -r "$SIWRAP" ] || return 1
    _sd=$(LD_PRELOAD= "$SHELLX" "$SIWRAP" --decide 2>/dev/null)
    case "$_sd" in
        "armed rearm"|"armed norearm") SI_MODE=armed; SI_WHY=${_sd#armed }; return 0 ;;
        "stock "*) SI_WHY=${_sd#stock } ;;
        *) SI_WHY=wrapper-error ;;
    esac
    return 1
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
# policy_known: every known=<key> value of the policy file, one per line (the daemon appends the phones it connected).
policy_known(){
    [ -r "$POLICY" ] || return 0
    while IFS= read -r _pl || [ -n "$_pl" ]; do
        case "$_pl" in known=*) echo "${_pl#*=}" ;; esac
    done < "$POLICY"
}
b01(){ if [ "$1" = on ]; then echo 1; else echo 0; fi; }
# render_policy: policy.conf from the option files and the menu switch. last_used is carried over unchanged (the
# daemon owns it); anything but plain token characters in it is dropped. Needs $PERSIST writable (caller: wr_begin).
render_policy(){
    _last=$(policy_get last_used)
    case "$_last" in *[!A-Za-z0-9_.:-]*) _last= ;; esac
    [ ${#_last} -le 64 ] || _last=
    _known=$(policy_known)   # filtered per line below; the daemon owns known= like last_used
    sw_read
    _sp=$(opt_get speed); case "$_sp" in veryslow) _si=0 ;; slow) _si=1 ;; fast) _si=3 ;; *) _si=2 ;; esac
    _dg=$(opt_get debug); case "$_dg" in normal) _di=1 ;; intense) _di=2 ;; *) _di=0 ;; esac
    mkdir -p "$PERSIST" "$PEERDIR" 2>/dev/null
    [ -d "$PEERDIR" ] || return 1
    # the hook's pairing store needs owner = euid and no group/other bits on BOTH directories, else EACCES (status=13) and
    # every CarPlay connection is refused: tighten on every render, also for directories that already exist
    chmod 700 "$PERSIST" "$PEERDIR" 2>/dev/null || note "policy: chmod 0700 of the pairing directories failed"
    { echo "# rendered by mibr-wireless.ksh from the menu options; last_used belongs to the daemon"
      echo "last_used=$_last"
      echo "$_known" | while IFS= read -r _kn; do
          case "$_kn" in ''|*[!A-Za-z0-9_.:-]*) continue ;; esac
          [ ${#_kn} -le 64 ] && echo "known=$_kn"
      done
      echo "wireless_carplay=$(b01 "$SW_VAL")"
      echo "usb_carplay=$(b01 "$(opt_get usb)")"
      echo "auto_connect=$(b01 "$(opt_get auto)")"
      echo "console_keys=$(b01 "$(opt_get keys)")"
      echo "touchpad_mode=$(opt_get padmode)"
      echo "cursor_speed=$_si"
      echo "wifi_internet=$(b01 "$(opt_get internet)")"
      echo "wifi_follow_client=$(b01 "$(opt_get follow)")"
      echo "si_usb_rearm=$(b01 "$(opt_get rearm)")"
      echo "wireless_altscreen=$(b01 "$(opt_get altscreen)")"
      echo "wireless_zoom=$(b01 "$(opt_get zoom)")"
      echo "debug_level=$_di"; } > "$POLICY.tmp.$$" 2>/dev/null && mv -f "$POLICY.tmp.$$" "$POLICY" 2>/dev/null \
        || { rm -f "$POLICY.tmp.$$" 2>/dev/null; return 1; }
    return 0
}

# ---- packet filter: the phone on the hotspot must reach the receiver (live ruleset only, no file is ever written) ----
# The stock firewall blocks WLAN-to-WLAN traffic ("block in quick on $wlan_if ... to ($wlan_if)"), which stops the phone from
# reaching the receiver and from seeing its mDNS announcements. On the MU1440 /etc/pf*.conf is served from /mnt/system/etc
# (flash, read-only), so nothing can or must be written there: PF_ETC is only the SOURCE. The transform
# (mibr-wireless-pf.awk, mode add) turns the stock profile that is live into $PF_DIR/<profile>.new (RAM), which is syntax
# checked (pfctl -nf) and loaded (pfctl -f). A reboot or a data-profile switch (the connection manager runs pfctl -f /etc/pf.X.conf)
# is the stock ruleset again, so a small background watcher (pf-watch, every PFW_INT seconds while the module is on) applies the
# allowances again. Disabling stops the watcher and loads the stock profile.
# All failures are soft: the module starts anyway, the firewall stays (or returns to) stock, the reason is in the log.
# pf_profile: the profile file the live ruleset came from ("pf.conf" without an external interface in the ALTQ list);
# empty when the answer is unclear (pfctl fails, or several external interfaces) - then nothing is loaded.
pf_profile(){
    _pq=$("$PFCTL" -s queue 2>/dev/null) || { echo; return 1; }
    _pn=0; _pp=pf.conf
    case "$_pq" in *"altq on ppp0 "*) _pp=pf.ppp0.conf; _pn=$((_pn+1)) ;; esac
    case "$_pq" in *"altq on ecm0 "*) _pp=pf.ecm0.conf; _pn=$((_pn+1)) ;; esac
    case "$_pq" in *"altq on mlan0 "*) _pp=pf.mlan0.conf; _pn=$((_pn+1)) ;; esac
    [ "$_pn" -le 1 ] && echo "$_pp" || echo
}
# pf_wl_wanted: the wireless module is on (uap0 allowances). pf_up_wanted PROFILE: the LTE option is on and the profile has the
# OEM anchor the reference goes in front of (a profile without it stays untouched). pf_wanted: either of the two.
pf_wl_wanted(){ marker_on "$M_A"; }
pf_dns_ok(){
    [ -n "$1" ] && [ -r "$PF_ETC/$1" ] || return 1
    grep -Eq '^[[:space:]]*anchor[[:space:]]+dns_data([[:space:]]|$)' "$PF_ETC/$1" 2>/dev/null
}
pf_up_wanted(){ [ "$(opt_get lteopen)" = on ] || return 1; pf_dns_ok "$1"; }
# pf_wlan_wanted PROFILE: option wlansim is on and the profile has the OEM anchor (reference mibr_wlan goes in front of it).
pf_wlan_wanted(){ [ "$(opt_get wlansim)" = on ] || return 1; pf_dns_ok "$1"; }
pf_wanted(){ _pwp=$(pf_profile); pf_wl_wanted || pf_up_wanted "$_pwp" || pf_wlan_wanted "$_pwp"; }
# pf_opt_wanted: any of the options is on at all (decides whether the watcher runs; pf_wanted decides whether there is anything to load).
pf_opt_wanted(){ pf_wl_wanted || [ "$(opt_get lteopen)" = on ] || [ "$(opt_get wlansim)" = on ]; }
# pf_main_ok PROFILE: the loaded main ruleset holds what is wanted: the uap0 rules when the module is on, the anchor
# reference exactly when the LTE option applies.
pf_main_ok(){
    _mr=$("$PFCTL" -s rules 2>/dev/null)
    if pf_wl_wanted; then case "$_mr" in *"$PF_RULE_PROBE"*) ;; *) return 1 ;; esac; fi
    case "$_mr" in *"anchor \"$PF_UP_ANCHOR\""*) _mu=1 ;; *) _mu=0 ;; esac
    if pf_up_wanted "$1"; then [ "$_mu" = 1 ] || return 1; else [ "$_mu" = 0 ] || return 1; fi
    case "$_mr" in *"anchor \"$PF_WL_ANCHOR\""*) _mw=1 ;; *) _mw=0 ;; esac
    if pf_wlan_wanted "$1"; then [ "$_mw" = 1 ] || return 1; else [ "$_mw" = 0 ] || return 1; fi
    return 0
}
# pf_up_live: the anchor holds the rules (a profile reload by the OEM leaves the reference out and the anchor empty).
pf_up_live(){ "$PFCTL" -a "$PF_UP_ANCHOR" -s rules 2>/dev/null | grep -q "ecm0"; }
# pf_rules_live: 0 when the loaded ruleset is the wanted one (uap0 rules and/or the uplink reference with its rules).
pf_rules_live(){
    _pr=$(pf_profile)
    pf_main_ok "$_pr" || return 1
    if pf_up_wanted "$_pr"; then pf_up_live || return 1; fi
    return 0
}
# pf_ours_present: anything of ours is in the live ruleset (either marker).
pf_ours_present(){
    _po=$("$PFCTL" -s rules 2>/dev/null)
    case "$_po" in *"$PF_RULE_PROBE"*|*"anchor \"$PF_UP_ANCHOR\""*|*"anchor \"$PF_WL_ANCHOR\""*) return 0 ;; esac
    return 1
}
# pf_load_uplink: the four rules of the anchor (DNS, web, tailnet/STUN, tailnet direct from source port 41641), written to RAM, syntax checked, loaded.
pf_load_uplink(){
    {
        echo 'pass out quick on ecm0 proto { tcp, udp } from (ecm0) to any port 53 keep state'
        echo 'pass out quick on ecm0 proto tcp from (ecm0) to any port { 80, 443 } keep state'
        echo 'pass out quick on ecm0 proto udp from (ecm0) to any port { 3478, 41641 } keep state'
        # Tailscale sends direct pings from the fixed source port 41641 to arbitrary mapped destination ports (EHOSTUNREACH -> DERP without this).
        echo 'pass out quick on ecm0 proto udp from (ecm0) port 41641 to any keep state'
    } > "$PF_UP_RULES" 2>/dev/null || { PF_RESULT=PF_UPLINK_WRITE_FAILED; return 1; }
    "$PFCTL" -nf "$PF_UP_RULES" >/dev/null 2>&1 || { PF_RESULT=PF_UPLINK_SYNTAX_FAILED; return 1; }
    "$PFCTL" -a "$PF_UP_ANCHOR" -f "$PF_UP_RULES" >/dev/null 2>&1 || { PF_RESULT=PF_UPLINK_LOAD_FAILED; return 1; }
    return 0
}
# pf_load_profile PROFILE: transform the stock profile, syntax check, load. Sets PF_RESULT on failure; a failed load puts the stock profile back.
pf_load_profile(){
    _pl=$1
    [ -r "$PF_ETC/$_pl" ] || { PF_RESULT=PF_PROFILE_MISSING; return 1; }
    _pv=
    if pf_up_wanted "$_pl"; then _pv="-v uplink=1"; fi
    if pf_wlan_wanted "$_pl"; then _pv="$_pv -v wlan=1"; fi
    if pf_wl_wanted; then _pw=; else _pw="-v wl=0"; fi
    "$AWKBIN" -v mode=add $_pv $_pw -f "$PF_AWK" "$PF_ETC/$_pl" > "$PF_DIR/$_pl.new" 2>/dev/null || { PF_RESULT=PF_PATTERN_MISMATCH; return 1; }
    # the syntax check is done on the live profile only: the other profiles name interfaces that need not exist now
    "$PFCTL" -nf "$PF_DIR/$_pl.new" >/dev/null 2>&1 || { PF_RESULT=PF_SYNTAX_FAILED; return 1; }
    if "$PFCTL" -f "$PF_DIR/$_pl.new" >/dev/null 2>&1; then return 0; fi
    "$PFCTL" -f "$PF_ETC/$_pl" >/dev/null 2>&1
    PF_RESULT=PF_LOAD_FAILED; return 1
}
# pf_apply: what is wanted in (uap0 allowances and/or the LTE anchor). PF_RESULT: PF_APPLIED, PF_ALREADY or a failure token (the live ruleset stays or returns to stock).
pf_apply(){
    PF_RESULT=
    pf_wanted || { PF_RESULT=PF_NOT_WANTED; return 1; }
    [ -x "$PFCTL" ] || { PF_RESULT=PF_NO_PFCTL; return 1; }
    [ -x "$AWKBIN" ] && [ -r "$PF_AWK" ] || { PF_RESULT=PF_NO_AWK; return 1; }
    if pf_rules_live; then PF_RESULT=PF_ALREADY; echo 1 > "$PFAPPLIED" 2>/dev/null; return 0; fi
    mkdir -p "$PF_DIR" 2>/dev/null && chmod 700 "$PF_DIR" 2>/dev/null || { PF_RESULT=PF_NO_WORKDIR; return 1; }
    _pa=$(pf_profile)
    [ -n "$_pa" ] || { PF_RESULT=PF_PROFILE_UNCLEAR; return 1; }
    if pf_main_ok "$_pa"; then :
    else
        pf_load_profile "$_pa" || return 1
        echo 1 > "$PFAPPLIED" 2>/dev/null
        # a profile switch between the decision and the load is followed once
        _pb=$(pf_profile)
        if [ -n "$_pb" ] && [ "$_pb" != "$_pa" ]; then
            pf_load_profile "$_pb" || return 1
            _pa=$_pb
        fi
    fi
    if pf_up_wanted "$_pa"; then
        pf_load_uplink || { note "pf: $PF_RESULT"; return 1; }
        echo 1 > "$PFAPPLIED" 2>/dev/null
    else
        "$PFCTL" -a "$PF_UP_ANCHOR" -F rules >/dev/null 2>&1
    fi
    if pf_rules_live; then PF_RESULT=PF_APPLIED; return 0; fi
    _pc=$(pf_profile); [ -n "$_pc" ] || _pc=pf.conf
    "$PFCTL" -f "$PF_ETC/$_pc" >/dev/null 2>&1
    "$PFCTL" -a "$PF_UP_ANCHOR" -F rules >/dev/null 2>&1
    "$PFCTL" -a "$PF_WL_ANCHOR" -F rules >/dev/null 2>&1
    PF_RESULT=PF_NOT_EFFECTIVE; return 1
}
# pf_watch_*: background watcher (subcommand pf-watch). Detached like wireless-dio-ctl; one instance (pid file + kill -0).
pf_watch_running(){ alive "$PFWPID"; }
pf_tools_ok(){ [ -x "$PFCTL" ] && [ -x "$AWKBIN" ] && [ -r "$PF_AWK" ]; }
pf_watch_start(){
    if pf_watch_running; then return 0; fi
    rm -f "$PFWPID" 2>/dev/null
    ( trap '' HUP; LD_PRELOAD= exec "$SHELLX" "$SELF" pf-watch </dev/null >/dev/null 2>&1 ) &
    echo $! > "$PFWPID" 2>/dev/null
    note "pf-watch: started pid=$(pid_of "$PFWPID")"
    return 0
}
pf_watch_stop(){
    [ -e "$PFWPID" ] || return 0
    stop_pid "$PFWPID"
    note "pf-watch: stopped"
    return 0
}
# beta8 status-watch: the status writer runs in its OWN detached loop (subcommand status-watch, pid file $SWPID). Before, it was
# one step of the pf-watch loop behind pf_wl_wanted and in front of pfctl/awk/uaputl/chain-restart work, so a slow or blocked
# step there (or a watcher that was not the one named by $PFWPID) froze the file at starting/bluetooth. Every start and every
# state change is logged ("status: ..."), and the loop leaves a "status-watch: started/ended" trace.
status_watch_running(){ alive "$SWPID"; }
status_watch_start(){
    if status_watch_running; then return 0; fi
    rm -f "$SWPID" 2>/dev/null
    ( trap '' HUP; LD_PRELOAD= exec "$SHELLX" "$SELF" status-watch </dev/null >/dev/null 2>&1 ) &
    echo $! > "$SWPID" 2>/dev/null
    note "status-watch: started pid=$(pid_of "$SWPID")"
    return 0
}
status_watch_stop(){
    [ -e "$SWPID" ] || return 0
    stop_pid "$SWPID"
    note "status-watch: stopped"
    return 0
}
# status_watch_loop: ends by itself when the pid file no longer names this process or the module is off.
# beta9: plain foreground sleep. The earlier "sleep & wait $!" hung on the unit (ksh in SIGSUSPEND with no child, status file frozen
# at boot): the TERM trap now runs when the sleep returns (at most one interval later).
sw_state(){
    _ws=; _wp=
    if [ -r "$STATUSF" ]; then
        while IFS= read -r _wl || [ -n "$_wl" ]; do
            case "$_wl" in state=*) _ws=${_wl#state=} ;; phase=*) _wp=${_wl#phase=} ;; esac
        done < "$STATUSF"
    fi
    echo "${_ws:--}/${_wp:--}"
}
status_watch_loop(){
    _me=$$; _swl=; _swn=0
    case "$SW_INT" in ""|*[!0-9]*|0) SW_INT=5 ;; esac
    case "$PFW_INT" in ""|*[!0-9]*|0) PFW_INT=20 ;; esac
    [ "$PFW_INT" -lt "$SW_INT" ] && SW_INT=$PFW_INT   # same step as before the split: the status is never older than a follow tick needs
    _swhb=$((60 / SW_INT)); [ "$_swhb" -ge 1 ] || _swhb=1
    trap 'exit 0' TERM INT
    note "status-watch: running pid=$_me interval=$SW_INT"
    while :; do
        status_sync
        _swc=$(sw_state)
        if [ "$_swc" != "$_swl" ]; then note "status-watch: state=$_swc"; _swl=$_swc; _swn=0
        else _swn=$((_swn+1)); [ "$_swn" -ge "$_swhb" ] && { note "status-watch: heartbeat state=$_swc"; _swn=0; }; fi
        sleep "$SW_INT"
        [ "$(pid_of "$SWPID")" = "$_me" ] || break
        pf_wl_wanted || break
    done
    note "status-watch: ended"
    [ "$(pid_of "$SWPID")" = "$_me" ] && rm -f "$SWPID" 2>/dev/null
    exit 0
}
# status_sync: keeps the status file true while the chain lives (the payload daemon only logs, it does not write the file).
# One awk pass over the chain log ($DIOLOG) gives the last known session stage; the file is rewritten (tmp + rename) every
# step so its mtime stays fresh for the menu. Mapping, last matching line wins:
#   "generation N: Streaming"                      -> state=connected phase=streaming
#   "generation N: Connecting"                     -> state=starting  phase=session
#   "generation N: Waiting|Draining|Ended|..."     -> state=ready
#   "[iap-tunnel] authenticated"                   -> state=starting  phase=iap2 (never downgrades connected)
#   "... wireless ready"                           -> state=ready (never downgrades connected)
# phone: name from the daemon's peer-name store for the peer of the session (peer=bt:<MAC> of the bridge line, else last_used);
# without a stored name "iPhone ..XX:XX" (last two address bytes only). channel: "WiFi config (ch=N)" of the iAP2 answer,
# else the uap0 channel. A dead chain becomes error DIO_STOPPED (and recovers when the chain is back); "stopped" is final.
status_sync(){
    _sfs=; _sfe=
    if [ -r "$STATUSF" ]; then
        while IFS= read -r _sfl || [ -n "$_sfl" ]; do
            case "$_sfl" in state=*) _sfs=${_sfl#state=} ;; last_error=*) _sfe=${_sfl#last_error=} ;; esac
        done < "$STATUSF"
    fi
    [ "$_sfs" = stopped ] && return 0
    [ "$_sfs" = error ] && [ -n "$_sfe" ] && [ "$_sfe" != DIO_STOPPED ] && return 0
    if ! dio_running; then
        [ "$_sfs" = error ] || { note "status: chain not running"; write_status error "" DIO_STOPPED; }
        return 0
    fi
    # beta5 car test: the file stayed starting/bluetooth while the log said "generation 3: Streaming". The awk pass of that version
    # is gone: no dependency on awk (library path of a detached watcher, awk build) - grep picks the stage lines, ksh reads them.
    _sst=starting; _sph=bluetooth; _spk=; _sch=
    if [ -r "$DIOLOG" ]; then
        _sfl2=$STATUSF.lines.$$
        grep -E '\[wireless-recovery\] generation [0-9]+: |\[iap-tunnel\] authenticated|wireless ready|WiFi config \(ch=[0-9]+\)|peer=(Some\(")?bt:[0-9A-Fa-f:]+' "$DIOLOG" > "$_sfl2" 2>/dev/null
        _sx=; _sy=; _sch=; _spk=
        while IFS= read -r _ll || [ -n "$_ll" ]; do
            case "$_ll" in
                *"[wireless-recovery] generation "[0-9]*": Streaming"*) _sx=connected; _sy=streaming; continue ;;
                *"[wireless-recovery] generation "[0-9]*": Connecting"*) _sx=starting; _sy=session; continue ;;
                *"[wireless-recovery] generation "[0-9]*": "[WDERBU]*) _sx=ready; _sy=; continue ;;
                *"[iap-tunnel] authenticated"*) [ "$_sx" = connected ] || { _sx=starting; _sy=iap2; } ;;
                *"wireless ready"*) [ "$_sx" = connected ] || { _sx=ready; _sy=; } ;;
            esac
            case "$_ll" in
                *"WiFi config (ch="[0-9]*)
                    _c=${_ll#*"(ch="}; _c=${_c%%[!0-9]*}; _sch=$_c ;;
            esac
            case "$_ll" in
                *"peer=Some(\"bt:"[0-9A-Fa-f]*)
                    _c=${_ll#*"peer=Some(\"bt:"}; _c=${_c%%[!0-9A-Fa-f:]*}; _spk=${_c%"${_c#?????????????????}"} ;;
                *"peer=bt:"[0-9A-Fa-f]*)
                    _c=${_ll#*"peer=bt:"}; _c=${_c%%[!0-9A-Fa-f:]*}; _spk=${_c%"${_c#?????????????????}"} ;;
            esac
        done < "$_sfl2"
        rm -f "$_sfl2" 2>/dev/null
        _sr="$_sx|$_sy|$_spk|$_sch"
        _sx=${_sr%%|*}; _sr=${_sr#*|}
        _sy=${_sr%%|*}; _sr=${_sr#*|}
        _spk=${_sr%%|*}; _sch=${_sr#*|}
        if [ -n "$_sx" ]; then _sst=$_sx; _sph=$_sy; fi
    fi
    # beta10.1 (hybrid): a second, log-independent witness for "streaming": the altScreen library rewrites its status file every
    # 250 ms while a session is shown (command_ready=1, config_valid=1). Counted only when the file is newer than the end of the
    # previous sync tick (a stale file of an ended session never counts).
    if [ "$_sst" != connected ] && [ -r "$G2STATUS" ] && [ "$G2STATUS" -nt "$STATUSF.tick" ]; then
        _g1=0; _g2=0
        while IFS= read -r _gl || [ -n "$_gl" ]; do
            case "$_gl" in command_ready=1) _g1=1 ;; config_valid=1) _g2=1 ;; esac
        done < "$G2STATUS"
        if [ "$_g1$_g2" = 11 ]; then _sst=connected; _sph=streaming; fi
    fi
    : > "$STATUSF.tick" 2>/dev/null
    _sname=
    if [ "$_sst" = connected ]; then
        [ -n "$_spk" ] || { _spk=$(policy_get last_used); _spk=${_spk#bt:}; }
        if [ -n "$_spk" ] && [ -r "$PEERNAMES" ]; then
            while IFS= read -r _nl || [ -n "$_nl" ]; do
                case "$_nl" in
                    "bt:$_spk"?*) _nn=${_nl#*"	"}; [ "$_nn" != "$_nl" ] && _sname=$_nn ;;
                esac
            done < "$PEERNAMES"
        fi
        if [ -z "$_sname" ] && [ -n "$_spk" ]; then _sname="iPhone ..${_spk#*:*:*:*:}"; fi
        case "$_sch" in *[!0-9]*) _sch= ;; esac
        if [ -z "$_sch" ] && [ -x "$UAPUTL" ] && uap_info && [ "$UAP_STATE" = started ]; then _sch=$UAP_CHAN; fi
    else
        _sch=
    fi
    [ "$_sfs" = "$_sst" ] || note "status: ${_sfs:-none} -> $_sst${_sph:+ ($_sph)}"
    write_status "$_sst" "$_sph" "" "$_sname" "$_sch"
    return 0
}
# pf_watch_loop: ends by itself when the pid file no longer names this process. It runs while the wireless module OR the LTE option
# is on; with both off it puts the stock ruleset back and ends. Logs only on a state change.
pf_watch_loop(){
    _me=$$; _last=; _tick=0
    case "$SW_INT" in ""|*[!0-9]*|0) SW_INT=5 ;; esac
    case "$PFW_INT" in ""|*[!0-9]*|0) PFW_INT=20 ;; esac
    [ "$PFW_INT" -lt "$SW_INT" ] && SW_INT=$PFW_INT
    _per=$((PFW_INT / SW_INT)); [ "$_per" -ge 1 ] || _per=1
    trap 'exit 0' TERM INT
    while :; do
        sleep "$SW_INT"
        [ "$(pid_of "$PFWPID")" = "$_me" ] || break
        if pf_wl_wanted; then rgi_respawn_check; fi
        _tick=$((_tick+1)); [ "$_tick" -ge "$_per" ] || continue
        _tick=0
        if pf_wl_wanted; then follow_tick; fi
        pf_tools_ok || continue
        wlan_tick
        if ! pf_opt_wanted; then
            # both options off (the menu wrote the switch files): stock again, then the watcher ends (a later "on" takes effect
            # with the next boot or "set lteopen on", like every wireless option)
            pf_stock_back && note "pf-watch: nothing wanted, stock restored"
            break
        fi
        if ! pf_wanted; then
            # the LTE option alone and a profile without the OEM dns_data anchor: nothing to load, keep watching the profile
            pf_stock_back; continue
        fi
        if pf_rules_live; then
            [ "$_last" = live ] || { note "pf-watch: rules live"; _last=live; }
            continue
        fi
        [ "$_last" = lost ] || { note "pf-watch: rules not loaded, applying again"; _last=lost; }
        if pf_apply; then note "pf-watch: $PF_RESULT"; _last=live
        elif [ "$_last" != "fail:$PF_RESULT" ]; then note "pf-watch: $PF_RESULT"; _last="fail:$PF_RESULT"; fi
    done
    [ "$(pid_of "$PFWPID")" = "$_me" ] && rm -f "$PFWPID" 2>/dev/null
    exit 0
}
# pf_stock_back: the stock profile is loaded again and the anchor emptied (only when something of ours is live).
pf_stock_back(){
    [ -x "$PFCTL" ] || return 0
    pf_ours_present || return 0
    _pa=$(pf_profile); [ -n "$_pa" ] || _pa=pf.conf
    if "$PFCTL" -f "$PF_ETC/$_pa" >/dev/null 2>&1; then
        "$PFCTL" -a "$PF_UP_ANCHOR" -F rules >/dev/null 2>&1
        "$PFCTL" -a "$PF_WL_ANCHOR" -F rules >/dev/null 2>&1
        PF_RESULT=PF_RESTORED; note "pf: $PF_RESULT"
    else PF_RESULT=PF_RESTORE_FAILED; note "pf: $PF_RESULT (the next stock profile load is stock)"; return 1; fi
    return 0
}
# pf_restore: watcher stopped, stock profile loaded when our rules are live. Silent no-op while nothing was ever applied.
pf_restore(){
    PF_RESULT=
    pf_watch_stop
    wlan_release
    [ -f "$PFAPPLIED" ] || return 0
    rm -f "$PFAPPLIED" 2>/dev/null
    pf_stock_back
}
# lte_boot: the LTE option alone (wireless off): apply and keep the watcher. Silent no-op while the option is off.
lte_boot(){
    [ "$(opt_get lteopen)" = on ] || [ "$(opt_get wlansim)" = on ] || return 0
    if pf_apply; then note "pf: $PF_RESULT"; else note "pf: $PF_RESULT (LTE internet for nav/Earth not opened)"; fi
    pf_watch_start
    return 0
}

# ---- option wlansim: WLAN (mlan0) alongside the SIM (ecm0) ----
# Proven on the unit 2026-12-08: with LTE up the OEM connectionmanager removes the home network from wpa_supplicant and the HMI
# refuses WLAN; a network added by hand (first block of the OEM-written $WPA_CONF) connects and stays, dhcp.client -R -n gives
# an address without touching the default route (ecm0) or /tmp/dhcp.resolv.conf. Rules of the anchor mibr_wlan send traffic
# that binds to the mlan0 address out through mlan0. Per pf-watch tick (wlan_tick): add network, start dhcp, load anchor;
# hand everything back (wlan_release) when the SIM address goes, the option goes off, or the module stops. Never touches uap0.
# wpa_cli prefixes every output line with a timestamp: wpa_out strips it. The psk is passed to wpa_cli only, never logged.
wpa_out(){ "$WPA_CLI" -i mlan0 "$@" 2>/dev/null | "$AWKBIN" '{ sub(/^[0-9:.]+: */, ""); print }'; }
wpa_state(){ wpa_out status | "$AWKBIN" -F'wpa_state=' 'NF>1 { print $2; exit }'; }
# if_addr IF: first usable IPv4 address of the interface (empty if none; 0.0.0.0 is the not yet configured state of dhcp.client)
if_addr(){ "$IFCONFIG" "$1" 2>/dev/null | "$AWKBIN" '$1=="inet" && $2!="0.0.0.0" { print $2; exit }'; }
# ecm_real: the SIM link has a real address (10.64.64.64 is the placeholder of the modem link)
ecm_real(){ _ea=$(if_addr ecm0); [ -n "$_ea" ] && [ "$_ea" != 10.64.64.64 ]; }
wl_netpresent(){ [ -n "$1" ] && wpa_out list_networks | "$AWKBIN" -v id="$1" '$1==id { f=1 } END { exit !f }'; }
# wl_gateway: default route via mlan0 (netstat -rn) when there is one; the DHCP client with -R sets none, so otherwise the .1 of the
# /24 of mlan0 (the router of the proven setup 192.168.20.1; the lease file is not known on the unit)
wl_gateway(){
    _wg=$("$NETSTAT" -rn 2>/dev/null | "$AWKBIN" '$1=="default" && $NF=="mlan0" { print $2; exit }')
    if [ -z "$_wg" ]; then
        _wa=$(if_addr mlan0)
        case "$_wa" in *.*.*.*) _wm=$("$IFCONFIG" mlan0 2>/dev/null | "$AWKBIN" '$1=="inet" && $2!="0.0.0.0" { for (i = 3; i < NF; i++) if ($i == "netmask") { print $(i+1); exit } }')
            case "$_wm" in 0xffffff00|255.255.255.0) _wg=${_wa%.*}.1 ;; esac ;;
        esac
    fi
    case "$_wg" in [0-9]*.[0-9]*.[0-9]*.[0-9]*) echo "$_wg" ;; *) echo ;; esac
}
# wl_conf_field NAME: value of NAME in the first network block of $WPA_CONF, quotes kept as in the file
wl_conf_field(){
    "$AWKBIN" -v k="$1" '/^[ \t]*network[ \t]*=/ { b++ } b==1 { l=$0; sub(/\r$/, "", l); if (match(l, "^[ \t]*" k "[ \t]*=")) { v=substr(l, RLENGTH+1); sub(/[ \t]+$/, "", v); print v; exit } }' "$WPA_CONF" 2>/dev/null
}
wl_add_network(){
    [ -r "$WPA_CONF" ] || { note "wlansim: $WPA_CONF not readable"; return 1; }
    _ws=$(wl_conf_field ssid); _wp=$(wl_conf_field psk); _wk=$(wl_conf_field key_mgmt)
    [ -n "$_ws" ] || { note "wlansim: no ssid in the first network block"; return 1; }
    _wi=$(wpa_out add_network | "$AWKBIN" '/^[0-9]+$/ { print; exit }')
    [ -n "$_wi" ] || { note "wlansim: add_network failed"; return 1; }
    echo "$_wi" > "$WLSID" 2>/dev/null
    "$WPA_CLI" -i mlan0 set_network "$_wi" ssid "$_ws" >/dev/null 2>&1 || note "wlansim: set ssid failed"
    if [ -n "$_wp" ]; then "$WPA_CLI" -i mlan0 set_network "$_wi" psk "$_wp" >/dev/null 2>&1 || note "wlansim: set psk failed"; fi
    if [ -n "$_wk" ]; then "$WPA_CLI" -i mlan0 set_network "$_wi" key_mgmt "$_wk" >/dev/null 2>&1 || note "wlansim: set key_mgmt failed"; fi
    "$WPA_CLI" -i mlan0 enable_network "$_wi" >/dev/null 2>&1 || note "wlansim: enable failed"
    "$WPA_CLI" -i mlan0 select_network "$_wi" >/dev/null 2>&1 || note "wlansim: select failed"
    note "wlansim: network $_wi added ssid=$_ws"
    return 0
}
wl_dhcp_start(){
    ( trap '' HUP; LD_PRELOAD= exec "$DHCPC" -i mlan0 -R -n </dev/null >/dev/null 2>&1 ) &
    echo $! > "$WLSDHCP" 2>/dev/null
    note "wlansim: dhcp.client started pid=$(pid_of "$WLSDHCP")"
}
wl_flush(){ [ -x "$PFCTL" ] && "$PFCTL" -a "$PF_WL_ANCHOR" -F rules >/dev/null 2>&1; return 0; }
# wl_rules_load GW: route-to rule (checked, loaded) into the anchor
wl_rules_load(){
    mkdir -p "$PF_DIR" 2>/dev/null && chmod 700 "$PF_DIR" 2>/dev/null || return 1
    echo "pass out quick on ecm0 route-to (mlan0 $1) from (mlan0) to any keep state" > "$PF_WL_RULES" 2>/dev/null || return 1
    "$PFCTL" -nf "$PF_WL_RULES" >/dev/null 2>&1 || { note "wlansim: rules syntax check failed"; return 1; }
    "$PFCTL" -a "$PF_WL_ANCHOR" -f "$PF_WL_RULES" >/dev/null 2>&1 || { note "wlansim: rules load failed"; return 1; }
    return 0
}
# wlan_release: hand mlan0 back to the OEM (only what this script created; silent no-op without state)
wlan_release(){
    _wid=$(pid_of "$WLSID"); _wdp=$(pid_of "$WLSDHCP")
    [ -n "$_wid" ] || [ -n "$_wdp" ] || [ -e "$WLSID" ] || return 0
    if [ -n "$_wid" ]; then "$WPA_CLI" -i mlan0 remove_network "$_wid" >/dev/null 2>&1; fi
    rm -f "$WLSID" 2>/dev/null
    [ -n "$_wdp" ] && stop_pid "$WLSDHCP"
    wl_flush
    note "wlansim: released (network removed, dhcp.client stopped, anchor flushed)"
    return 0
}
# wlan_tick: one step of the state machine; a no-op (no command at all) with the option off and nothing of ours around
wlan_tick(){
    if [ "$(opt_get wlansim)" != on ]; then wlan_release; return 0; fi
    _wid=$(pid_of "$WLSID")
    if ! ecm_real; then
        wlan_release   # SIM gone: the OEM takes WLAN itself
        return 0
    fi
    _wst=$(wpa_state)
    if [ -n "$_wid" ] && ! wl_netpresent "$_wid"; then
        # removed by somebody else: start over (the dhcp client of that association goes too)
        note "wlansim: network $_wid vanished"
        wlan_release; _wid=
    fi
    if [ -z "$_wid" ]; then
        # a) only while the OEM has not associated by itself
        [ "$_wst" = COMPLETED ] && return 0
        wl_add_network
        return 0
    fi
    [ "$_wst" = COMPLETED ] || { wl_flush; return 0; }
    _wa=$(if_addr mlan0)
    if [ -z "$_wa" ]; then
        # b) associated, no address
        alive "$WLSDHCP" || wl_dhcp_start
        wl_flush
        return 0
    fi
    # c) address and gateway: anchor rules (the reference is in the main ruleset when the profile allows it)
    _wgw=$(wl_gateway)
    [ -n "$_wgw" ] || return 0
    pf_tools_ok || return 0
    case "$("$PFCTL" -s rules 2>/dev/null)" in *"anchor \"$PF_WL_ANCHOR\""*) ;; *) return 0 ;; esac
    if ! "$PFCTL" -a "$PF_WL_ANCHOR" -s rules 2>/dev/null | grep -q "mlan0 $_wgw"; then
        if wl_rules_load "$_wgw"; then note "wlansim: anchor loaded mlan0=$_wa gw=$_wgw"; fi
    fi
    return 0
}

# ---- runtime ----
# ---- the payload's DIO owner chain ----
# dio_start: "wireless-dio-ctl start" (exit 0 started or already running, 1 failure, 2 usage, 78 missing addon file or ap.env).
# Its output is discarded here (the chain keeps its own log in RAM); nothing it prints can reach a log of this module.
dio_start(){
    if [ "$SI_MODE" = armed ]; then
        ( export LD_PRELOAD=; "$DIOCTL" start --si --addon-dir "$ROOT" </dev/null >/dev/null 2>&1 )
    else
        ( export LD_PRELOAD=; "$DIOCTL" start --addon-dir "$ROOT" </dev/null >/dev/null 2>&1 )
    fi
}
# dio_stop: ask the chain to stop (SIGTERM only; the control program waits up to 40 s). A payload that does not verify is
# not executed: then only the pid of this module's own pid file receives SIGTERM, and is waited for the same time.
dio_stop(){
    if [ -x "$DIOCTL" ] && verify_payload; then
        ( export LD_PRELOAD=; "$DIOCTL" stop </dev/null >/dev/null 2>&1 )
    else
        _p=$(pid_of "$DIOPID")
        if [ -n "$_p" ] && kill -0 "$_p" 2>/dev/null; then
            kill "$_p" 2>/dev/null
            _n=0
            while [ "$_n" -lt "$DIOWAIT" ] && kill -0 "$_p" 2>/dev/null; do sleep 1; _n=$((_n+1)); done
            kill -0 "$_p" 2>/dev/null || rm -f "$DIOPID" 2>/dev/null
        fi
    fi
    return 0
}
# SI mode: the unit's smartphone_integrator launches the dio_manager child itself, so the pid file written by the control program can
# name a dead process (car 2026-12: file 3666046, running child 6635660). The SI child shows up in pidin as plain
# "/mnt/app/eso/bin/apps/dio_manager" without arguments, so no args marker works: the chain counts as running when a dio_manager
# has the wireless hook (libcarplay_hook.so) mapped ("pidin -p <pid> mem"). Without a usable mem listing a living dio_manager counts.
DIO_SI_HOOK=${WCP_SI_HOOK:-libcarplay_hook}
si_child_running(){
    _sio=$(pidin -p dio_manager 2>/dev/null)
    _alive=0
    while IFS= read -r _sl; do
        case "$_sl" in *dio_manager*) ;; *) continue ;; esac
        set -- $_sl
        case "$1" in ""|*[!0-9]*) continue ;; esac
        _alive=1
        _m=$(pidin -p "$1" mem 2>/dev/null)
        case "$_m" in *"$DIO_SI_HOOK"*) return 0 ;; esac
        # a mem listing that does not name the hook means: not the wireless child; an empty listing means: mem unavailable
        [ -z "$_m" ] && _nomem=1
    done <<EOF
$_sio
EOF
    [ "$_alive" = 1 ] && [ "$_nomem" = 1 ] && return 0
    return 1
}
dio_running(){
    alive "$DIOPID" && return 0
    [ -n "$SI_MODE" ] || si_decide    # the detached watchers start without the boot decision
    [ "$SI_MODE" = armed ] || return 1
    si_child_running
}

# ---- stage 3: rotary zoom opt-in of the alt library (only on request, RAM marker, removed again by whoever set it) ----
# zoom_arm: with altscreen on AND zoom on the marker is created (never touched when it already exists: then somebody else,
# e.g. the cockpit tool, owns it and zoom_disarm leaves it alone). Soft: failures only go to the log.
zoom_arm(){
    [ "$(opt_get altscreen)" = on ] && [ "$(opt_get zoom)" = on ] || return 0
    if [ -e "$ZOOM_MARK" ]; then note "zoom: marker exists (not ours)"; return 0; fi
    if ( : > "$ZOOM_MARK" ) 2>/dev/null; then echo 1 > "$ZOOMFLAG" 2>/dev/null; note "zoom: marker armed"
    else note "zoom: marker could not be created"; fi
    return 0
}
zoom_disarm(){
    [ -e "$ZOOMFLAG" ] || return 0
    rm -f "$ZOOM_MARK" "$ZOOMFLAG" 2>/dev/null
    note "zoom: marker removed"
    return 0
}

# ---- stream frame rate (option "fps"): the wireless hook reads CP_WIRELESS_FPS from $HOOK_ENV ----
# The hook has no policy reader; its getenv() falls back to this RAM file for whitelisted names. The file is created only while
# the runtime runs and removed again on stop, and only when this script created it (a file of somebody else is never touched).
# The hook re-checks the file every 2 s, so a changed value is seen by the next /info (next phone connection). Soft: failures
# only go to the log.
fps_arm(){
    _fv=$(opt_get fps)
    if [ -e "$HOOK_ENV" ] && [ ! -e "$FPSFLAG" ]; then note "fps: $HOOK_ENV exists (not ours)"; return 0; fi
    # altscreen on additionally writes CP_WIRELESS_ALT=1: the wireless hook (bridge build) accepts stream type 111 and exports its
    # key/crypto service to the alt library ONLY with that explicit value (default off, wired CarPlay never sees it).
    _alt=""; [ "$(opt_get altscreen)" = on ] && _alt=1
    if ( umask 077; { echo "# written by mibr-wireless.ksh (options fps, altscreen); removed when the runtime stops"; echo "CP_WIRELESS_FPS=$_fv"; [ -n "$_alt" ] && echo "CP_WIRELESS_ALT=1"; : ; } > "$HOOK_ENV.tmp.$$" ) 2>/dev/null         && mv -f "$HOOK_ENV.tmp.$$" "$HOOK_ENV" 2>/dev/null; then
        echo 1 > "$FPSFLAG" 2>/dev/null; note "fps: $_fv written${_alt:+, CP_WIRELESS_ALT=1}"
    else rm -f "$HOOK_ENV.tmp.$$" 2>/dev/null; note "fps: could not write $HOOK_ENV"; fi
    return 0
}
fps_disarm(){
    [ -e "$FPSFLAG" ] || return 0
    rm -f "$HOOK_ENV" "$FPSFLAG" 2>/dev/null
    note "fps: removed"
    return 0
}

# ---- route guidance: mibr-rgi in sink mode ----
# Wired sessions run mibr-rgi as a child of mm-ipod. A wireless-only session has no mm-ipod, so the runtime starts its own
# helper in sink mode ("mibr-rgi --sink": wireless input only, one snapshot owner, see the helper source) when the route
# guidance kit is enabled (config/features/rgi.on) and the helper is installed, and stops only that helper.
RGI_LIBPATH=/mnt/app/root/lib-target:/eso/lib:/mnt/app/usr/lib:/mnt/app/armle/lib:/mnt/app/armle/lib/dll:/mnt/app/armle/usr/lib
rgi_running(){ alive "$RGIPID" mibr-rgi; }
# rgi_run: the detached helper entry (subcommand rgi-run). It writes its own pid (so the pid file names the process that really
# lives, whichever way it was launched), takes the unit library path and replaces itself with the helper. Assignments are made
# and exported explicitly: "VAR=x exec cmd" is not relied on in the QNX ksh.
rgi_run(){
    trap '' HUP
    echo $$ > "$RGIPID" 2>/dev/null
    LD_PRELOAD=
    LD_LIBRARY_PATH=$RGI_LIBPATH${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}
    export LD_PRELOAD LD_LIBRARY_PATH
    exec "$RGI" --sink </dev/null >/dev/null 2>&1
}
# rgi_launch: beta5 on the car: started from an SSH session as a plain background child, the helper was gone seconds later
# (a manual start with all redirections survived). Now "on -d" (QNX: detached from the controlling terminal, session-independent;
# same call as start-bg) when /bin/on exists, else a double fork. The launched shell (rgi-run) writes the pid file.
rgi_launch(){
    rm -f "$RGIPID" 2>/dev/null
    if [ -x "$ON" ]; then
        LD_PRELOAD= "$ON" -d "$SHELLX" "$SELF" rgi-run </dev/null >/dev/null 2>&1 && return 0
        note "rgi sink: on -d failed, double fork"
    fi
    ( LD_PRELOAD= "$SHELLX" "$SELF" rgi-run </dev/null >/dev/null 2>&1 & ) </dev/null >/dev/null 2>&1
    return 0
}
rgi_sink_start(){
    [ -f "$RGI_ENABLE" ] && [ -x "$RGI" ] || { note "rgi sink: not started (kit disabled or helper missing)"; return 0; }
    if rgi_running; then note "rgi sink: already running"; return 0; fi
    rgi_launch
    # the helper must be there a moment later and still there two seconds on (it was gone seconds after launch on the car)
    _rn=0; _ok=0
    while [ "$_rn" -lt 6 ]; do
        sleep 1; _rn=$((_rn+1))
        if rgi_running; then sleep 2; if rgi_running; then _ok=1; fi; break; fi
    done
    if [ "$_ok" = 1 ]; then note "rgi sink: started pid=$(pid_of "$RGIPID")"
    else note "rgi sink: start failed (not alive after launch)"; fi
    return 0
}
# rgi_respawn_check: called by the pf-watch loop. The helper is restarted when the kit is on, the module is on, the chain lives and
# no start/stop is in progress. At most one try per RGI_RESPAWN_MIN seconds (default 30); after 5 failures in a row one per 5 minutes.
RGI_RESP_AT=; RGI_RESP_FAILS=0
rgi_respawn_check(){
    [ -f "$RGI_ENABLE" ] && [ -x "$RGI" ] || return 0
    if rgi_running; then RGI_RESP_FAILS=0; return 0; fi
    dio_running || return 0
    [ -e "$LOCK" ] && alive "$LOCK" && return 0
    _gap=${WCP_RGI_RESPAWN_MIN:-30}
    [ "$RGI_RESP_FAILS" -ge 5 ] && _gap=$((_gap * 10))
    if [ -n "$RGI_RESP_AT" ] && [ $((SECONDS - RGI_RESP_AT)) -lt "$_gap" ]; then return 0; fi
    RGI_RESP_AT=$SECONDS
    note "rgi sink: helper not running while the chain lives, restarting (try $((RGI_RESP_FAILS+1)))"
    rgi_sink_start
    if rgi_running; then RGI_RESP_FAILS=0; else RGI_RESP_FAILS=$((RGI_RESP_FAILS+1)); fi
    return 0
}
rgi_sink_stop(){
    [ -e "$RGIPID" ] || return 0
    stop_pid "$RGIPID" mibr-rgi
    note "rgi sink: stopped"
    return 0
}

# ---- uAP follows the client channel (option "follow", policy key wifi_follow_client) ----
# The MU1440 WLAN chip has ONE radio: the car hotspot (uap0) and the client link (mlan0, home WLAN or a foreign hotspot) must use
# the same channel. Stock keeps the uAP BSS stopped while the client is active and the phone is told CP_CHANNEL (ap.env)
# regardless. With the option on (default) the runtime reads the client channel C (ifconfig mlan0: "status: active", "chan C")
# and, when uap0 runs on another channel or its BSS is stopped, does bss_stop, sys_cfg_channel C, bss_start (uaputl) and sets
# CP_CHANNEL=C in ap.env after the wireless-autoconf run, so the iPhone is sent the channel the hotspot really uses. Without an
# active client the BSS is started on the configured (ap.env) channel. A client above channel 14 (5 GHz) or an unreadable state
# leaves the uAP untouched (note only). CP_MANUAL=1 in ap.env disables the whole feature. The uAP state before the first change
# (channel, BSS) is kept in $UAPSAVED (RAM) and put back by stop/off. At start the change is applied before the daemon runs; the
# pf-watch job repeats it every PFW_INT seconds, and when the channel for the phone changes it rewrites ap.env and restarts the
# chain, but never while a session is connected (status state=connected). The ap.env content is never logged.
# client_info: CL_ACTIVE (0|1) and CL_CHAN (digits, only when active).
client_info(){
    CL_ACTIVE=0; CL_CHAN=
    _ci=$("$IFCONFIG" mlan0 2>/dev/null) || return 1
    while IFS= read -r _cl; do
        case "$_cl" in
            *"status: active"*) CL_ACTIVE=1 ;;
            *" chan "*) _ct=${_cl##* chan }; CL_CHAN=${_ct%%[!0-9]*} ;;
        esac
    done <<EOF
$_ci
EOF
    [ "$CL_ACTIVE" = 1 ] || CL_CHAN=
    return 0
}
# uap_info: UAP_STATE (started|stopped) and UAP_CHAN from "uaputl -i uap0 sys_config"; 1 when unreadable.
uap_info(){
    UAP_STATE=; UAP_CHAN=
    _ui=$("$UAPUTL" -i uap0 sys_config 2>/dev/null) || return 1
    while IFS= read -r _ul; do
        case "$_ul" in
            *"BSS status = "*) _ut=${_ul##*BSS status = }; UAP_STATE=${_ut%%[!a-z]*} ;;
            *"Primary channel = "*) _ut=${_ul##*Primary channel = }; UAP_CHAN=${_ut%%[!0-9]*} ;;
        esac
    done <<EOF
$_ui
EOF
    case "$UAP_STATE" in started|stopped) return 0 ;; esac
    return 1
}
uap_run(){ "$UAPUTL" -i uap0 "$@" >/dev/null 2>&1 || { note "follow: uaputl $1 failed"; return 1; }; }
# rawout LINE: the line unchanged (a ksh echo may interpret backslashes; ap.env holds the passphrase).
case "$(echo '\\')" in '\\') RAWOUT=echo ;; *) RAWOUT=print ;; esac
rawout(){ if [ "$RAWOUT" = echo ]; then echo "$1"; else print -r -- "$1"; fi; }
# apenv_scan: AE_CHAN (CP_CHANNEL digits) and AE_MANUAL (1 when CP_MANUAL=1). Nothing else is kept from the file.
apenv_scan(){
    AE_CHAN=; AE_MANUAL=0
    [ -r "$APENV" ] || return 1
    while IFS= read -r _al || [ -n "$_al" ]; do
        _ak=${_al#export }
        case "$_ak" in
            CP_MANUAL=1|"CP_MANUAL='1'"|'CP_MANUAL="1"') AE_MANUAL=1 ;;
            CP_CHANNEL=*) _av=${_ak#CP_CHANNEL=}
                case "$_av" in [\'\"]*) _av=${_av#?} ;; esac
                AE_CHAN=${_av%%[!0-9]*} ;;
        esac
    done < "$APENV"
    return 0
}
# apenv_set_chan N: CP_CHANNEL=N in ap.env, every other line byte-for-byte unchanged (mode 0600). Needs $PERSIST writable.
apenv_set_chan(){
    [ -r "$APENV" ] || return 1
    # the redirection of the group creates the tmp file, so the umask must be set around the redirection (not inside it)
    ( umask 077
      _done=0
      { while IFS= read -r _al || [ -n "$_al" ]; do
          case "$_al" in
              CP_CHANNEL=*) echo "CP_CHANNEL=$1"; _done=1 ;;
              "export CP_CHANNEL="*) echo "export CP_CHANNEL=$1"; _done=1 ;;
              *) rawout "$_al" ;;
          esac
      done < "$APENV"
      [ "$_done" = 1 ] || echo "CP_CHANNEL=$1"; } > "$APENV.tmp.$$" 2>/dev/null ) && { mv -f "$APENV.tmp.$$" "$APENV" 2>/dev/null || { cat "$APENV.tmp.$$" > "$APENV" 2>/dev/null; rm -f "$APENV.tmp.$$"; }; } \
        || { rm -f "$APENV.tmp.$$" 2>/dev/null; return 1; }
    return 0
}
FOLLOW_LAST=
fnote(){ [ "$FOLLOW_LAST" = "$1" ] || { FOLLOW_LAST=$1; note "follow: $1"; }; }
# follow_apply: FOLLOW_WANT = the channel the phone must be sent (empty: leave CP_CHANNEL alone). Changes only uap0.
follow_apply(){
    FOLLOW_WANT=
    [ "$(opt_get follow)" = on ] || return 1
    [ -x "$UAPUTL" ] || { fnote "uaputl missing, nothing done"; return 1; }
    [ -e "$WIFI_MARKER" ] && { fnote "wifi control marker present, skipped"; return 1; }
    apenv_scan
    [ "$AE_MANUAL" = 1 ] && { fnote "CP_MANUAL=1 in ap.env, left alone"; return 1; }
    client_info || { fnote "mlan0 not readable, nothing done"; return 1; }
    _want=$AE_CHAN
    if [ "$CL_ACTIVE" = 1 ]; then
        case "$CL_CHAN" in
            ""|*[!0-9]*) fnote "client active but channel unreadable, uAP untouched"; return 1 ;;
        esac
        if [ "$CL_CHAN" -lt 1 ] || [ "$CL_CHAN" -gt 14 ]; then
            fnote "client on channel $CL_CHAN (5 GHz): hotspot cannot run in parallel, uAP untouched"; return 1
        fi
        _want=$CL_CHAN
    fi
    uap_info || { fnote "uap0 state not readable, nothing done"; return 1; }
    if [ "$UAP_STATE" = started ] && { [ -z "$_want" ] || [ "$UAP_CHAN" = "$_want" ]; }; then
        FOLLOW_WANT=$_want; fnote "uap0 already on channel ${UAP_CHAN:-?}, BSS started"; return 0
    fi
    if [ ! -f "$UAPSAVED" ]; then
        { echo "chan=$UAP_CHAN"; echo "bss=$UAP_STATE"; } > "$UAPSAVED" 2>/dev/null || note "follow: could not save the uAP state"
    fi
    if [ "$UAP_STATE" = started ]; then uap_run bss_stop || return 1; fi
    if [ -n "$_want" ] && [ "$UAP_CHAN" != "$_want" ]; then uap_run sys_cfg_channel "$_want" || return 1; fi
    uap_run bss_start || return 1
    note "follow: uap0 chan ${UAP_CHAN:-?} bss $UAP_STATE -> chan ${_want:-unchanged} bss started (client ${CL_CHAN:-inactive})"
    FOLLOW_LAST=
    FOLLOW_WANT=$_want
    return 0
}
# follow_env: after follow_apply, CP_CHANNEL in ap.env = FOLLOW_WANT. FOLLOW_ENVCHG=1 when it changed. $PERSIST must be writable.
follow_env(){
    FOLLOW_ENVCHG=0
    [ -n "$FOLLOW_WANT" ] && [ "$FOLLOW_WANT" != "$AE_CHAN" ] || return 0
    if apenv_set_chan "$FOLLOW_WANT"; then FOLLOW_ENVCHG=1; note "follow: CP_CHANNEL ${AE_CHAN:-unset} -> $FOLLOW_WANT"
    else note "follow: ap.env could not be updated"; fi
    return 0
}
# follow_tick: one pf-watch step. Never while a session is connected.
follow_tick(){
    [ "$(opt_get follow)" = on ] && [ -x "$UAPUTL" ] || return 0
    status_sync   # beta8: refresh from the chain log first (the status writer is a separate loop now, a follow tick must not act on an older file)
    _fs=
    if [ -r "$STATUSF" ]; then
        while IFS= read -r _fl || [ -n "$_fl" ]; do case "$_fl" in state=*) _fs=${_fl#state=} ;; esac; done < "$STATUSF"
    fi
    [ "$_fs" = connected ] && return 0
    follow_apply || return 0
    getlock || return 0
    if wr_begin "$PERSIST_MNT" "$PERSIST_MNT"; then follow_env; else FOLLOW_ENVCHG=0; note "follow: persist not writable"; fi
    wr_end
    if [ "$FOLLOW_ENVCHG" = 1 ] && dio_running; then
        note "follow: restarting the chain for the new channel"
        si_decide
        dio_stop
        dio_start || note "follow: chain restart failed"
    fi
    rm -f "$LOCK" 2>/dev/null
    return 0
}
# follow_restore: the uAP state saved before the first change is put back (stop/off). No-op without a saved state.
follow_restore(){
    [ -f "$UAPSAVED" ] || return 0
    _sc=; _sb=
    while IFS= read -r _fl || [ -n "$_fl" ]; do
        case "$_fl" in chan=*) _sc=${_fl#chan=} ;; bss=*) _sb=${_fl#bss=} ;; esac
    done < "$UAPSAVED"
    rm -f "$UAPSAVED" 2>/dev/null
    FOLLOW_LAST=
    [ -x "$UAPUTL" ] || return 0
    case "$_sc" in *[!0-9]*) _sc= ;; esac
    uap_info || { note "follow: uap0 state not readable, restore skipped"; return 0; }
    if [ "$UAP_STATE" = "$_sb" ] && { [ -z "$_sc" ] || [ "$UAP_CHAN" = "$_sc" ]; }; then return 0; fi
    if [ "$UAP_STATE" = started ]; then uap_run bss_stop; fi
    if [ -n "$_sc" ] && [ "$UAP_CHAN" != "$_sc" ]; then uap_run sys_cfg_channel "$_sc"; fi
    if [ "$_sb" = started ]; then uap_run bss_start; fi
    note "follow: uap0 restored (chan ${_sc:-unchanged} bss ${_sb:-unchanged})"
    return 0
}

# ---- hotspot parameters and daemon identity: the payload helper wireless-autoconf ----
# ap_autoconf: the ONE place that invokes the helper. It reads the OEM ConnectionManager / persistence state, verifies it,
# and writes APENV (mode 0600): the complete daemon environment, read by the payload's owner chain (CP_SSID, CP_PASSPHRASE,
# CP_CHANNEL, CP_BT_MAC, CP_IP_ADDRESS, ...). CP_MANUAL=1 in that file is a manual override the helper leaves untouched. It never issues radio
# commands. Its output is discarded: the file content, in particular the passphrase, must never reach a log.
# Exit codes: 0 ok/unchanged, 1 write failed, 2 bad argument, 75 not ready yet, 76 hotspot disabled, 78 records invalid.
ap_autoconf(){
    _ac_extra=
    [ -e "$BDADDR_CACHE" ] || _ac_extra=--install-cache
    ( umask 077; LD_LIBRARY_PATH="$AP_LIBS" "$AUTOCONF" --output "$APENV" $_ac_extra </dev/null >/dev/null 2>&1 )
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
    [ -s "$APENV" ] || { AP_ERR=AP_CONFIG_INVALID; return 1; }
    return 0
}
# wifi_marker_recover: the daemon wraps every uaputl call in a pending marker ($WIFI_MARKER, "... daemon pid=<n>; recover HU
# before clearing"). A daemon killed in the middle of a call leaves it behind, and every later daemon then refuses to take the
# marker (the Bluetooth graft aborts at the first bridge connect). A marker whose pid is gone is cleared only when uaputl
# answers a harmless query ("Querying custom IE successful"); a live pid or an unhealthy uaputl leaves it alone.
wifi_marker_recover(){
    [ -e "$WIFI_MARKER" ] || return 0
    _wc=; read _wc < "$WIFI_MARKER" 2>/dev/null
    case "$_wc" in *pid=*) _wp=${_wc##*pid=}; _wp=${_wp%%[!0-9]*} ;; *) _wp= ;; esac
    if [ -n "$_wp" ] && kill -0 "$_wp" 2>/dev/null; then note "wifi marker: held by live pid $_wp; left alone"; return 0; fi
    _wo=$("$UAPUTL" -i uap0 sys_cfg_custom_ie 2>&1)
    case "$_wo" in
        *"Querying custom IE successful"*) rm -f "$WIFI_MARKER" 2>/dev/null; note "wifi marker: stale (pid ${_wp:-unknown} dead), uaputl healthy, cleared" ;;
        *) note "wifi marker: stale but uaputl not healthy; kept" ;;
    esac
    return 0
}

# start_runtime: foreground part of start-bg. Render the policy (creates the 0700 directory), verify the payload, fetch the
# hotspot parameters (wireless-autoconf), then "wireless-dio-ctl start". Any failure leaves the unit stock, with an error in the
# status file.
start_runtime(){
    getlock || { say "WIRELESS=BUSY"; return 0; }
    marker_on "$M_A" || { rm -f "$LOCK"; say "WIRELESS=DISABLED"; return 0; }
    write_status starting bluetooth
    wr_begin "$PERSIST_MNT" "$PERSIST_MNT" || { wr_end; write_status error "" PERSIST_NOT_WRITABLE; rm -f "$LOCK"; return 1; }
    render_policy; _rc=$?
    wr_end
    wifi_marker_recover
    [ "$_rc" -eq 0 ] || { write_status error "" POLICY_WRITE_FAILED; rm -f "$LOCK"; return 1; }
    note "policy rendered"
    if ! verify_payload; then
        note "payload: $PAYLOAD_ERR (stock behaviour)"
        write_status error "" "$PAYLOAD_ERR"
        rm -f "$LOCK"; return 0
    fi
    # the persistent directory (0700, root) exists since render_policy; the helper writes ap.env into it
    wr_begin "$PERSIST_MNT" "$PERSIST_MNT" || { wr_end; write_status error "" PERSIST_NOT_WRITABLE; rm -f "$LOCK"; return 1; }
    wireless_ap_env; _ar=$?
    if [ "$_ar" -eq 0 ]; then follow_apply && follow_env; fi
    wr_end
    if [ "$_ar" -ne 0 ]; then
        note "hotspot parameters: $AP_ERR (nothing started)"
        write_status error "" "$AP_ERR"
        rm -f "$LOCK"; return 0
    fi
    if si_decide; then note "si mode: armed ($SI_WHY): the unit's SI launches the wireless child, no standalone dio_manager"
    else note "si mode: stock ($SI_WHY): standalone owner chain"; fi
    if pf_apply; then note "pf: $PF_RESULT"; else note "pf: $PF_RESULT (stock firewall kept; the phone may not reach the receiver)"; fi
    # the session lines of an earlier run must not be read as the state of this one
    [ -f "$DIOLOG" ] && mv -f "$DIOLOG" "$DIOLOG.prev" 2>/dev/null
    if dio_start; then _dr=0; else _dr=$?; fi
    case $_dr in
        0) ;;
        78) note "dio chain: addon file or ap.env missing"; write_status error "" DIO_ADDON_MISSING; rm -f "$LOCK"; return 1 ;;
        *) note "dio chain did not start (exit $_dr)"; write_status error "" DIO_START_FAILED; rm -f "$LOCK"; return 1 ;;
    esac
    rgi_sink_start
    pf_watch_start
    status_watch_start
    zoom_arm
    fps_arm
    if stock_btstack_ok; then note "btstack: stock hash matches, patched copy usable"; else note "btstack: stock hash differs, wrapper keeps stock"; fi
    # refresh the pid in the status file unless the daemon has already moved the state on
    if [ ! -r "$STATUSF" ] || grep -q '^state=starting$' "$STATUSF" 2>/dev/null; then write_status starting bluetooth; fi
    note "runtime started (hookmode=$(opt_get hookmode))"
    rm -f "$LOCK"
    return 0
}
stop_runtime(){
    status_watch_stop
    pf_watch_stop   # first: the watcher must not restart the helper (or anything else) while the chain is taken down
    zoom_disarm
    fps_disarm
    rgi_sink_stop
    dio_stop
    follow_restore
    pf_restore
    wifi_marker_recover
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
    "$SHELLX" "$SELF" start-bg </dev/null >/dev/null 2>&1
    say "NOTE=starting in the background; progress and errors are in the status file"
    return 0
}
do_off(){
    do_set off || return $?
    lte_boot
    say "WIRELESS=OFF"
    return 0
}
# do_remove: full shutdown for the uninstaller: wireless off AND the LTE opening out (no lte_boot, watcher stopped, stock pf).
do_remove(){
    do_set off || return $?
    pf_watch_stop
    pf_stock_back
    rm -f "$PFAPPLIED" 2>/dev/null
    say "WIRELESS=REMOVED"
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
# boot (called by boot.ksh): reconcile the applied state with the menu switch, then start the runtime in the background
# when it is on. Never blocks the HMI boot.
do_boot(){
    do_reconcile || note "boot: reconcile failed (stock behaviour stays)"
    if marker_on "$M_A"; then "$SHELLX" "$SELF" start-bg </dev/null >/dev/null 2>&1
        # start-bg ends early (e.g. AP_DISABLED, payload check) before pf_apply/pf_watch_start: the LTE option must not depend
        # on it. After the runtime had its chance, lte_boot is idempotent (pf_apply checks pf_rules_live, one watcher only).
        ( trap '' HUP; sleep "${WCP_LTE_BOOT_DELAY:-90}"; lte_boot ) </dev/null >/dev/null 2>&1 &
    else ( lte_boot </dev/null >/dev/null 2>&1 & ); fi
    return 0
}

do_status(){
    sw_read
    echo "switch=$SW_VAL revision=$SW_REV"
    if marker_on "$M_A"; then echo "wireless=on"; else echo "wireless=off"; fi
    echo "backend=$BACKEND capabilities=$BACKEND_CAPS"
    for _o in usb auto keys padmode speed internet lteopen wlansim follow rearm altscreen zoom fps hookmode debug; do echo "option.$_o=$(opt_get $_o)"; done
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
    if dio_running; then echo "dio=running pid=$(pid_of "$DIOPID")"; else echo "dio=stopped"; fi
    if si_decide; then echo "si=armed variant=$SI_WHY"; else echo "si=stock reason=$SI_WHY"; fi
    if rgi_running; then echo "rgi-sink=running pid=$(pid_of "$RGIPID")"; else echo "rgi-sink=stopped"; fi
    if [ -x "$PFCTL" ] && pf_ours_present; then echo "pf=allowances"; else echo "pf=stock"; fi
    if [ -f "$UAPSAVED" ]; then echo "uap-follow=changed"; else echo "uap-follow=untouched"; fi
    if pf_watch_running; then echo "pf-watch=running pid=$(pid_of "$PFWPID")"; else echo "pf-watch=stopped"; fi
    if status_watch_running; then echo "status-watch=running pid=$(pid_of "$SWPID")"; else echo "status-watch=stopped"; fi
    if [ -x "$BTSTACK_PATCHED" ]; then echo "btstack-patched=present"; else echo "btstack-patched=missing"; fi
    if payload_present; then echo "payload=present"; else echo "payload=absent"; fi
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
    # a running runtime (it owns $HOOK_ENV) takes the new frame rate / the altscreen request (CP_WIRELESS_ALT) at once; otherwise
    # start renders it
    if [ "$_r" -eq 0 ] && { [ "$1" = fps ] || [ "$1" = altscreen ]; } && [ -e "$FPSFLAG" ]; then fps_arm; fi
    # the LTE option: the running watcher follows within PFW_INT seconds; apply at once, or start the watcher
    if [ "$_r" -eq 0 ] && { [ "$1" = lteopen ] || [ "$1" = wlansim ]; }; then
        [ "$1" = wlansim ] && [ "$2" = off ] && wlan_release
        if pf_opt_wanted; then pf_apply >/dev/null; pf_watch_start; else pf_restore; fi
    fi
    [ "$_r" -eq 0 ] && { say "SET=OK $1=$2"; return 0; }
    say "SET=FAILED"; return 1
}

# disconnect: end the running session. TODO: needs the daemon's control endpoint; not part of the daemon contract yet.
do_disconnect(){
    dio_running || { say "DISCONNECT=NOT_RUNNING"; return 1; }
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
              case "$_pl" in last_used=*) echo "last_used=" ;; known=*) ;; *) echo "$_pl" ;; esac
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
    for _c in pidin grep cp mv rm mkdir chmod sleep kill mount sync; do
        if command -v "$_c" >/dev/null 2>&1; then ok "cmd $_c"; else bad "cmd $_c (not found)"; fi
    done
    if [ -x "$ON" ]; then ok "cmd on"; else echo "warn on missing: start-bg falls back to a plain background job"; fi
    if [ -x "$PFCTL" ] && [ -x "$AWKBIN" ] && [ -r "$PF_AWK" ]; then ok "pf tools (pfctl, awk, transform)"; else echo "warn pf tools missing: the stock firewall stays"; fi
    if [ -d "$PERSIST_MNT" ]; then ok "persist mount point"; else bad "persist mount point missing"; fi
    if payload_present; then
        if verify_payload; then ok "payload manifest and hashes"; else bad "payload: $PAYLOAD_ERR"; fi
        if stock_btstack_ok; then ok "stock btstack matches btstack.stock.sha256"; else bad "stock btstack does not match btstack.stock.sha256"; fi
        if [ -e "$SIDIR/si.stock.sha256" ]; then
            if stock_si_ok; then ok "stock smartphone_integrator matches si.stock.sha256"; else bad "stock smartphone_integrator does not match si.stock.sha256"; fi
        else
            echo "info no SI payload (standalone owner chain)"
        fi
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
    pf-watch) pf_watch_loop ;;
    status-watch) status_watch_loop ;;
    rgi-run) rgi_run ;;
    status) do_status; exit 0 ;;
    on|enable) do_on; exit $? ;;
    off|disable) do_off; exit $? ;;
    remove) do_remove; exit $? ;;
    reconcile) do_reconcile; exit $? ;;
    boot) do_boot; exit $? ;;
    selftest) do_selftest; exit $? ;;
    set) do_setopt "$2" "$3"; exit $? ;;
    disconnect) do_disconnect; exit $? ;;
    forget) do_forget "$2"; exit $? ;;
    reset-identity) do_reset_identity; exit $? ;;
    collect-logs) do_collect "$2" "$3"; exit $? ;;
    *) echo "usage: mibr-wireless.ksh on|off|enable|disable|status|boot|reconcile|start|start-bg|stop|pf-watch|selftest|disconnect|forget [<peer>]|reset-identity|set <opt> <value>|collect-logs <dir> [<mount>]"; exit 2 ;;
esac
