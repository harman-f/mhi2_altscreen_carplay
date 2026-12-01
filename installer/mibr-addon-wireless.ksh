#!/bin/sh
# MIB Runtime optional add-on installer "wireless": check / apply / uninstall / status.
# Target: QNX 6.5 pdksh (same tool constraints as mibr-install.ksh); also any POSIX sh on a host.
#
#   ksh installer/mibr-addon-wireless.ksh [--check] [--addon DIR] [--manifest FILE]   read-only plan (default)
#   ksh installer/mibr-addon-wireless.ksh --apply [--addon DIR] [--manifest FILE]
#   ksh installer/mibr-addon-wireless.ksh --uninstall
#   ksh installer/mibr-addon-wireless.ksh --status                                   read-only report
#
# The add-on never installs by itself: it needs the MIBR base package (receipt present, profile
# skoda-mu1440-p4526 re-selected from the EEPROM train and the lsd.jxe hash, exactly as the base installer
# does it). The add-on is OFF after the install: no feature marker is set and the Bluetooth wrapper falls
# through to the stock program until the runtime script is switched on explicitly.
#
# Inputs
#   --addon DIR      project-owned add-on files: bin/*.ksh, bin/mibr-wcp-alt-bridge, ... plus PACKAGE.sha256
#                    (rows "sha256  relative/path"; every file listed, none unlisted, no symlink).
#                    Default: <package parent>/wireless-addon.
#   --manifest FILE  externally supplied opaque runtime inputs, one row per file:
#                        target  size  sha256  mode  source
#                    target = carplaymaps/<name> (wireless-receiver-exec, wireless-video-exec, wcp_video_stock,
#                    wcp_video_tap, wcp_receiver at mode 755; libomonob-wireless-maps.so, libv75-transport.so,
#                    libv75-wireless-video-tap.so at 644), carplaymaps/jars/<name> (HMI jars at 644, exactly
#                    MIBR-WcpTouch-MU1440.jar, CarPlayWireless-SI.jar, CarPlayWireless-CP.jar,
#                    MIBR-OmonobPhone-MU1440.jar, CarPlayClusterControls-MU1440.jar; all optional) or exactly
#                    ota/libbtwcp.so. source is relative to the manifest's directory. Every file is checked
#                    against size and sha256 before the first write; an unknown target, a missing or
#                    changed file ends the run without writing. Default: <addon dir>/../wireless-opaque.manifest.
#
# Write targets (all hash-verified, tmp + chmod + mv + read-back)
#   /mnt/app/root/mibr/addons/wireless/{bin,config}            add-on files (own scripts and bridge)
#   /mnt/app/carplaymaps/<8 fixed names>                       opaque runtime inputs at their fixed paths; a directory
#                                                              holding files not in the receipt = BLOCK; the directory
#                                                              is created/removed only if the add-on created it
#   /mnt/ota/libbtwcp.so                                       only this one file; a foreign file there = BLOCK
#   /mnt/system/etc/eso/production/connectivity.json           ONLY stock-file edit: the btstack exec entry
#                                                              "/eso/bin/apps/btstack" -> add-on wrapper.
#                                                              Exactly one match required, else BLOCK. The pre-bytes
#                                                              go to the SD backup root (never flash); uninstall
#                                                              restores them after checking the written bytes.
#   /mnt/app/eso/hmi/lsd/lsd.sh                                a second ONLY-stock-file edit: one marked block inserted
#                                                              directly after the end of the MIBR-RUNTIME block (so before the
#                                                              J9 start line). Exactly one MIBR-RUNTIME block required, else
#                                                              BLOCK. The block is gated at run time (feature marker 1, boot
#                                                              guard not disabling MIBR) and appends the jars listed in
#                                                              addons/wireless/config/hmi-jars.list to BOOTCLASSPATH; it never
#                                                              aborts lsd.sh. Pre-bytes go to the SD like connectivity.json.
#   /mnt/app/root/mibr/version/addon-wireless.{receipt,files}, ownership/<connectivity>.owned, ownership/addon-wireless-lsd.owned
# Order: SD backup -> receipt (pending) -> files -> /mnt/ota -> connectivity.json -> lsd.sh LAST -> receipt (complete).
# A run that stops anywhere is continued by repeating --apply or undone by --uninstall.
#
# Uninstall: stops the runtime (mibr-wireless.ksh stop, bounded wait), restores lsd.sh and connectivity.json first,
#   removes /mnt/ota/libbtwcp.so (only when its bytes are the installed ones), the add-on tree, the runtime flags
#   under /mnt/persist and the receipts. The SD backups are kept.
#
# Exit: 0 ok | 2 usage | 3 profile selection | 4 package/input verification | 5 missing tool
#       6 MIBR base missing or not compatible | 10 BLOCK (nothing written) | 11 lock busy | 12 mount/SD
#       21 filesystem not back to read-only | 30 write/verify failure | 99 injected test failure

SELF=$0
case $SELF in */*) SD=${SELF%/*} ;; *) SD=. ;; esac
SD=$(cd "$SD" 2>/dev/null && pwd) || { echo "MIBR_WCP_ADDON=FAIL cannot resolve installer directory"; exit 2; }
PKG=${SD%/*}
USAGE="usage: mibr-addon-wireless.ksh [--check] | --apply | --uninstall | --status  [--addon DIR] [--manifest FILE]"

MODE=check
ADDON=${MIBR_WCP_ADDON:-}
MANIFEST=${MIBR_WCP_MANIFEST:-}
while [ $# -gt 0 ]; do
  case $1 in
    --check) MODE=check ;;
    --apply) MODE=apply ;;
    --uninstall) MODE=uninstall ;;
    --status) MODE=status ;;
    --addon) [ $# -ge 2 ] || { echo "$USAGE"; exit 2; }; ADDON=$2; shift ;;
    --manifest) [ $# -ge 2 ] || { echo "$USAGE"; exit 2; }; MANIFEST=$2; shift ;;
    *) echo "$USAGE"; exit 2 ;;
  esac
  shift
done
if [ -z "$ADDON" ]; then ADDON=${PKG%/*}/wireless-addon; fi
case $ADDON in */) ADDON=${ADDON%/} ;; esac
if [ -z "$MANIFEST" ]; then MANIFEST=${ADDON%/*}/wireless-opaque.manifest; fi

case $ADDON$MANIFEST in *' '*) echo "MIBR_WCP_ADDON=FAIL add-on and manifest paths must not contain spaces"; exit 2 ;; esac

if [ "$MODE" = check ] || [ "$MODE" = status ]; then LOG=; else LOG=${MIBR_ADDON_LOG:-/tmp/mibr-addon-wireless.$$.log}; fi
. "$SD/lib/mibr-common.ksh"

# ---------------------------------------------------------------- add-on specific definitions
OTA=${MIBR_OTA:-/mnt/ota}
PERSIST=${MIBR_PERSIST:-/mnt/persist}
LAD=$LNEW/addons/wireless
AD=$NEW/addons/wireless
WRAP_L=$LAD/bin/mibr-wireless-btstack.ksh
RTCTL_L=$LAD/bin/mibr-wireless.ksh
CJ_L=/mnt/system/etc/eso/production/connectivity.json
CJ=$SYSTEM/etc/eso/production/connectivity.json
OTA_L=/mnt/ota/libbtwcp.so
CPM_L=/mnt/app/carplaymaps
CPM=$APP/carplaymaps
STOCK_EXEC='"/eso/bin/apps/btstack"'
WANT_PROFILE=skoda-mu1440-p4526
VERS=$NEW/version

# Same receipt-name rule as mibr-install.ksh: path with "/" -> "_".
own_name(){
  _o=${1#/}; _r=
  while :; do
    case $_o in
      */*) _r=$_r${_o%%/*}_; _o=${_o#*/} ;;
      *) _r=$_r$_o; break ;;
    esac
  done
  echo "$_r"
}

# EEPROM train, same reader as mibr-install.ksh (MIBR_TRAIN_CMD replaces it in host tests).
read_train(){
  TRAIN=
  if [ -n "${MIBR_TRAIN_CMD:-}" ]; then
    TRAIN=$("$MIBR_TRAIN_CMD" 2>/dev/null)
  else
    _awk=$(find_cmd awk) || return 1
    TRAIN=$(on -f rcc /net/rcc/usr/apps/modifyE2P r 3A0 19 2>/dev/null | "$_awk" '
      function hv(c, p) { p=index("0123456789abcdef",tolower(c)); return p ? p-1 : -1 }
      function byte(s, a,b) { a=hv(substr(s,1,1)); b=hv(substr(s,2,1)); if (a<0 || b<0) return -1; return a*16+b }
      { line=$0
        if (line !~ /^0x[0-9A-Fa-f]+/) next
        sub(/^0x[0-9A-Fa-f]+[^0-9A-Fa-f]+/,"",line)
        gsub(/[^0-9A-Fa-f]/,"",line)
        for (i=1; i+1<=length(line); i+=2) { n=byte(substr(line,i,2)); if (n>=32 && n<=126) out=out sprintf("%c",n) } }
      END { gsub(/[^A-Za-z0-9_-]/,"",out); if (length(out)) print out }')
  fi
  case $TRAIN in ''|*[!A-Za-z0-9_-]*) TRAIN=; return 1 ;; esac
  return 0
}
RC=$VERS/addon-wireless.receipt
RF=$VERS/addon-wireless.files
OWN=$VERS/ownership
CJ_OWNF=$OWN/$(own_name "$CJ_L").owned
LS_OWNF=$OWN/addon-wireless-lsd.owned
WBEGIN="# MIBR-WIRELESS BEGIN"
WEND="# MIBR-WIRELESS END"
FLAGS="btwcp_enable btwcp_off btwcp_present_target wcp_autostart wcp_cp_stage wcp_cp_off wcp_si_off wcp_touch_off wcp_alt_off wcp_pfwatch_off wcp_hs_off"
MARKERS="mibr-wireless.enabled mibr-wireless-alt111.enabled"
MNT_OTA=0
MNT_PER=0

# Same message vocabulary as the base installer, add-on result prefix.
die(){
  _rc=$1; shift
  say "MIBR_WCP_ADDON=FAIL $*"
  exit "$_rc"
}

# Test hook: MIBR_ADDON_FAIL_AT=<point> stops the run there (exit 99), leaving a half-written state.
inject(){
  [ "${MIBR_ADDON_FAIL_AT:-}" = "$1" ] || return 0
  say "MIBR_WCP_ADDON=INJECTED_FAILURE at=$1"
  exit 99
}

# ---------------------------------------------------------------- extra mounts (/mnt/ota, /mnt/persist)
# mnt_dir_rw DIR: 0 = remounted here (caller must restore), 1 = nothing to do (already writable or no mounts), 2 = failed.
mnt_dir_rw(){
  no_mount && return 1
  _sp=$1/.mibr-rwprobe.$$
  if [ "${MIBR_SD_FORCE_RO:-}" != 1 ] && ( echo probe > "$_sp" ) 2>/dev/null; then
    rm -f "$_sp"
    return 1
  fi
  rm -f "$_sp" 2>/dev/null
  mount -uw "$1" >/dev/null 2>&1 || return 2
  return 0
}
mnt_ota_rw(){
  [ "$MNT_OTA" = 1 ] && return 0
  mnt_dir_rw "$OTA"
  case $? in 0) MNT_OTA=1 ;; 2) return 1 ;; esac
  return 0
}
mnt_per_rw(){
  [ "$MNT_PER" = 1 ] && return 0
  mnt_dir_rw "$PERSIST"
  case $? in 0) MNT_PER=1 ;; 2) return 1 ;; esac
  return 0
}
mnt_x_ro(){
  if [ "$MNT_OTA" = 1 ] || [ "$MNT_PER" = 1 ]; then
    sync || { say "  BLOCK sync failed before read-only restore"; RO_FAIL=1; }
  fi
  if [ "$MNT_OTA" = 1 ]; then
    if mount -ur "$OTA" >/dev/null 2>&1; then MNT_OTA=0
    else say "  BLOCK $OTA not back to read-only"; RO_FAIL=1; fi
  fi
  if [ "$MNT_PER" = 1 ]; then
    if mount -ur "$PERSIST" >/dev/null 2>&1; then MNT_PER=0
    else say "  BLOCK $PERSIST not back to read-only"; RO_FAIL=1; fi
  fi
}

cleanup(){
  _crc=$?
  trap '' 0
  mnt_ro
  mnt_x_ro
  if [ -n "$W" ]; then rm -rf "$W"; fi
  if [ "$LOCKED" = 1 ]; then rm -f "$LOCK"; fi
  if [ "$RO_FAIL" = 1 ] && [ "$_crc" -eq 0 ]; then
    say "MIBR_WCP_ADDON=FAIL persistent filesystems could not be confirmed read-only"
    _crc=21
  fi
  exit "$_crc"
}
trap cleanup 0
trap 'exit 130' 1 2 15

# real_of LOGICAL: real path (host tests relocate every root).
real_of(){
  case $1 in
    *..*|*' '*) return 1 ;;
    /mnt/ota/*) echo "$OTA/${1#/mnt/ota/}" ;;
    /mnt/persist/*) echo "$PERSIST/${1#/mnt/persist/}" ;;
    *) rebase "$1" ;;
  esac
}

# ---------------------------------------------------------------- start: log, lock, tools, core package
mkwork || die 2 "cannot create work directory"
if [ -n "$LOG" ]; then
  if ! echo "=== mibr-addon-wireless $MODE pid $$ ===" >> "$LOG" 2>/dev/null; then
    LOG=/tmp/mibr-addon-wireless.$$.log
    echo "=== mibr-addon-wireless $MODE pid $$ ===" >> "$LOG" 2>/dev/null || die 30 "cannot write session log $LOG"
  fi
  say "session log $LOG"
fi
if [ "$MODE" = apply ] || [ "$MODE" = uninstall ]; then
  acquire_lock || die 11 "install lock busy: $LOCK"
fi
find_sha || die 5 "no sha256 helper (the package ships installer/bin/sha256sum)"
[ "$OUT_OK" = 1 ] || die 5 "no verbatim line writer (print -r / here-document)"
for _tool in $NEED_TOOLS; do
  find_cmd "$_tool" >/dev/null || die 5 "required tool missing on this unit: $_tool"
done
say "MIBR_WCP_ADDON=START mode=$MODE package=$PKG addon=$ADDON"

# Receipt readers (shared by all modes)
rc_get(){ getkey "$RC" "$1"; }
# rf_find LOGICAL: sets RF_SHA/RF_MODE from the files receipt.
rf_find(){
  RF_SHA=; RF_MODE=
  [ -f "$RF" ] || return 1
  while read -r rf_s rf_m rf_t; do
    case $rf_s in ''|'#'*) continue ;; esac
    if [ "$rf_t" = "$1" ]; then RF_SHA=$rf_s; RF_MODE=$rf_m; return 0; fi
  done < "$RF"
  return 1
}

# prune_empty DIR: remove DIR and empty subdirectories (never files).
prune_empty(){
  (
    [ -d "$1" ] || exit 0
    for _x in "$1"/* "$1"/.[!.]*; do
      if [ -d "$_x" ] && [ ! -L "$_x" ]; then prune_empty "$_x"; fi
    done
    for _x in "$1"/* "$1"/.[!.]*; do
      if [ -e "$_x" ] || [ -L "$_x" ]; then exit 0; fi
    done
    rm -r "$1" 2>/dev/null
  )
}

# ---------------------------------------------------------------- base, profile, packages
base_check(){
  _bp=$VERS/installed-version.properties
  [ -f "$_bp" ] || die 6 "BASE_MISSING: the MIBR base package is not installed (no $VERS/installed-version.properties); install it first"
  [ "$(getkey "$_bp" product)" = MIBR-CarPlay ] || die 6 "BASE_MISSING: installed-version.properties is not a MIBR-CarPlay receipt"
  [ "$(getkey "$_bp" identity_stage)" = INSTALLED_VERIFIED ] || die 6 "BASE_INCOMPLETE: base install is not in state INSTALLED_VERIFIED"
  BASE_ID=$(getkey "$_bp" install_id)
  BASE_PROFILE=$(getkey "$_bp" target_profile_id)
  case $BASE_ID in ''|*[!A-Za-z0-9._-]*) die 6 "BASE_MISSING: bad base install id" ;; esac
  [ -f "$VERS/install-$BASE_ID.receipt" ] && [ "$(getkey "$VERS/install-$BASE_ID.receipt" state)" = complete ] \
    || die 6 "BASE_INCOMPLETE: base install receipt for $BASE_ID is not complete"
  [ "$BASE_PROFILE" = "$WANT_PROFILE" ] || die 6 "BASE_PROFILE: the wireless add-on supports only $WANT_PROFILE (base profile: $BASE_PROFILE)"
  ok "MIBR base $BASE_ID, profile $BASE_PROFILE"
}

# Same selection as the base installer (EEPROM train + lsd.jxe hash); the result must be the base profile.
select_profile(){
  read_train || die 3 "EEPROM train unreadable (no profile selection without it)"
  PROFILE_OUT=$("$SH_BIN" "$PKG/installer/select-profile.ksh" "$PKG/installer/config/profiles.list" \
    --jxe "$JXE" --train "$TRAIN" 2>"$W/sel.err")
  _src=$?
  [ "$_src" -eq 0 ] || die 3 "profile selection failed (select-profile exit $_src): $(cat "$W/sel.err")"
  PROFILE=${PROFILE_OUT#PROFILE=}
  [ "$PROFILE" = "$WANT_PROFILE" ] || die 3 "profile $PROFILE is not supported by the wireless add-on ($WANT_PROFILE only)"
  [ "$PROFILE" = "$BASE_PROFILE" ] || die 3 "selected profile $PROFILE differs from the installed base profile $BASE_PROFILE"
  ok "profile $PROFILE (train $TRAIN)"
}

# verify_addon: ADDON/PACKAGE.sha256 matches, nothing unlisted, no symlinks; writes $W/add.sums "hash path".
verify_addon(){
  _ps=$ADDON/PACKAGE.sha256
  [ -d "$ADDON" ] || { say "ADDON_MISSING $ADDON"; return 1; }
  [ -f "$_ps" ] || { say "ADDON_SHA256 missing"; return 1; }
  : > "$W/add.sums"
  _bad=0
  while IFS= read -r _l || [ -n "$_l" ]; do
    case $_l in ''|'#'*) continue ;; esac
    _h=${_l%%  *}
    _p=${_l#*  }
    if ! is_sha "$_h" || [ "$_l" != "$_h  $_p" ] || ! safe_rel "$_p"; then
      say "ADDON_SHA256 malformed row: $_l"; _bad=1; continue
    fi
    if [ -L "$ADDON/$_p" ] || [ "$(sha_of "$ADDON/$_p")" != "$_h" ]; then say "ADDON_MISMATCH $_p"; _bad=1; continue; fi
    echo "$_h $_p" >> "$W/add.sums"
  done < "$_ps"
  walk "$ADDON" > "$W/add.files"
  while IFS= read -r _f; do
    _rel=${_f#"$ADDON"/}
    [ "$_rel" = PACKAGE.sha256 ] && continue
    if [ -L "$_f" ]; then say "ADDON_SYMLINK $_rel"; _bad=1; continue; fi
    if ! grep -q " $_rel\$" "$W/add.sums"; then say "ADDON_UNLISTED $_rel"; _bad=1; fi
  done < "$W/add.files"
  if ! grep -q " bin/mibr-wireless-btstack.ksh\$" "$W/add.sums"; then say "ADDON_INCOMPLETE bin/mibr-wireless-btstack.ksh is not part of the add-on"; _bad=1; fi
  [ "$_bad" = 0 ]
}

# read_manifest: validates every row and every source file; appends opaque rows to $W/rows.
# Row format of $W/rows: sha mode logical source kind
read_manifest(){
  _bad=0
  [ -f "$MANIFEST" ] || { say "MANIFEST_MISSING $MANIFEST"; return 1; }
  _md=${MANIFEST%/*}
  _n=0
  while read -r _t _z _h _m _s _x; do
    case $_t in ''|'#'*) continue ;; esac
    _n=$((_n + 1))
    if [ -z "$_s" ] || [ -n "$_x" ] || ! is_sha "$_h" || ! safe_rel "$_t" || ! safe_rel "$_s"; then
      say "MANIFEST_MALFORMED row: $_t"; _bad=1; continue
    fi
    case $_z in ''|*[!0-9]*) say "MANIFEST_MALFORMED size of $_t"; _bad=1; continue ;; esac
    case $_m in [0-7][0-7][0-7]) ;; *) say "MANIFEST_MALFORMED mode of $_t"; _bad=1; continue ;; esac
    case $_t in
      carplaymaps/jars/*)
        _nm=${_t#carplaymaps/jars/}
        case $_nm in
          MIBR-WcpTouch-MU1440.jar|CarPlayWireless-SI.jar|CarPlayWireless-CP.jar|MIBR-OmonobPhone-MU1440.jar|CarPlayClusterControls-MU1440.jar) _wm=644 ;;
          *) say "MANIFEST_UNKNOWN_TARGET $_t"; _bad=1; continue ;;
        esac
        if [ "$_m" != "$_wm" ]; then say "MANIFEST_MALFORMED mode of $_t (must be $_wm)"; _bad=1; continue; fi
        _lt=$CPM_L/jars/$_nm ;;
      carplaymaps/*)
        _nm=${_t#carplaymaps/}
        case $_nm in
          wireless-receiver-exec|wireless-video-exec|wcp_video_stock|wcp_video_tap|wcp_receiver) _wm=755 ;;
          libomonob-wireless-maps.so|libv75-transport.so|libv75-wireless-video-tap.so) _wm=644 ;;
          *) say "MANIFEST_UNKNOWN_TARGET $_t"; _bad=1; continue ;;
        esac
        if [ "$_m" != "$_wm" ]; then say "MANIFEST_MALFORMED mode of $_t (must be $_wm)"; _bad=1; continue; fi
        _lt=$CPM_L/$_nm ;;
      ota/libbtwcp.so) _lt=$OTA_L ;;
      *) say "MANIFEST_UNKNOWN_TARGET $_t"; _bad=1; continue ;;
    esac
    _sr=$_md/$_s
    if [ -L "$_sr" ] || [ ! -f "$_sr" ]; then say "OPAQUE_MISSING $_s"; _bad=1; continue; fi
    if [ "$(size_of "$_sr")" != "$_z" ]; then say "OPAQUE_SIZE_MISMATCH $_s"; _bad=1; continue; fi
    if [ "$(sha_of "$_sr")" != "$_h" ]; then say "OPAQUE_SHA_MISMATCH $_s"; _bad=1; continue; fi
    echo "$_h $_m $_lt $_sr opaque" >> "$W/rows"
  done < "$MANIFEST"
  [ "$_n" -gt 0 ] || { say "MANIFEST_EMPTY $MANIFEST"; _bad=1; }
  [ "$_bad" = 0 ]
}

# ---------------------------------------------------------------- plan (read-only)
plan_files(){
  : > "$W/plan"
  : > "$W/seen"
  _tot=0; _tota=0; _toto=0
  while read -r _h _m _t _s _k; do
    if grep -qF " $_t " "$W/seen"; then block "duplicate target $_t"; continue; fi
    echo " $_t " >> "$W/seen"
    _real=$(real_of "$_t") || { block "bad target $_t"; continue; }
    _cur=$(sha_of "$_real")
    if [ -L "$_real" ]; then block "target is a symlink: $_t"; continue; fi
    _sz=$(size_of "$_s")
    _act=
    if [ "$_cur" = missing ]; then _act=create
    elif rf_find "$_t"; then
      if [ "$_cur" = "$_h" ]; then _act=skip
      elif [ "$_cur" = "$RF_SHA" ]; then _act=replace
      else block "$_t was changed after the add-on wrote it (sha256 $_cur)"; continue
      fi
    else
      block "foreign file at $_t (sha256 $_cur): not written by this add-on, never overwritten"; continue
    fi
    if [ "$_t" = "$OTA_L" ]; then
      if [ ! -d "$OTA" ]; then block "$OTA is not available"; continue; fi
      _toto=$((_toto + _sz))
    else
      _tota=$((_tota + _sz))
    fi
    echo "$_act $_h $_m $_t $_s $_k" >> "$W/plan"
  done < "$W/rows"
  NEED_APP_KB=$((_tota / 1024 + 1024))
  NEED_OTA_KB=$((_toto / 1024 + 64))
  say "  files: $(grep -c . "$W/plan") rows: $(grep -c '^create' "$W/plan") create, $(grep -c '^replace' "$W/plan") replace, $(grep -c '^skip' "$W/plan") unchanged"
}

# cj_transform IN OUT: exactly one line carrying the stock btstack exec value, in an exec entry.
cj_transform(){
  : > "$2" || return 1
  _cnt=0
  while IFS= read -r _ln || [ -n "$_ln" ]; do
    case $_ln in
      *"$STOCK_EXEC"*)
        _pre=${_ln%%"$STOCK_EXEC"*}
        _post=${_ln#*"$STOCK_EXEC"}
        case $_post in *"$STOCK_EXEC"*) return 2 ;; esac
        case $_pre in *exec*) ;; *) return 3 ;; esac
        _cnt=$((_cnt + 1))
        _ln=$_pre'"'$WRAP_L'"'$_post ;;
    esac
    out "$_ln" >> "$2"
  done < "$1"
  [ "$_cnt" = 1 ]
}

plan_connectivity(){
  CJ_ACTION=none; CJ_PRE=; CJ_POST=; CJ_MODE=
  if [ -L "$CJ" ] || [ ! -f "$CJ" ]; then block "connectivity.json not found at $CJ_L"; return 0; fi
  CJ_MODE=$(mode_of "$CJ") || { block "unrecognised file mode at connectivity.json"; return 0; }
  _cur=$(sha_of "$CJ")
  if [ -f "$RC" ] && [ "$(rc_get connectivity_post_sha256)" = "$_cur" ] && [ "$_cur" != - ]; then
    # patched by this add-on: the pre-bytes must still be on the SD, the result must be the same bytes
    CJ_PRE=$(rc_get connectivity_pre_sha256); CJ_POST=$_cur
    _bk=$BKBASE/$(rc_get connectivity_backup)
    if [ "$(sha_of "$_bk")" != "$CJ_PRE" ]; then block "SD backup of the original connectivity.json is missing ($_bk)"; return 0; fi
    cj_transform "$_bk" "$W/cj.chk" && [ "$(sha_of "$W/cj.chk")" = "$CJ_POST" ] \
      || { block "connectivity.json does not equal the transform of its backup"; return 0; }
    CJ_ACTION=skip
    ok "connectivity.json already carries the add-on wrapper"
    return 0
  fi
  cj_transform "$CJ" "$W/cj.out"
  _trc=$?
  if [ "$_trc" -ne 0 ]; then
    block "connectivity.json: expected exactly one btstack exec entry $STOCK_EXEC, transform refused (rc $_trc); stock file left untouched"
    return 0
  fi
  CJ_PRE=$_cur
  CJ_POST=$(sha_of "$W/cj.out")
  CJ_ACTION=apply
  say "  connectivity.json: btstack exec -> $WRAP_L (pre ${CJ_PRE%"${CJ_PRE#????????????}"}.. post ${CJ_POST%"${CJ_POST#????????????}"}..)"
}

# The block that is inserted into lsd.sh. It runs inside lsd.sh under the stock shell: plain POSIX syntax,
# every command that can fail sits in a condition (no set -e effect, no exit), nothing is created.
mk_wblock(){
  cat > "$W/wblock" <<'WBLK'
# Installed by the MIB Runtime wireless add-on installer. Remove with installer/mibr-addon-wireless.ksh --uninstall.
MIBRW_ON=
if [ -r /mnt/app/root/mibr/config/features/mibr-wireless.enabled ]; then read MIBRW_ON < /mnt/app/root/mibr/config/features/mibr-wireless.enabled || MIBRW_ON=; fi
if [ "$MIBRW_ON" = 1 ] && [ "$MIBR_LOAD" = 1 ] && [ -r /mnt/app/root/mibr/addons/wireless/config/hmi-jars.list ]; then
while IFS= read -r MIBRW_J || [ -n "$MIBRW_J" ]; do
case "$MIBRW_J" in ""|"#"*) continue ;; esac
case "$BOOTCLASSPATH" in *"$MIBRW_J"*) continue ;; esac
if [ -r "$MIBRW_J" ]; then BOOTCLASSPATH="$BOOTCLASSPATH -Xbootclasspath/p:$MIBRW_J"; fi
done < /mnt/app/root/mibr/addons/wireless/config/hmi-jars.list
fi
WBLK
}

emit_wblock(){
  out "$WBEGIN"
  while IFS= read -r _b || [ -n "$_b" ]; do out "$_b"; done < "$W/wblock"
  out "$WEND"
}

# lsd_wtransform IN OUT: copy IN to OUT and insert the block directly after the single MIBR-RUNTIME END line.
# Refuses (rc 2/3) when that line is not unique or the J9 start line comes before it.
lsd_wtransform(){
  : > "$2" || return 1
  _cnt=0; _j9=0
  while IFS= read -r _ln || [ -n "$_ln" ]; do
    case $_ln in
      '$J9 '*) _j9=1 ;;
    esac
    out "$_ln" >> "$2"
    case $_ln in
      "$END_NEW"*)
        [ "$_j9" = 0 ] || return 3
        _cnt=$((_cnt + 1))
        emit_wblock >> "$2" ;;
    esac
  done < "$1"
  [ "$_cnt" = 1 ] || return 2
  return 0
}

# lsd_wremove IN OUT: drop the add-on block, copy everything else verbatim.
lsd_wremove(){
  : > "$2" || return 1
  _skip=0
  while IFS= read -r _ln || [ -n "$_ln" ]; do
    if [ "$_skip" = 1 ]; then
      case $_ln in "$WEND"*) _skip=0 ;; esac
      continue
    fi
    case $_ln in "$WBEGIN"*) _skip=1; continue ;; esac
    out "$_ln" >> "$2"
  done < "$1"
  [ "$_skip" = 0 ]
}

plan_lsdw(){
  LS_ACTION=none; LS_PRE=; LS_POST=; LS_MODE=; LS_BK=
  if [ -L "$LSD" ] || [ ! -f "$LSD" ]; then block "lsd.sh not found at $LLSD"; return 0; fi
  LS_MODE=$(mode_of "$LSD") || { block "unrecognised file mode at lsd.sh"; return 0; }
  mk_wblock
  _cur=$(sha_of "$LSD")
  if [ -f "$RC" ] && [ -n "$(rc_get lsd_post_sha256)" ] && [ "$(rc_get lsd_post_sha256)" = "$_cur" ] && [ "$_cur" != - ]; then
    # patched by this add-on: the pre-bytes must still be on the SD; a changed block text is re-derived from them
    LS_PRE=$(rc_get lsd_pre_sha256); LS_BK=$(rc_get lsd_backup)
    _bk=$BKBASE/$LS_BK
    if [ "$(sha_of "$_bk")" != "$LS_PRE" ]; then block "SD backup of the original lsd.sh is missing ($_bk)"; return 0; fi
    lsd_wtransform "$_bk" "$W/ls.out" || { block "lsd.sh: the backed-up original no longer passes the anchor check"; return 0; }
    LS_POST=$(sha_of "$W/ls.out")
    if [ "$LS_POST" = "$_cur" ]; then LS_ACTION=skip; ok "lsd.sh already carries the add-on block"
    else LS_ACTION=apply; say "  lsd.sh: add-on block text changed, will be replaced from the backed-up original"; fi
    return 0
  fi
  if grep -q "^$WBEGIN" "$LSD" || grep -q "^$WEND" "$LSD"; then
    block "lsd.sh carries a wireless add-on block that the add-on receipt does not describe: left untouched"; return 0
  fi
  lsd_scan "$LSD"
  [ "$LSD_J9" = 1 ] || { block "found $LSD_J9 J9 start lines in lsd.sh, expected exactly 1"; return 0; }
  if [ "$LSD_NB" != 1 ] || [ "$LSD_NE" != 1 ]; then
    block "lsd.sh: expected exactly one MIBR-RUNTIME block (begin $LSD_NB, end $LSD_NE); install the MIBR base package first"; return 0
  fi
  lsd_wtransform "$LSD" "$W/ls.out"
  _trc=$?
  if [ "$_trc" -ne 0 ]; then block "lsd.sh: block insertion point refused (rc $_trc); lsd.sh left untouched"; return 0; fi
  lsd_wremove "$W/ls.out" "$W/ls.rt" && [ "$(sha_of "$W/ls.rt")" = "$_cur" ] \
    || { block "round-trip check of the new lsd.sh failed (foreign content would change)"; return 0; }
  LS_PRE=$_cur
  LS_POST=$(sha_of "$W/ls.out")
  LS_ACTION=apply
  say "  lsd.sh: add-on block after the MIBR-RUNTIME block (pre ${LS_PRE%"${LS_PRE#????????????}"}.. post ${LS_POST%"${LS_POST#????????????}"}..)"
}

plan_space(){
  _kb=${MIBR_FREE_KB:-}
  if [ -z "$_kb" ]; then
    set -- $(df -k "$APP" 2>/dev/null | tail -1)
    _kb=${4:-}
  fi
  case $_kb in
    ''|*[!0-9]*) warn "free space on $APP could not be determined" ;;
    *) if [ "$_kb" -lt "$NEED_APP_KB" ]; then block "only $_kb KiB free on $APP (need $NEED_APP_KB)"; else ok "free space $_kb KiB on $APP"; fi ;;
  esac
  if grep -qF " $OTA_L " "$W/plan"; then
    _kb=${MIBR_FREE_OTA_KB:-}
    if [ -z "$_kb" ]; then
      set -- $(df -k "$OTA" 2>/dev/null | tail -1)
      _kb=${4:-}
    fi
    case $_kb in
      ''|*[!0-9]*) warn "free space on $OTA could not be determined" ;;
      *) if [ "$_kb" -lt "$NEED_OTA_KB" ]; then block "only $_kb KiB free on $OTA (need $NEED_OTA_KB)"; else ok "free space $_kb KiB on $OTA"; fi ;;
    esac
  fi
}

# Backups of this unit live on the SD below the base installer's pointer; flash mode (pre-r14 base) is refused.
plan_backup_root(){
  bk_resolve || { block "BACKUP_POINTER_BAD: $BKPTR is malformed"; return 0; }
  if [ "$BKMODE" != sd ]; then block "BACKUP_SD_MISSING: the base install has no SD backup root (backups never go to flash); update the base first"; return 0; fi
  if [ ! -d "$SDROOT" ] || [ ! -d "$BKBASE" ]; then block "BACKUP_SD_MISSING: insert the SD that holds $SDTOP/$BKKEY ($BKBASE)"; return 0; fi
  ok "backup root $BKBASE"
}

plan_apply(){
  say "[plan]"
  : > "$W/rows"
  while read -r _h _p; do
    case $_p in
      bin/*) _m=755 ;;
      config/*) _m=644 ;;
      *) block "add-on file outside bin/ and config/: $_p"; continue ;;
    esac
    echo "$_h $_m $LAD/$_p $ADDON/$_p ours" >> "$W/rows"
  done < "$W/add.sums"
  read_manifest || die 4 "ADDON_INPUT_INVALID: external manifest or opaque input rejected (nothing was written)"
  plan_files
  plan_backup_root
  plan_connectivity
  plan_lsdw
  plan_space
  # /mnt/app/carplaymaps: a directory with files this add-on did not write is a foreign pre-installation
  if [ -e "$CPM" ] || [ -L "$CPM" ]; then
    if [ -L "$CPM" ] || [ ! -d "$CPM" ]; then block "$CPM_L is not a plain directory"
    else
      for _e in "$CPM"/* "$CPM"/.[!.]*; do
        [ -e "$_e" ] || [ -L "$_e" ] || continue
        if [ "${_e##*/}" = jars ] && [ -d "$_e" ] && [ ! -L "$_e" ]; then
          for _j in "$_e"/* "$_e"/.[!.]*; do
            [ -e "$_j" ] || [ -L "$_j" ] || continue
            rf_find "$CPM_L/jars/${_j##*/}" || block "foreign file in $CPM_L/jars: ${_j##*/} (existing pre-installation, nothing is overwritten)"
          done
          continue
        fi
        rf_find "$CPM_L/${_e##*/}" || block "foreign file in $CPM_L: ${_e##*/} (existing pre-installation, nothing is overwritten)"
      done
    fi
  fi
  if [ -f "$RC" ] && [ -n "$(rc_get carplaymaps_created)" ]; then CPM_CREATED=$(rc_get carplaymaps_created)
  elif [ -e "$CPM" ]; then CPM_CREATED=0
  else CPM_CREATED=1
  fi
  if [ -f "$RC" ] && [ -n "$(rc_get carplaymaps_jars_created)" ]; then JARS_CREATED=$(rc_get carplaymaps_jars_created)
  elif [ -e "$CPM/jars" ]; then JARS_CREATED=0
  else JARS_CREATED=1
  fi
  # obsolete files of an earlier add-on version
  : > "$W/obsolete"
  if [ -f "$RF" ]; then
    while read -r _s _m _t; do
      case $_s in ''|'#'*) continue ;; esac
      grep -qF " $_t " "$W/seen" || echo "$_s $_t" >> "$W/obsolete"
    done < "$RF"
  fi
  if [ -f "$RC" ] && [ -n "$(rc_get persist_wcp_preexisting)" ]; then PER_WCP_PRE=$(rc_get persist_wcp_preexisting)
  elif [ -e "$PERSIST/wcp" ] || [ ! -d "$PERSIST" ]; then PER_WCP_PRE=1
  else PER_WCP_PRE=0
  fi
}

load_inputs(){
  verify_package || die 4 "package verification failed (nothing was written)"
  base_check
  select_profile
  verify_addon || die 4 "ADDON_VERIFY: add-on package verification failed (nothing was written)"
  _sa=$(sha_of "$ADDON/PACKAGE.sha256")
  _sm=$(sha_of "$MANIFEST")
  { echo "$_sa"; echo "$_sm"; } > "$W/id.seed"
  _ih=$(sha_of "$W/id.seed")
  ADD_SHA=$_sa; MAN_SHA=$_sm
  ADD_ID=a${_ih%"${_ih#????????????}"}
  ok "add-on package verified ($(grep -c . "$W/add.sums") files), id $ADD_ID"
}

# ---------------------------------------------------------------- apply
sd_open(){
  say "[backup root on SD ($SDROOT)]"
  mnt_sd_rw || die 12 "BACKUP_SD_MISSING: cannot remount $SDROOT read-write; nothing was written"
  _pr=$SDROOT/$SDTOP/.probe.$$
  mkdir -p "$SDROOT/$SDTOP" 2>/dev/null && echo probe > "$_pr" 2>/dev/null && [ "$(cat "$_pr" 2>/dev/null)" = probe ] \
    || { rm -f "$_pr" 2>/dev/null; die 12 "BACKUP_SD_MISSING: $SDROOT is not writable; nothing was written"; }
  rm -f "$_pr"
}

write_rc(){ # $1 = state
  {
    echo "state=$1"
    echo "addon_id=$ADD_ID"
    echo "addon_package_sha256=$ADD_SHA"
    echo "manifest_sha256=$MAN_SHA"
    echo "base_install_id=$BASE_ID"
    echo "profile=$PROFILE"
    echo "connectivity_target=$CJ_L"
    echo "connectivity_pre_sha256=${CJ_PRE:--}"
    echo "connectivity_post_sha256=${CJ_POST:--}"
    echo "connectivity_mode=${CJ_MODE:-644}"
    echo "connectivity_backup=${CJ_BK:--}"
    echo "lsd_target=$LLSD"
    echo "lsd_pre_sha256=${LS_PRE:--}"
    echo "lsd_post_sha256=${LS_POST:--}"
    echo "lsd_mode=${LS_MODE:-755}"
    echo "lsd_backup=${LS_BK:--}"
    echo "carplaymaps_jars_created=${JARS_CREATED:-0}"
    echo "persist_wcp_preexisting=$PER_WCP_PRE"
    echo "carplaymaps_created=$CPM_CREATED"
    echo "wrapper=$WRAP_L"
  } > "$W/rc.new"
  put "$W/rc.new" "$RC" "$(sha_of "$W/rc.new")" 644 || die 30 "cannot write add-on receipt"
}

step_backup(){
  say "[backup]"
  CJ_BK=
  if [ "$CJ_ACTION" = apply ]; then
    _pk=${CJ_PRE%"${CJ_PRE#????????????}"}
    CJ_BK=addon-wireless/$_pk/connectivity.json
    if [ "$(sha_of "$BKBASE/$CJ_BK")" != "$CJ_PRE" ]; then
      sdput "$CJ" "$BKBASE/$CJ_BK" "$CJ_PRE" || die 30 "cannot back up connectivity.json to the SD"
    fi
    { echo "target=$CJ_L"; echo "pre_sha256=$CJ_PRE"; echo "post_sha256=$CJ_POST"; echo "addon_id=$ADD_ID"; } \
      | sdput_text "$BKBASE/addon-wireless/$_pk/MANIFEST" || die 30 "cannot write the SD backup manifest"
    sync
    ok "connectivity.json pre-bytes on the SD: $BKBASE/$CJ_BK"
  elif [ -f "$RC" ]; then
    CJ_BK=$(rc_get connectivity_backup)
  fi
  LS_BK=
  if [ "$LS_ACTION" = apply ]; then
    _pk=${LS_PRE%"${LS_PRE#????????????}"}
    LS_BK=addon-wireless/lsd-$_pk/lsd.sh
    if [ "$(sha_of "$BKBASE/$LS_BK")" != "$LS_PRE" ]; then
      sdput "$LSD" "$BKBASE/$LS_BK" "$LS_PRE" || die 30 "cannot back up lsd.sh to the SD"
    fi
    { echo "target=$LLSD"; echo "pre_sha256=$LS_PRE"; echo "post_sha256=$LS_POST"; echo "addon_id=$ADD_ID"; } \
      | sdput_text "$BKBASE/addon-wireless/lsd-$_pk/MANIFEST" || die 30 "cannot write the SD backup manifest"
    sync
    ok "lsd.sh pre-bytes on the SD: $BKBASE/$LS_BK"
  elif [ -f "$RC" ]; then
    LS_BK=$(rc_get lsd_backup)
  fi
}

step_receipts_pending(){
  say "[receipts (pending)]"
  mkdir -p "$VERS" "$OWN" || die 30 "cannot create version dirs"
  : > "$W/rf.new"
  while read -r _h _m _t _s _k; do echo "$_h $_m $_t" >> "$W/rf.new"; done < "$W/rows"
  put "$W/rf.new" "$RF" "$(sha_of "$W/rf.new")" 644 || die 30 "cannot write add-on files receipt"
  if [ "$CJ_ACTION" = apply ]; then
    {
      echo "kind=variant"
      echo "target=$CJ_L"
      echo "install_id=$ADD_ID"
      echo "stock_sha256=$CJ_PRE"
      echo "patched_sha256=$CJ_POST"
      echo "mode=$CJ_MODE"
      echo "stock_backup=backup/$CJ_BK"
      echo "owner=addon-wireless"
    } | put_text "$CJ_OWNF" 644 || die 30 "cannot write ownership receipt for connectivity.json"
  fi
  if [ "$LS_ACTION" = apply ]; then
    {
      echo "kind=lsd-wireless-block"
      echo "target=$LLSD"
      echo "install_id=$ADD_ID"
      echo "stock_sha256=$LS_PRE"
      echo "patched_sha256=$LS_POST"
      echo "mode=$LS_MODE"
      echo "stock_backup=backup/$LS_BK"
      echo "owner=addon-wireless"
    } | put_text "$LS_OWNF" 644 || die 30 "cannot write ownership receipt for lsd.sh"
  fi
  write_rc pending
}

step_payload(){
  say "[files]"
  _first=1
  while read -r _act _h _m _t _s _k; do
    case $_act in create|replace) ;; *) continue ;; esac
    _real=$(real_of "$_t")
    case $_t in
      "$OTA_L") mnt_ota_rw || die 12 "cannot remount $OTA read-write" ;;
    esac
    put "$_s" "$_real" "$_h" "$_m" || die 30 "cannot install $_t"
    if [ "$_first" = 1 ]; then _first=0; inject payload_mid; fi
  done < "$W/plan"
  while read -r _s _t; do
    _real=$(real_of "$_t")
    if [ "$(sha_of "$_real")" = "$_s" ]; then rm -f "$_real" || die 30 "cannot remove obsolete $_t"; say "  removed obsolete $_t"; fi
  done < "$W/obsolete"
}

step_connectivity(){
  say "[connectivity.json]"
  case $CJ_ACTION in
    skip) ok "already patched" ;;
    apply)
      inject before_connectivity
      mnt_rw "$CJ" || die 12 "cannot remount $SYSTEM read-write"
      put "$W/cj.out" "$CJ" "$CJ_POST" "$CJ_MODE" || die 30 "cannot write connectivity.json"
      say "  patched $CJ_L" ;;
  esac
}

step_lsdw(){
  say "[lsd.sh]"
  case $LS_ACTION in
    skip) ok "already patched" ;;
    apply)
      inject before_lsd
      mnt_rw "$LSD" || die 12 "cannot remount for lsd.sh"
      put "$W/ls.out" "$LSD" "$LS_POST" "$LS_MODE" || die 30 "cannot write lsd.sh"
      say "  patched $LLSD" ;;
  esac
}

apply_main() {
  load_inputs
  plan_apply
  if [ "$BLOCKS" -gt 0 ]; then die 10 "$BLOCKS BLOCK(s); nothing was written"; fi
  sd_open
  say "[writing]"
  mnt_rw "$NEW" || die 12 "cannot remount $APP read-write"
  step_backup; inject after_backup
  step_receipts_pending; inject after_receipts
  step_payload; inject after_payload
  step_connectivity; inject after_connectivity
  step_lsdw; inject after_lsd
  write_rc complete
  sync
  say "backup_root=$BKBASE"
  say "KEEP the SD folder $SDROOT/$SDTOP (unit key $BKKEY): --uninstall needs the connectivity.json and lsd.sh backups."
  say "The add-on is OFF: no feature marker was set. Turn it on with the runtime script: $RTCTL_L on (takes effect after the next restart)."
  say "MIBR_WCP_ADDON=OK id=$ADD_ID profile=$PROFILE warnings=$WARNS"
}

check_main(){
  load_inputs
  plan_apply
  if [ "$BLOCKS" -gt 0 ]; then
    say "MIBR_WCP_ADDON=CHECK_BLOCKED blocks=$BLOCKS profile=$PROFILE"
    exit 10
  fi
  say "MIBR_WCP_ADDON=CHECK_OK profile=$PROFILE id=$ADD_ID connectivity=$CJ_ACTION lsd=$LS_ACTION warnings=$WARNS"
}

# ---------------------------------------------------------------- status
status_main(){
  _drift=0
  if [ ! -f "$RC" ]; then
    _o=absent
    [ -e "$OTA/libbtwcp.so" ] && { say "  note: $OTA_L exists but is not owned by this add-on"; }
    if [ -f "$CJ" ] && grep -qF "$WRAP_L" "$CJ"; then say "  DRIFT connectivity.json references the wrapper but no receipt exists"; _drift=$((_drift + 1)); fi
    if [ -f "$LSD" ] && grep -q "^$WBEGIN" "$LSD"; then say "  DRIFT lsd.sh carries the add-on block but no receipt exists"; _drift=$((_drift + 1)); fi
    say "MIBR_WCP_ADDON=STATUS state=$_o drift=$_drift"
    return 0
  fi
  _st=$(rc_get state)
  say "  receipt: state=$_st id=$(rc_get addon_id) base=$(rc_get base_install_id)"
  if [ -f "$RF" ]; then
    while read -r _s _m _t; do
      case $_s in ''|'#'*) continue ;; esac
      _r=$(real_of "$_t")
      if [ "$(sha_of "$_r")" != "$_s" ]; then say "  DRIFT $_t differs from the receipt"; _drift=$((_drift + 1)); fi
    done < "$RF"
  fi
  _cur=$(sha_of "$CJ")
  if [ "$_cur" = "$(rc_get connectivity_post_sha256)" ]; then _cj=patched
  elif [ "$_cur" = "$(rc_get connectivity_pre_sha256)" ]; then _cj=stock
  else _cj=changed; _drift=$((_drift + 1)); fi
  say "  connectivity.json: $_cj"
  _cur=$(sha_of "$LSD")
  if [ "$(rc_get lsd_post_sha256)" = - ] || [ -z "$(rc_get lsd_post_sha256)" ]; then _ls=none
  elif [ "$_cur" = "$(rc_get lsd_post_sha256)" ]; then _ls=patched
  elif [ "$_cur" = "$(rc_get lsd_pre_sha256)" ]; then _ls=stock
  else _ls=changed; _drift=$((_drift + 1)); fi
  say "  lsd.sh: $_ls"
  _fl=
  for _f in $FLAGS; do [ -e "$PERSIST/$_f" ] && _fl="$_fl $_f"; done
  say "  runtime flags present:${_fl:- none}"
  say "MIBR_WCP_ADDON=STATUS state=$_st drift=$_drift connectivity=$_cj lsd=$_ls"
}

# ---------------------------------------------------------------- uninstall
stop_runtime(){
  _rt=$AD/bin/mibr-wireless.ksh
  if [ ! -f "$_rt" ]; then say "  runtime script not present: nothing to stop"; return 0; fi
  say "  stopping the runtime ($RTCTL_L stop)"
  "$SH_BIN" "$_rt" stop >> "${LOG:-/dev/null}" 2>&1 &
  _pid=$!
  _n=0
  while kill -0 "$_pid" 2>/dev/null && [ "$_n" -lt 30 ]; do sleep 1; _n=$((_n + 1)); done
  if kill -0 "$_pid" 2>/dev/null; then kill "$_pid" 2>/dev/null; warn "runtime stop did not finish in 30 s (terminated)"; fi
  wait "$_pid" 2>/dev/null
  return 0
}

un_plan(){
  say "[uninstall plan]"
  UN_CJ=none
  _pre=$(rc_get connectivity_pre_sha256); _post=$(rc_get connectivity_post_sha256)
  _cur=$(sha_of "$CJ")
  if [ "$_cur" = missing ]; then block "connectivity.json is missing at $CJ_L"
  elif [ "$_post" != - ] && [ "$_cur" = "$_post" ]; then
    plan_backup_root
    _bk=$BKBASE/$(rc_get connectivity_backup)
    if [ "$(sha_of "$_bk")" != "$_pre" ]; then block "BACKUP_SD_MISSING: original connectivity.json not found/damaged at $_bk"; else UN_CJ=restore; fi
  elif [ "$_cur" = "$_pre" ]; then
    ok "connectivity.json already holds the original bytes"
  elif [ "$_post" = - ]; then
    if grep -qF "$WRAP_L" "$CJ"; then block "connectivity.json references the wrapper but the receipt records no patch"; fi
  else
    block "connectivity.json changed after the add-on wrote it (sha256 $_cur); not touched"
  fi
  UN_LS=none
  _lpre=$(rc_get lsd_pre_sha256); _lpost=$(rc_get lsd_post_sha256)
  _lcur=$(sha_of "$LSD")
  if [ -z "$_lpost" ] || [ "$_lpost" = - ]; then
    if [ -f "$LSD" ] && grep -q "^$WBEGIN" "$LSD"; then block "lsd.sh carries the add-on block but the receipt records no patch"; fi
  elif [ "$_lcur" = missing ]; then block "lsd.sh is missing at $LLSD"
  elif [ "$_lcur" = "$_lpost" ]; then
    plan_backup_root
    _lbk=$BKBASE/$(rc_get lsd_backup)
    if [ "$(sha_of "$_lbk")" != "$_lpre" ]; then block "BACKUP_SD_MISSING: original lsd.sh not found/damaged at $_lbk"; else UN_LS=restore; fi
  elif [ "$_lcur" = "$_lpre" ]; then
    ok "lsd.sh already holds the original bytes"
  else
    block "lsd.sh changed after the add-on wrote it (sha256 $_lcur); not touched"
  fi
  if [ ! -f "$RF" ]; then warn "no files receipt: only known paths are removed"; fi
}

un_apply(){
  stop_runtime
  mnt_rw "$NEW" || die 12 "cannot remount $APP read-write"
  if [ "$UN_LS" = restore ]; then
    _lbk=$BKBASE/$(rc_get lsd_backup)
    mnt_rw "$LSD" || die 12 "cannot remount for lsd.sh"
    put "$_lbk" "$LSD" "$(rc_get lsd_pre_sha256)" "$(rc_get lsd_mode)" || die 30 "cannot restore lsd.sh"
    say "  restored $LLSD"
  fi
  inject uninstall_after_lsd
  if [ "$UN_CJ" = restore ]; then
    _bk=$BKBASE/$(rc_get connectivity_backup)
    mnt_rw "$CJ" || die 12 "cannot remount $SYSTEM read-write"
    put "$_bk" "$CJ" "$(rc_get connectivity_pre_sha256)" "$(rc_get connectivity_mode)" || die 30 "cannot restore connectivity.json"
    say "  restored $CJ_L"
  fi
  inject uninstall_after_restore
  if [ -f "$RF" ]; then
    while read -r _s _m _t; do
      case $_s in ''|'#'*) continue ;; esac
      _r=$(real_of "$_t") || continue
      [ -e "$_r" ] || continue
      if [ "$_t" = "$OTA_L" ]; then
        if [ "$(sha_of "$_r")" = "$_s" ]; then
          mnt_ota_rw || die 12 "cannot remount $OTA read-write"
          rm -f "$_r" || die 30 "cannot remove $_t"
          say "  removed $_t"
        else warn "$_t no longer has the installed bytes: kept"; fi
        continue
      fi
      [ "$(sha_of "$_r")" = "$_s" ] || warn "$_t was modified: removed anyway (add-on owned)"
      rm -f "$_r" || die 30 "cannot remove $_t"
    done < "$RF"
  fi
  if [ "$(rc_get carplaymaps_jars_created)" = 1 ] && [ -d "$CPM/jars" ] && [ ! -L "$CPM/jars" ]; then
    prune_empty "$CPM/jars"
    [ -d "$CPM/jars" ] && warn "$CPM_L/jars was created by the add-on but still holds other files: kept"
  fi
  if [ "$(rc_get carplaymaps_created)" = 1 ] && [ -d "$CPM" ] && [ ! -L "$CPM" ]; then
    prune_empty "$CPM"
    [ -d "$CPM" ] && warn "$CPM_L was created by the add-on but still holds other files: kept"
  fi
  # the add-on tree is owned entirely by the add-on (runtime scratch files included)
  if [ -d "$AD" ] && [ ! -L "$AD" ]; then
    rm -rf "$AD" || die 30 "cannot remove $LAD"
    say "  removed $LAD"
  fi
  prune_empty "$NEW/addons"
  # runtime flags
  for _f in $FLAGS; do
    if [ -e "$PERSIST/$_f" ] || [ -L "$PERSIST/$_f" ]; then
      mnt_per_rw || die 12 "cannot remount $PERSIST read-write"
      rm -f "$PERSIST/$_f" || die 30 "cannot remove $PERSIST/$_f"
      say "  removed flag $_f"
    fi
  done
  if [ "$(rc_get persist_wcp_preexisting)" = 0 ] && [ -d "$PERSIST/wcp" ] && [ ! -L "$PERSIST/wcp" ]; then
    mnt_per_rw || die 12 "cannot remount $PERSIST read-write"
    rm -rf "$PERSIST/wcp" || die 30 "cannot remove $PERSIST/wcp"
    say "  removed $PERSIST/wcp (created by the add-on runtime)"
  fi
  # the feature markers belong to the add-on: a later reinstall must start OFF
  for _f in $MARKERS; do rm -f "$NEW/config/features/$_f"; done
  rm -f "$CJ_OWNF" "$LS_OWNF" "$RF" || die 30 "cannot remove receipts"
  inject uninstall_before_receipt
  rm -f "$RC" || die 30 "cannot remove add-on receipt"
  sync
}

uninstall_main(){
  verify_package || die 4 "package verification failed (nothing was written)"
  if [ ! -f "$RC" ]; then
    say "MIBR_WCP_ADDON=NOT_INSTALLED (no add-on receipt; nothing to do)"
    return 0
  fi
  bk_resolve || die 10 "BACKUP_POINTER_BAD: $BKPTR is malformed (nothing was written)"
  un_plan
  if [ "$BLOCKS" -gt 0 ]; then die 10 "$BLOCKS BLOCK(s); nothing was written"; fi
  if [ "$UN_CJ" = restore ] || [ "$UN_LS" = restore ]; then
    mnt_sd_rw || die 12 "BACKUP_SD_MISSING: cannot remount $SDROOT"
  fi
  un_apply
  say "MIBR_WCP_ADDON=UNINSTALLED warnings=$WARNS"
}

case $MODE in
  check) check_main ;;
  apply) apply_main ;;
  uninstall) uninstall_main ;;
  status) status_main ;;
esac
exit 0
