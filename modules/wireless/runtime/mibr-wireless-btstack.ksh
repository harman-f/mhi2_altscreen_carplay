#!/bin/ksh
# Replacement exec target for the "btstack" entry of connectivity.json (optional native wireless module).
# Fail-safe by construction: every doubt ends in an unmodified exec of the stock btstack with the original arguments.
# The module is only armed when
#   - the feature marker mibr-wireless.enabled contains 1,
#   - the stock btstack is present and its SHA-256 equals btstack/btstack.stock.sha256 (the build the patch was made from),
#   - the patched copy btstack/btstack.patched exists, is executable and its SHA-256 equals btstack/btstack.patched.sha256.
# The stock program is never modified. When armed the module runtime is started detached (empty LD_PRELOAD; it verifies
# the whole payload manifest itself) and the patched copy is exec'd.
ROOT=${WCP_ADDON_ROOT:-/mnt/app/root/mibr/addons/wireless}
MIBR_ROOT=${MIBR_ROOT:-/mnt/app/root/mibr}
REAL=${WCP_STOCK_BTSTACK:-/eso/bin/apps/btstack}
MARK=${WCP_MARKER:-$MIBR_ROOT/config/features/mibr-wireless.enabled}
BIN=${WCP_BIN:-$ROOT/bin}
BTDIR=${WCP_BTDIR:-$ROOT/btstack}
PATCHED=${WCP_BTSTACK_PATCHED:-$BTDIR/btstack.patched}
SHA256=${WCP_SHA256:-$MIBR_ROOT/bin/sha256sum}
CTL=${WCP_CTL:-$BIN/mibr-wireless.ksh}
SHELLX=${WCP_SHELL:-/bin/ksh}
LOG=${WCP_TMP:-/tmp}/mibr-wireless-btstack.log

note(){ echo "$1" >> "$LOG" 2>/dev/null; }
sha_of(){
    [ -f "$1" ] && [ -x "$SHA256" ] || { echo; return 0; }
    set -- $("$SHA256" "$1" 2>/dev/null)
    case "$1" in ""|*[!0-9a-f]*) echo ;; *) [ ${#1} -eq 64 ] && echo "$1" || echo ;; esac
}
first_token(){ _t=; [ -r "$1" ] && read _t _x < "$1"; echo "$_t"; }

ARM=0; WHY=
decide(){
    v=; [ -r "$MARK" ] && read v < "$MARK"
    [ "$v" = 1 ] || { WHY=feature-off; return 1; }
    [ -x "$REAL" ] || { WHY=stock-btstack-missing; return 1; }
    [ -x "$PATCHED" ] && [ -s "$PATCHED" ] || { WHY=patched-btstack-missing; return 1; }
    [ -x "$SHA256" ] || { WHY=no-hash-tool; return 1; }
    sh_stock=$(first_token "$BTDIR/btstack.stock.sha256")
    [ -n "$sh_stock" ] && [ "$(sha_of "$REAL")" = "$sh_stock" ] || { WHY=stock-hash-mismatch; return 1; }
    sh_patched=$(first_token "$BTDIR/btstack.patched.sha256")
    [ -n "$sh_patched" ] && [ "$(sha_of "$PATCHED")" = "$sh_patched" ] || { WHY=patched-hash-mismatch; return 1; }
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
