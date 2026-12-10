# mibr-options.lib.sh: the one place that validates an options request and writes its receipt.
#
# Sourced by mibr-telemetry.ksh (the supervisor that copies the request to options.conf). Shell builtins only
# (no awk, cksum, date), ksh88/pdksh/mksh compatible. The table of known keys and values is generated from the
# menu registries: mibr-options.tab.sh (modules/*/menu.registry.json, tools generate_catalog.py --blocks).
#
# Flow: request file (complete MIBR_OPTIONS/1 text, crc32 line last, built by the HMI or the configurator)
#       -> opts_validate (every key and value against the table) -> caller writes options.conf atomically
#       -> opts_ack RESULT writes /tmp/mibr-options.ack:
#            MIBR_OPTIONS_ACK/1 / generation=N / result=OK|REJECTED|SD_FAIL / request_crc=<crc32 of the request> / keys=a,b / bad=x,y
# The crc32 value is not recomputed here (no crc tool on the unit); the format is checked, the writers compute it.

OPTLIB_DIR=${OPTLIB_DIR:-.}
OPTTAB=${MIBR_OPTIONS_TABLE:-$OPTLIB_DIR/mibr-options.tab.sh}
OPTACK=${MIBR_OPTIONS_ACK:-/tmp/mibr-options.ack}
OPT_BAD=; OPT_KEYS=; OPT_CRC=

# numeric value in MIN..MAX (at most 9 digits)
mibr_opt_range(){
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    [ ${#1} -le 9 ] || return 1
    [ "$1" -ge "$2" ] && [ "$1" -le "$3" ]
}
# PIN-like digit string (leading zeros allowed): mibr_opt_digits VALUE MINLEN MAXLEN
mibr_opt_digits(){
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    [ ${#1} -ge "$2" ] && [ ${#1} -le "$3" ]
}
# short token: export id and similar free but bounded text
mibr_opt_token(){
    case "$1" in ''|*[!A-Za-z0-9._-]*) return 1 ;; esac
    [ ${#1} -le 40 ]
}

[ -r "$OPTTAB" ] && . "$OPTTAB"

# A carriage return (an options.conf edited or copied on Windows has CRLF line ends). There is no printf on the unit,
# so awk (only under /mnt/app/armle on the MU1440) emits it; without awk MIBR_CR stays empty and lines are compared as they are.
MIBR_OPT_AWK=${MIBR_AWK:-/mnt/app/armle/usr/bin/awk}
[ -x "$MIBR_OPT_AWK" ] || MIBR_OPT_AWK=awk
MIBR_CR=$("$MIBR_OPT_AWK" 'BEGIN { ORS = ""; print "\r" }' 2>/dev/null)

# opts_validate FILE: 0 = every line is a known key with a valid value, header and crc32 line present.
# Sets OPT_KEYS (comma list of the keys seen), OPT_CRC (the crc32 value) and OPT_BAD (comma list of offenders).
opts_validate(){
    OPT_BAD=; OPT_KEYS=; OPT_CRC=
    type mibr_opt_check >/dev/null 2>&1 || { OPT_BAD="table,"; return 1; }
    _first=1; _bytes=0
    while IFS= read -r _l || [ -n "$_l" ]; do
        _bytes=$((_bytes + ${#_l} + 1))
        [ -n "$MIBR_CR" ] && _l=${_l%"$MIBR_CR"}
        if [ "$_first" = 1 ]; then
            _first=0
            [ "$_l" = "$MIBR_OPT_MAGIC" ] || { OPT_BAD="header,"; return 1; }
            continue
        fi
        [ -n "$_l" ] || continue
        case "$_l" in
            crc32=*)
                _v=${_l#crc32=}
                case "$_v" in
                    [0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f]) OPT_CRC=$_v ;;
                    *) OPT_BAD="${OPT_BAD}crc32," ;;
                esac
                continue ;;
            *=*) _k=${_l%%=*}; _v=${_l#*=} ;;
            *) OPT_BAD="${OPT_BAD}line," ; continue ;;
        esac
        mibr_opt_check "$_k" "$_v"
        case $? in
            0) OPT_KEYS="${OPT_KEYS}${_k}," ;;
            *) OPT_BAD="${OPT_BAD}${_k}," ;;
        esac
    done < "$1"
    [ -n "$OPT_CRC" ] || OPT_BAD="${OPT_BAD}crc32-missing,"
    [ "$_bytes" -le "$MIBR_OPT_MAX_BYTES" ] || OPT_BAD="${OPT_BAD}size,"
    [ -z "$OPT_BAD" ]
}

# opts_ack RESULT: receipt for the request validated last (OPT_CRC, OPT_KEYS, OPT_BAD). The generation counts up with every
# new receipt; an unchanged repeat (same result, crc, keys and offenders) does not write again.
opts_ack(){
    _g=0; _pr=; _pc=; _pk=; _pb=
    if [ -r "$OPTACK" ]; then
        while IFS= read -r _l || [ -n "$_l" ]; do
            case "$_l" in
                generation=*) _g=${_l#generation=} ;;
                result=*) _pr=${_l#result=} ;;
                request_crc=*) _pc=${_l#request_crc=} ;;
                keys=*) _pk=${_l#keys=} ;;
                bad=*) _pb=${_l#bad=} ;;
            esac
        done < "$OPTACK"
    fi
    _crc=${OPT_CRC:--}
    [ "$_pr" = "$1" ] && [ "$_pc" = "$_crc" ] && [ "$_pk" = "${OPT_KEYS%,}" ] && [ "$_pb" = "${OPT_BAD%,}" ] && return 0
    case "$_g" in ''|*[!0-9]*) _g=0 ;; esac
    _g=$((_g + 1))
    {
        echo "MIBR_OPTIONS_ACK/1"
        echo "generation=$_g"
        echo "result=$1"
        echo "request_crc=$_crc"
        echo "keys=${OPT_KEYS%,}"
        [ -z "$OPT_BAD" ] || echo "bad=${OPT_BAD%,}"
    } > "$OPTACK.tmp" 2>/dev/null && { mv -f "$OPTACK.tmp" "$OPTACK" 2>/dev/null || { cat "$OPTACK.tmp" > "$OPTACK" 2>/dev/null; rm -f "$OPTACK.tmp"; }; }   # MMX /tmp is /dev/shmem: no rename
}
