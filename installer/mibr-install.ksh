#!/bin/sh
# MIB Runtime installer: check / apply / uninstall / rollback for one extracted package.
# Run from the unit's shell (QNX pdksh) or any POSIX sh on a host:
#
#   ksh installer/mibr-install.ksh --check                 read-only report (default); writes nothing on the unit
#   ksh installer/mibr-install.ksh --apply [--authorize-single-writer]
#   ksh installer/mibr-install.ksh --uninstall [--purge]   (also: installer/mibr-uninstall.ksh)
#   ksh installer/mibr-install.ksh --rollback <install-id>
#   ksh installer/mibr-status.ksh                          read-only status
#   --id <install-id>                                      override the derived install id (A-Z a-z 0-9 . _ -)
#
# Exit: 0 ok | 2 usage | 3 profile selection (unknown/ambiguous/disabled/train/unreadable)
#       4 package verification | 5 missing tool | 10 BLOCK (nothing written) | 11 lock busy
#       12 mount | 20 migration | 21 filesystem not back to read-only | 30 write/verify failure
#       99 injected test failure
#
# --apply order, every step fail-closed (steps 1-4 never write to the unit):
#   1 session log in the package dir, exit trap (always mount -ur), lock /tmp/mibr-install.lock
#   2 PACKAGE.sha256: every listed file matches, no unlisted file, no symlink
#   3 profile: installer/select-profile.ksh with the train read from the EEPROM
#   4 classify every target by hash (stock / package / known-previous / owned / foreign), precompute
#     every OEM transform and its result hash, check lsd.sh; any BLOCK ends here
#   5 root migration (installer/lib/migrate-root.ksh run --id <id>; kill switch first)
#   4b backup root on the SD: $SDROOT/MIBR-Backup/<unit-key>/backup (remount rw + write test; BACKUP_SD_MISSING if
#      absent), pointer mibr/state/backup-root; pre-r14 flash backups are copied (sha256) and removed at the end
#   5b backups of every file about to change -> <backup root>/<id>/oem/ (+ MANIFEST with hashes)
#   6 payload (tmp + chmod + mv + read-back), config only when absent
#   7 OEM variants (ownership receipt first, then the write)
#   8 defaults on a first install only
#   9 receipts: installed.manifest, components.manifest, installed-version.properties, install-<id>.receipt
#   7b lsd.sh block LAST (the hook that makes the unit load MIBR), then receipt state=complete
#   10 sync, read-only
# Re-running after any interruption continues (all steps are idempotent for the same install id).
#
# Rollback semantics (exact): --rollback <id> restores, for every row of
#   mibr/backup/<id>/oem/MANIFEST, the bytes that existed before install <id> (OEM variants, lsd.sh,
#   payload files outside mibr/ that were replaced or created), after checking the current bytes still
#   equal what install <id> wrote (otherwise BLOCK, nothing written). lsd.sh is restored last. The legacy
#   trees are never touched by any step (M1 copies, it does not move), so restoring the previous lsd.sh
#   re-enables the previous package's hooks together with its disabled/enabled state. mibr/ itself
#   (payload, config, state, kill switch, backup) stays in place unreferenced; ownership receipts of <id> are
#   removed and install-<id>.receipt gets state=rolled-back.
#
# Uninstall: always returns the unit to its ORIGINAL pre-MIBR state (not merely the state before the last
#   install). It acts only on what ownership receipts and installed.manifest prove is ours:
#   - MIBR's own files are removed, including payload files outside mibr/ (e.g. eso/lib/libmibr_*.so) that
#     never existed on a stock unit. The installed.manifest row keeps the ORIGIN of the first install
#     (new/replaced + backup + presha) across updates; a file whose earlier bytes were a MIBR-own known
#     state (known-states.list) counts as new, not as replaced.
#   - OEM files patched by MIBR or by the legacy kit return to verified stock bytes after a hash check
#     (own receipt, legacy kit backup or legacy-stock-backups.list). A file the legacy kit had already
#     patched gets its ownership receipt on the first install that finds a verified stock copy; without
#     one, --apply warns that uninstall cannot restore it.
#   - files the installer created outside the payload manifest (single-writer gate, late-migrated files) are
#     recorded as "created <path> <sha>" rows in version/install-created.receipt and removed when unchanged.
#   - the mibr/ payload is removed; config the user changed, state/, backup/ and logs/ stay unless --purge.
#   A MIBR block in lsd.sh without receipt or known content is left untouched (warning). Legacy marker
#   "# MIBR-KIT" is recognised when it is ours. (--rollback <id> stays the one-step-back tool.)

SELF=$0
case $SELF in */*) SD=${SELF%/*} ;; *) SD=. ;; esac
SD=$(cd "$SD" 2>/dev/null && pwd) || { echo "MIBR_INSTALL=FAIL cannot resolve installer directory"; exit 2; }
PKG=${SD%/*}
USAGE="usage: mibr-install.ksh [--check] | --apply [--authorize-single-writer] | --uninstall [--purge] | --rollback <install-id> [--id <install-id>]"

MODE=check
RB_ID=
ID_OPT=
PURGE=0
SW=0
while [ $# -gt 0 ]; do
  case $1 in
    --check) MODE=check ;;
    --apply) MODE=apply ;;
    --uninstall) MODE=uninstall ;;
    --rollback) MODE=rollback; [ $# -ge 2 ] || { echo "$USAGE"; exit 2; }; RB_ID=$2; shift ;;
    --id) [ $# -ge 2 ] || { echo "$USAGE"; exit 2; }; ID_OPT=$2; shift ;;
    --purge) PURGE=1 ;;
    --authorize-single-writer) SW=1 ;;
    *) echo "$USAGE"; exit 2 ;;
  esac
  shift
done
[ "$PURGE" = 0 ] || [ "$MODE" = uninstall ] || { echo "$USAGE"; exit 2; }
[ "$SW" = 0 ] || [ "$MODE" = apply ] || { echo "$USAGE"; exit 2; }
for _v in "$ID_OPT" "$RB_ID"; do
  case $_v in
    *[!A-Za-z0-9._-]*|.*) echo "bad install id (allowed: A-Z a-z 0-9 . _ -)"; exit 2 ;;
  esac
done
if [ "$MODE" = rollback ] && [ -z "$RB_ID" ]; then echo "$USAGE"; exit 2; fi

if [ "$MODE" = check ]; then LOG=; else LOG=${MIBR_LOG:-$PKG/mibr-install.log}; fi
. "$SD/lib/mibr-common.ksh"

trap cleanup 0
trap 'exit 130' 1 2 15

inject(){
  [ "${MIBR_INSTALL_FAIL_AT:-}" = "$1" ] || return 0
  say "MIBR_INSTALL=INJECTED_FAILURE at=$1"
  exit 99
}

# ---------------------------------------------------------------- step 1/2: log, lock, package
mkwork || die 2 "cannot create work directory"
if [ -n "$LOG" ]; then
  if ! echo "=== mibr-install $MODE pid $$ ===" >> "$LOG" 2>/dev/null; then
    # read-only package location (e.g. SD card): flat file in /tmp (MU1440 /tmp holds files, not dirs)
    LOG=/tmp/mibr-install.$$.log
    echo "=== mibr-install $MODE pid $$ ===" >> "$LOG" 2>/dev/null || die 30 "cannot write session log $LOG"
  fi
  say "session log $LOG"
fi
if [ "$MODE" != check ]; then
  acquire_lock || die 11 "install lock busy: $LOCK"
fi
find_sha || die 5 "no sha256 helper (the package ships installer/bin/sha256sum)"
[ "$OUT_OK" = 1 ] || die 5 "no verbatim line writer (print -r / here-document)"
for _tool in $NEED_TOOLS; do
  find_cmd "$_tool" >/dev/null || die 5 "required tool missing on this unit: $_tool"
done
say "MIBR_INSTALL=START mode=$MODE package=$PKG"
verify_package || die 4 "package verification failed (nothing was written)"
PKGSHA=$(sha_of "$PKG/PACKAGE.sha256")
PKG12=${PKGSHA%"${PKGSHA#????????????}"}
if [ -n "$ID_OPT" ]; then ID=$ID_OPT; else ID=p$PKG12; fi
BLOCKVER=$PKG12
BLOCKFILE=$PKG/installer/config/lsd-block.txt
ok "package verified ($(grep -c . "$W/pkg.sums") files), install id $ID"
bk_resolve || die 10 "BACKUP_POINTER_BAD: $BKPTR is malformed (nothing was written)"

# An assembled package declares "package_status": "complete" only when every input
# (native binaries, menu JARs, installer) is present; anything else is never installed.
if [ "$MODE" = check ] || [ "$MODE" = apply ]; then
  grep -q '"package_status": "complete"' "$PKG/package.json" 2>/dev/null \
    || die 4 "package is not complete (package.json package_status), nothing was written"
fi

# Top-level string field of package.json (sorted keys, one per line); pure ksh, no sed/tr.
pkg_field() {
  _v=
  [ -f "$PKG/package.json" ] || return 0
  while IFS= read -r _jl || [ -n "$_jl" ]; do
    case $_jl in
      '  "'"$1"'":'*'"'*'"'*) _jl=${_jl#*'"'"$1"'"'}; _jl=${_jl#*:}; _jl=${_jl#*'"'}; _v=${_jl%%'"'*}; break ;;
    esac
  done < "$PKG/package.json"
  case $_v in *[!A-Za-z0-9._+-]*) _v= ;; esac
  return 0
}
PKGVER=-
pkg_field version; [ -n "$_v" ] && PKGVER=$_v
PKGSRC=-
pkg_field source_commit; [ -n "$_v" ] && PKGSRC=$_v

OWN=$NEW/version/ownership
PREVMF=$NEW/version/installed.manifest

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

# ---------------------------------------------------------------- step 3: profile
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

select_profile(){
  read_train || die 3 "EEPROM train unreadable (no profile selection without it)"
  PROFILE_OUT=$("$SH_BIN" "$PKG/installer/select-profile.ksh" "$PKG/installer/config/profiles.list" \
    --jxe "$JXE" --train "$TRAIN" 2>"$W/sel.err")
  _src=$?
  [ "$_src" -eq 0 ] || die 3 "profile selection failed (select-profile exit $_src): $(cat "$W/sel.err")"
  PROFILE=${PROFILE_OUT#PROFILE=}
  safe_rel "$PROFILE" || die 3 "bad profile id from selector"
  [ -d "$PKG/profiles/$PROFILE" ] || die 3 "selected profile $PROFILE is not part of this package"
  ok "profile $PROFILE (train $TRAIN)"
}

# ---------------------------------------------------------------- step 4: plan (read-only)
kind_mode(){ case $1 in bin/*|scripts/*) echo 755 ;; *) echo 644 ;; esac; }

append_manifest(){ # package-relative manifest path
  while read -r _a _b _c _d _x; do
    case $_a in ''|'#'*) continue ;; esac
    if [ -z "$_d" ] || [ -n "$_x" ] || ! is_sha "$_a" || ! safe_rel "$_d"; then
      block "malformed payload manifest row in $1: $_a $_b $_c $_d"; continue
    fi
    case $_b in [0-7][0-7][0-7]|[0-7][0-7][0-7][0-7]) ;; *) block "bad mode '$_b' for $_c"; continue ;; esac
    case $_d in
      common/*|"profiles/$PROFILE/"*) ;;
      *) block "payload source outside common/ and the selected profile: $_d"; continue ;;
    esac
    _ph=$(pkg_sha "$_d") || { block "payload source not in package: $_d"; continue; }
    [ "$_ph" = "$_a" ] || { block "payload hash differs from package hash: $_d"; continue; }
    echo "$_a $_b $_c $_d" >> "$W/rows"
  done < "$PKG/$1"
}

derive_rows(){
  while read -r _h _p; do
    _t=
    case $_p in
      common/config/*) _r=config/${_p#common/config/} ;;
      common/*/*)
        _r=${_p#common/}; _r=${_r#*/}
        case $_r in bin/*|scripts/*|config/*) ;; *) continue ;; esac ;;
      "profiles/$PROFILE/display/platform-defaults.conf") _r=config/platform/defaults.conf ;;
      "profiles/$PROFILE/"*)
        _r=${_p#profiles/$PROFILE/}
        case $_r in bin/*|scripts/*|config/*) ;; *) continue ;; esac ;;
      *) continue ;;
    esac
    echo "$_h $(kind_mode "$_r") $LNEW/$_r $_p" >> "$W/rows"
  done < "$W/pkg.sums"
}

payload_target_ok(){
  case $1 in
    "$LNEW"/*|/mnt/app/eso/lib/*|/mnt/app/eso/hmi/lsd/jars/*|/mnt/app/eso/hmi/lsd/mibr/icons/*) rebase "$1" >/dev/null ;;
    *) return 1 ;;
  esac
}

# User-owned things the installer must never write, replace or remove, whatever a package row says (beta6, 2026-12-08):
# the Audio-UpMix hook (SD kit mibr-audio-upmix), the Google Earth gate JAR (SD kit v2d-gate), mibmqtt and the telemetry kit.
AUDIO_HOOK=/mnt/app/eso/hooks/libmhi2_audio_hook.so
# Named change (beta9): the flash copy of mibmqtt, /mnt/app/root/mibr/telemetry/bin/mibmqtt, is a package target (SHA-pinned in the
# build, known state keep-mibmqtt-a8181704 in known-states.list). Every other mibmqtt path stays protected.
protected_target(){
  case $1 in
    /mnt/app/root/mibr/telemetry/bin/mibmqtt) return 1 ;;
    /mnt/app/eso/hooks/*|*/MIBR-GoogleEarthGate.jar|*/mibmqtt|*/mib-telemetry|*/mib-telemetry/*) return 0 ;;
  esac
  return 1
}
# Audio-UpMix hook in smartphone_integrator.json: the SD kit appends AUDIO_HOOK to LD_PRELOAD of children.carplay.envs.
# audio_hook_awk writes the same add/remove logic (kit awk/patch_si.awk) to $W/audio-hook.awk; the installer strips the
# entry before it classifies the file (so the hooked file is recognised as stock/package) and re-adds it after a rewrite.
audio_hook_awk(){
  [ -f "$W/audio-hook.awk" ] && return 0
  cat > "$W/audio-hook.awk" <<'AWKEOF'
BEGIN { inch = 0; incp = 0; done = 0; rc = 0 }
{
  line = $0
  if (line ~ /"children"[ \t]*:/) inch = 1
  if (inch && !incp && line ~ /^[ \t]*"carplay"[ \t]*:/) incp = 1
  if (incp && !done && line ~ /^[ \t]*"envs"[ \t]*:[ \t]*\[/) {
    done = 1
    if (line !~ /\][ \t]*,?[ \t]*$/) { rc = 5; print line; next }
    p = index(line, "\"LD_PRELOAD=")
    if (mode == "add") {
      if (index(line, hook) > 0) { rc = 4; print line; next }
      if (p > 0) {
        rest = substr(line, p + 1); q = index(rest, "\""); cur = substr(substr(rest, 1, q - 1), 12)
        line = substr(line, 1, p) "LD_PRELOAD=" cur ":" hook substr(rest, q)
      } else {
        b = index(line, "["); after = substr(line, b + 1)
        sep = (after ~ /^[ \t]*\]/) ? "" : ", "
        line = substr(line, 1, b) "\"LD_PRELOAD=" hook "\"" sep after
      }
      print line; next
    }
    if (mode == "remove") {
      if (index(line, hook) == 0 || p == 0) { rc = 4; print line; next }
      rest = substr(line, p + 1); q = index(rest, "\""); cur = substr(substr(rest, 1, q - 1), 12)
      if (cur == hook) {
        tail = substr(rest, q + 1)
        if (substr(tail, 1, 2) == ", ") tail = substr(tail, 3)
        else if (substr(tail, 1, 1) == ",") tail = substr(tail, 2)
        head = substr(line, 1, p - 1)
        if (substr(tail, 1, 1) == "]") {
          if (substr(head, length(head) - 1) == ", ") head = substr(head, 1, length(head) - 2)
          else if (substr(head, length(head)) == ",") head = substr(head, 1, length(head) - 1)
        }
        line = head tail
      } else {
        k = index(cur, ":" hook)
        if (k > 0) cur = substr(cur, 1, k - 1) substr(cur, k + 1 + length(hook))
        else {
          k = index(cur, hook ":")
          if (k > 0) cur = substr(cur, 1, k - 1) substr(cur, k + length(hook) + 1)
          else { rc = 5; print $0; next }
        }
        line = substr(line, 1, p) "LD_PRELOAD=" cur substr(rest, q)
      }
      print line; next
    }
  }
  print line
}
END { if (!done) exit 3; exit rc }
AWKEOF
}

# stock_source TARGET STOCKSHA: path of verified stock bytes (own receipt, then legacy kit backup).
stock_source(){
  _rf=$OWN/$(own_name "$1").owned
  if [ -f "$_rf" ] && [ "$(getkey "$_rf" stock_sha256)" = "$2" ]; then
    _sb=$(bkfile "$(getkey "$_rf" stock_backup)")
    if [ "$(sha_of "$_sb")" = "$2" ]; then echo "$_sb"; return 0; fi
  fi
  _lb=$ROOT/mibr-kit/backup$1
  if [ "$(sha_of "$_lb")" = "$2" ]; then echo "$_lb"; return 0; fi
  # Stock copies kept by earlier stand-alone installs (R2 RGI, GEN2), listed per target in
  # installer/config/legacy-stock-backups.list; used only when the bytes hash to STOCKSHA.
  _ll=$PKG/installer/config/legacy-stock-backups.list
  if [ -f "$_ll" ]; then
    while read -r _lt _lr _lx; do
      case $_lt in ''|'#'*) continue ;; esac
      [ "$_lt" = "$1" ] || continue
      case $_lr in /*|*..*) continue ;; esac
      _lb=$ROOT/$_lr
      if [ -f "$_lb" ] && [ ! -L "$_lb" ] && [ "$(sha_of "$_lb")" = "$2" ]; then echo "$_lb"; return 0; fi
    done < "$_ll"
  fi
  return 1
}

plan_payload(){
  : > "$W/rows"; : > "$W/payload.plan"
  if [ -f "$PKG/installer/config/payload.manifest" ]; then
    SRC_MODE=manifest
    append_manifest installer/config/payload.manifest
    if [ -f "$PKG/profiles/$PROFILE/payload.manifest" ]; then append_manifest "profiles/$PROFILE/payload.manifest"; fi
  else
    SRC_MODE=derived
    derive_rows
  fi
  KNOWN=$PKG/profiles/$PROFILE/integration/known-states.list
  _n=0
  while read -r _h _m _t _s; do
    _n=$((_n + 1))
    if ! payload_target_ok "$_t"; then block "payload target outside the allowed roots: $_t"; continue; fi
    if protected_target "$_t"; then block "payload target is a protected user-owned path (audio hook, gate JAR, mibmqtt, telemetry kit): $_t"; continue; fi
    if grep -qF " $_t " "$W/payload.plan"; then block "duplicate payload target $_t"; continue; fi
    _real=$(rebase "$_t")
    if [ -L "$_real" ] || { [ -e "$_real" ] && [ ! -f "$_real" ]; }; then block "$_t is not a regular file"; continue; fi
    _cur=$(sha_of "$_real")
    _act=; _cls=
    if [ "$_cur" = missing ]; then _act=create; _cls=absent
    elif [ "$_cur" = "$_h" ]; then _act=skip; _cls=package
    elif mf_find "$PREVMF" "$_t" && [ "$MF_SHA" = "$_cur" ]; then _act=replace; _cls=previous-own
    elif is_config "$_t"; then _act=keep; _cls=user-owned
    elif _lbl=$(known_state "$KNOWN" "$_t" "$_cur"); then _act=replace; _cls=known-previous:$_lbl
    else block "foreign file at $_t (sha256 $_cur is neither stock, package nor a known previous state)"; continue
    fi
    if ! under_new "$_t" && mf_find "$PREVMF" "$_t" && [ "$MF_STATE" = replaced ] && ! known_state "$KNOWN" "$_t" "$MF_PRE" >/dev/null && [ "$(sha_of "$(bkfile "$MF_BK")")" != "$MF_PRE" ]; then
      block "original-state backup of $_t ($MF_BK) is missing or damaged; cannot carry the uninstall origin"; continue
    fi
    echo "$_act $_h $_m $_t $_s $_cls" >> "$W/payload.plan"
  done < "$W/rows"
  [ "$_n" -gt 0 ] || block "package carries no payload"
  # files of the previous install that this package no longer ships (inside mibr/, not config)
  : > "$W/obsolete.list"
  if [ -f "$PREVMF" ]; then
    while read -r _s _m _t _st _bk _pre; do
      case $_s in ''|'#'*) continue ;; esac
      under_new "$_t" || continue
      is_config "$_t" && continue
      protected_target "$_t" && continue
      grep -qF " $_t " "$W/payload.plan" || echo "$_t $_s" >> "$W/obsolete.list"
    done < "$PREVMF"
  fi
  say "  payload: $_n rows ($SRC_MODE): $(grep -c '^create' "$W/payload.plan") create, $(grep -c '^replace' "$W/payload.plan") replace, $(grep -c '^skip' "$W/payload.plan") unchanged, $(grep -c '^keep' "$W/payload.plan") kept (user-owned)"
}

plan_variants(){
  : > "$W/var.plan"
  VAR=$PKG/profiles/$PROFILE/integration/variants.list
  if [ ! -f "$VAR" ]; then say "  variants: none (no variants.list)"; return 0; fi
  _n=0
  while read -r _t _s _p _tf _ts _m _x; do
    case $_t in ''|'#'*) continue ;; esac
    _n=$((_n + 1))
    if [ -z "$_ts" ] || [ -n "$_x" ] || ! is_sha "$_s" || ! is_sha "$_p" || ! is_sha "$_ts"; then
      block "malformed variants row: $_t"; continue
    fi
    case $_t in
      /mnt/system/*|/mnt/app/eso/*) ;;
      *) block "variant target outside /mnt/system and /mnt/app/eso: $_t"; continue ;;
    esac
    if under_new "$_t" || ! _real=$(rebase "$_t"); then block "bad variant target $_t"; continue; fi
    if protected_target "$_t"; then block "variant target is a protected user-owned path: $_t"; continue; fi
    case $_tf in "profiles/$PROFILE/integration/"*) ;; *) block "transform outside the profile integration dir: $_tf"; continue ;; esac
    _kh=$(pkg_sha "$_tf") || { block "transform not in package: $_tf"; continue; }
    [ "$_kh" = "$_ts" ] || { block "transform hash differs from variants.list: $_tf"; continue; }
    case $_tf in
      *.awk|*.sh|*.ksh) ;;
      *) block "unsupported transform kind (only .awk, .sh, .ksh run on the unit): $_tf"; continue ;;
    esac
    if grep -qF " $_t " "$W/var.plan"; then block "duplicate variant target $_t"; continue; fi
    if [ -L "$_real" ] || [ ! -f "$_real" ]; then block "OEM target missing or not a regular file: $_t"; continue; fi
    _cur=$(sha_of "$_real")
    # Audio-UpMix co-install: a hook entry (AUDIO_HOOK in LD_PRELOAD) is user-owned. It is stripped for the classification
    # (stripped bytes = stock/package -> normal flow) and put back after a rewrite; a file that already matches stays untouched.
    _au=0; _src=$_real; _fs=-
    if grep -qF "$AUDIO_HOOK" "$_real" 2>/dev/null; then
      _aw=$(find_cmd awk) || { block "awk not found (needed to separate the Audio-UpMix hook entry in $_t)"; continue; }
      audio_hook_awk
      _src=$W/var.strip.$_n
      "$_aw" -v hook="$AUDIO_HOOK" -v mode=remove -f "$W/audio-hook.awk" "$_real" > "$_src" 2>/dev/null
      _arc=$?
      if [ "$_arc" -eq 0 ]; then _au=1; _cur=$(sha_of "$_src"); say "  variant $_t: Audio-UpMix hook entry found (user-owned, preserved)"
      elif [ "$_arc" -ne 4 ]; then block "Audio-UpMix hook entry in $_t cannot be separated safely (awk exit $_arc)"; continue
      else _src=$_real; fi
    fi
    _in=; _cls=; _act=apply
    if [ "$_cur" = "$_p" ]; then
      _act=skip; _cls=package
      # already patched (e.g. by the legacy kit) and no ownership receipt yet: adopt it from verified stock bytes
      if [ ! -f "$OWN/$(own_name "$_t").owned" ]; then
        if _in=$(stock_source "$_t" "$_s"); then _cls=adopt
        else _in=; warn "$_t is already patched and no verified stock copy exists: --uninstall cannot restore it"
        fi
      fi
    elif [ "$_cur" = "$_s" ]; then
      _in=$_src; _cls=stock
    elif _lbl=$(known_state "$KNOWN" "$_t" "$_cur") && [ "${_lbl#keep-}" != "$_lbl" ]; then
      # a known state labelled keep-* is equivalent to the package state (e.g. an engine choice of the kit or of
      # mibr-engine on iap2.cfg): left as it is. The receipt records the bytes that are really there.
      _act=skip; _cls=package; _p=$_cur
      if [ ! -f "$OWN/$(own_name "$_t").owned" ] || [ "$(getkey "$OWN/$(own_name "$_t").owned" patched_sha256)" != "$_cur" ]; then
        if _in=$(stock_source "$_t" "$_s"); then _cls=adopt
        elif [ ! -f "$OWN/$(own_name "$_t").owned" ]; then _in=; warn "$_t is in a kept state ($_lbl) and no verified stock copy exists: --uninstall cannot restore it"
        else _in=; warn "$_t is in a kept state ($_lbl) and no verified stock copy exists: the ownership receipt keeps its old patched hash"
        fi
      fi
    elif _lbl=$(known_state "$KNOWN" "$_t" "$_cur") || { [ -f "$OWN/$(own_name "$_t").owned" ] && [ "$(getkey "$OWN/$(own_name "$_t").owned" patched_sha256)" = "$_cur" ] && _lbl=owned; }; then
      if _in=$(stock_source "$_t" "$_s"); then _cls=previous:$_lbl
      else block "$_t is in a previous state ($_lbl) but no verified stock bytes are available"; continue
      fi
    else
      block "foreign state at $_t (sha256 $_cur is neither stock, package nor a known previous state)"; continue
    fi
    _mode=$_m
    if [ -z "$_mode" ]; then _mode=$(mode_of "$_real") || { block "unrecognised file mode at $_t"; continue; }; fi
    case $_mode in [0-7][0-7][0-7]|[0-7][0-7][0-7][0-7]) ;; *) block "bad mode $_mode for $_t"; continue ;; esac
    _out=-
    if [ "$_act" = apply ]; then
      _out=$W/var.out.$_n
      case $_tf in
        *.awk) _tool=$(find_cmd awk) || { block "awk not found for $_tf"; continue; }
               "$_tool" -f "$PKG/$_tf" "$_in" > "$_out" 2>"$W/var.err" ;;
        *) "$SH_BIN" "$PKG/$_tf" < "$_in" > "$_out" 2>"$W/var.err" ;;
      esac
      _trc=$?
      if [ "$_trc" -ne 0 ]; then block "transform failed (exit $_trc) for $_t: $(head -1 "$W/var.err")"; continue; fi
      if [ "$(sha_of "$_out")" != "$_p" ]; then block "transform result for $_t has the wrong hash (expected $_p)"; continue; fi
      if [ "$_au" = 1 ]; then
        _aw=$(find_cmd awk) || { block "awk not found for $_t"; continue; }
        "$_aw" -v hook="$AUDIO_HOOK" -v mode=add -v order=last -f "$W/audio-hook.awk" "$_out" > "$_out.hook" 2>/dev/null \
          || { block "cannot put the Audio-UpMix hook entry back into $_t"; continue; }
        _out=$_out.hook; _fs=$(sha_of "$_out")
      fi
    fi
    [ -n "$_in" ] || _in=-
    echo "$_n $_act $_t $_s $_p $_mode $_in $_cls $_out $_tf $_fs" >> "$W/var.plan"
    say "  variant $_t: $_cls -> $_act"
  done < "$VAR"
}

# An OEM variant this installer applied earlier must stay part of the package; dropping it silently would leave
# the unit pointing at files the new install removes (e.g. the wireless btstack wrapper).
plan_variant_continuity(){
  for _rf in "$OWN"/*.owned; do
    [ -f "$_rf" ] || continue
    [ "$(getkey "$_rf" kind)" = variant ] || continue
    _vt=$(getkey "$_rf" target)
    grep -qF " $_vt " "$W/var.plan" || block "OEM variant $_vt was applied by an earlier install but this package does not ship it: --uninstall first, then install this package"
  done
}

legacy_kit_evidence(){
  [ -f "$ROOT/mibr-kit/installed.manifest" ] && return 0
  [ -f "$ROOT/mibr-kit/installed-version.properties" ] && return 0
  [ -f "$NEW/version/installed-version.properties" ] && [ "$(getkey "$NEW/version/installed-version.properties" product)" = MIBR-CarPlay ] && return 0
  return 1
}

plan_lsd(){
  LSD_ACTION=none
  if [ -L "$LSD" ] || [ ! -f "$LSD" ]; then block "lsd.sh not found at $LLSD"; return 0; fi
  lsd_scan "$LSD"
  [ "$LSD_J9" = 1 ] || { block "found $LSD_J9 J9 start lines in lsd.sh, expected exactly 1"; return 0; }
  _fm=$(lsd_foreign_markers "$LSD") && { block "lsd.sh carries a development-install marker ('$_fm'); migrate that unit manually"; return 0; }
  if [ "$LSD_NB" != "$LSD_NE" ] || [ "$LSD_OB" != "$LSD_OE" ] || [ $((LSD_NB + LSD_OB)) -gt 1 ]; then
    block "broken or multiple MIBR block markers in lsd.sh (runtime $LSD_NB/$LSD_NE, kit $LSD_OB/$LSD_OE)"; return 0
  fi
  [ "$LSD_DSI" = 1 ] || { block "DSITRACER_ACTIVATED line found $LSD_DSI times, expected exactly 1"; return 0; }
  _dsi=$(grep '^DSITRACER_ACTIVATED=' "$LSD")
  case $_dsi in DSITRACER_ACTIVATED=no|DSITRACER_ACTIVATED=yes) ;; *) block "unexpected DSITRACER_ACTIVATED value"; return 0 ;; esac
  LSD_FLIP=0
  [ "$LSD_DSI_NO" = 1 ] && LSD_FLIP=1
  if [ "$LSD_OB" = 1 ]; then
    _bs=$(lsd_body_sha "$LSD")
    if [ -f "$OWN/lsd-block.owned" ]; then _why=receipt
    elif known_state "$PKG/installer/config/known-lsd-blocks.list" "$_bs" "$_bs" >/dev/null 2>&1; then _why=known-content
    elif _kl=$(grep -v '^#' "$PKG/installer/config/known-lsd-blocks.list" 2>/dev/null | grep "^$_bs " | head -1) && [ -n "$_kl" ]; then _why=known-content
    elif legacy_kit_evidence; then _why=legacy-kit-state
    else block "legacy MIBR-KIT block in lsd.sh without ownership proof (no receipt, unknown content, no kit state)"; return 0
    fi
    say "  lsd.sh: legacy MIBR-KIT block ours by $_why, will be replaced in place"
  elif [ "$LSD_NB" = 1 ]; then
    say "  lsd.sh: MIBR block present, will be replaced in place"
  else
    say "  lsd.sh: no MIBR block, will be inserted before the J9 line"
  fi
  _dsiarg=keep
  [ "$LSD_DSI_NO" = 1 ] && _dsiarg=yes
  lsd_filter "$LSD" "$W/lsd.new" install "$_dsiarg" || { block "cannot build the new lsd.sh"; return 0; }
  lsd_scan "$W/lsd.new"
  if [ "$LSD_J9" != 1 ] || [ "$LSD_NB" != 1 ] || [ "$LSD_NE" != 1 ] || [ "$LSD_OB" != 0 ] || [ "$LSD_OE" != 0 ]; then
    block "new lsd.sh failed the structure check (J9 $LSD_J9, block $LSD_NB/$LSD_NE)"; return 0
  fi
  # round trip: removing our block from old and new must give identical foreign content
  lsd_filter "$LSD" "$W/lsd.rt1" remove no && lsd_filter "$W/lsd.new" "$W/lsd.rt2" remove no \
    && [ "$(sha_of "$W/lsd.rt1")" = "$(sha_of "$W/lsd.rt2")" ] || { block "round-trip check of the new lsd.sh failed (foreign content would change)"; return 0; }
  LSD_PRE=$(sha_of "$LSD")
  LSD_POST=$(sha_of "$W/lsd.new")
  LSD_MODE=$(mode_of "$LSD") || { block "unrecognised file mode at lsd.sh"; return 0; }
  if [ "$LSD_PRE" = "$LSD_POST" ]; then LSD_ACTION=skip; else LSD_ACTION=apply; fi
}

plan_migration(){
  LEGACY_PRESENT=0
  for _d in altscreen-u2 mibr-kit mibr-v3 mibr-rgi; do [ -d "$ROOT/$_d" ] && LEGACY_PRESENT=1; done
  for _f in "$ROOT"/mibr-*.enabled; do [ -e "$_f" ] && LEGACY_PRESENT=1; done
  "$SH_BIN" "$PKG/installer/lib/migrate-root.ksh" plan --app "$APP" > "$W/mig.plan" 2>&1
  _mrc=$?
  cat "$W/mig.plan" >> "${LOG:-/dev/null}" 2>/dev/null
  MIG_DONE=
  if [ "$_mrc" -ne 0 ]; then
    block "root migration plan failed (exit $_mrc): $(tail -1 "$W/mig.plan")"
  elif MIG_DONE=$(grep '^already-migrated ' "$W/mig.plan" | head -1) && [ -n "$MIG_DONE" ]; then
    MIG_DONE=${MIG_DONE#already-migrated }
    say "  migration: already done (id $MIG_DONE), the new root is kept as it is, legacy present=$LEGACY_PRESENT"
    grep '^late ' "$W/mig.plan" > "$W/mig.late"
    _ll=
    while read -r _lk _ll1 _ln; do _ll="$_ll $_ln"; done < "$W/mig.late"
    [ -n "$_ll" ] && say "  migration: late addition(s) (new map rows, target absent):$_ll"
  else
    MIG_DONE=
    say "  migration plan: $(grep -c '^migrate ' "$W/mig.plan") to copy, $(grep -c '^skip-equal ' "$W/mig.plan") equal, legacy present=$LEGACY_PRESENT, $(grep '^legacy_disabled=' "$W/mig.plan" | head -1)"
  fi
}

plan_space(){
  _need=$((4096))
  _kb=${MIBR_FREE_KB:-}
  if [ -z "$_kb" ]; then
    set -- $(df -k "$APP" 2>/dev/null | tail -1)
    _kb=${4:-}
  fi
  case $_kb in
    ''|*[!0-9]*) warn "free space on $APP could not be determined" ;;
    *) if [ "$_kb" -lt "$_need" ]; then block "only $_kb KiB free on $APP (need $_need)"; else ok "free space $_kb KiB"; fi ;;
  esac
}

plan_apply(){
  say "[4] plan"
  plan_payload
  plan_variants
  plan_variant_continuity
  plan_lsd
  plan_migration
  plan_space
  plan_single_writer
}

# Single-writer gate (registry boot.single_writer_gate, owner decision 2026-11-05):
# config/features/mibr-v3-single-writer.enabled in the new root. With it the broker
# starts with --qualify-durable and may persist settings; without it it is read-only.
# Only an explicit --authorize-single-writer creates it; a migration never moves it.
plan_single_writer(){
  SWF=$NEW/config/features/mibr-v3-single-writer.enabled
  _swl=$ROOT/altscreen-u2/config/mibr-v3-single-writer.enabled
  if [ -f "$SWF" ]; then say "  single-writer: present"; return 0; fi
  if [ "$SW" = 1 ]; then say "  single-writer: will be created (--authorize-single-writer)"; return 0; fi
  _swv=
  [ -f "$_swl" ] && read -r _swv < "$_swl"
  if [ "$_swv" = 1 ]; then
    warn "single-writer gate is on in the legacy tree but absent in $LNEW: broker stays read-only (settings not saved) until --apply --authorize-single-writer"
  else
    say "  single-writer: absent (broker read-only; enable with --authorize-single-writer)"
  fi
}
# record_created LOGICAL-PATH SHA: files the installer created outside the payload manifest (single-writer
# gate, late-migrated files) go into version/install-created.receipt as "created <path> <sha>" rows, the
# same format as install-defaults.receipt; --uninstall deletes a row's file when its bytes are unchanged.
record_created(){
  _rcf=$NEW/version/install-created.receipt
  { [ -f "$_rcf" ] && cat "$_rcf"; echo "created $1 $2"; } > "$W/created.rows"
  # one row per path (last wins in uninstall; keep the file small on re-runs)
  : > "$W/created.new"
  while read -r _cw _cp _cs; do
    [ "$_cw" = created ] || continue
    [ "$_cp" = "$1" ] && [ "$_cs" != "$2" ] && continue
    grep -qF "created $_cp $_cs" "$W/created.new" || echo "created $_cp $_cs" >> "$W/created.new"
  done < "$W/created.rows"
  put "$W/created.new" "$_rcf" "$(sha_of "$W/created.new")" 644 || die 30 "cannot write created-files receipt"
}
step_single_writer(){
  [ "$SW" = 1 ] || return 0
  say "[8b] single-writer gate"
  if [ -f "$SWF" ]; then ok "single-writer gate already present"; return 0; fi
  mkdir -p "$NEW/config/features" || die 30 "cannot create config/features"
  echo 1 > "$W/sw.val"
  put "$W/sw.val" "$SWF" "$(sha_of "$W/sw.val")" 644 || die 30 "cannot create single-writer gate"
  record_created "$LNEW/config/features/mibr-v3-single-writer.enabled" "$(sha_of "$SWF")"
  ok "created $LNEW/config/features/mibr-v3-single-writer.enabled"
}

# ---------------------------------------------------------------- writes
bk_row(){ # TARGET: sets BK_KIND BK_PRE BK_POST BK_MODE BK_REL from the MANIFEST
  BK_KIND=; BK_PRE=; BK_POST=; BK_MODE=; BK_REL=
  [ -f "$BKM" ] || return 1
  while read -r bk_k bk_t bk_pre bk_post bk_m bk_r; do
    if [ "$bk_t" = "$1" ]; then BK_KIND=$bk_k; BK_PRE=$bk_pre; BK_POST=$bk_post; BK_MODE=$bk_m; BK_REL=$bk_r; return 0; fi
  done < "$BKM"
  return 1
}

step_migrate(){
  say "[5] root migration"
  if [ -n "${MIG_DONE:-}" ]; then
    say "  skipped: already migrated (id $MIG_DONE)"
    # late additions: copy once, verified, never over an existing target
    while read -r _lk _ll1 _ln; do
      [ "$_lk" = late ] || continue
      [ -e "$NEW/$_ln" ] && continue
      mkdir -p "$NEW/${_ln%/*}" || die 30 "cannot create $LNEW/${_ln%/*}"
      put "$ROOT/$_ll1" "$NEW/$_ln" "$(sha_of "$ROOT/$_ll1")" 644 || die 30 "late migration of $_ll1 failed"
      case $_ln in state/*|backup/*|logs/*) ;; *) record_created "$LNEW/$_ln" "$(sha_of "$NEW/$_ln")" ;; esac
      say "  late-migrated $_ll1 -> $_ln"
    done < "$W/mig.late"
    return 0
  fi
  mkdir -p "$NEW" || die 30 "cannot create $NEW"
  MIBR_MIGRATE_NO_MOUNT=1 MIBR_LOCK_FILE="$LOCK.migrate" MIBR_SHA256="$SHA" \
    "$SH_BIN" "$PKG/installer/lib/migrate-root.ksh" run --app "$APP" --id "$ID" > "$W/mig.out" 2>&1
  _mrc=$?
  cat "$W/mig.out" >> "${LOG:-/dev/null}" 2>/dev/null
  tail -3 "$W/mig.out"
  [ "$_mrc" -eq 0 ] || die 20 "root migration failed (exit $_mrc); the kill switch stays as migrate-root left it"
}

# ---------------------------------------------------------------- backup root on the SD
# bk_need_sd: uninstall/rollback with a pointer need the SD backup tree; fail closed, never guess.
bk_need_sd(){
  [ "$BKMODE" = sd ] || return 0
  [ -d "$BKBASE" ] || die 10 "BACKUP_SD_MISSING: backups of this unit are on the SD at $BKBASE (insert the SD that holds $SDTOP/$BKKEY); nothing was written"
  return 0
}

# bk_sd_open (before any flash write): SD present, remounted read-write, write-tested; unit key chosen.
bk_sd_open(){
  say "[4b] backup root on SD ($SDROOT)"
  [ -d "$SDROOT" ] || die 12 "BACKUP_SD_MISSING: $SDROOT is not available (backups never go to flash); nothing was written"
  mnt_sd_rw || die 12 "BACKUP_SD_MISSING: cannot remount $SDROOT read-write; nothing was written"
  _pr=$SDROOT/$SDTOP/.probe.$$
  mkdir -p "$SDROOT/$SDTOP" 2>/dev/null && echo probe > "$_pr" 2>/dev/null && [ "$(cat "$_pr" 2>/dev/null)" = probe ] \
    || { rm -f "$_pr" 2>/dev/null; die 12 "BACKUP_SD_MISSING: $SDROOT is not writable; nothing was written"; }
  rm -f "$_pr"
  if [ -z "$BKKEY" ]; then
    # unit key: train + 12 hex of a hash over run-specific data; persisted in the flash pointer
    echo "${RANDOM:-0}.${RANDOM:-0}.$$.$SECONDS $(ls -ld /tmp /dev/shmem /ramdisk 2>/dev/null)" > "$W/key.seed"
    _kh=$(sha_of "$W/key.seed"); _k12=${_kh%"${_kh#????????????}"}
    NEWKEY=${MIBR_BACKUP_KEY:-${TRAIN:-unit}-$_k12}
    case $NEWKEY in *[!A-Za-z0-9._-]*) NEWKEY=unit-$_k12 ;; esac
  fi
}

# bk_adopt (flash writable): copy pre-r14 flash backups to the SD (verified), then write the pointer.
# Flash copies are removed only afterwards by bk_flash_cleanup.
bk_adopt(){
  if [ -z "$BKKEY" ]; then
    _nb=$SDROOT/$SDTOP/$NEWKEY/backup
    mkdir -p "$_nb" || die 12 "BACKUP_SD_MISSING: cannot create $_nb"
    echo "train=${TRAIN:-unknown} first_install_id=$ID" | sdput_text "$SDROOT/$SDTOP/$NEWKEY/UNIT.txt" || die 30 "cannot write UNIT.txt on the SD"
  else
    _nb=$BKBASE
  fi
  # Flash backups are adopted whenever any exist, also when a pointer is already set (leftovers of an
  # interrupted adoption or an older install): verify-then-copy, identical SD files skipped.
  if [ -d "$NEW/backup" ]; then
    walk "$NEW/backup" > "$W/fb.list"
    _nf=0
    while IFS= read -r _f; do
      _rel=${_f#"$NEW"/backup/}
      case $_rel in *.mibr-tmp.*) continue ;; esac
      _h=$(sha_of "$_f")
      if [ "$_h" = missing ] || [ "$_h" = error ]; then die 30 "cannot hash flash backup $_rel"; fi
      _d=$_nb/$_rel
      _dh=$(sha_of "$_d")
      if [ "$_dh" = "$_h" ]; then continue; fi
      [ "$_dh" = missing ] || die 30 "SD backup $_rel exists with different bytes; refusing to overwrite"
      sdput "$_f" "$_d" "$_h" || die 30 "cannot copy flash backup $_rel to the SD"
      _nf=$((_nf + 1))
    done < "$W/fb.list"
    if [ "$_nf" != 0 ] || [ -z "$BKKEY" ]; then say "  copied $_nf flash backup file(s) to $_nb (sha256 verified)"; fi
  fi
  sync
  if [ -z "$BKKEY" ]; then
    echo "key=$NEWKEY" | put_text "$BKPTR" 644 || die 30 "cannot write backup pointer $BKPTR"
  fi
  bk_resolve || die 30 "backup pointer unreadable after write"
  [ -d "$BKBASE" ] || die 12 "BACKUP_SD_MISSING: $BKBASE"
  ok "backup root $BKBASE"
}

# bk_flash_cleanup (end of apply): drop flash backup files whose SD copy verifies; keep anything else.
bk_flash_cleanup(){
  [ "$BKMODE" = sd ] && [ -d "$NEW/backup" ] || return 0
  walk "$NEW/backup" > "$W/fb.list"
  _rm=0
  while IFS= read -r _f; do
    _rel=${_f#"$NEW"/backup/}
    _h=$(sha_of "$_f")
    if [ "$_h" != missing ] && [ "$_h" != error ] && [ "$(sha_of "$BKBASE/$_rel")" = "$_h" ]; then
      rm -f "$_f" && _rm=$((_rm + 1))
    else warn "flash backup $_rel has no verified SD copy: kept"; fi
  done < "$W/fb.list"
  prune "$NEW/backup"
  if [ "$_rm" != 0 ]; then say "  removed $_rm flash backup file(s) (verified copies are on the SD)"; fi
}

step_backup(){
  say "[5b] backups"
  BK=$BKBASE/$ID/oem
  BKM=$BK/MANIFEST
  mkdir -p "$BK/pre" "$BK/stock" || die 30 "cannot create $BK"
  # installed.manifest as it was before this install (kept once, an interrupted re-run must not
  # capture the half-written new one); --rollback puts the origin rows of restored files back from it
  _mfp=$BKBASE/$ID
  if [ ! -f "$_mfp/installed.manifest.pre" ] && [ ! -f "$_mfp/installed.manifest.none" ]; then
    if [ -f "$PREVMF" ]; then sdput "$PREVMF" "$_mfp/installed.manifest.pre" "$(sha_of "$PREVMF")" || die 30 "cannot back up installed.manifest"
    else echo none | sdput_text "$_mfp/installed.manifest.none" || die 30 "cannot back up installed.manifest"
    fi
  fi
  # ownership receipts as they were before this install (kept once): a later install overwrites them, and
  # --rollback must put the previous install's receipts back (lsd-block.owned carries dsitracer_flipped).
  # The snapshot counts only with its completion marker: an interrupted or failed copy is redone on the
  # next run (the receipts are not overwritten before this step finished).
  if [ ! -f "$_mfp/owned.pre/.complete" ]; then
    mkdir -p "$_mfp/owned.pre" || die 30 "cannot create $_mfp/owned.pre"
    for _rf in "$OWN"/*.owned; do
      [ -f "$_rf" ] || continue
      inject receipt_snapshot
      sdput "$_rf" "$_mfp/owned.pre/${_rf##*/}" "$(sha_of "$_rf")" || die 30 "cannot back up ownership receipt ${_rf##*/}"
    done
    echo complete | sdput_text "$_mfp/owned.pre/.complete" || die 30 "cannot mark the ownership receipt backup complete"
  fi
  : > "$W/bk.cand"
  while read -r _act _s _m _t _src _cls; do
    case $_act in replace|create) under_new "$_t" || echo "payload $_t $_s $_m - -" >> "$W/bk.cand" ;; esac
  done < "$W/payload.plan"
  while read -r _n _act _t _s _p _m _in _cls _out _tf _fs; do
    [ "$_act" = apply ] || continue
    if [ "$_in" = "$(rebase "$_t")" ]; then echo "variant $_t $_p $_m - -" >> "$W/bk.cand"
    else echo "variant $_t $_p $_m $_in $_s" >> "$W/bk.cand"; fi
  done < "$W/var.plan"
  if [ "$LSD_ACTION" = apply ]; then echo "lsd $LLSD $LSD_POST $LSD_MODE - -" >> "$W/bk.cand"; fi
  : > "$W/bk.new"
  while read -r _k _t _post _m _ssrc _ssha; do
    _real=$(rebase "$_t"); _rel=${_t#/}
    if [ -n "$_ssrc" ] && [ "$_ssrc" != - ]; then
      _sb=$BK/stock/$_rel
      if [ "$(sha_of "$_sb")" != "$_ssha" ]; then
        mkdir -p "${_sb%/*}" && cp "$_ssrc" "$_sb" && [ "$(sha_of "$_sb")" = "$_ssha" ] || die 30 "stock backup failed for $_t"
      fi
    fi
    bk_row "$_t" && continue
    _cur=$(sha_of "$_real")
    if [ "$_cur" = missing ]; then
      echo "$_k $_t absent $_post $_m -" >> "$W/bk.new"
    else
      mkdir -p "$BK/pre/${_rel%/*}" && cp "$_real" "$BK/pre/$_rel" && [ "$(sha_of "$BK/pre/$_rel")" = "$_cur" ] || die 30 "backup failed for $_t"
      echo "$_k $_t $_cur $_post $_m pre/$_rel" >> "$W/bk.new"
    fi
  done < "$W/bk.cand"
  { [ -f "$BKM" ] && cat "$BKM"; cat "$W/bk.new"; } > "$W/bk.merged"
  sdput "$W/bk.merged" "$BKM" "$(sha_of "$W/bk.merged")" || die 30 "cannot write backup manifest"
  sync
  ok "backup manifest $(grep -c . "$BKM") rows"
}

step_payload(){
  say "[6] payload"
  _first=1
  while read -r _act _h _m _t _s _cls; do
    case $_act in create|replace) ;; *) continue ;; esac
    _real=$(rebase "$_t")
    put "$PKG/$_s" "$_real" "$_h" "$_m" || die 30 "cannot install $_t"
    if [ "$_first" = 1 ]; then _first=0; inject payload_mid; fi
  done < "$W/payload.plan"
  while read -r _t _s; do
    _real=$(rebase "$_t")
    if [ "$(sha_of "$_real")" = "$_s" ]; then rm -f "$_real" || die 30 "cannot remove obsolete $_t"; say "  removed obsolete $_t"; fi
  done < "$W/obsolete.list"
}

write_variant_receipt(){ # n target stock patched mode
  _rn=$(own_name "$2")
  case $_rn in *[!A-Za-z0-9._-]*) die 30 "unusable receipt name for $2" ;; esac
  _rel=${2#/}
  if [ -f "$BK/stock/$_rel" ]; then _sbk=backup/$ID/oem/stock/$_rel
  else
    bk_row "$2" && [ "$BK_PRE" = "$3" ] || die 30 "no stock backup for $2"
    _sbk=backup/$ID/oem/$BK_REL
  fi
  [ "$(sha_of "$(bkfile "$_sbk")")" = "$3" ] || die 30 "stock backup of $2 does not hash to the stock sha"
  mkdir -p "$OWN" || die 30 "cannot create ownership dir"
  {
    echo "kind=variant"
    echo "target=$2"
    echo "install_id=$ID"
    echo "stock_sha256=$3"
    echo "patched_sha256=$4"
    echo "mode=$5"
    echo "stock_backup=$_sbk"
  } | put_text "$OWN/$_rn.owned" 644 || die 30 "cannot write ownership receipt for $2"
}

step_variants(){
  say "[7] OEM integration"
  _first=1
  while read -r _n _act _t _s _p _m _in _cls _out _tf _fs; do
    if [ "$_act" = skip ] && [ "$_cls" = adopt ]; then
      _rel=${_t#/}
      if [ "$(sha_of "$BK/stock/$_rel")" != "$_s" ]; then
        mkdir -p "$BK/stock/${_rel%/*}" && cp "$_in" "$BK/stock/$_rel" && [ "$(sha_of "$BK/stock/$_rel")" = "$_s" ] || die 30 "stock backup failed for $_t"
      fi
      write_variant_receipt "$_n" "$_t" "$_s" "$_p" "$_m"
      say "  adopted already patched $_t (stock copy kept, uninstall restores it)"
      continue
    fi
    [ "$_act" = apply ] || continue
    write_variant_receipt "$_n" "$_t" "$_s" "$_p" "$_m"
    if [ "$_first" = 1 ]; then _first=0; inject variants_mid; fi
    mnt_rw "$(rebase "$_t")" || die 12 "cannot remount for $_t"
    [ "$_fs" = - ] || [ -z "$_fs" ] && _fs=$_p   # with the Audio-UpMix hook put back the written bytes differ from the receipt hash
    put "$_out" "$(rebase "$_t")" "$_fs" "$_m" || die 30 "cannot write $_t"
    say "  patched $_t"
  done < "$W/var.plan"
}

# vehicle data to the phone is ON by default: a missing mode file becomes "send"; an existing file (any value, e.g. the
# user switched it off in the menu) is never touched. Rows go into $W/def.rows in the defaults receipt format.
vdata_defaults(){
  _vdoff=0
  for _d in vdata:vdata.mode vstatus:vstatus.mode; do
    _f=$NEW/config/vehicle/${_d#*:}
    if [ -e "$_f" ]; then
      echo "present vehicle/${_d#*:}" >> "$W/def.rows"
      _vl=; read -r _vl < "$_f" 2>/dev/null
      case $_vl in send*) ;; *) _vdoff=$((_vdoff + 1)) ;; esac
      continue
    fi
    echo send > "$W/def.val"
    put "$W/def.val" "$_f" "$(sha_of "$W/def.val")" 644 || die 30 "cannot create default vehicle/${_d#*:}"
    echo "created $LNEW/config/vehicle/${_d#*:} $(sha_of "$_f")" >> "$W/def.rows"; VD_NEW=1
  done
  # both mode files already say "off" (the user switched it off before the switch file existed): the switch file gets
  # the same value in the format of the broker (mibr_durable_switch.c), else the menu would show the default "on".
  # One file saying "send" is left alone: the switch reads its default and the next SET writes both files.
  _vc=$NEW/config/features/vehicle-data.conf
  if [ "$_vdoff" = 2 ] && [ ! -e "$_vc" ]; then
    { echo "MIBR_VEHICLE_DATA/1"; echo "revision=1"; echo "value=off"; } > "$W/def.val"
    mkdir -p "$NEW/config/features" || die 30 "cannot create features dir"
    put "$W/def.val" "$_vc" "$(sha_of "$W/def.val")" 644 || die 30 "cannot create vehicle-data.conf"
    echo "created $LNEW/config/features/vehicle-data.conf $(sha_of "$_vc")" >> "$W/def.rows"; VD_NEW=1
  fi
}

step_defaults(){
  say "[8] defaults"
  DR=$NEW/version/install-defaults.receipt
  if [ -f "$DR" ]; then
    # not a first install: only the vehicle-data default may still be missing (an older MIBR install had no writer for it)
    cp "$DR" "$W/def.rows" || die 30 "cannot read the defaults receipt"
    VD_NEW=0
    [ "$LEGACY_PRESENT" = 1 ] || vdata_defaults
    if [ "$VD_NEW" = 1 ]; then
      put "$W/def.rows" "$DR" "$(sha_of "$W/def.rows")" 644 || die 30 "cannot update defaults receipt"
    fi
    ok "not a first install (defaults receipt present): defaults untouched"; return 0
  fi
  mkdir -p "$NEW/version" || die 30 "cannot create version dir"
  : > "$W/def.rows"
  if [ "$LEGACY_PRESENT" = 1 ]; then
    echo "skipped=legacy-install-present" >> "$W/def.rows"
    ok "upgrade from a legacy install: no defaults written"
  else
    for _d in parity-drive:mibr-parity-drive.enabled cpvc:mibr-cpvc.enabled; do
      _f=$NEW/config/features/${_d#*:}
      if [ -e "$_f" ]; then echo "present ${_d#*:}" >> "$W/def.rows"; continue; fi
      echo 1 > "$W/def.val"
      put "$W/def.val" "$_f" "$(sha_of "$W/def.val")" 644 || die 30 "cannot create default ${_d#*:}"
      echo "created $LNEW/config/features/${_d#*:} $(sha_of "$_f")" >> "$W/def.rows"
    done
    vdata_defaults
    echo "not-written=autodirect-value (target path undecided); single-writer-gate only via --authorize-single-writer" >> "$W/def.rows"
  fi
  put "$W/def.rows" "$DR" "$(sha_of "$W/def.rows")" 644 || die 30 "cannot write defaults receipt"
}

step_receipts(){ # $1 = state
  say "[9] receipts ($1)"
  mkdir -p "$NEW/version" "$OWN" || die 30 "cannot create version dirs"
  if [ "$1" = pending ]; then
    # installed.manifest: sha mode target state backup-rel pre-sha
    { echo "# sha256 mode target state backup presha   (install $ID)"
      while read -r _act _h _m _t _s _cls; do
        _st=same; _bk=-; _pre=-
        if is_config "$_t"; then
          case $_act in
            create) _st=created ;;
            keep) _st=kept ;;
            skip) _st=created; mf_find "$PREVMF" "$_t" && _st=$MF_STATE ;;
          esac
        elif under_new "$_t"; then
          case $_act in create|replace) _st=new ;; skip) _st=new; mf_find "$PREVMF" "$_t" && _st=$MF_STATE ;; esac
        else
          # origin of the FIRST install wins: carry the previous row; only derive from this install's
          # backup row when there is none (the current backup/<ID> stays for --rollback)
          if mf_find "$PREVMF" "$_t"; then _st=$MF_STATE; _bk=$MF_BK; _pre=$MF_PRE
            # rows written before this rule may record an own earlier build as the origin: fold them to new
            if [ "$_st" = replaced ] && known_state "$KNOWN" "$_t" "$_pre" >/dev/null; then _st=new; _bk=-; _pre=-; fi
          elif bk_row "$_t" && [ "$BK_KIND" = payload ]; then
            if [ "$BK_PRE" = absent ]; then _st=new
            elif known_state "$KNOWN" "$_t" "$BK_PRE" >/dev/null; then _st=new   # MIBR-own earlier build
            else _st=replaced; _bk=backup/$ID/oem/$BK_REL; _pre=$BK_PRE
            fi
          fi
        fi
        echo "$_h $_m $_t $_st $_bk $_pre"
      done < "$W/payload.plan"
      # carried rows of the previous install outside mibr/ that this package no longer lists
      if [ -f "$PREVMF" ]; then
        while read -r _s _m _t _st _bk _pre; do
          case $_s in ''|'#'*) continue ;; esac
          under_new "$_t" && continue
          grep -qF " $_t " "$W/payload.plan" || echo "$_s $_m $_t $_st $_bk $_pre"
        done < "$PREVMF"
      fi
    } > "$W/installed.manifest"
    put "$W/installed.manifest" "$PREVMF" "$(sha_of "$W/installed.manifest")" 644 || die 30 "cannot write installed.manifest"
    # components.manifest (MIBR_COMPONENTS/1: id|version|sha256|size|path)
    { echo "MIBR_COMPONENTS/1"
      while read -r _s _m _t _st _bk _pre; do
        case $_s in ''|'#'*) continue ;; esac
        case $_t in "$LNEW"/bin/*) ;; *) continue ;; esac
        _real=$(rebase "$_t")
        echo "${_t##*/}|$PKGVER|$(sha_of "$_real")|$(size_of "$_real")|$_t"
      done < "$PREVMF"
      echo "end=1"
    } > "$W/components.manifest"
    put "$W/components.manifest" "$NEW/version/components.manifest" "$(sha_of "$W/components.manifest")" 644 || die 30 "cannot write components.manifest"
  fi
  if [ "$1" = complete ]; then
    # the identity is only claimed verified once every install step has succeeded
    _brand=GENERIC
    case $PROFILE in skoda-*) _brand=SKODA ;; seat-*) _brand=SEAT ;; esac
    { echo "identity_schema=1"
      echo "product=MIBR-CarPlay"
      echo "product_version=$PKGVER"
      echo "target_profile_id=$PROFILE"
      echo "target_brand=$_brand"
      echo "source_commit=$PKGSRC"
      # Every payload file was hash-verified on write (put); the menu shows this as
      # "installation receipt present (runtime unverified)".
      echo "identity_stage=INSTALLED_VERIFIED"
      echo "package_sha256=$PKGSHA"
      echo "install_id=$ID"
    } > "$W/ivp"
    put "$W/ivp" "$NEW/version/installed-version.properties" "$(sha_of "$W/ivp")" 644 || die 30 "cannot write installed-version.properties"
  fi
  { echo "install_id=$ID"
    echo "state=$1"
    echo "profile=$PROFILE"
    echo "package_sha256=$PKGSHA"
    echo "package_version=$PKGVER"
    echo "jxe_sha256=$(sha_of "$JXE")"
    echo "train=$TRAIN"
    echo "legacy_present=$LEGACY_PRESENT"
    echo "payload_rows=$(grep -c . "$W/payload.plan")"
    echo "variants=$(grep -c . "$W/var.plan")"
    echo "lsd_block=MIBR-RUNTIME"
  } > "$W/ir"
  put "$W/ir" "$NEW/version/install-$ID.receipt" "$(sha_of "$W/ir")" 644 || die 30 "cannot write install receipt"
}

step_lsd(){
  say "[7b] lsd.sh hook"
  case $LSD_ACTION in
    skip) ok "lsd.sh already carries the current block" ;;
    apply)
      bk_row "$LLSD" || die 30 "no backup row for lsd.sh"
      _flip=$LSD_FLIP
      [ -f "$OWN/lsd-block.owned" ] && [ "$(getkey "$OWN/lsd-block.owned" dsitracer_flipped)" = 1 ] && _flip=1
      lsd_body_sha "$W/lsd.new" >/dev/null
      { echo "kind=lsd-block"
        echo "target=$LLSD"
        echo "install_id=$ID"
        echo "marker=MIBR-RUNTIME"
        echo "pre_sha256=$BK_PRE"
        echo "post_sha256=$LSD_POST"
        echo "mode=$LSD_MODE"
        echo "dsitracer_flipped=$_flip"
        echo "backup=backup/$ID/oem/$BK_REL"
      } | put_text "$OWN/lsd-block.owned" 644 || die 30 "cannot write lsd ownership receipt"
      inject before_lsd_write
      mnt_rw "$LSD" || die 12 "cannot remount for lsd.sh"
      put "$W/lsd.new" "$LSD" "$LSD_POST" "$LSD_MODE" || die 30 "cannot write lsd.sh"
      lsd_scan "$LSD"
      [ "$LSD_J9" = 1 ] && [ "$LSD_NB" = 1 ] && [ "$LSD_OB" = 0 ] || die 30 "lsd.sh failed the post-write structure check"
      say "  lsd.sh hook installed" ;;
  esac
}

apply_main(){
  plan_apply
  if [ "$BLOCKS" -gt 0 ]; then die 10 "$BLOCKS BLOCK(s); nothing was written"; fi
  bk_sd_open
  say "[5-10] writing"
  mnt_rw "$NEW" || die 12 "cannot remount $APP read-write"
  bk_adopt
  [ -z "$(cat "$W/var.plan")" ] || mnt_rw "$SYSTEM/x" || die 12 "cannot remount $SYSTEM read-write"
  step_migrate; inject after_migrate
  step_backup; inject after_backup
  step_payload; inject after_payload
  step_variants; inject after_variants
  step_defaults; inject after_defaults
  step_single_writer; inject after_single_writer
  step_receipts pending; inject after_receipts
  step_lsd; inject after_lsd
  step_receipts complete
  bk_flash_cleanup
  if [ -n "${MIG_DONE:-}" ]; then _vo="MIBR_MIGRATE_VERIFY=OK (migrated earlier, id $MIG_DONE)"
  else _vo=$("$SH_BIN" "$PKG/installer/lib/migrate-root.ksh" verify --app "$APP" --id "$ID" 2>&1); fi
  case $_vo in
    *"install-in-progress"*) die 20 "migration kill switch still install-in-progress: $_vo" ;;
    *MIBR_MIGRATE_VERIFY=OK*) ok "migration verify" ;;
    *) warn "migration verify: $(echo "$_vo" | tail -2)" ;;
  esac
  inject final
  sync
  say "backup_root=$BKBASE"
  say "KEEP the SD folder $SDROOT/$SDTOP (unit key ${BKKEY:-?}): uninstall/rollback need these backups. Without them --uninstall is refused."
  say "MIBR_INSTALL=OK id=$ID profile=$PROFILE warnings=$WARNS"
  say "REBOOT_REQUIRED=YES"
}

check_main(){
  select_profile
  plan_apply
  if [ "$BLOCKS" -gt 0 ]; then
    say "MIBR_INSTALL=CHECK_BLOCKED blocks=$BLOCKS profile=$PROFILE"
    exit 10
  fi
  if [ "$BKMODE" = sd ]; then
    if [ -d "$BKBASE" ]; then ok "backup root $BKBASE"; else warn "backup SD tree $BKBASE not present (uninstall/rollback would fail BACKUP_SD_MISSING)"; fi
  elif [ -d "$SDROOT" ]; then
    say "  backup root will be $SDROOT/$SDTOP/<unit-key>/backup (flash backups, if any, are migrated)"
  else
    warn "$SDROOT not available: --apply would fail BACKUP_SD_MISSING (backups never go to flash)"
  fi
  say "MIBR_INSTALL=CHECK_OK profile=$PROFILE id=$ID warnings=$WARNS"
}

# ---------------------------------------------------------------- uninstall
prune(){
  (
    [ -d "$1" ] || exit 0
    for _x in "$1"/* "$1"/.[!.]*; do
      if [ -d "$_x" ] && [ ! -L "$_x" ]; then prune "$_x"; fi
    done
    for _x in "$1"/* "$1"/.[!.]*; do
      if [ -e "$_x" ] || [ -L "$_x" ]; then exit 0; fi
    done
    rm -r "$1" 2>/dev/null
  )
}

un_plan(){
  say "[uninstall plan]"
  : > "$W/un.var"; UN_LSD=none
  # lsd.sh
  if [ -f "$LSD" ]; then
    lsd_scan "$LSD"
    if [ $((LSD_NB + LSD_OB)) -gt 1 ] || [ "$LSD_NB" != "$LSD_NE" ] || [ "$LSD_OB" != "$LSD_OE" ]; then
      block "broken or multiple MIBR block markers in lsd.sh"
    elif [ $((LSD_NB + LSD_OB)) = 0 ]; then
      UN_LSD=drop
    elif [ $((LSD_NB + LSD_OB)) = 1 ]; then
      _ours=
      if [ -f "$OWN/lsd-block.owned" ]; then _ours=receipt
      else
        _bs=$(lsd_body_sha "$LSD")
        if grep -v '^#' "$PKG/installer/config/known-lsd-blocks.list" 2>/dev/null | grep -q "^$_bs "; then _ours=known-content; fi
      fi
      if [ -n "$_ours" ]; then
        _flip=keep
        if [ -f "$OWN/lsd-block.owned" ] && [ "$(getkey "$OWN/lsd-block.owned" dsitracer_flipped)" = 1 ] && [ "$LSD_DSI_NO" = 0 ]; then _flip=no; fi
        lsd_filter "$LSD" "$W/lsd.un" remove "$_flip" || block "cannot build lsd.sh without the MIBR block"
        lsd_scan "$W/lsd.un"
        if [ "$LSD_J9" != 1 ] || [ $((LSD_NB + LSD_OB)) != 0 ]; then block "lsd.sh without the block fails the structure check"; fi
        UN_LSD=remove
        say "  lsd.sh: MIBR block ours by $_ours, will be removed"
      else
        warn "lsd.sh carries a MIBR block without ownership receipt or known content: left untouched"
      fi
    fi
  fi
  # OEM variants
  for _rf in "$OWN"/*.owned; do
    [ -f "$_rf" ] || continue
    [ "$(getkey "$_rf" kind)" = variant ] || continue
    _t=$(getkey "$_rf" target); _ss=$(getkey "$_rf" stock_sha256); _ps=$(getkey "$_rf" patched_sha256)
    _bk=$(bkfile "$(getkey "$_rf" stock_backup)"); _m=$(getkey "$_rf" mode)
    _real=$(rebase "$_t") || { block "bad target in $_rf"; continue; }
    _cur=$(sha_of "$_real"); _au=0
    if grep -qF "$AUDIO_HOOK" "$_real" 2>/dev/null && _aw=$(find_cmd awk); then
      # Audio-UpMix hook entry (user-owned): judged without it and put back after the restore
      audio_hook_awk
      if "$_aw" -v hook="$AUDIO_HOOK" -v mode=remove -f "$W/audio-hook.awk" "$_real" > "$W/un.strip" 2>/dev/null; then _au=1; _cur=$(sha_of "$W/un.strip"); fi
    fi
    if [ "$_cur" = "$_ps" ]; then
      if [ "$(sha_of "$_bk")" != "$_ss" ]; then block "stock backup of $_t is missing or damaged"; continue; fi
      echo "restore $_t $_bk $_m $_rf $_au" >> "$W/un.var"
      say "  variant $_t: will be restored to stock"
    elif [ "$_cur" = "$_ss" ]; then
      echo "drop $_t - - $_rf 0" >> "$W/un.var"
      say "  variant $_t: already stock, receipt will be dropped"
    else
      block "$_t was changed after install (sha256 $_cur): not restoring over foreign bytes"
    fi
  done
  # payload
  : > "$W/un.pay"
  if [ -f "$PREVMF" ]; then
    while read -r _s _m _t _st _bk _pre; do
      case $_s in ''|'#'*) continue ;; esac
      _real=$(rebase "$_t") || { block "bad target in installed.manifest: $_t"; continue; }
      if protected_target "$_t"; then warn "kept protected user-owned path $_t"; continue; fi
      _cur=$(sha_of "$_real")
      if under_new "$_t"; then
        case $_st in
          kept) continue ;;
          created) if [ "$_cur" = "$_s" ]; then echo "delete $_t - -" >> "$W/un.pay"; elif [ "$_cur" != missing ]; then warn "kept user-modified config $_t"; fi ;;
          *) if [ "$_cur" = "$_s" ]; then echo "delete $_t - -" >> "$W/un.pay"; elif [ "$_cur" != missing ]; then warn "kept modified payload file $_t"; fi ;;
        esac
      else
        case $_st in
          new) if [ "$_cur" = "$_s" ]; then echo "delete $_t - -" >> "$W/un.pay"; elif [ "$_cur" != missing ]; then warn "kept modified file $_t"; fi ;;
          replaced)
            if [ "$_cur" = "$_s" ]; then
              _bkf=$(bkfile "$_bk")
              if [ "$(sha_of "$_bkf")" != "$_pre" ]; then block "backup of replaced $_t is missing or damaged ($BKMODE backup $_bkf)"; else echo "restore $_t $_bkf $_m" >> "$W/un.pay"; fi
            elif [ "$_cur" != "$_pre" ]; then warn "kept modified file $_t"; fi ;;
        esac
      fi
    done < "$PREVMF"
  fi
  say "  payload: $(grep -c '^delete' "$W/un.pay") delete, $(grep -c '^restore' "$W/un.pay") restore"
}

un_apply(){
  mnt_rw "$NEW" || die 12 "cannot remount $APP read-write"
  [ ! -s "$W/un.var" ] || mnt_rw "$SYSTEM/x" || die 12 "cannot remount $SYSTEM read-write"
  # 0. optional wireless module: stop its runtime and reset its flags/markers while its control script still exists
  if [ -f "$NEW/addons/wireless/bin/mibr-wireless.ksh" ]; then
    say "  wireless module: stopping runtime, clearing flags"
    # 'remove' also takes the LTE opening out (older control scripts know only 'off')
    "$SH_BIN" "$NEW/addons/wireless/bin/mibr-wireless.ksh" remove >> "${LOG:-/dev/null}" 2>&1 \
      || "$SH_BIN" "$NEW/addons/wireless/bin/mibr-wireless.ksh" off >> "${LOG:-/dev/null}" 2>&1 \
      || warn "wireless module: 'remove'/'off' reported a failure (flags may remain under /mnt/persist)"
  fi
  # 1. hook first: the unit stops loading MIBR before anything it needs disappears
  if [ "$UN_LSD" = remove ]; then
    lsd_scan "$W/lsd.un"
    _mode=$(mode_of "$LSD") || die 30 "unrecognised lsd.sh mode"
    mnt_rw "$LSD" || die 12 "cannot remount for lsd.sh"
    put "$W/lsd.un" "$LSD" "$(sha_of "$W/lsd.un")" "$_mode" || die 30 "cannot write lsd.sh"
    say "  lsd.sh block removed"
  fi
  inject un_after_lsd
  if [ "$UN_LSD" != none ]; then rm -f "$OWN/lsd-block.owned"; fi
  # 2. OEM variants back to stock
  while read -r _a _t _bk _m _rf _au; do
    case $_a in
      restore) mnt_rw "$(rebase "$_t")" || die 12 "remount"
               _rsrc=$_bk
               if [ "$_au" = 1 ]; then
                 audio_hook_awk
                 "$(find_cmd awk)" -v hook="$AUDIO_HOOK" -v mode=add -v order=last -f "$W/audio-hook.awk" "$_bk" > "$W/un.hook" 2>/dev/null                    && _rsrc=$W/un.hook || warn "could not keep the Audio-UpMix hook entry in $_t"
               fi
               put "$_rsrc" "$(rebase "$_t")" "$(sha_of "$_rsrc")" "$_m" || die 30 "cannot restore $_t"
               say "  restored $_t" ;;
    esac
    rm -f "$_rf"
  done < "$W/un.var"
  inject un_after_variants
  # 3. payload
  while read -r _a _t _bk _m; do
    case $_a in
      delete) rm -f "$(rebase "$_t")" || die 30 "cannot remove $_t" ;;
      restore) put "$_bk" "$(rebase "$_t")" "$(sha_of "$_bk")" "$_m" || die 30 "cannot restore $_t" ;;
    esac
  done < "$W/un.pay"
  # 4. receipts and empty directories
  for _cr in "$NEW/version/install-defaults.receipt" "$NEW/version/install-created.receipt"; do
    [ -f "$_cr" ] || continue
    while read -r _w _p _s; do
      [ "$_w" = created ] || continue
      _real=$(rebase "$_p") || continue
      if [ "$(sha_of "$_real")" = "$_s" ]; then rm -f "$_real"; fi
    done < "$_cr"
  done
  for _f in "$NEW"/version/install-*.receipt; do
    [ -f "$_f" ] || continue
    case $_f in */install-defaults.receipt|*/install-created.receipt) continue ;; esac
    _iid=$(getkey "$_f" install_id)
    if [ -n "$_iid" ] && [ -d "$BKBASE/$_iid" ]; then
      if [ "$BKMODE" = flash ] || mnt_sd_rw; then cp "$_f" "$BKBASE/$_iid/install.receipt.uninstalled" 2>/dev/null; fi
    fi
    rm -f "$_f"
  done
  rm -f "$NEW/config/features/wireless.conf" "$NEW/config/features/mibr-wireless.enabled"
  rm -f "$NEW/config/features/vehicle-data.conf"
  rm -f "$NEW/version/install-defaults.receipt" "$NEW/version/install-created.receipt" "$NEW/version/components.manifest" "$NEW/version/installed-version.properties"
  rm -f "$OWN"/*.owned
  rm -f "$PREVMF"
  prune "$OWN"
  prune "$NEW/bin"; prune "$NEW/scripts"; prune "$NEW/config"; prune "$NEW/addons"
  if [ "$PURGE" = 1 ]; then
    rm -rf "$NEW" || die 30 "cannot purge $NEW"
    say "  purged $LNEW (backup and logs removed)"
  fi
  sync
  say "MIBR_INSTALL=UNINSTALL_OK warnings=$WARNS purge=$PURGE"
  say "REBOOT_REQUIRED=YES"
}

uninstall_main(){
  if [ ! -d "$NEW" ]; then say "MIBR_INSTALL=NOTHING_INSTALLED ($LNEW absent)"; return 0; fi
  bk_need_sd
  un_plan
  if [ "$BLOCKS" -gt 0 ]; then die 10 "$BLOCKS BLOCK(s); nothing was written"; fi
  un_apply
}

# ---------------------------------------------------------------- rollback
rollback_main(){
  bk_need_sd
  BK=$BKBASE/$RB_ID/oem
  BKM=$BK/MANIFEST
  say "[rollback plan] id $RB_ID"
  [ -f "$BKM" ] || die 10 "no OEM backup manifest for install id $RB_ID ($BKM)"
  : > "$W/rb.plan"
  while read -r _k _t _pre _post _m _bkr; do
    case $_k in ''|'#'*) continue ;; esac
    _real=$(rebase "$_t") || { block "bad target $_t"; continue; }
    _cur=$(sha_of "$_real")
    [ "$_cur" = error ] && { block "cannot hash $_t"; continue; }
    if [ "$_cur" = "$_pre" ] || { [ "$_pre" = absent ] && [ "$_cur" = missing ]; }; then
      say "  $_k $_t: already in the pre-install state"; continue
    fi
    if [ "$_cur" = "$_post" ]; then
      if [ "$_pre" != absent ] && [ "$(sha_of "$BK/$_bkr")" != "$_pre" ]; then block "backup of $_t is missing or damaged"; continue; fi
      echo "$_k $_t $_pre $_m $_bkr" >> "$W/rb.plan"
      say "  $_k $_t: will be restored"
    else
      block "$_t changed after install $RB_ID (sha256 $_cur): not restoring over foreign bytes"
    fi
  done < "$BKM"
  if [ "$BLOCKS" -gt 0 ]; then die 10 "$BLOCKS BLOCK(s); nothing was written"; fi
  mnt_rw "$NEW" || die 12 "cannot remount $APP read-write"
  [ ! -s "$W/rb.plan" ] || mnt_rw "$SYSTEM/x" || die 12 "cannot remount $SYSTEM read-write"
  for _pass in other lsd; do
    while read -r _k _t _pre _m _bkr; do
      if [ "$_pass" = lsd ] && [ "$_k" != lsd ]; then continue; fi
      if [ "$_pass" = other ] && [ "$_k" = lsd ]; then continue; fi
      _real=$(rebase "$_t")
      if [ "$_pre" = absent ]; then rm -f "$_real" || die 30 "cannot remove $_t"
      else put "$BK/$_bkr" "$_real" "$_pre" "$_m" || die 30 "cannot restore $_t"; fi
      say "  restored $_t"
      [ "$_pass" = other ] && inject rb_mid
    done < "$W/rb.plan"
  done
  # installed.manifest: the rows of every restored file go back to what they were before install <id>
  # (dropped when the file did not exist), so a following --apply does not see the restored bytes as foreign
  if [ -f "$PREVMF" ]; then
    _mfp=$BKBASE/$RB_ID/installed.manifest.pre
    : > "$W/rb.targets"
    while read -r _k _t _x; do
      case $_k in payload) echo "$_t" >> "$W/rb.targets" ;; esac
    done < "$BKM"
    { echo "# sha256 mode target state backup presha   (after rollback of $RB_ID)"
      while read -r _s _m _t _st _bk _pre; do
        case $_s in ''|'#'*) continue ;; esac
        if grep -qxF "$_t" "$W/rb.targets"; then
          if [ -f "$_mfp" ] && mf_find "$_mfp" "$_t"; then echo "$MF_SHA $MF_MODE $_t $MF_STATE $MF_BK $MF_PRE"
          elif [ ! -f "$_mfp" ] && [ ! -f "$BKBASE/$RB_ID/installed.manifest.none" ]; then echo "$_s $_m $_t $_st $_bk $_pre"
          fi
        else echo "$_s $_m $_t $_st $_bk $_pre"
        fi
      done < "$PREVMF"
    } > "$W/rb.mf"
    put "$W/rb.mf" "$PREVMF" "$(sha_of "$W/rb.mf")" 644 || die 30 "cannot update installed.manifest"
  fi
  for _rf in "$OWN"/*.owned; do
    [ -f "$_rf" ] || continue
    if [ "$(getkey "$_rf" install_id)" = "$RB_ID" ]; then rm -f "$_rf"; fi
  done
  # receipts of the earlier install that this install overwrote or whose file it removed come back
  for _rf in "$BKBASE/$RB_ID/owned.pre"/*.owned; do
    [ -f "$_rf" ] || continue
    [ -f "$OWN/${_rf##*/}" ] || put "$_rf" "$OWN/${_rf##*/}" "$(sha_of "$_rf")" 644 || die 30 "cannot restore ownership receipt ${_rf##*/}"
  done
  if [ -f "$NEW/version/install-$RB_ID.receipt" ]; then
    { while IFS= read -r _rl || [ -n "$_rl" ]; do
        case $_rl in state=*) _rl=state=rolled-back ;; esac
        out "$_rl"
      done < "$NEW/version/install-$RB_ID.receipt"; } > "$W/rb.receipt" \
      && put "$W/rb.receipt" "$NEW/version/install-$RB_ID.receipt" "$(sha_of "$W/rb.receipt")" 644 || die 30 "cannot update install receipt"
  fi
  sync
  say "MIBR_INSTALL=ROLLBACK_OK id=$RB_ID"
  say "REBOOT_REQUIRED=YES"
}

# ---------------------------------------------------------------- dispatch
case $MODE in
  check) check_main ;;
  apply) select_profile; apply_main ;;
  uninstall) uninstall_main ;;
  rollback) rollback_main ;;
esac
exit 0
