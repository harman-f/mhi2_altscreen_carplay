#!/bin/ksh
# connect-module.ksh - Installer/Hook fuer den Modulteil v2f.1 des Connect-Moduls (MU1440 P4526, PRIVATE).
#   connect-module.ksh check | install | status | rollback | postboot
# Ruft v2f1-gate.ksh aus dem Paketverzeichnis auf der SD (Bundles mibr2 + Gate-JAR v2d4); dessen Logik/Backups/SHA-Pruefungen bleiben massgeblich.
# check    : rein lesend (Log nur SD). Prueft Paketdateien (SHA gegen eingebaute Soll-Werte), ruft v2f1-gate check.
# install  : nur aus dem v2f-Zustand (oder idempotent aus v2f1): v2f1-gate upgrade, danach Marker $MARKER (Flash, kurz rw) + SD-Marker.
#            Aendert keinen vorhandenen Schalter; Install-Standard earth.enabled=an nur, wenn kein Wert existiert (seed_defaults).
# rollback : Reihenfolge strikt: (1) connect-apply off (hosts, Flag, Wizard-Datei), (2) v2f1-gate rollback (zurueck auf v2f), (3) Marker weg.
#            NICHT v2f-gate.ksh rollback vor diesem rollback ausfuehren. mibmqtt-Rueckweg (prev25 6e16d060) macht der Telemetrie-Thread.
# Kein Neustart durch dieses Skript. Logs/Backups nur SD. Kein grep -A, tr, wc, printf; awk = /mnt/app/armle/usr/bin/awk.
# Test-Overrides (nur Mock): CM_ROOT, CM_SD, CM_AWK, CM_SHA, CM_PKG (v2f1-Paketordner), CM_APPLY (Pfad connect-apply.ksh)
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
MODVER="connect-module/1 (v2f.1 + gate v2d4)"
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

do_check() {
  say "== connect-module check $(stamp) (rein lesend)"
  [ -x "$AWK" ] || die "awk fehlt ($AWK)"
  [ -f "$APPLY" ] || die "connect-apply.ksh fehlt ($APPLY)"
  pkg_check
  gate check || die "v2f1-gate check fehlgeschlagen"
  st=$(gate_state)
  say "v2f.1-Zustand: $st (v2f = Ausgangszustand fuer install; v2f1 = schon installiert)"
  case $st in v2f|v2f1) ;; *) die "Zustand $st nicht installierbar (fail-closed)" ;; esac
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
  if [ "$st" = v2f ]; then
    gate upgrade || die "v2f1-gate upgrade fehlgeschlagen (Details im Gate-Log; Zustand pruefen: status)"
  else
    say "v2f.1 schon installiert (idempotent), kein upgrade"
  fi
  [ "$(gate_state)" = v2f1 ] || die "Zustand nach upgrade nicht v2f1"
  put_marker
  seed_defaults
  print -r -- installed > "$MK/installed"
  say "install fertig. Alle Connect-Schalter bleiben aus (Standard), ausser dem Install-Standard earth.enabled=an (nur wenn noch kein Wert da war). Kein Neustart durch dieses Skript. Voller Neustart noetig: $RESTART"
}

do_rollback() {
  say "== connect-module rollback $(stamp) (Reihenfolge: apply off -> v2f1-gate rollback -> Marker)"
  [ -f "$APPLY" ] || die "connect-apply.ksh fehlt ($APPLY): erst hosts/Flag/Wizard von Hand zuruecknehmen"
  ksh "$APPLY" off || die "connect-apply off fehlgeschlagen - nicht weitergemacht"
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
  [ -f "$APPLY" ] && ksh "$APPLY" status
}

do_postboot() {
  do_status
  say "== postboot"
  [ -f "$GATE" ] && gate postboot
  if [ -f "$MK/installed" ] && [ ! -f "$MARKER" ]; then say "WARNUNG: Modul installiert, aber Marker $MARKER fehlt (Flash-Update?): requires module:connect waere falsch"; fi
  if [ -f "$MK/installed" ] && [ "$(gate_state)" != v2f1 ]; then say "WARNUNG: Modul installiert, aber v2f.1-Zustand ist nicht v2f1"; fi
  [ -f "$APPLY" ] && ksh "$APPLY" apply
}

case $1 in
  check) do_check ;;
  install) do_install ;;
  status) do_status ;;
  rollback) do_rollback ;;
  postboot) do_postboot ;;
  *) print -r -- "Aufruf: $0 check|install|status|rollback|postboot"; exit 2 ;;
esac
