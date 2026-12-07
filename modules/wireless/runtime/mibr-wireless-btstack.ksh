#!/bin/ksh
# Replacement exec target for the "btstack" entry of connectivity.json (optional native wireless module).
# Fail-safe by construction: every doubt ends in an unmodified exec of the stock btstack with the original arguments.
# The module is only armed when
#   - the feature marker mibr-wireless.enabled contains 1,
#   - the module's patched btstack copy exists and is executable,
#   - the stock btstack is present.
# When armed it starts the module runtime detached (with an empty LD_PRELOAD) and then execs the patched copy.
# TODO: verify the stock btstack build against an expectation file before the patched copy is used (size, hash helper),
#       and add the hook preload for the Bluetooth side once the daemon exists.
ROOT=${WCP_ADDON_ROOT:-/mnt/app/root/mibr/addons/wireless}
MIBR_ROOT=${MIBR_ROOT:-/mnt/app/root/mibr}
REAL=${WCP_STOCK_BTSTACK:-/eso/bin/apps/btstack}
MARK=${WCP_MARKER:-$MIBR_ROOT/config/features/mibr-wireless.enabled}
BIN=${WCP_BIN:-$ROOT/bin}
PATCHED=${WCP_BTSTACK_PATCHED:-$BIN/btstack-wireless}
CTL=${WCP_CTL:-$BIN/mibr-wireless.ksh}
SHELLX=${WCP_SHELL:-/bin/ksh}
LOG=${WCP_TMP:-/tmp}/mibr-wireless-btstack.log

note(){ echo "$1" >> "$LOG" 2>/dev/null; }

ARM=0; WHY=
decide(){
    v=; [ -r "$MARK" ] && read v < "$MARK"
    [ "$v" = 1 ] || { WHY=feature-off; return 1; }
    [ -x "$REAL" ] || { WHY=stock-btstack-missing; return 1; }
    [ -x "$PATCHED" ] && [ -s "$PATCHED" ] || { WHY=patched-btstack-missing; return 1; }
    return 0
}
if decide; then ARM=1; fi

if [ "$ARM" != 1 ]; then
    note "STOCK reason=$WHY"
    exec "$REAL" "$@"
fi

note "ARMED"
# Runtime first, detached, with an empty preload.
if [ -r "$CTL" ]; then
    LD_PRELOAD= "$SHELLX" "$CTL" start-bg </dev/null >/dev/null 2>&1 &
fi
exec "$PATCHED" "$@"
