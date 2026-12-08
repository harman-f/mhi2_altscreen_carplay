#!/bin/ksh
# mibr audio-upmix - install/remove the CarPlay UpMix hook for the Skoda MU1440 (MMX)
# Runs entirely from the SD card. Logs and backups only on the SD card, never on the unit flash.
# Exactly two things change on the unit flash:
#   1. /mnt/app/eso/hooks/libmhi2_audio_hook.so (new file)
#   2. /mnt/system/etc/eso/production/smartphone_integrator.json: one line (children.carplay.envs,
#      LD_PRELOAD gets the hook appended; no extra env entry if LD_PRELOAD already exists)
# Effective after the next unit restart. The default level is OFF (no level source = stock behaviour).
#
# Usage (SSH on the MMX):
#   ksh /fs/sda0/mibr-audio-upmix/audio.ksh check        pre-check, writes only the SD log
#   ksh /fs/sda0/mibr-audio-upmix/audio.ksh install      copy + verify the .so, then patch the JSON
#   ksh /fs/sda0/mibr-audio-upmix/audio.ksh uninstall    restore the JSON (byte-exact from backup), then remove the .so
#   ksh /fs/sda0/mibr-audio-upmix/audio.ksh status       state + whether dio_manager has loaded the hook
#   ksh /fs/sda0/mibr-audio-upmix/audio.ksh level off|normal|intense|clear|show

# Host-test hook only: MIBR_AUDIO_ROOT is a path prefix for every file the script reads or writes on the unit,
# and it keeps the caller's PATH unchanged (the test supplies a QNX-poor PATH). Unset (the unit) it is empty,
# the unit tool directories are added to PATH and all paths are the real absolute ones.
ROOT=${MIBR_AUDIO_ROOT:-}
if [ -z "$ROOT" ]; then
  PATH=/proc/boot:/bin:/usr/bin:/sbin:/usr/sbin:/mnt/app/armle/bin:/mnt/app/armle/sbin:/mnt/app/armle/usr/bin:/mnt/app/armle/usr/sbin:$PATH
fi
export PATH

MODE=$1
ARG=$2

# HOOK_ENTRY is the path that is written into the JSON and always stays the unit path.
TARGET=$ROOT/mnt/system/etc/eso/production/smartphone_integrator.json
HOOK_ENTRY=/mnt/app/eso/hooks/libmhi2_audio_hook.so
HOOK_DIR=$ROOT/mnt/app/eso/hooks
HOOK_DEST=$HOOK_DIR/libmhi2_audio_hook.so
LEVELFILE=$ROOT/tmp/mhi2_audio_level
MENUFILE=$ROOT/mnt/app/root/mibr/config/features/audio-upmix.conf
EXP_AIRPLAY=193a4fd9101ec2aa05e7159cfa307b96500810d379ca74a194f172adc13a46b5
AIRPLAY=$ROOT/mnt/app/eso/lib/libairplay.so
AWK=$ROOT/mnt/app/armle/usr/bin/awk
# Position in LD_PRELOAD: last = behind existing hooks (default), first = in front
ORDER=last

# --- find the SD card ---
SDROOT=
for d in $ROOT/fs/sda0 $ROOT/fs/sdb0 $ROOT/net/mmx/fs/sda0 $ROOT/net/mmx/fs/sdb0; do
  if [ -f "$d/mibr-audio-upmix/audio.ksh" ]; then
    SDROOT=$d
    break
  fi
done
if [ -z "$SDROOT" ]; then
  echo "ERROR: kit not found on the SD card"
  exit 1
fi
KIT=$SDROOT/mibr-audio-upmix
SHA=$KIT/bin/sha256sum
HOOK_SRC=$KIT/lib/libmhi2_audio_hook.so
STATE=$KIT/state
BACKUP=$STATE/si.pre-audio.json
CAND=$STATE/si.candidate.json
if [ -f "$KIT/config" ]; then
  . "$KIT/config"
fi

# --- make the SD writable + write test ---
# Remember the initial state: if the SD was already writable (e.g. telemetry), it stays writable at the end.
SDWAS=ro
if ( echo x > "$SDROOT/.mhi2_rwprobe" ) 2>/dev/null; then
  SDWAS=rw
  rm -f "$SDROOT/.mhi2_rwprobe"
fi
mount -uw "$SDROOT" 2>/dev/null
LOGDIR=$KIT/log
for dd in "$LOGDIR" "$STATE"; do
  if [ ! -d "$dd" ]; then
    mkdir "$dd"
  fi
done
echo probe > "$LOGDIR/.wtest" 2>/dev/null
if [ ! -f "$LOGDIR/.wtest" ]; then
  echo "ERROR: SD not writable - aborting, nothing changed"
  exit 1
fi
rm -f "$LOGDIR/.wtest"
n=1
while [ -e "$LOGDIR/audio-$n.log" ]; do
  n=$((n+1))
done
LOG=$LOGDIR/audio-$n.log

log() {
  echo "$*"
  echo "$*" >> "$LOG"
}

# Level sources of the hook: 1. session override in /tmp, 2. the menu switch's durable file (value=...), 3. off.
show_levels() {
  MV=off
  if [ -r "$MENUFILE" ]; then
    while IFS= read -r ML; do
      case "$ML" in
      value=*) MV=${ML#value=} ;;
      esac
    done < "$MENUFILE"
  else
    MV="off (no menu file)"
  fi
  log "level menu switch: $MV"
  if [ -f "$LEVELFILE" ]; then
    log "level session override: $(cat "$LEVELFILE")"
  else
    log "level session override: none"
  fi
}

finish() {
  log "# FINISH log=$LOG sd_before=$SDWAS"
  sync
  if [ "$SDWAS" = ro ]; then
    mount -ur "$SDROOT" 2>/dev/null
  fi
}

die() {
  log "ERROR: $*"
  finish
  exit 2
}

trap 'log "# ABORTED by signal"; finish; exit 130' INT TERM

hash256() {
  HL=$("$SHA" "$1" 2>/dev/null) || return 1
  set -- $HL
  [ -n "$1" ] || return 1
  echo "$1"
}

expected_hook_sha() {
  if [ -f "$HOOK_SRC.sha256" ]; then
    set -- $(cat "$HOOK_SRC.sha256")
    echo "$1"
  fi
}

# Pre-check. Writes only $CAND (SD). Returns 0 = ready, 4 = already installed.
precheck() {
  [ -x "$SHA" ] || die "SHA helper missing or not executable: $SHA"
  [ -x "$AWK" ] || die "awk missing: $AWK"
  [ -r "$TARGET" ] || die "$TARGET missing"
  [ -f "$HOOK_SRC" ] || die "$HOOK_SRC missing"
  H=$(hash256 "$AIRPLAY")
  [ "$H" = "$EXP_AIRPLAY" ] || die "libairplay hash mismatch: $H"
  log "OK libairplay $H"
  EXPH=$(expected_hook_sha)
  [ -n "$EXPH" ] || die "expected hash file $HOOK_SRC.sha256 missing"
  SRCH=$(hash256 "$HOOK_SRC")
  [ "$SRCH" = "$EXPH" ] || die "hook on SD damaged: $SRCH != $EXPH"
  log "OK hook on SD $SRCH"
  CUR=$(hash256 "$TARGET")
  log "INFO smartphone_integrator.json current $CUR"
  "$AWK" -v hook="$HOOK_ENTRY" -v mode=add -v order="$ORDER" -f "$KIT/awk/patch_si.awk" "$TARGET" > "$CAND"
  rc=$?
  if [ $rc -eq 4 ]; then
    log "INFO hook already present in the JSON"
    return 4
  fi
  [ $rc -eq 0 ] || die "JSON patch not possible (awk rc=$rc; 3=carplay.envs missing, 5=unknown layout)"
  "$AWK" -f "$KIT/awk/compare.awk" "$TARGET" "$CAND" >> "$LOG" 2>&1
  rc=$?
  "$AWK" -f "$KIT/awk/compare.awk" "$TARGET" "$CAND"
  [ $rc -eq 0 ] || die "validation of the new JSON failed"
  grep -F -q "$HOOK_ENTRY" "$CAND" || die "hook path missing in the new JSON"
  grep -F -q '"gal"' "$CAND" || die "candidate incomplete (gal)"
  grep -F -q '"carplay"' "$CAND" || die "candidate incomplete (carplay)"
  log "OK candidate $(hash256 "$CAND")"
  return 0
}

loadtest() {
  so=$1
  log "# load test: LD_PRELOAD=$so uname -a"
  LD_PRELOAD=$so uname -a >> "$LOG" 2>&1
  lrc=$?
  log "# load test rc=$lrc"
  return $lrc
}

log "# audio-upmix run $n mode=$MODE arg=$ARG sd=$SDROOT order=$ORDER"

# Put the hook file on flash + hash + load test. The JSON is NEVER touched here.
place_hook() {
  EXPH=$(expected_hook_sha)
  if [ -f "$HOOK_DEST" ] && [ "$(hash256 "$HOOK_DEST")" = "$EXPH" ]; then
    log "OK hook already on flash $EXPH"
  else
    mount -uw /mnt/app 2>/dev/null || die "mount -uw /mnt/app failed"
    if [ ! -d "$HOOK_DIR" ]; then
      mkdir "$HOOK_DIR"
    fi
    cp "$HOOK_SRC" "$HOOK_DEST.new" && chmod 755 "$HOOK_DEST.new" && mv "$HOOK_DEST.new" "$HOOK_DEST"
    prc2=$?
    sync
    mount -ur /mnt/app 2>/dev/null
    [ $prc2 -eq 0 ] || return 1
    DH=$(hash256 "$HOOK_DEST")
    [ "$DH" = "$EXPH" ] || return 2
    log "OK hook on flash $HOOK_DEST $DH"
  fi
  loadtest "$HOOK_DEST" || return 3
  return 0
}

case "$MODE" in
check)
  precheck
  prc=$?
  log "# control: missing preload file (expected: the test program aborts, rc!=0):"
  LD_PRELOAD=/nonexistent/mhi2_missing.so uname -a >> "$LOG" 2>&1
  log "# missing file: rc=$?"
  loadtest "$HOOK_SRC"
  log "# load test von SD rc=$? (0 = loader accepts the .so)"
  log "CHECK_DONE precheck_rc=$prc (0=ready, 4=already installed)"
  ;;
install)
  precheck
  prc=$?
  if [ $prc -eq 4 ]; then
    # The hook path is already in the JSON (own install or the wireless start path). A missing preload file would be
    # fatal for dio_manager -> make sure the file exists, leave the JSON unchanged.
    log "Hook already in the JSON - JSON stays unchanged, checking only the hook file"
    place_hook
    prc=$?
    [ $prc -eq 0 ] || die "hook file could not be placed (rc=$prc) - the JSON points to it: run 'audio.ksh uninstall' IMMEDIATELY or check the hook manually"
    log "INSTALL_OK REBOOT_REQUIRED=YES (JSON unchanged, hook file present)"
    finish
    exit 0
  fi
  CUR=$(hash256 "$TARGET")
  # Back up the current JSON (state before audio) on the SD card
  if [ -f "$BACKUP" ] && [ ! -f "$STATE/si.with-audio.sha256" ]; then
    # The backup is from an earlier, uninstalled cycle -> archive it on the SD card (do not delete)
    a=1
    while [ -e "$BACKUP.old$a" ]; do
      a=$((a+1))
    done
    mv "$BACKUP" "$BACKUP.old$a" && mv "$BACKUP.sha256" "$BACKUP.old$a.sha256" 2>/dev/null
    log "INFO old SD backup archived as $BACKUP.old$a"
  fi
  if [ -f "$BACKUP" ]; then
    BH=$(hash256 "$BACKUP")
    [ "$BH" = "$CUR" ] || die "existing SD backup ($BH) does not match the current JSON ($CUR) - please check"
  else
    cp "$TARGET" "$BACKUP" || die "backup to SD failed"
    BH=$(hash256 "$BACKUP")
    [ "$BH" = "$CUR" ] || die "backup hash wrong"
    echo "$BH  si.pre-audio.json" > "$BACKUP.sha256"
  fi
  log "OK Backup $BACKUP $BH"
  CANDH=$(hash256 "$CAND")
  # 1.+2. hook on flash, hash, load test (JSON still unchanged)
  place_hook
  prc=$?
  if [ $prc -ne 0 ]; then
    mount -uw /mnt/app 2>/dev/null
    rm -f "$HOOK_DEST"
    sync
    mount -ur /mnt/app 2>/dev/null
    die "hook placement failed (rc=$prc: 1 copy, 2 hash, 3 load test) - hook removed, JSON unchanged"
  fi
  # 3. write the JSON
  mount -uw /mnt/system 2>/dev/null || die "mount -uw /mnt/system failed (hook placed, JSON unchanged -> no effect)"
  cp "$CAND" "$TARGET.audio-new" && chmod 644 "$TARGET.audio-new" && mv "$TARGET.audio-new" "$TARGET"
  rc=$?
  sync
  mount -ur /mnt/system 2>/dev/null
  NH=$(hash256 "$TARGET")
  if [ $rc -ne 0 ] || [ "$NH" != "$CANDH" ]; then
    log "ERROR writing the JSON rc=$rc hash=$NH - restoring the backup"
    mount -uw /mnt/system 2>/dev/null
    cp "$BACKUP" "$TARGET.audio-restore" && mv "$TARGET.audio-restore" "$TARGET"
    sync
    mount -ur /mnt/system 2>/dev/null
    log "Restored: $(hash256 "$TARGET")"
    die "installation aborted"
  fi
  echo "$NH  si.with-audio.json" > "$STATE/si.with-audio.sha256"
  log "OK JSON $NH"
  log "INSTALL_OK REBOOT_REQUIRED=YES (default level OFF; switch it in the MIBR menu: CarPlay UpMix)"
  ;;
uninstall)
  [ -x "$SHA" ] || die "SHA helper missing: $SHA"
  [ -x "$AWK" ] || die "awk missing: $AWK"
  CUR=$(hash256 "$TARGET")
  WITH=
  if [ -f "$STATE/si.with-audio.sha256" ]; then
    set -- $(cat "$STATE/si.with-audio.sha256")
    WITH=$1
  fi
  if grep -F -q "$HOOK_ENTRY" "$TARGET"; then
    if [ -n "$WITH" ] && [ "$CUR" = "$WITH" ] && [ -f "$BACKUP" ]; then
      set -- $(cat "$BACKUP.sha256")
      [ "$(hash256 "$BACKUP")" = "$1" ] || die "SD backup damaged"
      SRC=$BACKUP
      log "JSON unchanged since install -> byte-exact restore from backup"
    else
      log "JSON changed since install -> removing only the hook entry surgically"
      "$AWK" -v hook="$HOOK_ENTRY" -v mode=remove -f "$KIT/awk/patch_si.awk" "$TARGET" > "$STATE/si.remove.json"
      [ $? -eq 0 ] || die "removal via awk not possible"
      "$AWK" -f "$KIT/awk/compare.awk" "$TARGET" "$STATE/si.remove.json" >> "$LOG" 2>&1 || die "validation of the removal failed"
      SRC=$STATE/si.remove.json
    fi
    SRCH=$(hash256 "$SRC")
    mount -uw /mnt/system 2>/dev/null || die "mount -uw /mnt/system failed"
    cp "$SRC" "$TARGET.audio-restore" && chmod 644 "$TARGET.audio-restore" && mv "$TARGET.audio-restore" "$TARGET"
    rc=$?
    sync
    mount -ur /mnt/system 2>/dev/null
    [ $rc -eq 0 ] && [ "$(hash256 "$TARGET")" = "$SRCH" ] || die "JSON restore failed - hook NOT removed"
    log "OK JSON $(hash256 "$TARGET")"
  else
    log "JSON does not contain the hook"
  fi
  grep -F -q "$HOOK_ENTRY" "$TARGET" && die "hook still in the JSON - .so stays"
  if [ -f "$HOOK_DEST" ]; then
    mount -uw /mnt/app 2>/dev/null || die "mount -uw /mnt/app failed"
    rm -f "$HOOK_DEST"
    rmdir "$HOOK_DIR" 2>/dev/null
    sync
    mount -ur /mnt/app 2>/dev/null
    [ -f "$HOOK_DEST" ] && die "hook file could not be removed"
    log "OK hook file removed"
  fi
  rm -f "$STATE/si.with-audio.sha256"
  if [ -f "$BACKUP" ]; then
    a=1
    while [ -e "$BACKUP.old$a" ]; do
      a=$((a+1))
    done
    mv "$BACKUP" "$BACKUP.old$a" && mv "$BACKUP.sha256" "$BACKUP.old$a.sha256" 2>/dev/null
    log "INFO SD backup archived as $BACKUP.old$a (the next install backs up the then-current state again)"
  fi
  log "UNINSTALL_OK REBOOT_REQUIRED=YES"
  ;;
status)
  log "JSON: $(hash256 "$TARGET")"
  if grep -F -q "$HOOK_ENTRY" "$TARGET"; then
    log "JSON: hook present"
  else
    log "JSON: hook NOT present"
  fi
  if [ -f "$HOOK_DEST" ]; then
    log "hook file: $(hash256 "$HOOK_DEST")"
  else
    log "hook file: missing"
  fi
  show_levels
  pidin -p dio_manager mem > "$LOGDIR/status-$n-dio-mem.txt" 2>&1
  if grep -F -q libmhi2_audio_hook "$LOGDIR/status-$n-dio-mem.txt"; then
    log "dio_manager: hook LOADED"
  else
    log "dio_manager: hook not loaded (or dio_manager not running)"
  fi
  grep -F -q libmibr_carplay111 "$LOGDIR/status-$n-dio-mem.txt" && log "dio_manager: carplay111 loaded"
  grep -F -q libcarplay_hook "$LOGDIR/status-$n-dio-mem.txt" && log "dio_manager: wireless hook loaded"
  pidin -p dio_manager arg >> "$LOG" 2>&1
  ;;
level)
  # Session override only (a file in /tmp, gone after a restart). The normal switch is the MIBR menu entry
  # "CarPlay UpMix"; a valid override takes precedence over it until it is cleared.
  case "$ARG" in
  off|normal|intense)
    echo "$ARG" > "$LEVELFILE"
    log "session override set: $(cat "$LEVELFILE")"
    ;;
  clear)
    rm -f "$LEVELFILE"
    log "session override cleared (the menu switch applies again)"
    ;;
  show|"")
    show_levels
    ;;
  *)
    log "level must be off, normal, intense, clear or show"
    ;;
  esac
  ;;
*)
  log "usage: audio.ksh check | install | uninstall | status | level off|normal|intense|clear|show"
  ;;
esac

finish
