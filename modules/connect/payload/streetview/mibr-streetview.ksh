#!/bin/ksh
# Paket mibr-streetview MU1440 P4526 (PRIVATE, nicht veroeffentlichen). Offline gebaut und im Mock getestet, auf der Unit NICHT gelaufen.
# Aufruf auf der MMX:  ksh /fs/sda0/mibr-streetview/mibr-streetview.ksh check|install|rollback|status|postboot
# Zweck: Street View auf der MU1440 ueber den mibmqtt-Proxy (127.0.0.1:8181, mibmqtt-Branch work/192-sv-quota) statt Google-Direktzugriff.
# Bestandteile:
#   1. Binaerpatch: sv-binpatch.ksh (im Paket, SHA wird vor dem Aufruf geprueft) biegt die vier Google-URLs im nativen streetview auf
#      http://127.0.0.1:8181/... und den Symlink /mnt/app/streetview auf /mnt/app/streetview.mibr (OEM-Verzeichnis streetview.factory bleibt unberuehrt;
#      setzt der Launcher zurueck, laeuft automatisch das Original).
#   2. Schalter-Default AN: legt /mnt/app/root/mibr/config/features/google-streetview.conf (MIBR_STREETVIEW/1, value=on) NUR an, wenn sie fehlt.
#      Eine vorhandene Datei (auch value=off) wird nie ueberschrieben. Beide Leser (Java-Gate, mibmqtt) lesen diese Datei.
#   3. Java-Gate (MibrStreetViewGate) ist Teil des Boot-JARs v2d4 (/mnt/app/eso/hmi/lsd/jars/MIBR-GoogleEarthGate.jar), wird hier NICHT installiert,
#      nur geprueft (Hinweis). Dieses Skript startet die Unit nicht neu und loescht nichts vom OEM.
# Der Google-API-Key (/fs/sda0/mibr/google_maps_api_key) wird nur auf Vorhandensein geprueft, nie gelesen oder ausgegeben.
PATH=/bin:/usr/bin:/sbin:/usr/sbin:/proc/boot:/mnt/app/armle/bin:/mnt/app/armle/sbin:/mnt/app/armle/usr/bin:/mnt/app/armle/usr/sbin
LD_LIBRARY_PATH=/lib:/eso/lib:/mnt/app/usr/lib:/mnt/app/armle/lib:/mnt/app/armle/lib/dll:/mnt/app/armle/usr/lib
export PATH LD_LIBRARY_PATH
unset LD_PRELOAD

SD=/fs/sda0
PKG=$SD/mibr-streetview
STATE=$PKG/state
LOG=$PKG/mibr-streetview.log
AWK=/mnt/app/armle/usr/bin/awk
SHABIN=$SD/esd/isotx2-gate/sha256sum
SVB=$PKG/sv-binpatch.ksh
SVBSHA=2cadc0b7877db669a5943438a132c9bcc1e10fd016923ccb7e9b1fed963b9ace
PATSHA=ba66f583185e3b3fee0a0823efdd7eca8e14ea8f461f1ef01628f820bb960a8d
PORT=8181
LINK=/mnt/app/streetview
FACT=/mnt/app/streetview.factory
NEWD=/mnt/app/streetview.mibr
SWDIR=/mnt/app/root/mibr/config/features
SW=$SWDIR/google-streetview.conf
KEYF=$SD/mibr/google_maps_api_key
TSTATE=$SD/mib-telemetry/state
GCOUNT=$TSTATE/google-counter.json
CSTATUS=/tmp/mibr-connect.status
GATEJAR=/mnt/app/eso/hmi/lsd/jars/MIBR-GoogleEarthGate.jar
GATESHA=814ad82b4798eec38d7fde56062b5a94d384247fc42e7e757e2fc25930f87339
RESTART="sync; sync; on -f rcc /usr/apps/mib2_ioc_flash reboot"

LOGOK=0
log(){ print -r -- "$*"; [ "$LOGOK" = 1 ] && print -r -- "$*" >> "$LOG"; }
die(){ log "FEHLER: $*"; mount -ur /mnt/app 2>/dev/null; exit 1; }
sd_rw(){ mount -uw $SD || die "SD nicht schreibbar"; mkdir -p $STATE 2>/dev/null; : >> "$LOG" || die "Log auf SD nicht schreibbar"; LOGOK=1; }
sd_log(){ mount -uw $SD 2>/dev/null; if : >> "$LOG" 2>/dev/null; then LOGOK=1; else LOGOK=0; fi; }
shaof(){ if [ -x $SHABIN ]; then $SHABIN "$1" | $AWK '{print $1}'; else print -r -- NOSHA; fi; }
linkof(){ ls -ld "$1" 2>/dev/null | $AWK '/^l/ {print $NF}'; }
listening(){ netstat -an 2>/dev/null | grep -c "127.0.0.1.$PORT .*LISTEN"; }
swline(){ [ -f $SW ] && $AWK '{ sub(/\r$/, ""); s = s $0 " | " } END { print s }' $SW || print fehlt; }
# Wert der letzten value=-Zeile bei gueltigem Kopf, sonst "ungueltig"; "fehlt" ohne Datei
swvalue(){
  [ -f $SW ] || { print fehlt; return; }
  $AWK '{ sub(/\r$/, "") } NR == 1 { ok = ($0 == "MIBR_STREETVIEW/1") } /^value=/ { v = substr($0, 7) } END { if (ok && (v == "on" || v == "off")) print v; else print "ungueltig" }' $SW
}

svb(){ # sv-binpatch.ksh aus dem Paket, nur nach SHA-Pruefung (fail-closed)
  [ -f $SVB ] || die "sv-binpatch.ksh fehlt im Paket"
  [ "$(shaof $SVB)" = "$SVBSHA" ] || die "sv-binpatch.ksh SHA256 falsch (Paket veraendert/unvollstaendig)"
  ksh $SVB "$1"
}

check(){
  log "== check (aendert nichts ausser SD-Log)"
  [ -x $AWK ] || die "awk fehlt ($AWK)"
  [ -x $SHABIN ] || die "SHA-Werkzeug fehlt ($SHABIN), fail-closed"
  svb check || die "sv-binpatch check fehlgeschlagen (siehe oben)"
  n=$(listening)
  if [ "$n" = 0 ]; then log "WARNUNG: nichts hoert auf 127.0.0.1:$PORT (mibmqtt mit Street-View-Modul work/192-sv-quota laeuft nicht / Schalter aus / Port belegt). install verlangt das (Ausnahme: 'install force')."; else log "Port $PORT: $n LISTEN-Zeile(n) (mibmqtt-Proxy da)"; fi
  if [ -s $KEYF ]; then log "Google-Key-Datei: vorhanden (Inhalt wird nie gelesen/ausgegeben)"; else log "WARNUNG: Google-Key-Datei $KEYF fehlt/leer: Proxy bleibt auf 'nokey', Street View zeigt kein Bild"; fi
  case $(swvalue) in
    fehlt) log "Schalter $SW: fehlt -> install legt ihn mit value=on an (Owner-Default AN)";;
    on) log "Schalter $SW: on";;
    off) log "WARNUNG: Schalter $SW steht auf value=off ($(swline)) - wird NICHT veraendert, Street View bleibt aus";;
    *) log "WARNUNG: Schalter $SW ungueltig ($(swline)) = aus fuer Gate und mibmqtt - wird NICHT veraendert";;
  esac
  if [ -f $GATEJAR ]; then
    if [ "$(shaof $GATEJAR)" = "$GATESHA" ]; then log "Boot-JAR MIBR-GoogleEarthGate.jar = v2d4 (enthaelt MibrStreetViewGate)"; else log "HINWEIS: Boot-JAR hat nicht den v2d4-SHA ($(shaof $GATEJAR)); Java-Gate/Street-View-Lizenz nur mit v2b/v2c/v2d4-Familie, hier nicht geprueft"; fi
  else
    log "WARNUNG: Boot-JAR $GATEJAR fehlt (Java-Gate nicht installiert; ohne Gate kein Street-View-Eintrag im Navi)"
  fi
  log "check OK"
}

install(){
  sd_rw; check
  [ ! -f $STATE/pkg-installed ] || die "schon installiert (erst rollback)"
  if [ "$(listening)" = 0 ] && [ "$1" != force ]; then die "kein Listener auf 127.0.0.1:$PORT: erst mibmqtt work/192-sv-quota starten (oder 'install force')"; fi
  : > $STATE/pkg-installed
  svb install || { rm -f $STATE/pkg-installed; die "sv-binpatch install fehlgeschlagen (Symlink/OEM wie vorher, siehe Log)"; }
  if [ "$(swvalue)" = fehlt ]; then
    mount -uw /mnt/app || die "mount -uw /mnt/app (Binary ist installiert, Schalter nicht gesetzt)"
    [ -d $SWDIR ] || mkdir -p $SWDIR || die "mkdir $SWDIR"
    { print -r -- "MIBR_STREETVIEW/1"; print -r -- "revision=1"; print -r -- "value=on"; } > $SW.new || die "Schalter schreiben"
    mv $SW.new $SW || { rm -f $SW.new; die "mv Schalter"; }
    mount -ur /mnt/app
    shaof $SW > $STATE/sw-created
    log "Schalter angelegt: $SW ($(swline))"
  else
    log "Schalter unveraendert: $SW ($(swline))"
  fi
  sync
  log "install fertig. Kein Neustart durch dieses Skript. Voller Neustart noetig: $RESTART"
  log "Danach: ksh $PKG/mibr-streetview.ksh postboot"
}

rollback(){
  sd_rw
  log "== rollback"
  if [ -f $STATE/sw-created ]; then
    if [ -f $SW ] && [ "$(shaof $SW)" = "$(cat $STATE/sw-created)" ]; then
      mount -uw /mnt/app || die "mount -uw /mnt/app"
      rm -f $SW; rm -f $SW.new
      mount -ur /mnt/app
      log "Schalter entfernt (war von uns angelegt, unveraendert): $SW"
    else
      log "Schalter $SW bleibt (nicht mehr unser Stand oder schon weg)"
    fi
    rm -f $STATE/sw-created
  else
    log "Schalter nicht von uns angelegt: unberuehrt"
  fi
  svb rollback || die "sv-binpatch rollback fehlgeschlagen (siehe Log)"
  rm -f $STATE/pkg-installed
  sync
  log "rollback fertig. Symlink: $(ls -ld $LINK 2>/dev/null). Voller Neustart noetig: $RESTART"
}

status(){
  log "== status"
  log "Paket-Marker: $([ -f $STATE/pkg-installed ] && print ja || print nein)  Schalter: $(swvalue) ($(swline))"
  svb status
  log "Port $PORT: $(listening) LISTEN-Zeile(n)"
  log "Google-Key-Datei: $([ -s $KEYF ] && print vorhanden || print fehlt)"
}

postboot(){
  sd_log
  bad=0
  status
  log "== postboot"
  t=$(linkof $LINK)
  if [ "$t" = "$NEWD" ]; then log "OK    Symlink $LINK -> $NEWD (gepatchtes Binary aktiv)"; else log "FEHLT Symlink zeigt auf '$t' (soll $NEWD): Launcher hat zurueckgesetzt oder nicht installiert"; bad=1; fi
  if [ -f $NEWD/streetview ] && [ "$(shaof $NEWD/streetview)" = "$PATSHA" ]; then log "OK    gepatchtes Binary SHA $PATSHA"; else log "FEHLT gepatchtes Binary fehlt oder SHA weicht ab"; bad=1; fi
  if pidin -F '%a %N' 2>/dev/null | grep -i streetview > /dev/null; then log "OK    Prozess streetview laeuft"; else log "WARN  Prozess streetview laeuft nicht (startet erst mit Street-View-Nutzung im Navi?)"; fi
  if [ "$(listening)" != 0 ]; then log "OK    Proxy hoert auf 127.0.0.1:$PORT"; else log "FEHLT kein Listener auf 127.0.0.1:$PORT"; bad=1; fi
  if [ -s $KEYF ]; then log "OK    Key-Datei vorhanden (nicht gelesen)"; else log "WARN  Key-Datei fehlt: Proxy 'nokey'"; fi
  if [ -f $GATEJAR ]; then
    if [ "$(shaof $GATEJAR)" = "$GATESHA" ]; then log "OK    Boot-JAR = v2d4 (Java-Gate vorhanden)"; else log "WARN  Boot-JAR hat nicht den v2d4-SHA (Java-Gate nicht geprueft)"; fi
  else
    log "WARN  Boot-JAR $GATEJAR fehlt: kein Java-Gate, kein Street-View-Eintrag im Navi"
  fi
  [ "$(swvalue)" = on ] && log "OK    Schalter on" || log "WARN  Schalter $(swvalue): Street View aus"
  if [ -f $GCOUNT ]; then log "Zaehler $GCOUNT: $($AWK '{ s = s $0 } END { print s }' $GCOUNT)"; else log "Zaehler $GCOUNT: noch nicht vorhanden (erst nach dem ersten abgerechneten Google-Aufruf bzw. Uhr >= 2026)"; fi
  if [ -f $CSTATUS ]; then log "Diagnose google=$($AWK -F= '$1 == "google" { v = $2 } END { print (v == "" ? "(Zeile fehlt)" : v) }' $CSTATUS)"; else log "Diagnose: $CSTATUS fehlt"; fi
  [ $bad = 0 ] && log "postboot: OK" || log "postboot: FEHLER (siehe FEHLT-Zeilen; Rollback: ksh $PKG/mibr-streetview.ksh rollback)"
  return $bad
}

case $1 in
  check) sd_log; check ;;
  install) install $2 ;;
  rollback) rollback ;;
  status) sd_log; status ;;
  postboot) postboot; exit $? ;;
  *) print -r -- "Aufruf: $0 check|install [force]|rollback|status|postboot"; exit 2 ;;
esac
