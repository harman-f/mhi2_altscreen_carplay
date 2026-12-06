#!/bin/ksh
# mibr-wireless-pf.ksh on | off | check | status
# Opens the CarPlay ports for the hotspot interface uap0 only, in a COPY of the stock pf rule file
# that is currently active, and loads that copy. Nothing under /etc is ever written. The stock
# rules (including everything for mlan0) stay byte for byte in the copy; only three comment/pass
# lines (five with hotspot_internet=0, see below) are inserted directly before the stock rule
# "block in quick on <if> from any to (<if>)".
# hotspot_internet (default 0 = off): with 0 two more lines (comment + rule) are inserted after the pass rules:
#   block in quick on uap0 from (uap0:network) to ! (uap0:network)
# Hotspot clients then reach only the unit itself (DHCP, DNS, CarPlay ports, SSH to the uap0 address stay allowed
# by the rules above and by the stock rules); nothing they send is forwarded to mlan0 or anywhere else. Traffic
# the unit originates is not affected (the rule is "in" on uap0). The value comes from the menu switch file
# config/features/wireless-internet.conf (broker format) and, below it, from "hotspot_internet=" in
# addons/wireless/config/wireless.conf; the switch file wins; anything unreadable means 0.
# Fail closed: unknown active file, missing/ambiguous anchor, failed syntax check -> nothing is loaded.
# "off" reloads the stock file the copy was based on, but only when our rules are live.
PFCTL=${WCP_PFCTL:-/mnt/app/armle/sbin/pfctl}
[ -x "$PFCTL" ] || PFCTL=pfctl
ETC=${WCP_PF_ETC:-/etc}
T=${WCP_TMP:-/tmp}
DST=$T/mibr-wireless-pf.conf
SRCF=$T/mibr-wireless-pf.src
NATF=$T/mibr-wireless-pf.nat
LOG=$T/mibr-wireless-pf.log
MARK='from (uap0:network) to (uap0) port = 5000'
ANCHOR1='block in quick on $wlan_if from any to ($wlan_if)'
ANCHOR2='block in quick on uap0 from any to (uap0)'
TAG='# mibr-wireless: CarPlay ports on uap0 (runtime copy, stock file untouched)'
BLOCK='block in quick on uap0 from (uap0:network) to ! (uap0:network)'
BTAG='# mibr-wireless: hotspot clients reach the unit only (hotspot_internet=0)'
MIBR_ROOT=${MIBR_ROOT:-/mnt/app/root/mibr}
FEAT=${WCP_FEATURES:-$MIBR_ROOT/config/features}
ROOT=${WCP_ADDON_ROOT:-$MIBR_ROOT/addons/wireless}
CONF=${WCP_CONF:-$ROOT/config/wireless.conf}
SWI=${WCP_SWITCH_INTERNET:-$FEAT/wireless-internet.conf}
INTERNET=0
SRC=

note(){ echo "$1" >> "$LOG" 2>/dev/null; }
say(){ echo "$1"; note "$1"; }

# internet_wanted: sets INTERNET (1 = hotspot clients may reach other networks, 0 = default).
internet_wanted(){
    INTERNET=0
    if [ -r "$CONF" ]; then
        while IFS= read -r _l || [ -n "$_l" ]; do
            case "$_l" in hotspot_internet=1) INTERNET=1 ;; hotspot_internet=0) INTERNET=0 ;; esac
        done < "$CONF"
    fi
    [ -r "$SWI" ] || return 0
    _i=0; _m=; _v=
    while IFS= read -r _l || [ -n "$_l" ]; do
        _i=$((_i+1))
        case $_i in 1) _m=$_l ;; 3) case "$_l" in value=*) _v=${_l#value=} ;; esac ;; esac
    done < "$SWI"
    [ "$_m" = MIBR_WIRELESS_INTERNET/1 ] || return 0
    case "$_v" in on) INTERNET=1 ;; off) INTERNET=0 ;; esac
    return 0
}

# Active stock file from the first two "nat pass on <if> all tagged WLAN" lines of the live ruleset.
detect(){
    i1=; i2=
    "$PFCTL" -s nat > "$NATF" 2>/dev/null
    while read -r w1 w2 w3 w4 w5 w6 w7 rest; do
        [ "$w1" = nat ] && [ "$w6" = tagged ] && [ "$w7" = WLAN ] || continue
        if [ -z "$i1" ]; then i1=$w4; else i2=$w4; break; fi
    done < "$NATF"
    case "$i1,$i2" in
        mlan0,*) SRC=$ETC/pf.mlan0.conf ;;
        ecm0,*) SRC=$ETC/pf.ecm0.conf ;;
        ppp0,ecm0) SRC=$ETC/pf.conf ;;
        ppp0,en0) SRC=$ETC/pf.ppp0.conf ;;
        *) note "nat interfaces '$i1','$i2' not recognized"; return 1 ;;
    esac
    [ -r "$SRC" ] || { note "$SRC not readable"; return 2; }
    return 0
}

gen(){
    internet_wanted
    cnt=0
    while IFS= read -r line; do
        case "$line" in "$ANCHOR1"|"$ANCHOR2") cnt=$((cnt+1)) ;; esac
    done < "$SRC"
    [ "$cnt" -eq 1 ] || { note "anchor count $cnt in $SRC"; return 1; }
    : > "$DST" || return 2
    while IFS= read -r line; do
        case "$line" in
            "$ANCHOR1"|"$ANCHOR2")
                echo "$TAG" >> "$DST"
                echo 'pass in quick on uap0 proto tcp from (uap0:network) to (uap0) port { 5000, 5001, 6030, 6031 } keep state allow-opts' >> "$DST"
                echo 'pass in quick on uap0 proto udp from (uap0:network) to (uap0) port { 5020, 6000, 6003, 6004, 6011, 6020 } keep state allow-opts' >> "$DST"
                if [ "$INTERNET" != 1 ]; then echo "$BTAG" >> "$DST"; echo "$BLOCK" >> "$DST"; fi
                ;;
        esac
        echo "$line" >> "$DST" || return 2
    done < "$SRC"
    return 0
}

live_ours(){
    rules=$("$PFCTL" -s rules 2>/dev/null)
    case "$rules" in *"$MARK"*) return 0 ;; esac
    return 1
}

prepare(){
    detect; rc=$?
    [ "$rc" -eq 1 ] && { say "PF=UNRECOGNIZED_ACTIVE_FILE"; return 1; }
    [ "$rc" -ne 0 ] && { say "PF=STOCK_FILE_UNREADABLE"; return 1; }
    gen; rc=$?
    [ "$rc" -eq 1 ] && { say "PF=ANCHOR_MISSING src=$SRC"; return 1; }
    [ "$rc" -ne 0 ] && { say "PF=WRITE_FAILED"; return 1; }
    "$PFCTL" -n -f "$DST" >/dev/null 2>&1 || { say "PF=SYNTAX_FAILED src=$SRC"; return 1; }
    return 0
}

case "$1" in
    on)
        if live_ours; then say "PF=ALREADY_ON"; exit 0; fi
        prepare || exit 1
        "$PFCTL" -f "$DST" >/dev/null 2>&1 || { say "PF=LOAD_FAILED src=$SRC"; exit 1; }
        echo "$SRC" > "$SRCF" 2>/dev/null
        say "PF=ON src=$SRC internet=$INTERNET"
        exit 0 ;;
    off)
        if ! live_ours; then say "PF=ALREADY_OFF"; exit 0; fi
        b=; [ -s "$SRCF" ] && read b < "$SRCF"
        if [ -z "$b" ] || [ ! -r "$b" ]; then
            detect || { say "PF=NO_STOCK_SOURCE"; exit 1; }
            b=$SRC
        fi
        "$PFCTL" -f "$b" >/dev/null 2>&1 || { say "PF=RESTORE_FAILED src=$b"; exit 1; }
        rm -f "$SRCF" 2>/dev/null
        say "PF=OFF src=$b"
        exit 0 ;;
    check)
        prepare || exit 1
        say "PF=CHECK_OK src=$SRC"
        exit 0 ;;
    status)
        if live_ours; then echo "PF=ON"; else echo "PF=OFF"; fi
        exit 0 ;;
    *) echo "usage: mibr-wireless-pf.ksh on|off|check|status"; exit 2 ;;
esac
