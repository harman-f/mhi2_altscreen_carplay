#!/bin/sh
# Shared helpers of mibr-install.ksh and mibr-status.ksh. Sourced, never run.
# Target: QNX 6.5 pdksh / POSIX sh. Uses only grep, sort, cp, mv, rm, chmod, ls,
# mkdir, df, sync, mount, cat and the package's own sha256sum. No find, date,
# stat, diff, comm, xargs. awk/sed are located lazily (only transforms need them).
#
# Callers set PKG (extracted package root) before sourcing.
#
# Unit roots and their host-test overrides (logical unit path -> real path):
#   /mnt/app -> $MIBR_APP   /mnt/system -> $MIBR_SYSTEM   /mnt/app/eso -> $MIBR_ESO
#   /ifs     -> $MIBR_IFS

# Environment bootstrap, M.I.B. pattern (docs/MHI2_SHELL_RUNTIME_CONVENTION.md: every entry
# point sets its own PATH / LD_LIBRARY_PATH and drops LD_PRELOAD; never trust the login shell).
# The SSH login PATH lacks /mnt/app/armle/usr/bin, where the unit's awk lives. Package helpers
# (sha256sum) come first. MIBR_TOOL_DIRS replaces the unit dirs in host tests.
TOOL_DIRS=${MIBR_TOOL_DIRS:-/proc/boot:/bin:/usr/bin:/usr/sbin:/sbin:/mnt/app/media/gracenote/bin:/mnt/app/armle/bin:/mnt/app/armle/sbin:/mnt/app/armle/usr/bin:/mnt/app/armle/usr/sbin}
PATH=$PKG/installer/bin:$PKG/common/bin:$TOOL_DIRS
export PATH
LD_LIBRARY_PATH=${MIBR_LD_DIRS:-/lib:/eso/lib:/mnt/app/usr/lib:/mnt/app/armle/lib:/mnt/app/armle/lib/dll:/mnt/app/armle/usr/lib}${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}
export LD_LIBRARY_PATH
unset LD_PRELOAD

APP=${MIBR_APP:-/mnt/app}
SYSTEM=${MIBR_SYSTEM:-/mnt/system}
ESO=${MIBR_ESO:-$APP/eso}
OTA=${MIBR_OTA:-/mnt/ota}
IFS_ROOT=${MIBR_IFS:-/ifs}
ROOT=$APP/root
NEW=$ROOT/mibr
LNEW=/mnt/app/root/mibr
LLSD=/mnt/app/eso/hmi/lsd/lsd.sh
LSD=$ESO/hmi/lsd/lsd.sh
JXE=$IFS_ROOT/lsd.jxe
LOCK=${MIBR_LOCK_FILE:-/tmp/mibr-install.lock}

# Backups live on the SD card, never on the unit's flash (wear). The SD (FAT32, normally mounted
# read-only) is remounted read-write only for the writes. Layout (real path = logical path):
#   $SDROOT/MIBR-Backup/<unit-key>/backup/<install-id>/...   the tree the installer used to keep in
#   $NEW/backup/<id>; installed.manifest and receipts keep the relative name "backup/<id>/..." and
#   bkfile maps it. FAT keeps no modes or links: modes are carried by MANIFEST / receipts.
# The only flash trace is $BKPTR (one line "key=<unit-key>"); it tells uninstall/rollback where to
# look. No pointer = pre-r14 install whose backups still sit on flash ($NEW/backup).
SDROOT=${MIBR_SD_ROOT:-/fs/sda0}
SDTOP=MIBR-Backup
BKPTR=$NEW/state/backup-root
MNT_SD=0
BKMODE=flash
BKBASE=$NEW/backup
BKKEY=

BEGIN_NEW="# MIBR-RUNTIME BEGIN"
END_NEW="# MIBR-RUNTIME END"
BEGIN_OLD="# MIBR-KIT BEGIN"
END_OLD="# MIBR-KIT END"

LOCKED=0
MNT_APP=0
MNT_SYS=0
MNT_OTA=0
RO_FAIL=0
BLOCKS=0
WARNS=0
LOG=${LOG:-}
W=

say(){
  echo "$*"
  if [ -n "$LOG" ]; then echo "$*" >> "$LOG" 2>/dev/null; fi
  return 0
}
warn(){ WARNS=$((WARNS + 1)); say "  WARN  $*"; }
block(){ BLOCKS=$((BLOCKS + 1)); say "  BLOCK $*"; }
ok(){ say "  OK    $*"; }
die(){
  _rc=$1; shift
  say "MIBR_INSTALL=FAIL $*"
  exit "$_rc"
}

# ---------------------------------------------------------------- mounts, lock, cleanup
no_mount(){
  [ "${MIBR_NO_MOUNT:-}" = 1 ] || [ "${MIBR_MIGRATE_NO_MOUNT:-}" = 1 ]
}

# mnt_sd_rw: remount the backup SD read-write once (the exit trap restores read-only).
mnt_sd_rw(){
  if [ "$MNT_SD" = 0 ] && ! no_mount; then
    # Already writable (probe): leave it alone and never "restore" it. Only a remount done here is undone.
    # MIBR_SD_FORCE_RO=1 skips the probe (host tests, where root can write anywhere).
    _sp=$SDROOT/.mibr-rwprobe.$$
    if [ "${MIBR_SD_FORCE_RO:-}" != 1 ] && ( echo probe > "$_sp" ) 2>/dev/null; then
      rm -f "$_sp"
      return 0
    fi
    rm -f "$_sp" 2>/dev/null
    mount -uw "$SDROOT" >/dev/null 2>&1 || return 1
    MNT_SD=1
  fi
  return 0
}

# mnt_rw REALPATH: remount the owning partition read-write once.
mnt_rw(){
  case $1 in
    "$SYSTEM"/*|"$SYSTEM")
      if [ "$MNT_SYS" = 0 ] && ! no_mount; then
        mount -uw "$SYSTEM" >/dev/null 2>&1 || return 1
        MNT_SYS=1
      fi ;;
    "$OTA"/*|"$OTA")
      # /mnt/ota is a separate, normally read-only partition (only libbtwcp.so of the optional wireless
      # module lives there). Like the SD: remount only when a write probe fails, restore only a remount done here.
      if [ "$MNT_OTA" = 0 ] && ! no_mount; then
        _op=$OTA/.mibr-rwprobe.$$
        if ( echo probe > "$_op" ) 2>/dev/null; then rm -f "$_op"; return 0; fi
        rm -f "$_op" 2>/dev/null
        mount -uw "$OTA" >/dev/null 2>&1 || return 1
        MNT_OTA=1
      fi ;;
    *)
      if [ "$MNT_APP" = 0 ] && ! no_mount; then
        mount -uw "$APP" >/dev/null 2>&1 || return 1
        MNT_APP=1
      fi ;;
  esac
  return 0
}

mnt_ro(){
  if [ "$MNT_SYS" = 1 ] || [ "$MNT_APP" = 1 ] || [ "$MNT_SD" = 1 ] || [ "$MNT_OTA" = 1 ]; then
    sync || { say "  BLOCK sync failed before read-only restore"; RO_FAIL=1; }
  fi
  if [ "$MNT_SYS" = 1 ]; then
    if mount -ur "$SYSTEM" >/dev/null 2>&1; then MNT_SYS=0
    else say "  BLOCK $SYSTEM not back to read-only"; RO_FAIL=1; fi
  fi
  if [ "$MNT_APP" = 1 ]; then
    if mount -ur "$APP" >/dev/null 2>&1; then MNT_APP=0
    else say "  BLOCK $APP not back to read-only"; RO_FAIL=1; fi
  fi
  if [ "$MNT_OTA" = 1 ]; then
    if mount -ur "$OTA" >/dev/null 2>&1; then MNT_OTA=0
    else say "  BLOCK $OTA not back to read-only"; RO_FAIL=1; fi
  fi
  if [ "$MNT_SD" = 1 ]; then
    if mount -ur "$SDROOT" >/dev/null 2>&1; then MNT_SD=0
    else MNT_SD=0; WARNS=$((WARNS + 1)); say "  WARN  $SDROOT could not be set back to read-only (the SD only holds backups; no persistent unit filesystem is affected)"; fi
  fi
}

cleanup(){
  _crc=$?
  trap '' 0
  mnt_ro
  if [ -n "$W" ]; then rm -rf "$W"; fi
  if [ "$LOCKED" = 1 ]; then rm -f "$LOCK"; fi
  if [ "$RO_FAIL" = 1 ] && [ "$_crc" -eq 0 ]; then
    say "MIBR_INSTALL=FAIL persistent filesystems could not be confirmed read-only"
    _crc=21
  fi
  exit "$_crc"
}

acquire_lock(){
  _n=0
  while [ "$_n" -lt 3 ]; do
    if ( set -C; echo $$ > "$LOCK" ) 2>/dev/null; then LOCKED=1; return 0; fi
    _op=$(cat "$LOCK" 2>/dev/null)
    if [ -z "$_op" ]; then sleep 1; _op=$(cat "$LOCK" 2>/dev/null); fi
    case $_op in
      ''|*[!0-9]*) ;;
      *) if kill -0 "$_op" 2>/dev/null; then say "lock held by live pid $_op"; return 1; fi ;;
    esac
    rm -f "$LOCK"
    _n=$((_n + 1))
  done
  return 1
}

# mkwork: private work directory. On QNX MU1440 /tmp (= /dev/shmem) holds no directories,
# so prefer /ramdisk, then /fs/tmpfs (data only; nothing is executed from it).
mkwork(){
  for _wd in ${TMPDIR:-} /ramdisk /fs/tmpfs /tmp; do
    [ -n "$_wd" ] && [ -d "$_wd" ] || continue
    W=$_wd/mibr-install.$$
    rm -rf "$W" 2>/dev/null
    if mkdir "$W" 2>/dev/null && : > "$W/.probe" 2>/dev/null; then rm -f "$W/.probe"; return 0; fi
    rm -rf "$W" 2>/dev/null
  done
  W=
  return 1
}

# ---------------------------------------------------------------- small helpers
find_cmd(){
  _c=$1
  case $_c in
    */*) [ -x "$_c" ] && { echo "$_c"; return 0; } ;;
    *)
      _old=$IFS
      IFS=:
      # ksh splits only expansion results on IFS, so the list must come from a variable.
      _sp=$TOOL_DIRS:$PATH
      for _d in $_sp; do
        [ -n "$_d" ] || continue
        if [ -x "$_d/$_c" ]; then IFS=$_old; echo "$_d/$_c"; return 0; fi
      done
      IFS=$_old ;;
  esac
  return 1
}

if [ -x /bin/ksh ]; then SH_BIN=/bin/ksh; else SH_BIN=sh; fi

# out LINE: write one line verbatim. The unit's ksh has no printf (builtin or binary) and its
# echo interprets backslashes: use print -r when the shell has it, else a here-document
# (expansion results inside a here-document are not re-scanned for backslashes).
if [ "$( (print -r -- '-n a\\tb') 2>/dev/null)" = '-n a\\tb' ]; then
  out(){ print -r -- "$1"; }
  OUT_IMPL=print
else
  out(){
    cat <<MIBR_OUT_EOF
$1
MIBR_OUT_EOF
  }
  OUT_IMPL=heredoc
fi
OUT_OK=0
_out_probe='-n a\\tb\\\\c %s $x'
[ "$(out "$_out_probe")" = "$_out_probe" ] && OUT_OK=1

# Tools the installer runs outside the shell (preflight in step 1). awk is looked up lazily
# (train, transforms). Never: printf, sed, tr, find, sort, cut, date (absent or unproven).
NEED_TOOLS="cat cp mv rm chmod ls mkdir grep df sync mount head tail sleep"


is_sha(){
  case $1 in
    *[!0123456789abcdef]*) return 1 ;;
  esac
  [ ${#1} -eq 64 ]
}

safe_rel(){
  case $1 in
    ''|/*|*..*|*//*|*' '*|*/) return 1 ;;
  esac
  return 0
}

# Logical unit path -> real path (host tests relocate the roots).
rebase(){
  case $1 in
    *..*|*' '*) return 1 ;;
    /mnt/system/*) echo "$SYSTEM/${1#/mnt/system/}" ;;
    /mnt/ota/*) echo "$OTA/${1#/mnt/ota/}" ;;
    /mnt/app/eso/*) echo "$ESO/${1#/mnt/app/eso/}" ;;
    /mnt/app/*) echo "$APP/${1#/mnt/app/}" ;;
    /ifs/*) echo "$IFS_ROOT/${1#/ifs/}" ;;
    *) return 1 ;;
  esac
}

under_new(){ case $1 in "$LNEW"/*) return 0 ;; esac; return 1; }
is_config(){ case $1 in "$LNEW"/config/*) return 0 ;; esac; return 1; }

find_sha(){
  SHA=${MIBR_SHA256:-}
  if [ -z "$SHA" ]; then
    for _c in "$PKG/installer/bin/sha256sum" "$PKG/installer/sha256sum" "$PKG/installer/lib/sha256sum" "$PKG/common/bin/sha256sum"; do
      if [ -x "$_c" ]; then SHA=$_c; break; fi
    done
  fi
  [ -n "$SHA" ] || return 1
  export MIBR_SHA256="$SHA"
  return 0
}

# sha_of FILE: hash, or "missing" / "error".
sha_of(){
  if [ ! -f "$1" ]; then echo missing; return 0; fi
  set -- $("$SHA" "$1" 2>/dev/null)
  echo "${1:-error}"
}

# mode_of FILE: 755 / 644 / 600 (the only modes the unit's files use); else fail.
mode_of(){
  set -- $(ls -ld "$1" 2>/dev/null) || return 1
  case ${1:-} in
    -rwxr-xr-x) echo 755 ;;
    -rw-r--r--) echo 644 ;;
    -rw-------) echo 600 ;;
    *) return 1 ;;
  esac
}

size_of(){
  set -- $(ls -l "$1" 2>/dev/null)
  echo "${5:--}"
}

# getkey FILE KEY: value of the first KEY=value line (empty if absent).
getkey(){
  _gk=
  while IFS= read -r _gl || [ -n "$_gl" ]; do
    case $_gl in "$2="*) _gk=${_gl#*=}; break ;; esac
  done < "$1" 2>/dev/null
  echo "$_gk"
}

# safe_replace TMP DEST: put TMP at DEST without ever losing the only copy of DEST.
# mv first; if that fails (FAT/fs-dos refusing to overwrite) move DEST aside, move TMP in, and only
# then drop the aside copy. On any failure DEST is restored and TMP is kept (return 1).
safe_replace(){
  mv "$1" "$2" 2>/dev/null && return 0
  [ -e "$2" ] || return 1
  _so=$2.mibr-old.$$
  mv "$2" "$_so" 2>/dev/null || return 1
  if mv "$1" "$2" 2>/dev/null; then rm -f "$_so"; return 0; fi
  mv "$_so" "$2" 2>/dev/null
  return 1
}

# put SRC DST SHA MODE: tmp + chmod + mv, read back.
put(){
  _pd=${2%/*}
  mkdir -p "$_pd" || return 1
  _pt=$2.mibr-tmp.$$
  cp "$1" "$_pt" && chmod "$4" "$_pt" && [ "$(sha_of "$_pt")" = "$3" ] && mv "$_pt" "$2" || { rm -f "$_pt"; return 1; }
  [ "$(sha_of "$2")" = "$3" ]
}

# sdput SRC DST SHA: copy onto the backup SD (FAT: no chmod), tmp + mv, read back.
sdput(){
  mkdir -p "${2%/*}" || return 1
  _pt=$2.mibr-tmp.$$
  cp "$1" "$_pt" && [ "$(sha_of "$_pt")" = "$3" ] || { rm -f "$_pt"; return 1; }
  safe_replace "$_pt" "$2" || return 1
  [ "$(sha_of "$2")" = "$3" ]
}

# sdput_text DST: stdin -> backup SD (tmp + mv, no chmod).
sdput_text(){
  mkdir -p "${1%/*}" || return 1
  _pt=$1.mibr-tmp.$$
  cat > "$_pt" || { rm -f "$_pt"; return 1; }
  safe_replace "$_pt" "$1" || return 1
}

# bk_resolve: BKMODE/BKBASE/BKKEY from the flash pointer (read-only). Fails on a malformed pointer.
bk_resolve(){
  BKMODE=flash; BKBASE=$NEW/backup; BKKEY=
  [ -f "$BKPTR" ] || return 0
  BKKEY=$(getkey "$BKPTR" key)
  case $BKKEY in ''|*[!A-Za-z0-9._-]*|.*) BKKEY=; return 1 ;; esac
  BKMODE=sd; BKBASE=$SDROOT/$SDTOP/$BKKEY/backup
  MIBR_BACKUP_ROOT=$BKBASE; export MIBR_BACKUP_ROOT
  return 0
}

# bkfile REL: real path of a manifest/receipt-relative backup file ("backup/<id>/...").
bkfile(){
  case $1 in
    backup/*) echo "$BKBASE/${1#backup/}" ;;
    *) echo "$NEW/$1" ;;
  esac
}

# put_text DST MODE: stdin -> tmp + mv (no hash check).
put_text(){
  _pd=${1%/*}
  mkdir -p "$_pd" || return 1
  _pt=$1.mibr-tmp.$$
  cat > "$_pt" && chmod "$2" "$_pt" && mv "$_pt" "$1" || { rm -f "$_pt"; return 1; }
}

# ---------------------------------------------------------------- package integrity
walk(){
  for _e in "$1"/* "$1"/.[!.]*; do
    if [ -L "$_e" ]; then echo "$_e"; continue; fi
    [ -e "$_e" ] || continue
    if [ -d "$_e" ]; then ( walk "$_e" ); else echo "$_e"; fi
  done
}

# verify_package: every PACKAGE.sha256 row matches, no unlisted or symlinked file,
# and the installer's own files are covered. Writes $W/pkg.sums ("hash path").
verify_package(){
  _ps=$PKG/PACKAGE.sha256
  [ -f "$_ps" ] || { say "PACKAGE_SHA256 missing"; return 1; }
  : > "$W/pkg.sums"
  _bad=0
  while IFS= read -r _l || [ -n "$_l" ]; do
    case $_l in ''|'#'*) continue ;; esac
    _h=${_l%%  *}
    _p=${_l#*  }
    if ! is_sha "$_h" || [ "$_l" != "$_h  $_p" ] || ! safe_rel "$_p"; then
      say "PACKAGE_SHA256 malformed row: $_l"; _bad=1; continue
    fi
    if [ "$(sha_of "$PKG/$_p")" != "$_h" ]; then say "PACKAGE_MISMATCH $_p"; _bad=1; continue; fi
    echo "$_h $_p" >> "$W/pkg.sums"
  done < "$_ps"
  for _r in installer/mibr-install.ksh installer/lib/mibr-common.ksh installer/lib/migrate-root.ksh \
            installer/select-profile.ksh installer/config/profiles.list installer/config/root-migration.list \
            installer/config/lsd-block.txt; do
    if ! grep -q " $_r\$" "$W/pkg.sums"; then say "PACKAGE_INCOMPLETE $_r is not covered by PACKAGE.sha256"; _bad=1; fi
  done
  walk "$PKG" > "$W/pkg.files"
  while IFS= read -r _f; do
    _rel=${_f#"$PKG"/}
    case $_rel in PACKAGE.sha256|mibr-install.log) continue ;; esac
    if [ -L "$_f" ]; then say "PACKAGE_SYMLINK $_rel"; _bad=1; continue; fi
    if ! grep -q " $_rel\$" "$W/pkg.sums"; then say "PACKAGE_UNLISTED $_rel"; _bad=1; fi
  done < "$W/pkg.files"
  [ "$_bad" = 0 ]
}

# pkg_sha PATH: recorded sha of a verified package file.
pkg_sha(){
  while read -r _ph _pp; do
    if [ "$_pp" = "$1" ]; then echo "$_ph"; return 0; fi
  done < "$W/pkg.sums"
  return 1
}

# ---------------------------------------------------------------- manifests and receipts
# mf_find FILE TARGET: sets MF_SHA MF_MODE MF_STATE MF_BK MF_PRE from an installed.manifest row.
mf_find(){
  MF_SHA=; MF_MODE=; MF_STATE=; MF_BK=; MF_PRE=
  [ -f "$1" ] || return 1
  while read -r mf_s mf_m mf_t mf_st mf_bk mf_pre; do
    case $mf_s in ''|'#'*) continue ;; esac
    if [ "$mf_t" = "$2" ]; then MF_SHA=$mf_s; MF_MODE=$mf_m; MF_STATE=$mf_st; MF_BK=$mf_bk; MF_PRE=$mf_pre; return 0; fi
  done < "$1"
  return 1
}

# known_state FILE TARGET SHA: label of a known-previous state, or fail.
known_state(){
  [ -f "$1" ] || return 1
  while read -r ks_t ks_s ks_l; do
    case $ks_t in ''|'#'*) continue ;; esac
    if [ "$ks_t" = "$2" ] && [ "$ks_s" = "$3" ]; then echo "${ks_l:-known}"; return 0; fi
  done < "$1"
  return 1
}

# ---------------------------------------------------------------- lsd.sh block handling
# lsd_scan FILE: sets LSD_J9 LSD_NB LSD_NE LSD_OB LSD_OE LSD_DSI LSD_DSI_NO.
lsd_scan(){
  LSD_J9=$(grep -c '^\$J9 ' "$1")
  LSD_NB=$(grep -c "^$BEGIN_NEW" "$1")
  LSD_NE=$(grep -c "^$END_NEW" "$1")
  LSD_OB=$(grep -c "^$BEGIN_OLD" "$1")
  LSD_OE=$(grep -c "^$END_OLD" "$1")
  LSD_DSI=$(grep -c '^DSITRACER_ACTIVATED=' "$1")
  LSD_DSI_NO=$(grep -c '^DSITRACER_ACTIVATED=no$' "$1")
}

emit_block(){
  out "$BEGIN_NEW $BLOCKVER"
  while IFS= read -r _b || [ -n "$_b" ]; do out "$_b"; done < "$BLOCKFILE"
  out "$END_NEW"
}

# lsd_filter IN OUT MODE DSI: copy IN to OUT, handling only our MIBR block(s).
#   MODE install  replace the block in place (or insert before the single J9 line)
#   MODE remove   drop the block
#   DSI  keep | yes | no   value forced onto the DSITRACER_ACTIVATED line
# Needs BLOCKFILE and BLOCKVER for install. Foreign lines are copied verbatim.
lsd_filter(){
  _in=$1; _out=$2; _mode=$3; _dsi=$4
  _placed=0; _skip=0
  : > "$_out" || return 1
  while IFS= read -r _ln || [ -n "$_ln" ]; do
    if [ "$_skip" = 1 ]; then
      case $_ln in
        "$END_NEW"*|"$END_OLD"*) _skip=0 ;;
      esac
      continue
    fi
    case $_ln in
      "$BEGIN_NEW"*|"$BEGIN_OLD"*)
        _skip=1
        if [ "$_mode" = install ] && [ "$_placed" = 0 ]; then emit_block >> "$_out"; _placed=1; fi
        continue ;;
      DSITRACER_ACTIVATED=no|DSITRACER_ACTIVATED=yes)
        if [ "$_dsi" != keep ]; then _ln="DSITRACER_ACTIVATED=$_dsi"; fi ;;
      '$J9 '*)
        if [ "$_mode" = install ] && [ "$_placed" = 0 ]; then emit_block >> "$_out"; _placed=1; fi ;;
    esac
    out "$_ln" >> "$_out"
  done < "$_in"
  [ "$_skip" = 0 ]
}

# lsd_body_sha FILE: hash of the lines between the markers of the (single) block;
# sets LSD_BODY_KIND to new or old.
lsd_body_sha(){
  : > "$W/body"
  _in=0; LSD_BODY_KIND=
  while IFS= read -r _ln || [ -n "$_ln" ]; do
    if [ "$_in" = 1 ]; then
      case $_ln in "$END_NEW"*|"$END_OLD"*) break ;; esac
      out "$_ln" >> "$W/body"
      continue
    fi
    case $_ln in
      "$BEGIN_NEW"*) _in=1; LSD_BODY_KIND=new ;;
      "$BEGIN_OLD"*) _in=1; LSD_BODY_KIND=old ;;
    esac
  done < "$1"
  sha_of "$W/body"
}

# lsd_foreign_markers FILE: print the first development-install marker found.
lsd_foreign_markers(){
  [ -f "$PKG/installer/config/legacy-markers.list" ] || return 1
  while IFS= read -r _m || [ -n "$_m" ]; do
    case $_m in ''|'#'*) continue ;; esac
    if grep -qF -- "$_m" "$1"; then echo "$_m"; return 0; fi
  done < "$PKG/installer/config/legacy-markers.list"
  return 1
}
