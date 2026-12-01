#!/bin/ksh
# mibr-wireless-pf.ksh on | off | check | status
# Opens the CarPlay ports for the hotspot interface uap0 only, in a COPY of the stock pf rule file
# that is currently active, and loads that copy. Nothing under /etc is ever written. The stock
# rules (including everything for mlan0) stay byte for byte in the copy; only three comment/pass
# lines are inserted directly before the stock rule "block in quick on <if> from any to (<if>)".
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
SRC=

note(){ echo "$1" >> "$LOG" 2>/dev/null; }
say(){ echo "$1"; note "$1"; }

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
        say "PF=ON src=$SRC"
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
