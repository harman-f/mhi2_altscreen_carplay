#!/bin/ksh
# connect-module.ksh - Installer/Hook fuer den Modulteil v2f.1 des Connect-Moduls (MU1440 P4526, PRIVATE).
#   connect-module.ksh check | install | status | rollback | postboot | certs
# Ruft v2f1-gate.ksh aus dem Paketverzeichnis auf der SD (Bundles mibr2 + Gate-JAR v2d4); dessen Logik/Backups/SHA-Pruefungen bleiben massgeblich.
# check    : rein lesend (Log nur SD). Prueft Paketdateien (SHA gegen eingebaute Soll-Werte), ruft v2f1-gate check.
# certs    : stellt (bei telemetry_connect_server=on) die connectsrv-Zertifikate im State-Dir sicher (connect-apply.ksh certs); sonst nichts. check meldet FAIL, wenn Server an, Dateien fehlen und kein Erzeugungsweg da ist.
# install  : nur aus dem v2f-Zustand (oder idempotent aus v2f1): v2f1-gate upgrade, danach Marker $MARKER (Flash, kurz rw) + SD-Marker.
#            Aendert keinen vorhandenen Schalter; Install-Standard earth.enabled=an nur, wenn kein Wert existiert (seed_defaults).
# rollback : Reihenfolge strikt: (1) connect-apply off (hosts, Flag, Wizard-Datei), (2) v2f1-gate rollback (zurueck auf v2f), (3) Marker weg.
#            NICHT v2f-gate.ksh rollback vor diesem rollback ausfuehren. mibmqtt-Rueckweg (prev25 6e16d060) macht der Telemetrie-Thread.
# Kein Neustart durch dieses Skript. Logs/Backups nur SD. Kein grep -A, tr, wc, printf; awk = /mnt/app/armle/usr/bin/awk.
# Test-Overrides (nur Mock): CM_V3FILES/CM_SVFILES (Dateilisten der Teilpakete), CM_V3SRC/CM_V3DST/CM_SVSRC/CM_SVDST, CM_ROOT, CM_SD, CM_AWK, CM_SHA, CM_PKG (v2f1-Paketordner), CM_APPLY (Pfad connect-apply.ksh)
PATH=/bin:/usr/bin:/sbin:/usr/sbin:/proc/boot:/mnt/app/armle/bin:/mnt/app/armle/sbin:/mnt/app/armle/usr/bin:/mnt/app/armle/usr/sbin:$PATH
export PATH
R="${CM_ROOT:-}"
# the unit has no date binary (car test beta10): a time stamp only where one exists
stamp(){ if [ "$1" = day ]; then _f='+%Y-%m-%d'; else _f='+%Y-%m-%d %H:%M:%S'; fi; if whence date >/dev/null 2>&1; then date "$_f"; else print -r -- "ohne-Uhr"; fi; }
SD="${CM_SD:-/fs/sda0}"
AWK="${CM_AWK:-/mnt/app/armle/usr/bin/awk}"
SHABIN="${CM_SHA:-$SD/esd/isotx2-gate/sha256sum}"
# v2f.1 parts: the package copies the three JARs and v2f1-gate.ksh into the flash staging dir (permanent, installer payload); the SD folder is the
# fallback (hand-copied package). State, backups and logs of the gate are on the SD in both cases.
PKG="${CM_PKG:-}"
if [ -z "$PKG" ]; then
  PKG="$SD/mibr-v2f1"
  for d in "$R/mnt/app/root/mibr/modules/connect/v2f1" "$SD/mibr-v2f1"; do [ -f "$d/v2f1-gate.ksh" ] && { PKG="$d"; break; }; done
fi
GATE="$PKG/v2f1-gate.ksh"
HERE="${0%/*}"
APPLY="${CM_APPLY:-$HERE/connect-apply.ksh}"
WORK="$SD/mibr-connect"
MK="$WORK/state"
LOG="$WORK/connect-module.log"
MARKER="$R/mnt/app/root/mibr/modules/connect.installed"
# Flash paths of the install default (constants; verify on the unit): CAS file of the switch google_earth_enabled and its state mirror
EARTH_CAS="${CM_EARTH_CAS:-$R/mnt/app/root/mibr/config/features/google-earth.conf}"
EARTH_STATE="${CM_EARTH_STATE:-$R/mnt/app/root/mibr/state/google_earth_enabled}"
MODVER="connect-module/2 (v2f.1 + gate v2d4 + v2f.3 fuel prices + Street View)"
# beta10.2: two more staged parts, installed from the exact v2f.1 state in this order (one reboot afterwards, then postboot):
#   v2f.3 (mibr3 poi bundle, Ruecksprung auf v2f.1 per rollback) -> Street View (binary patch, proxy 127.0.0.1:8181, own switch default on).
# Their scripts keep their state/backups/logs under /fs/sda0 and address their own SD folder, so the verified files are copied there first.
# The Street View key file (/fs/sda0/mibr/google_maps_api_key) is NOT part of the package; the Street View installer only checks that it exists.
V3SRC="${CM_V3SRC:-$R/mnt/app/root/mibr/modules/connect/v2f3}"; V3DST="${CM_V3DST:-$SD/mibr-v2f3}"
SVSRC="${CM_SVSRC:-$R/mnt/app/root/mibr/modules/connect/streetview}"; SVDST="${CM_SVDST:-$SD/mibr-streetview}"
V3GATE="$V3DST/v2f3-gate.ksh"; SVINST="$SVDST/mibr-streetview.ksh"
V3FILES="${CM_V3FILES:-service.dsi.poi_1.0.1.mibr3.jar:d4d32ea682250f84ead55e0812a53530dc5c07ec0a543ef576666561f66a369a v2f3-gate.ksh:1e733d9571001056f89c0c01063a206ee1364a37477d38a0baea0edfe020b9c4 INSTALL.md:e5c8736ae6c2e3e99d008ee676916333c8eb72b3442142e71239cacf1a1ca2a5}"
SVFILES="${CM_SVFILES:-streetview.patched:ba66f583185e3b3fee0a0823efdd7eca8e14ea8f461f1ef01628f820bb960a8d sv-binpatch.ksh:2cadc0b7877db669a5943438a132c9bcc1e10fd016923ccb7e9b1fed963b9ace mibr-streetview.ksh:c0e9a0733b050dbc5e2de22bf7551abe09c5ca7c4d1ccfd97db2718b08e01397 INSTALL.md:d0c1a709c5ee03e2998dfc486eba98043a8f44a675a3f14913d2f569730fd923 STREETVIEW_TEST.md:81226066f0c2ba9d0ba92a2e4713d081b620971c6db1628a7cf6f118a784659e}"
# Soll-Werte der drei Paketdateien (packages/mibr-v2f1 @ ifxasg b5e1e1c49; Quelle: payload/MANIFEST.md)
POI=service.dsi.poi_1.0.1.mibr2.jar;        POISIZE=244080; POISHA=c5d659ecd18c3848c39f25634c2bc4930d525dffab0304f472ba057e2ba0ce78
TR=service.onlinetraffic_1.0.1.mibr2.jar;   TRSIZE=96792;   TRSHA=9099cd279848e497ee5bc08ebf0a4008f92a8cc72c57e0e2b5e1c1e29ba4de5d
GJ=MIBR-GoogleEarthGate.jar;                GJSIZE=81927;   GJSHA=814ad82b4798eec38d7fde56062b5a94d384247fc42e7e757e2fc25930f87339
RESTART="sync; sync; on -f rcc /usr/apps/mib2_ioc_flash reboot"

mkdir -p "$WORK" "$MK" 2>/dev/null
say() { print -r -- "$*"; print -r -- "$*" >> "$LOG" 2>/dev/null; }
RW_OPEN=""
rorestore() { for m in $RW_OPEN; do sync; mount -ur "$m" 2>/dev/null; done; RW_OPEN=""; }
die() { say "FEHLER: $*"; rorestore; exit 1; }
trap 'rorestore' EXIT
fsize() { ls -lL "$1" 2>/dev/null | $AWK '{print $5}'; }
shaof() { if [ -x "$SHABIN" ]; then "$SHABIN" "$1" | $AWK '{print $1}'; else print -r -- NOSHA; fi; }

pkg_check() {
  [ -f "$GATE" ] || die "v2f1-gate.ksh fehlt in $PKG"
  for t in "$POI $POISIZE $POISHA" "$TR $TRSIZE $TRSHA" "$GJ $GJSIZE $GJSHA"; do
    set -- $t
    f="$1"; [ "$f" = "$GJ" ] && f="$SRCJAR_NAME"
    [ -f "$PKG/$f" ] || die "Paketdatei fehlt: $PKG/$f"
    [ "$(fsize "$PKG/$f")" = "$2" ] || die "Groesse falsch: $f ($(fsize "$PKG/$f") statt $2)"
    [ "$(shaof "$PKG/$f")" = "$3" ] || die "SHA256 falsch: $f"
    say "  Paket ok: $1 $2 B"
  done
}
# the staged JAR in the flash is named MIBR-GoogleEarthGate.v2d4.jar (installer path protection), the SD package keeps the original name
SRCJAR_NAME=MIBR-GoogleEarthGate.jar; [ -f "$PKG/MIBR-GoogleEarthGate.v2d4.jar" ] && SRCJAR_NAME=MIBR-GoogleEarthGate.v2d4.jar
gate() { V2F1_SRC="$PKG" V2F1_SRCJAR="$SRCJAR_NAME" ksh "$GATE" "$@"; }
gate_state() { gate status 2>&1 | $AWK '/Zustand: / { print $2; exit }'; }

# stage_sd <srcdir> <dstdir> <name:sha ...>: verify every source file, copy missing or different ones to the SD folder, verify the copy
stage_sd() {
  _src=$1; _dst=$2; shift 2
  [ -d "$_src" ] || { say "  Teilpaket nicht im Paket: $_src"; return 1; }
  for t in "$@"; do
    _n=${t%%:*}; _h=${t#*:}
    [ -f "$_src/$_n" ] || { say "  Paketdatei fehlt: $_src/$_n"; return 1; }
    [ "$(shaof "$_src/$_n")" = "$_h" ] || { say "  SHA256 falsch: $_src/$_n"; return 1; }
  done
  mkdir -p "$_dst" 2>/dev/null || { say "  Ordner nicht anlegbar: $_dst"; return 1; }
  for t in "$@"; do
    _n=${t%%:*}; _h=${t#*:}
    if [ "$(shaof "$_dst/$_n")" != "$_h" ]; then
      cat "$_src/$_n" > "$_dst/$_n" || { say "  Kopieren fehlgeschlagen: $_n"; return 1; }
      [ "$(shaof "$_dst/$_n")" = "$_h" ] || { say "  SHA256 der Kopie falsch: $_dst/$_n"; return 1; }
    fi
  done
  return 0
}
v3_state() { [ -f "$V3GATE" ] && ksh "$V3GATE" status 2>&1 | $AWK '/Zustand: / { print $2; exit }'; }
sv_installed() { [ -f "$SVDST/state/pkg-installed" ]; }
SUBFAIL=""
sub_install() {
  # v2f.3 (fuel prices in the navigation POI list): only from the exact v2f.1 state, its installer is fail-closed itself
  if stage_sd "$V3SRC" "$V3DST" $V3FILES; then
    if [ "$(v3_state)" = v2f3 ]; then say "v2f.3 schon installiert (idempotent)"
    elif ksh "$V3GATE" check && ksh "$V3GATE" install; then say "v2f.3 installiert"
    else SUBFAIL="$SUBFAIL v2f3"; say "FEHLER: v2f.3 nicht installiert (Gate-Log: $V3DST/v2f3-gate.log); v2f.1 bleibt wirksam"; fi
  else SUBFAIL="$SUBFAIL v2f3-paket"; fi
  # Street View: the new mibmqtt only listens after the reboot, so the listener check of the installer is skipped here (install force);
  # postboot after the reboot reports a missing listener. Without the key file on the SD the proxy stays idle (no error, nothing printed).
  if stage_sd "$SVSRC" "$SVDST" $SVFILES; then
    if sv_installed; then say "Street View schon installiert (idempotent)"
    elif ksh "$SVINST" check && ksh "$SVINST" install force; then say "Street View installiert"
    else SUBFAIL="$SUBFAIL streetview"; say "FEHLER: Street View nicht installiert (Log: $SVDST/mibr-streetview.log); Original-streetview bleibt"; fi
  else SUBFAIL="$SUBFAIL streetview-paket"; fi
}

do_check() {
  say "== connect-module check $(stamp) (rein lesend)"
  [ -x "$AWK" ] || die "awk fehlt ($AWK)"
  [ -f "$APPLY" ] || die "connect-apply.ksh fehlt ($APPLY)"
  pkg_check
  ksh "$APPLY" certs dry || die "Connect-Zertifikate fehlen (Server an) und kein Erzeugungsweg: mibmqtt connect-certs oder Dateien unter /fs/sda0/mibr-connect/certs-in/ (server.crt, server.key, ca.crt) bereitstellen"
  if [ "$(v3_state)" = v2f3 ]; then
    say "v2f.3 schon installiert: v2f.1-Gate-Pruefung entfaellt (Zustand v2f3 ist der Folgezustand von v2f1)"
  else
    gate check || die "v2f1-gate check fehlgeschlagen"
    st=$(gate_state)
    say "v2f.1-Zustand: $st (v2f = Ausgangszustand fuer install; v2f1 = schon installiert)"
    case $st in v2f|v2f1) ;; *) die "Zustand $st nicht installierbar (fail-closed)" ;; esac
  fi
  say "Marker: $([ -f "$MARKER" ] && print vorhanden || print fehlt) ($MARKER)"
  say "check OK"
}

put_marker() {
  mount -uw "$R/mnt/app" || die "mount -uw /mnt/app"
  RW_OPEN="$R/mnt/app"
  mkdir -p "${MARKER%/*}" 2>/dev/null
  { print -r -- "MIBR_MODULE_CONNECT/1"; print -r -- "version=$MODVER"; print -r -- "date=$(stamp day)"; } > "$MARKER.new" && mv "$MARKER.new" "$MARKER" || { rm -f "$MARKER.new"; die "Marker schreiben"; }
  sync; rorestore
}
drop_marker() {
  [ -f "$MARKER" ] || return 0
  mount -uw "$R/mnt/app" || die "mount -uw /mnt/app"
  RW_OPEN="$R/mnt/app"
  rm -f "$MARKER" || die "Marker entfernen"
  sync; rorestore
}

# Install default earth.enabled=on (menu.registry.json install_defaults), only where the unit has no value yet:
# an existing value (CAS file or state mirror, on or off) is never overwritten. Same file formats as the broker writes
# (line 1 magic, revision=1, value=on; state file "on"). fuel.online stays at its stock default off (no seed).
seed_defaults() {
  if [ -e "$EARTH_CAS" ] || [ -e "$EARTH_STATE" ]; then say "  earth.enabled: vorhandener Wert bleibt unveraendert"; return 0; fi
  mount -uw "$R/mnt/app" || die "mount -uw /mnt/app"
  RW_OPEN="$R/mnt/app"
  mkdir -p "${EARTH_CAS%/*}" "${EARTH_STATE%/*}" 2>/dev/null
  { print -r -- "MIBR_GOOGLE_EARTH/1"; print -r -- "revision=1"; print -r -- "value=on"; } > "$EARTH_CAS.new" && mv "$EARTH_CAS.new" "$EARTH_CAS" || { rm -f "$EARTH_CAS.new"; die "earth Standard schreiben"; }
  print -r -- on > "$EARTH_STATE.new" && mv "$EARTH_STATE.new" "$EARTH_STATE" || { rm -f "$EARTH_STATE.new"; die "earth Zustand schreiben"; }
  sync; rorestore
  say "  earth.enabled: Standard an gesetzt (neue Installation)"
}

do_install() {
  do_check
  st=$(gate_state)
  if [ "$(v3_state)" = v2f3 ]; then
    say "v2f.3 schon installiert (idempotent), kein v2f.1-upgrade"
  elif [ "$st" = v2f ]; then
    gate upgrade || die "v2f1-gate upgrade fehlgeschlagen (Details im Gate-Log; Zustand pruefen: status)"
    [ "$(gate_state)" = v2f1 ] || die "Zustand nach upgrade nicht v2f1"
  else
    say "v2f.1 schon installiert (idempotent), kein upgrade"
    [ "$(gate_state)" = v2f1 ] || die "Zustand nicht v2f1"
  fi
  put_marker
  seed_defaults
  sub_install
  print -r -- installed > "$MK/installed"
  ksh "$APPLY" certs || say "WARNUNG: Zertifikate konnten nicht bereitgestellt werden (error=tls, hosts-Umleitung bleibt aus); siehe connect-apply.log"
  say "install fertig. Alle Connect-Schalter bleiben aus (Standard), ausser dem Install-Standard earth.enabled=an (nur wenn noch kein Wert da war). Kein Neustart durch dieses Skript. Voller Neustart noetig: $RESTART; danach postboot."
  [ -z "$SUBFAIL" ] || { say "TEILWEISE: nicht installiert:$SUBFAIL (siehe oben)"; exit 1; }
}

do_rollback() {
  say "== connect-module rollback $(stamp) (Reihenfolge: apply off -> Street View -> v2f.3 -> v2f1-gate rollback -> Marker)"
  [ -f "$APPLY" ] || die "connect-apply.ksh fehlt ($APPLY): erst hosts/Flag/Wizard von Hand zuruecknehmen"
  ksh "$APPLY" off || die "connect-apply off fehlgeschlagen - nicht weitergemacht"
  if sv_installed; then ksh "$SVINST" rollback || die "Street View rollback fehlgeschlagen - nicht weitergemacht"; else say "Street View nicht installiert"; fi
  if [ "$(v3_state)" = v2f3 ]; then ksh "$V3GATE" rollback || die "v2f.3 rollback fehlgeschlagen - nicht weitergemacht"; else say "v2f.3 nicht installiert"; fi
  st=$(gate_state)
  case $st in
    v2f1) gate rollback || die "v2f1-gate rollback fehlgeschlagen (Marker bleibt)" ;;
    v2f) say "v2f.1 nicht installiert (nichts zurueckzunehmen)" ;;
    *) die "Zustand $st: nichts geaendert (manuell pruefen)" ;;
  esac
  drop_marker
  rm -f "$MK/installed"
  say "rollback fertig (Zustand v2f). mibmqtt-Rueckweg und telemetry_connect_server=off: Telemetrie/Menue. Voller Neustart noetig: $RESTART"
}

do_status() {
  say "== connect-module status"
  say "Marker: $([ -f "$MARKER" ] && print vorhanden || print fehlt)  SD-Marker: $([ -f "$MK/installed" ] && print ja || print nein)"
  [ -f "$GATE" ] && say "v2f.1-Zustand: $(gate_state)" || say "v2f1-gate.ksh nicht gefunden ($GATE)"
  [ -f "$V3GATE" ] && say "v2f.3-Zustand: $(v3_state)"
  say "Street View: $(sv_installed && print installiert || print nicht installiert)  Key-Datei: $([ -s "$SD/mibr/google_maps_api_key" ] && print vorhanden || print fehlt)"
  [ -f "$APPLY" ] && ksh "$APPLY" status
}

do_postboot() {
  do_status
  say "== postboot"
  [ -f "$GATE" ] && gate postboot
  [ -f "$V3GATE" ] && [ "$(v3_state)" = v2f3 ] && ksh "$V3GATE" postboot
  sv_installed && { ksh "$SVINST" postboot || say "WARNUNG: Street View postboot meldet Fehler (siehe Log; Rollback: $SVINST rollback)"; }
  if [ -f "$MK/installed" ] && [ ! -f "$MARKER" ]; then say "WARNUNG: Modul installiert, aber Marker $MARKER fehlt (Flash-Update?): requires module:connect waere falsch"; fi
  if [ -f "$MK/installed" ] && [ "$(gate_state)" != v2f1 ] && [ "$(v3_state)" != v2f3 ]; then say "WARNUNG: Modul installiert, aber v2f.1-Zustand ist nicht v2f1"; fi
  [ -f "$APPLY" ] && ksh "$APPLY" apply
}

case $1 in
  check) do_check ;;
  install) do_install ;;
  status) do_status ;;
  rollback) do_rollback ;;
  postboot) do_postboot ;;
  certs) [ -f "$APPLY" ] || die "connect-apply.ksh fehlt ($APPLY)"; ksh "$APPLY" certs ;;
  *) print -r -- "Aufruf: $0 check|install|status|rollback|postboot|certs"; exit 2 ;;
esac
