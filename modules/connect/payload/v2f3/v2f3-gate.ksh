#!/bin/ksh
# Gate v2f.3 Upgrade-Installer MU1440 P4526 (PRIVATE, nicht veroeffentlichen). Offline gebaut und im Mock getestet, auf der Unit noch NICHT gelaufen.
# Aufruf auf der MMX:  ksh /fs/sda0/mibr-v2f3/v2f3-gate.ksh check|install|rollback|status|postboot
# Zweck: v2f.1 (Bundle-JARs 1.0.1.mibr2 + Boot-JAR v2d4) -> v2f.3: NUR das poi-Bundle wird ergaenzt (service.dsi.poi_1.0.1.mibr3.jar = Tankpreise im Navi:
#        Preis im Listennamen, Sortierung nach Entfernung, Sorte aus dem Cache). onlinetraffic (mibr2) und das Boot-JAR v2d4 bleiben unveraendert; lsd.sh wird nicht angefasst.
# Versionsregel (BUNDLE_CLASSLOADING.md Abschnitt 7): arc.launcher.BundleLoader behaelt pro Symbolname die hoechste Version: "mibr3" > "mibr2" > "mibr1" > 1.0.0.x.
#   mibr2-poi bleibt absichtlich liegen: faellt mibr3 weg, gewinnt automatisch wieder mibr2 (= v2f.1). OEM-Dateien werden NIE veraendert/geloescht.
# check    = rein lesend (einzige Schreibzugriffe: Log auf der SD).
# install  = nur aus dem exakten v2f.1-Zustand (mibr2-poi/-traffic mit bekanntem SHA, Boot-JAR v2d4 (oder in bootjar.accepted gelistet), kein mibr3, kein mibr1):
#            (1) Sicherung des mibr2-poi + Verzeichnislisten auf der SD (state/), (2) mibr3 per .new + Groessen-/SHA-Pruefung + mv, (3) Marker. KEIN Neustart durch dieses Skript.
#            /mnt/app nur waehrend des Schreibens rw.
# rollback = genau die mibr3-Datei loeschen (nach SHA-Pruefung); mibr2-poi pruefen (fehlt/abweichend: aus der SD-Sicherung wiederherstellen). Danach gilt wieder v2f.1.
# Danach jeweils voller Neustart noetig (hmi liest Bundles nur beim Start).
PATH=/bin:/usr/bin:/sbin:/usr/sbin:/proc/boot:/mnt/app/armle/bin:/mnt/app/armle/sbin:/mnt/app/armle/usr/bin:/mnt/app/armle/usr/sbin
LD_LIBRARY_PATH=/lib:/eso/lib:/mnt/app/usr/lib:/mnt/app/armle/lib:/mnt/app/armle/lib/dll:/mnt/app/armle/usr/lib
export PATH LD_LIBRARY_PATH
unset LD_PRELOAD

SD=/fs/sda0
PKG=$SD/mibr-v2f3
STATE=$PKG/state
V2FSTATE=$SD/mibr-v2f/state
LOG=$PKG/v2f3-gate.log
AWK=/mnt/app/armle/usr/bin/awk
SHABIN=$SD/esd/isotx2-gate/sha256sum
LSD=/mnt/app/eso/hmi/lsd/lsd.sh
BUNDLES=/mnt/app/eso/bundles
JAR=/mnt/app/eso/hmi/lsd/jars/MIBR-GoogleEarthGate.jar
SWITCH=/mnt/app/root/mibr/config/features/nav-fuelprices.conf
CACHE=$SD/mibr/cache/fuelprices.json
# v2f.1 (Vorzustand; Werte aus packages/mibr-v2f1/SHA256SUMS)
OLDPOI=service.dsi.poi_1.0.1.mibr2.jar
OLDPOISHA=c5d659ecd18c3848c39f25634c2bc4930d525dffab0304f472ba057e2ba0ce78
OLDPOISIZE=244080
TR=service.onlinetraffic_1.0.1.mibr2.jar
TRSHA=9099cd279848e497ee5bc08ebf0a4008f92a8cc72c57e0e2b5e1c1e29ba4de5d
TRSIZE=96792
JARSHA=814ad82b4798eec38d7fde56062b5a94d384247fc42e7e757e2fc25930f87339
JARSIZE=81927
# aelteres v2f (mibr1) darf nicht mehr da sein
V2FPOI=service.dsi.poi_1.0.1.mibr1.jar
V2FTR=service.onlinetraffic_1.0.1.mibr1.jar
# v2f.3 (Ziel)
NEWPOI=service.dsi.poi_1.0.1.mibr3.jar
POISIZE=244810
POISHA=d4d32ea682250f84ead55e0812a53530dc5c07ec0a543ef576666561f66a369a
POISRC=$PKG/$NEWPOI
# optional: weitere akzeptierte Boot-JAR-SHAs (eine je Zeile, # = Kommentar), falls das Boot-JAR inzwischen durch eine spaetere Gate-Version ersetzt wurde (Mindestanforderung: v2d3+ mit MibrServiceGate.precheckOk)
ACCEPTED=$PKG/bootjar.accepted
# bekannte OEM-Stuecke (wie v2f1-gate.ksh)
OEM_POI_1115=c70fc5f25d47f3c66ee467d41829dbb6bf11eb09b68a9c465f97faad1237930d
OEM_POI_1054=0beb85bda23e7b7fe5a4f6255dca73f712550e4cb4d20cfeceb276eb150b997d
BEGIN="# GE-GATE-V2F BEGIN"
RESTART="sync; sync; on -f rcc /usr/apps/mib2_ioc_flash reboot"

LOGOK=0
log(){ print -r -- "$*"; [ "$LOGOK" = 1 ] && print -r -- "$*" >> "$LOG"; }
die(){ log "FEHLER: $*"; mount -ur /mnt/app 2>/dev/null; exit 1; }

sd_log(){ mount -uw $SD 2>/dev/null; if : >> "$LOG" 2>/dev/null; then LOGOK=1; else LOGOK=0; fi; }
sd_rw(){ mount -uw $SD || die "SD nicht schreibbar"; mkdir -p $STATE 2>/dev/null; : >> "$LOG" || die "Log auf SD nicht schreibbar"; LOGOK=1; }
fsize(){ ls -lL "$1" 2>/dev/null | $AWK '{print $5}'; }
shaof(){ if [ -x $SHABIN ]; then $SHABIN "$1" | $AWK '{print $1}'; else print -r -- NOSHA; fi; }

# Gewinner-Version wie arc.launcher.BundleLoader (identisch zu v2f1-gate.ksh). $1 = Symbolname, $2 = optional zusaetzlicher (hypothetischer) Dateiname.
winner(){
  { ls $BUNDLES 2>/dev/null; [ -n "$2" ] && print -r -- "$2"; } | $AWK -v p="$1" '
    function vparse(v, a,    n, t, i) {
      a[1] = 0; a[2] = 0; a[3] = 0; a[4] = ""
      n = split(v, t, ".")
      for (i = 1; i <= 3 && i <= n; i++) { if (t[i] ~ /^[0-9]+$/) a[i] = t[i] + 0; else return }
      if (n >= 4) a[4] = t[4] ""
    }
    function vcmp(x, y,    a, b, i) {
      vparse(x, a); vparse(y, b)
      for (i = 1; i <= 3; i++) { if (a[i] < b[i]) return -1; if (a[i] > b[i]) return 1 }
      if ((a[4] "") < (b[4] "")) return -1
      if ((a[4] "") > (b[4] "")) return 1
      return 0
    }
    {
      f = $0; i = index(f, "_")
      if (i < 2 || length(f) < 5 || tolower(substr(f, length(f) - 3)) != ".jar") next
      if (substr(f, 1, i - 1) != p) next
      v = substr(f, i + 1, length(f) - i - 4)
      if (best == "" || vcmp(bestv, v) < 0) { best = f; bestv = v }
    }
    END { print best }'
}

# bekannte OEM-Dateien des poi-Bundles. Eigene Dateien (mibr1/2/3) werden uebersprungen.
oem_ok(){
  ok=0; bad=0
  for f in $(ls $BUNDLES 2>/dev/null | grep "^service.dsi.poi_"); do
    case $f in $V2FPOI|$OLDPOI|$NEWPOI) continue ;; esac
    s=$(shaof $BUNDLES/$f)
    if [ "$s" = "$OEM_POI_1115" ] || [ "$s" = "$OEM_POI_1054" ]; then ok=$((ok+1)); log "  OEM $f: sha ok (bekannte Variante)"; else bad=$((bad+1)); log "  OEM $f: sha UNBEKANNT ($s)"; fi
  done
  [ $ok -ge 1 ] && [ $bad = 0 ]
}

# Paketdatei pruefen: $1 = Pfad, $2 = Groesse, $3 = SHA
pkg_ok(){
  [ -f $1 ] || die "Paketdatei fehlt: $1"
  [ "$(fsize $1)" = "$2" ] || die "Groesse falsch: $1 ($(fsize $1) statt $2)"
  [ "$(shaof $1)" = "$3" ] || die "SHA256 falsch: $1"
}

# Boot-JAR akzeptiert? v2d4-SHA oder in $ACCEPTED gelistet
jar_accepted(){
  cur=$(shaof $JAR)
  [ "$cur" = "$JARSHA" ] && return 0
  [ -f $ACCEPTED ] || return 1
  $AWK -v s="$cur" '$1 == s { f = 1 } END { exit f ? 0 : 1 }' $ACCEPTED
}

# Zustand: v2f1 = mibr2-poi + mibr2-traffic mit bekanntem SHA, Boot-JAR akzeptiert, kein mibr3, kein mibr1; v2f3 = mibr3 mit bekanntem SHA + mibr2-Dateien wie v2f1; sonst unbekannt
state_of(){
  base=0
  if [ ! -f $BUNDLES/$V2FPOI ] && [ ! -f $BUNDLES/$V2FTR ] && [ -f $BUNDLES/$OLDPOI ] && [ -f $BUNDLES/$TR ] && [ "$(shaof $BUNDLES/$OLDPOI)" = "$OLDPOISHA" ] && [ "$(shaof $BUNDLES/$TR)" = "$TRSHA" ] && jar_accepted; then base=1; fi
  if [ $base = 1 ] && [ ! -f $BUNDLES/$NEWPOI ]; then print v2f1
  elif [ $base = 1 ] && [ -f $BUNDLES/$NEWPOI ] && [ "$(shaof $BUNDLES/$NEWPOI)" = "$POISHA" ]; then print v2f3
  else print unbekannt; fi
}

check(){
  log "== check (rein lesend)"
  [ -x $AWK ] || die "awk fehlt ($AWK)"
  [ -x $SHABIN ] || die "SHA-Werkzeug fehlt ($SHABIN), fail-closed"
  pkg_ok $POISRC $POISIZE $POISHA
  log "Paket ok: $NEWPOI $POISIZE B (Groesse+SHA geprueft)"
  [ -d $BUNDLES ] || die "Bundle-Verzeichnis fehlt: $BUNDLES"
  [ -f $LSD ] || die "lsd.sh fehlt"
  log "lsd.sh: v2f-Block (GE-GATE-V2F): $(grep -c "^$BEGIN" $LSD) (wird nicht veraendert)"
  [ "$(grep -c "^$BEGIN" $LSD)" = 1 ] || log "WARNUNG: lsd.sh hat keinen v2f-Block - das Boot-JAR (Service-Vorabpruefung gasstations_v1) wird nur ueber andere Bloecke geladen"
  log "Bundle-JARs poi/onlinetraffic in $BUNDLES:"
  ls -l $BUNDLES 2>/dev/null | grep -E "service\.(dsi\.poi|onlinetraffic)_" | while read l; do log "  $l"; done
  st=$(state_of)
  log "Zustand: $st (v2f1 = Ausgangszustand fuer install; v2f3 = schon aufgeruestet)"
  if [ "$st" = unbekannt ]; then
    log "  Detail: mibr1 poi/traffic vorhanden: $([ -f $BUNDLES/$V2FPOI ] || [ -f $BUNDLES/$V2FTR ] && print ja || print nein); mibr2-poi sha: $([ -f $BUNDLES/$OLDPOI ] && shaof $BUNDLES/$OLDPOI || print fehlt); mibr2-traffic sha: $([ -f $BUNDLES/$TR ] && shaof $BUNDLES/$TR || print fehlt); Boot-JAR akzeptiert: $(jar_accepted && print ja || print NEIN)"
    log "  Boot-JAR sha: $(shaof $JAR) (erwartet v2d4 $JARSHA oder Eintrag in $ACCEPTED)"
  fi
  log "Gewinner jetzt: $(winner service.dsi.poi) / $(winner service.onlinetraffic)"
  log "Gewinner nach install: $(winner service.dsi.poi $NEWPOI) / $(winner service.onlinetraffic)"
  [ "$(winner service.dsi.poi $NEWPOI)" = "$NEWPOI" ] || die "v2f.3-poi wuerde NICHT gewinnen (hoehere Version im Verzeichnis?)"
  [ "$(winner service.onlinetraffic)" = "$TR" ] || die "service.onlinetraffic-Gewinner ist nicht $TR ($(winner service.onlinetraffic)) - nicht v2f.1?"
  oem_ok || die "service.dsi.poi: OEM-Datei(en) unbekannt/fehlen, fail-closed"
  log "Boot-JAR: $(fsize $JAR) B sha $(shaof $JAR)"
  need=$(( POISIZE / 1024 + 64 ))
  free=$(df -k /mnt/app 2>/dev/null | $AWK 'END{print $4}')
  log "Flash-Bedarf ca. $need kB (mibr2 bleibt liegen), frei: $free kB"
  case $free in ''|*[!0-9]*) log "WARNUNG: freier Flash nicht lesbar" ;; *) [ $free -ge $need ] || die "zu wenig freier Flash ($free kB < $need kB)" ;; esac
  df -k $SD 2>/dev/null | $AWK 'END{print "  SD frei (kB): " $4}'
  if [ -f $SWITCH ]; then log "Schalter $SWITCH: vorhanden ($(fsize $SWITCH) B)"; else log "HINWEIS: Schalter $SWITCH fehlt - Tankpreise bleiben bis zum Anlegen (value=on) aus (OEM-Verhalten)"; fi
  if [ -f $CACHE ]; then log "Cache $CACHE: $(fsize $CACHE) B (mibmqtt/fuelprices)"; else log "HINWEIS: Cache $CACHE fehlt (Liste bleibt leer/Fehler bis mibmqtt ihn schreibt)"; fi
  if [ -d $V2FSTATE ]; then log "Status-Verzeichnis $V2FSTATE: vorhanden (Java schreibt dort runtime-<komponente>.txt)"; else log "WARNUNG: $V2FSTATE fehlt - die Java-Statusdateien koennen nicht geschrieben werden"; fi
  log "check OK"
}

# kopiert $1 (SD) nach $BUNDLES/$2 ueber .new (endet nicht auf .jar -> vom BundleLoader ignoriert) mit Groessen-/SHA-Pruefung; $3 = size, $4 = sha
put_bundle(){
  cp $1 $BUNDLES/$2.new || { rm -f $BUNDLES/$2.new; return 1; }
  if [ "$(fsize $BUNDLES/$2.new)" != "$3" ] || [ "$(shaof $BUNDLES/$2.new)" != "$4" ]; then rm -f $BUNDLES/$2.new; return 1; fi
  mv $BUNDLES/$2.new $BUNDLES/$2 || { rm -f $BUNDLES/$2.new; return 1; }
  return 0
}

install(){
  sd_rw; check
  [ ! -f $STATE/installed ] || die "schon installiert (erst rollback)"
  [ "$(state_of)" = v2f1 ] || die "Zustand ist nicht der exakte v2f.1-Zustand ($(state_of)): fail-closed, nichts geaendert"
  # Sicherungen nur auf der SD, vor dem ersten Schreibzugriff auf /mnt/app
  cp $BUNDLES/$OLDPOI $STATE/$OLDPOI.bak || die "Sicherung $OLDPOI"
  [ "$(shaof $STATE/$OLDPOI.bak)" = "$OLDPOISHA" ] || die "Sicherung weicht ab"
  ls -l $BUNDLES > $STATE/bundles.pre-v2f3.ls 2>/dev/null
  ls $BUNDLES > $STATE/bundles.pre-v2f3.names 2>/dev/null
  print -r -- "$(shaof $LSD)" > $STATE/lsd.sh.sha
  print -r -- "$(shaof $JAR)" > $STATE/bootjar.sha
  [ -f $SWITCH ] && cp $SWITCH $STATE/nav-fuelprices.conf.pre 2>/dev/null
  sync
  mount -uw /mnt/app || die "mount -uw /mnt/app"
  if ! put_bundle $POISRC $NEWPOI $POISIZE $POISHA; then rm -f $BUNDLES/$NEWPOI $BUNDLES/$NEWPOI.new; die "Bundle-JAR $NEWPOI kopieren/pruefen (mibr2 unveraendert)"; fi
  log "mibr3-JAR installiert: $(ls -l $BUNDLES/$NEWPOI)"
  # Endkontrolle: mibr2-poi und -traffic unveraendert
  if [ "$(shaof $BUNDLES/$OLDPOI)" != "$OLDPOISHA" ] || [ "$(shaof $BUNDLES/$TR)" != "$TRSHA" ]; then rm -f $BUNDLES/$NEWPOI; die "mibr2-Dateien weichen nach dem Kopieren ab - mibr3 wieder entfernt"; fi
  mount -ur /mnt/app
  : > $STATE/installed
  sync
  log "install fertig. Gewinner jetzt: $(winner service.dsi.poi) / $(winner service.onlinetraffic)"
  log "Kein Neustart durch dieses Skript. Voller Neustart noetig: $RESTART"
}

rollback(){
  sd_rw
  log "== rollback (v2f.3 -> v2f.1)"
  if [ ! -f $STATE/installed ] && [ ! -f $BUNDLES/$NEWPOI ]; then log "nichts installiert"; return 0; fi
  # 1) alles pruefen, bevor irgendetwas geschrieben wird
  [ -f $BUNDLES/$NEWPOI ] && [ "$(shaof $BUNDLES/$NEWPOI)" != "$POISHA" ] && die "$BUNDLES/$NEWPOI hat nicht den erwarteten SHA - nicht geloescht, nichts geaendert (manuell pruefen)"
  if [ -f $BUNDLES/$OLDPOI ]; then
    [ "$(shaof $BUNDLES/$OLDPOI)" = "$OLDPOISHA" ] || die "$BUNDLES/$OLDPOI liegt da, aber mit unbekanntem SHA - nichts geaendert"
  else
    [ -f $STATE/$OLDPOI.bak ] || die "Sicherung $OLDPOI.bak fehlt auf der SD"
    [ "$(shaof $STATE/$OLDPOI.bak)" = "$OLDPOISHA" ] || die "Sicherung $OLDPOI.bak beschaedigt (sha)"
  fi
  mount -uw /mnt/app || die "mount -uw /mnt/app"
  # 2) zuerst sicherstellen, dass mibr2 da ist (es ist immer mindestens eine eigene Version da), dann mibr3 weg
  if [ ! -f $BUNDLES/$OLDPOI ]; then put_bundle $STATE/$OLDPOI.bak $OLDPOI $OLDPOISIZE $OLDPOISHA || die "Wiederherstellen $OLDPOI"; fi
  log "mibr2 vorhanden: $(ls -l $BUNDLES/$OLDPOI)"
  if [ -f $BUNDLES/$NEWPOI ]; then
    if rm -f $BUNDLES/$NEWPOI; then log "geloescht: $BUNDLES/$NEWPOI"; else die "loeschen $NEWPOI"; fi
  else
    log "schon weg: $BUNDLES/$NEWPOI"
  fi
  rm -f $BUNDLES/$NEWPOI.new
  mount -ur /mnt/app
  if [ -f $STATE/bundles.pre-v2f3.names ]; then
    ls $BUNDLES > $STATE/bundles.post-rollback.names 2>/dev/null
    if [ "$(shaof $STATE/bundles.post-rollback.names)" = "$(shaof $STATE/bundles.pre-v2f3.names)" ]; then log "Bundle-Verzeichnis: Dateiliste identisch zum v2f.1-Zustand"; else log "WARNUNG: Bundle-Verzeichnis weicht in der Dateiliste vom v2f.1-Zustand ab (anderweitig geaendert?)"; fi
  fi
  rm -f $STATE/installed $STATE/bundles.post-rollback.names
  sync
  log "rollback fertig (Zustand v2f.1). Gewinner: $(winner service.dsi.poi) / $(winner service.onlinetraffic). Voller Neustart noetig: $RESTART"
}

status(){
  log "== status"
  log "Zustand: $(state_of)  installed-Marker: $([ -f $STATE/installed ] && print ja || print nein)"
  log "Boot-JAR: $(ls -l $JAR 2>&1)  sha: $(shaof $JAR)"
  for n in $V2FPOI $OLDPOI $NEWPOI $TR; do
    if [ -f $BUNDLES/$n ]; then log "Bundle $n: $(fsize $BUNDLES/$n) B sha $(shaof $BUNDLES/$n)"; else log "Bundle $n: nicht vorhanden"; fi
  done
  log "Gewinner: $(winner service.dsi.poi) / $(winner service.onlinetraffic)"
  log "lsd.sh v2f-Block: $(grep -c "^$BEGIN" $LSD 2>/dev/null)"
}

postboot(){
  status
  log "== postboot"
  if [ -f $STATE/installed ]; then
    [ -f $BUNDLES/$NEWPOI ] || log "WARNUNG: v2f.3 installiert, aber $BUNDLES/$NEWPOI fehlt (Update/UOTA hat Bundles veraendert?)"
    [ "$(winner service.dsi.poi)" = "$NEWPOI" ] || log "WARNUNG: service.dsi.poi-Gewinner ist nicht v2f.3 ($(winner service.dsi.poi))"
    [ "$(winner service.onlinetraffic)" = "$TR" ] || log "WARNUNG: service.onlinetraffic-Gewinner ist nicht $TR ($(winner service.onlinetraffic))"
    jar_accepted || log "WARNUNG: Boot-JAR ist nicht v2d4/akzeptiert ($(shaof $JAR))"
    [ "$(grep -c "^$BEGIN" $LSD 2>/dev/null)" = 1 ] || log "WARNUNG: lsd.sh-Block GE-GATE-V2F fehlt (lsd.sh zurueckgesetzt?)"
  fi
  # Schalter + Cache (Voraussetzung fuer die Liste)
  if [ -f $SWITCH ]; then log "Schalter $SWITCH:"; while read l; do log "  $l"; done < $SWITCH; else log "Schalter $SWITCH: FEHLT (Tankpreise aus)"; fi
  if [ -f $CACHE ]; then
    log "Cache $CACHE: $(fsize $CACHE) B, $(ls -l $CACHE | $AWK '{print $6, $7, $8}')"
    $AWK '{ t = t $0 } END { n = 0; s = t; while ((i = index(s, "\"isOpen\"")) > 0) { n++; s = substr(s, i + 8) }; if (match(t, /"fetchedAt": *"[^"]*"/)) print "  " substr(t, RSTART, RLENGTH); if (match(t, /"fuelType": *"[^"]*"/)) print "  " substr(t, RSTART, RLENGTH); else print "  fuelType: (nicht im Cache -> fuel= der Schalterdatei / e10)"; print "  Stationen (isOpen-Felder): " n }' $CACHE | while read l; do log "$l"; done
  else
    log "Cache $CACHE: FEHLT"
  fi
  # Java-Statusdateien (ueberschreibend, nie wachsend): letzter Ereignisstand je Komponente
  found=0
  for f in $V2FSTATE/runtime-*.txt; do
    [ -f "$f" ] || continue
    found=1
    log "Status ${f##*/} ($(fsize $f) B, $(ls -l $f | $AWK '{print $6, $7, $8}')):"
    while read l; do log "  $l"; done < "$f"
  done
  [ $found = 1 ] || log "keine runtime-*.txt in $V2FSTATE (Komponenten noch nicht gelaufen, SD read-only gemountet oder Verzeichnis fehlt)"
  td=""; for d in $SD/esotrace_SD/[0-9]*; do [ -d "$d" ] && td=$d; done
  [ -n "$td" ] || { log "kein esotrace-Ordner"; return 0; }
  log "Trace-Ordner $td"
  for f in $td/*.esotrace; do
    [ -f "$f" ] || continue
    # v2f.3-Zeilen (OEM-Logger info): "PoiOnlineSearchImpl v2f.3 loaded", hook ..., "precheck category=1 -> serviceID=gasstations_v1 errorCode=0 (lokal)", "startSelection category=1 sortKey=.. : N Stationen, Sorte .. sort=..", "startSelection first names: ..." (Preis im Namen), "valueList start=.. count=.. von N"; dazu Service-Gate und Bundle-Startfehler
    $AWK 'BEGIN{RS="[^ -~]+"} /PoiOnlineSearchImpl v2f|startSelection|valueList start|precheck category|ServiceGate: precheck gasstations|exception starting bundle|NoClassDefFoundError|AbstractDSIImpl|MibrFuelCache|MibrPoiFuel/ {if (length($0) > 6 && n < 120) {print substr($0,1,260); n++}}' "$f" | while read l; do log "  ${f##*/}: $l"; done
  done
}

case $1 in
  check) sd_log; check ;;
  install|upgrade) install ;;
  rollback) rollback ;;
  status) sd_log; status ;;
  postboot) sd_log; postboot ;;
  *) print -r -- "Aufruf: $0 check|install|rollback|status|postboot"; exit 2 ;;
esac
