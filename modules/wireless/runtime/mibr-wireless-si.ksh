#!/bin/ksh
# Replacement exec target for the "smartphone_integrator" entry of framework.json (optional native wireless module).
# Fail-safe by construction, exactly like mibr-wireless-btstack.ksh: every doubt ends in an unmodified exec of the stock
# smartphone_integrator (SI) with the original arguments. The module is only armed when
#   - the feature marker mibr-wireless.enabled contains 1,
#   - the stock SI is present and its SHA-256 equals si/si.stock.sha256 (the build the patched copies were made from),
#   - the launcher (si_startup or si_startup_norearm, by the policy key si_usb_rearm), the adapter library, the matching
#     patched SI copy and the wireless hook all exist and their SHA-256 equals the entry of the payload MANIFEST.sha256.
# The stock program is never modified (it stays where it is). When armed this script execs si_startup, which preloads
# libsi_adapter.so into the patched SI copy below $ROOT/si (same pid, same arguments).
#
# Variants (policy key si_usb_rearm, rendered from the menu option "rearm"): 1 (default) = the patched SI keeps the stock
# USB CarPlay re-arm behaviour, so wired CarPlay works in parallel; 0 = the variant without it (fallback).
#
# "--decide" prints the decision and exits without starting anything; the runtime asks the same code which mode to use:
#   armed rearm | armed norearm | stock <reason>
ROOT=${WCP_ADDON_ROOT:-/mnt/app/root/mibr/addons/wireless}
MIBR_ROOT=${MIBR_ROOT:-/mnt/app/root/mibr}
REAL=${WCP_STOCK_SI:-/mnt/app/eso/bin/apps/smartphone_integrator}
MARK=${WCP_MARKER:-$MIBR_ROOT/config/features/mibr-wireless.enabled}
SIDIR=${WCP_SI_DIR:-$ROOT/si}
MANIFEST=${WCP_MANIFEST:-$ROOT/MANIFEST.sha256}
HOOK=${WCP_HOOK:-$ROOT/lib/libcarplay_hook.so}
POLICY=${WCP_POLICY:-${WCP_PERSIST:-/mnt/persist/mibr/wireless}/policy.conf}
SHA256=${WCP_SHA256:-$MIBR_ROOT/bin/sha256sum}
T=${WCP_TMP:-/tmp}
LOG=$T/mibr-wireless-si.log
MODEF=$T/mibr-wireless-si.mode

note(){ echo "$1" >> "$LOG" 2>/dev/null; }
sha_of(){
    [ -f "$1" ] && [ -x "$SHA256" ] || { echo; return 0; }
    set -- $("$SHA256" "$1" 2>/dev/null)
    case "$1" in ""|*[!0-9a-f]*) echo ;; *) [ ${#1} -eq 64 ] && echo "$1" || echo ;; esac
}
first_token(){ _t=; [ -r "$1" ] && read _t _x < "$1"; echo "$_t"; }
# manifest_hash REL: the hash of REL in MANIFEST.sha256, empty when absent or listed twice.
manifest_hash(){
    _mh=; _mc=0
    [ -r "$MANIFEST" ] || { echo; return 0; }
    while IFS= read -r _ml || [ -n "$_ml" ]; do
        set -- $_ml
        [ $# -eq 2 ] || continue
        _f=$2; case "$_f" in "*"*) _f=${_f#?} ;; esac
        if [ "$_f" = "$_REL" ]; then _mh=$1; _mc=$((_mc+1)); fi
    done < "$MANIFEST"
    [ "$_mc" -eq 1 ] && echo "$_mh" || echo
}
# part_ok REL: the file below $ROOT exists, is executable (or a library) and matches its manifest entry.
part_ok(){
    _REL=$1
    _want=$(manifest_hash)
    [ -n "$_want" ] || return 1
    [ "$(sha_of "$ROOT/$1")" = "$_want" ]
}
policy_rearm(){
    _v=
    if [ -r "$POLICY" ]; then
        while IFS= read -r _pl || [ -n "$_pl" ]; do
            case "$_pl" in si_usb_rearm=*) _v=${_pl#*=} ;; esac
        done < "$POLICY"
    fi
    [ "$_v" = 0 ] && echo 0 || echo 1
}

VARIANT=; EXE=; START=; WHY=
decide(){
    v=; [ -r "$MARK" ] && read v < "$MARK"
    [ "$v" = 1 ] || { WHY=feature-off; return 1; }
    [ -x "$REAL" ] || { WHY=stock-si-missing; return 1; }
    [ -x "$SHA256" ] || { WHY=no-hash-tool; return 1; }
    sh_stock=$(first_token "$SIDIR/si.stock.sha256")
    [ -n "$sh_stock" ] && [ "$(sha_of "$REAL")" = "$sh_stock" ] || { WHY=stock-hash-mismatch; return 1; }
    if [ "$(policy_rearm)" = 1 ]; then
        VARIANT=rearm; EXE=smartphone_integrator; START=si_startup
    else
        VARIANT=norearm; EXE=norearm/smartphone_integrator; START=si_startup_norearm
    fi
    [ -x "$SIDIR/$EXE" ] && [ -x "$SIDIR/$START" ] && [ -r "$SIDIR/libsi_adapter.so" ] && [ -r "$HOOK" ] || { WHY=si-payload-missing; return 1; }
    part_ok "si/$EXE" || { WHY=patched-si-hash-mismatch; return 1; }
    part_ok "si/$START" || { WHY=si-startup-hash-mismatch; return 1; }
    part_ok si/libsi_adapter.so || { WHY=si-adapter-hash-mismatch; return 1; }
    part_ok lib/libcarplay_hook.so || { WHY=hook-hash-mismatch; return 1; }
    return 0
}

if decide; then ARM=1; else ARM=0; fi

if [ "$1" = "--decide" ]; then
    if [ "$ARM" = 1 ]; then echo "armed $VARIANT"; else echo "stock $WHY"; fi
    exit 0
fi

if [ "$ARM" != 1 ]; then
    note "STOCK reason=$WHY"
    echo "stock $WHY" > "$MODEF" 2>/dev/null
    exec "$REAL" "$@"
fi

note "ARMED variant=$VARIANT"
echo "armed $VARIANT" > "$MODEF" 2>/dev/null
exec "$SIDIR/$START" "$@"
# only reached when the exec itself failed: the stock program still starts
note "EXEC FAILED, STOCK"
exec "$REAL" "$@"
