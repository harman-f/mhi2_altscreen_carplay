#!/bin/ksh
# Launch wrapper for dio_manager (optional native wireless module). While the runtime is active it has written
# /tmp/mibr-wireless.env (the launcher environment array is full, so the preload and owner-mode variables travel in a
# file). This script reads that file (never sources it), exports the allowed keys and execs the real program with the
# original arguments. Without the active marker, an unreadable file or a missing hook it execs the program unchanged.
# LD_PRELOAD of the file replaces the inherited value: the file already lists the hook BEFORE libmibr_carplay111.so.
MIBR_ROOT=${MIBR_ROOT:-/mnt/app/root/mibr}
REAL=${WCP_DIO_REAL:-/eso/bin/apps/dio_manager}
T=${WCP_TMP:-/tmp}
ENVF=${WCP_ENV_FILE:-$T/mibr-wireless.env}
ACTIVEF=${WCP_ACTIVE_FILE:-$T/mibr-wireless.active}
MARK=${WCP_MARKER:-$MIBR_ROOT/config/features/mibr-wireless.enabled}

if [ -e "$ACTIVEF" ] && [ -r "$ENVF" ]; then
    m=; [ -r "$MARK" ] && read m < "$MARK"
    if [ "$m" = 1 ]; then
        WL_PRE=; WL_OWN=; WL_AUTO=
        while IFS= read -r l || [ -n "$l" ]; do
            case "$l" in
                LD_PRELOAD=*) WL_PRE=${l#LD_PRELOAD=} ;;
                MIBR_WIRELESS_OWNER=1) WL_OWN=1 ;;
                ALTSCREEN111_AUTO_SHOW=0) WL_AUTO=0 ;;
            esac
        done < "$ENVF"
        ok=1
        case "$WL_PRE" in ""|*[!A-Za-z0-9_./:-]*) ok=0 ;; esac
        if [ "$ok" = 1 ]; then
            first=${WL_PRE%%:*}
            [ -r "$first" ] || ok=0
        fi
        if [ "$ok" = 1 ] && [ "$WL_OWN" = 1 ]; then
            export LD_PRELOAD="$WL_PRE" MIBR_WIRELESS_OWNER=1
            [ "$WL_AUTO" = 0 ] && export ALTSCREEN111_AUTO_SHOW=0
        fi
    fi
fi
exec "$REAL" "$@"
