#!/bin/ksh
# Boot guard, called from the MIBR-KIT block in lsd.sh before the MIBR JARs are put on the classpath.
#   check  rc 0 = load MIBR, rc 1 = this boot runs without MIBR.
#   clear  called by mibr-watch.ksh once the HMI has been up for a while.
#   reset  called by the broker (verb BOOTGUARD_RESET, menu action "Notschalter zurücksetzen"): removes
#          disabled, last-trip and probe-count and sets boot-count 0 in ONE read-write window, under the lease.
# After LIMIT boots in a row without a cleared counter it writes the kill switch, so a menu JAR that
# stops the HMI from starting cannot lock the unit out. Back on: delete /mnt/app/root/mibr/state/boot/disabled.
# Self-healing (2026-12): short ignition cycles also end boots before the HMI confirms, so an AUTOMATIC
# kill switch ("auto: ...") is not final. Every PROBE_EVERY-th boot while it is set loads MIBR once more
# (MIBR_BOOT_GUARD=PROBE, RAM marker /tmp/mibr-boot-probe for boot.ksh); if the HMI comes up in that boot, "clear" moves the switch to state/boot/last-trip.
# A manually written switch (any other text) is never probed. The SD card file mibr-notschalter-reset
# (root of /fs/sda0) removes either kind at the next check and is renamed to *.done.
# The ONLY kill switch is $MIBR_ROOT/state/boot/disabled and the counter is state/boot/boot-count; the legacy
# mibr-kit/disabled is never read (single kill switch, E4).
# A broken structure behaves as DISABLED (rc 1, MIBR_BOOT_GUARD=STRUCTURE_INVALID): state/boot exists but is
# not a directory, or $MIBR_ROOT/version/ is missing (never migrated / damaged install).
# A mere write failure of the counter is not a structure problem and keeps fail-open: MIBR loads.
# Any other failure of the guard itself also means "load MIBR": it must never be the reason for a lost feature.
PATH=$PATH:/proc/boot:/bin:/usr/bin
A=${MIBR_GUARD_APP:-/mnt/app}
MIBR_ROOT=${MIBR_ROOT:-$A/root/mibr}
BOOTD=$MIBR_ROOT/state/boot
VERSIOND=$MIBR_ROOT/version
COUNT=$BOOTD/boot-count
DISABLED=$BOOTD/disabled
LAST=$BOOTD/last-trip
PROBE=$BOOTD/probe-count
LIMIT=${MIBR_GUARD_LIMIT:-6}
PROBE_EVERY=${MIBR_GUARD_PROBE_EVERY:-3}
SDMNT=${MIBR_GUARD_SD:-/fs/sda0}
SDRESET=${MIBR_GUARD_SD_RESET:-$SDMNT/mibr-notschalter-reset}
PROBEMARK=${MIBR_GUARD_PROBE_MARK:-/tmp/mibr-boot-probe}
LEASE=${MIBR_APP_RW_LOCK:-/tmp/mibr-app-rw.lock}

read_num(){
    n=0
    [ -s "$1" ] && read n < "$1"
    case "$n" in ''|*[!0-9]*) n=0 ;; esac
}
read_count(){ read_num "$COUNT"; }
is_auto(){
    r=; [ -s "$DISABLED" ] && read r < "$DISABLED"
    case "$r" in auto:*) return 0 ;; esac
    return 1
}
move_to_last(){
    # One rename keeps the reason for the menu; the switch itself is gone.
    mount -uw "$A" 2>/dev/null || return 1
    mv "$DISABLED" "$LAST" 2>/dev/null
    rc=$?
    rm -f "$PROBE" 2>/dev/null
    sync
    mount -ur "$A" 2>/dev/null
    return $rc
}
write_file(){
    mount -uw "$A" 2>/dev/null || return 1
    [ -d "$BOOTD" ] || mkdir -p "$BOOTD" 2>/dev/null
    echo "$2" > "$1.tmp" 2>/dev/null && mv "$1.tmp" "$1" 2>/dev/null
    rc=$?
    sync
    mount -ur "$A" 2>/dev/null
    return $rc
}
lease_get(){
    i=0
    while :; do
        if ( set -C; echo $$ > "$LEASE" ) 2>/dev/null; then return 0; fi
        p=; read p < "$LEASE" 2>/dev/null
        if [ -n "$p" ] && ! kill -0 "$p" 2>/dev/null; then rm -f "$LEASE"; continue; fi
        i=$((i+1))
        [ "$i" -lt 30 ] || return 1
        sleep 0.1
    done
}

reset_all(){
    # One mount -uw window for all four files; the lease keeps it from overlapping a clear or another reset.
    mount -uw "$A" 2>/dev/null || return 1
    [ -d "$BOOTD" ] || mkdir -p "$BOOTD" 2>/dev/null
    rm -f "$DISABLED" "$LAST" "$PROBE" 2>/dev/null
    echo 0 > "$COUNT.tmp" 2>/dev/null && mv "$COUNT.tmp" "$COUNT" 2>/dev/null
    rc=$?
    sync
    mount -ur "$A" 2>/dev/null
    [ ! -e "$DISABLED" ] || rc=1
    return $rc
}

case "$1" in
    check)
        rm -f "$PROBEMARK" 2>/dev/null
        if [ -e "$SDRESET" ] && [ -e "$DISABLED" ]; then
            # The SD may come back read-only after a reboot: remount it, consume the marker, restore ro.
            # Only a consumed marker resets, so a stuck marker can never keep removing later switches.
            mount -uw "$SDMNT" 2>/dev/null
            mv "$SDRESET" "$SDRESET.done" 2>/dev/null
            sync
            mount -ur "$SDMNT" 2>/dev/null
            if [ -e "$SDRESET" ]; then
                echo MIBR_BOOT_GUARD=SD_RESET_NOT_CONSUMED
            else
                move_to_last && { write_file "$COUNT" 0; echo MIBR_BOOT_GUARD=SD_RESET; }
            fi
        fi
        if [ -r "$DISABLED" ]; then
            if is_auto; then
                read_num "$PROBE"
                if [ $((n+1)) -ge "$PROBE_EVERY" ]; then
                    write_file "$PROBE" 0
                    # RAM marker: boot.ksh and the other boot parts run in a probe boot despite the switch.
                    echo 1 > "$PROBEMARK" 2>/dev/null
                    echo MIBR_BOOT_GUARD=PROBE
                    exit 0
                fi
                write_file "$PROBE" $((n+1))
            fi
            echo MIBR_BOOT_GUARD=DISABLED; exit 1
        fi
        if { [ -e "$BOOTD" ] && [ ! -d "$BOOTD" ]; } || [ ! -d "$VERSIOND" ]; then
            echo MIBR_BOOT_GUARD=STRUCTURE_INVALID; exit 1
        fi
        read_count
        if [ "$n" -ge "$LIMIT" ]; then
            write_file "$COUNT" 0
            write_file "$DISABLED" "auto: $n boots without a confirmed HMI start"
            echo "MIBR_BOOT_GUARD=AUTO_DISABLED count=$n"
            exit 1
        fi
        write_file "$COUNT" $((n+1)) || echo MIBR_BOOT_GUARD=COUNT_NOT_WRITTEN
        echo "MIBR_BOOT_GUARD=LOAD count=$((n+1))"
        exit 0
        ;;
    clear)
        read_count
        healed=0
        is_auto && healed=1
        [ "$n" -eq 0 ] && [ "$healed" -eq 0 ] && exit 0
        lease_get || { echo MIBR_BOOT_GUARD=CLEAR_BUSY; exit 1; }
        rc=0
        [ "$n" -eq 0 ] || { write_file "$COUNT" 0; rc=$?; }
        [ "$healed" -eq 1 ] && move_to_last && echo MIBR_BOOT_GUARD=HEALED
        rm -f "$LEASE"
        echo MIBR_BOOT_GUARD=CLEARED
        exit $rc
        ;;
    reset)
        lease_get || { echo MIBR_BOOT_GUARD=RESET_BUSY; exit 1; }
        reset_all
        rc=$?
        rm -f "$LEASE"
        if [ "$rc" -eq 0 ]; then echo MIBR_BOOT_GUARD=RESET; else echo MIBR_BOOT_GUARD=RESET_FAILED; fi
        exit $rc
        ;;
esac
echo 'usage: boot-guard.ksh check|clear|reset'
exit 2
