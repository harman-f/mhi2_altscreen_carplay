#!/bin/ksh
# Replacement exec target for the "btstack" entry of connectivity.json (optional wireless module).
# Fail-safe by construction: every doubt ends in an unmodified exec of the stock btstack
# with the original arguments and without any preload. The add-on is only armed when
#   - the feature marker mibr-wireless.enabled contains 1,
#   - the Bluetooth interposer library is present and readable at its fixed path,
#   - the stock btstack matches the expected build (SHA-256 if a helper is installed,
#     otherwise size only, which is logged as unverified).
# When armed it starts the add-on runtime detached (with an empty LD_PRELOAD, the interposer
# must never reach other processes) and then execs btstack with the interposer preloaded.
ROOT=${WCP_ADDON_ROOT:-/mnt/app/root/mibr/addons/wireless}
MIBR_ROOT=${MIBR_ROOT:-/mnt/app/root/mibr}
REAL=${WCP_STOCK_BTSTACK:-/eso/bin/apps/btstack}
LIB=${WCP_LIBBTWCP:-/mnt/ota/libbtwcp.so}
MARK=${WCP_MARKER:-$MIBR_ROOT/config/features/mibr-wireless.enabled}
SWF=${WCP_SWITCH:-$MIBR_ROOT/config/features/wireless.conf}
EXPECT=${WCP_BTSTACK_EXPECT:-$ROOT/config/stock-btstack.expect}
BIN=${WCP_BIN:-$ROOT/bin}
CTL=${WCP_CTL:-$BIN/mibr-wireless.ksh}
SHELLX=${WCP_SHELL:-/bin/ksh}
LOG=${WCP_TMP:-/tmp}/mibr-wireless-btstack.log

note(){ echo "$1" >> "$LOG" 2>/dev/null; }
first_word(){ for _w in $1; do echo "$_w"; return 0; done; echo; }

# The menu switch is the choice of the user; the applied state (marker, flags) must follow it before the decision.
# Whichever of this wrapper and boot.ksh runs first brings it in step. A failure here changes nothing.
reconcile_first(){
    wish=0
    if [ -r "$SWF" ]; then
        while IFS= read -r l || [ -n "$l" ]; do
            [ "$l" = value=on ] && wish=1
        done < "$SWF"
    fi
    mk=; [ -r "$MARK" ] && read mk < "$MARK"
    [ "$mk" = 1 ] || mk=0
    if [ "$wish" != "$mk" ] && [ -r "$CTL" ]; then
        note "reconcile wish=$wish marker=$mk"
        LD_PRELOAD= "$SHELLX" "$CTL" reconcile </dev/null >/dev/null 2>&1
    fi
}
reconcile_first

ARM=0; WHY=; VERIFY=
decide(){
    v=; [ -r "$MARK" ] && read v < "$MARK"
    [ "$v" = 1 ] || { WHY=feature-off; return 1; }
    [ -r "$LIB" ] && [ -s "$LIB" ] || { WHY=interposer-missing; return 1; }
    [ -x "$REAL" ] || { WHY=stock-btstack-missing; return 1; }
    [ -r "$EXPECT" ] || { WHY=no-expect-file; return 1; }
    ESHA=; ESIZE=
    while IFS= read -r line; do
        case "$line" in
            sha256=*) ESHA=${line#sha256=} ;;
            size=*) ESIZE=${line#size=} ;;
        esac
    done < "$EXPECT"
    HELPER=
    for h in "$ROOT/bin/sha256sum" "$MIBR_ROOT/bin/sha256sum"; do
        if [ -x "$h" ]; then HELPER=$h; break; fi
    done
    if [ -n "$HELPER" ]; then
        case "$ESHA" in ""|*[!0-9a-fA-F]*) WHY=bad-expected-hash; return 1 ;; esac
        out=$("$HELPER" "$REAL" 2>/dev/null)
        asha=$(first_word "$out")
        [ "$asha" = "$ESHA" ] || { WHY=stock-btstack-hash-mismatch; return 1; }
        VERIFY=sha256
    else
        case "$ESIZE" in ""|*[!0-9]*) WHY=no-hash-helper-and-no-size; return 1 ;; esac
        n=$(wc -c < "$REAL" 2>/dev/null)
        n=$(first_word "$n")
        [ "$n" = "$ESIZE" ] || { WHY=stock-btstack-size-mismatch; return 1; }
        VERIFY=size-only-unverified
    fi
    return 0
}
if decide; then ARM=1; fi

if [ "$ARM" != 1 ]; then
    note "STOCK reason=$WHY"
    exec "$REAL" "$@"
fi

note "ARMED verify=$VERIFY"
# Runtime first, detached, with an empty preload.
if [ -r "$CTL" ]; then
    LD_PRELOAD= "$SHELLX" "$CTL" start-bg </dev/null >/dev/null 2>&1 &
fi
PRE=$LIB
TRANSPORT=${WCP_CARPLAYMAPS:-/mnt/app/carplaymaps}/libv75-transport.so
# The transport shim is only used when explicitly requested by config/use-transport = 1.
if [ -r "$ROOT/config/use-transport" ] && [ -r "$TRANSPORT" ]; then
    t=; read t < "$ROOT/config/use-transport"
    if [ "$t" = 1 ]; then
        PRE=$TRANSPORT:$LIB
        V75_WCP_TRANSPORT=1
        export V75_WCP_TRANSPORT
    fi
fi
LD_PRELOAD=$PRE
BTWCP_PRESENT=1
export LD_PRELOAD BTWCP_PRESENT
exec "$REAL" "$@"
