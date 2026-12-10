#!/bin/ksh
# Gate v2f.1 Upgrade-Installer MU1440 P4526 (PRIVATE, nicht veroeffentlichen). Offline gebaut und im Mock getestet, auf der Unit noch NICHT gelaufen.
# Aufruf auf der MMX:  ksh /fs/sda0/mibr-v2f1/v2f1-gate.ksh check|upgrade|rollback|status|postboot
# Zweck: v2f (Bundle-JARs 1.0.1.mibr1 + Boot-JAR v2d3) -> v2f.1 (Bundle-JARs 1.0.1.mibr2 + Boot-JAR v2d4): nur Diagnose (OEM-Logger-Zeilen + Status-Dateien), kein neues Verhalten.
# Versionsregel (BUNDLE_CLASSLOADING.md Abschnitt 7): arc.launcher.BundleLoader behaelt pro Symbolname die hoechste Version (3 Integer, dann 4. Token als String):
#   "mibr2" > "mibr1" (strcmp) und beide > 1.0.0.x -> mibr2 gewinnt. OEM-Dateien werden NIE veraendert/geloescht.
# check    = rein lesend (einzige Schreibzugriffe: Log auf der SD).
# upgrade  = nur aus dem exakten v2f-Zustand (mibr1-Dateien mit bekanntem SHA, Boot-JAR v2d3, kein mibr2): (1) Sicherung der mibr1-JARs und des Boot-JAR auf der SD (state/),
#            (2) mibr2-JARs per .new + SHA-Pruefung + mv, (3) Boot-JAR v2d4 per .new + SHA + mv, (4) genau die 2 mibr1-Dateien loeschen (nach erneuter SHA-Pruefung).
#            lsd.sh und der v2f-state (/fs/sda0/mibr-v2f/state/installed ...) werden nicht angefasst. /mnt/app nur waehrend des Schreibens rw. KEIN Neustart durch dieses Skript.
# rollback = zurueck in den v2f-Zustand: mibr1 aus der SD-Sicherung (SHA-geprueft) wiederherstellen, genau die 2 mibr2-Dateien loeschen (nach SHA-Pruefung), Boot-JAR v2d3 zurueck.
#            Danach gilt wieder v2f; dessen rollback (v2f-gate.ksh) stellt wie bisher v2d2 her. NICHT v2f-gate.ksh rollback VOR diesem rollback ausfuehren.
# Danach jeweils voller Neustart noetig (hmi liest Bundles und Bootclasspath nur beim Start).
PATH=/bin:/usr/bin:/sbin:/usr/sbin:/proc/boot:/mnt/app/armle/bin:/mnt/app/armle/sbin:/mnt/app/armle/usr/bin:/mnt/app/armle/usr/sbin
LD_LIBRARY_PATH=/lib:/eso/lib:/mnt/app/usr/lib:/mnt/app/armle/lib:/mnt/app/armle/lib/dll:/mnt/app/armle/usr/lib
export PATH LD_LIBRARY_PATH
unset LD_PRELOAD

SD=/fs/sda0
PKG=$SD/mibr-v2f1
STATE=$PKG/state
V2FPKG=$SD/mibr-v2f
V2FSTATE=$V2FPKG/state
LOG=$PKG/v2f1-gate.log
AWK=/mnt/app/armle/usr/bin/awk
SHABIN=$SD/esd/isotx2-gate/sha256sum
LSD=/mnt/app/eso/hmi/lsd/lsd.sh
BUNDLES=/mnt/app/eso/bundles
JAR=/mnt/app/eso/hmi/lsd/jars/MIBR-GoogleEarthGate.jar
# beta10: the three JARs are read from SRC (flash staging dir of the package, default = PKG on the SD); state, backups and log stay on the SD (PKG)
SRC=${V2F1_SRC:-$PKG}
# the staged copy in the flash has another file name (the installer protects every path ending in MIBR-GoogleEarthGate.jar); same bytes, same pins
SRCJAR=$SRC/${V2F1_SRCJAR:-MIBR-GoogleEarthGate.jar}
# v2f (Vorzustand)
OLDPOI=service.dsi.poi_1.0.1.mibr1.jar
OLDTR=service.onlinetraffic_1.0.1.mibr1.jar
OLDPOISHA=9c3a33c27d989b38a5f509a165b4a2aa964567f840845452c201b8ce1cb9fa65
OLDPOISIZE=239483
OLDTRSHA=0dc5e29052bf5e2dc12d13d00bbaf68fa98fac1c88436607f78e791a093b0e29
OLDTRSIZE=92064
OLDJARSHA=3658ac3de8fff625b4cfdd69702f0fe3035efb5f7ff35cb9193a92e9a25d9d47
OLDJARSIZE=73479
# v2f.1 (Ziel)
NEWPOI=service.dsi.poi_1.0.1.mibr2.jar
NEWTR=service.onlinetraffic_1.0.1.mibr2.jar
POISIZE=244080
POISHA=c5d659ecd18c3848c39f25634c2bc4930d525dffab0304f472ba057e2ba0ce78
TRSIZE=96792
TRSHA=9099cd279848e497ee5bc08ebf0a4008f92a8cc72c57e0e2b5e1c1e29ba4de5d
JARSIZE=81927
JARSHA=814ad82b4798eec38d7fde56062b5a94d384247fc42e7e757e2fc25930f87339
POISRC=$SRC/$NEWPOI
TRSRC=$SRC/$NEWTR
# bekannte OEM-Stuecke (wie v2f-gate.ksh)
OEM_POI_1115=c70fc5f25d47f3c66ee467d41829dbb6bf11eb09b68a9c465f97faad1237930d
OEM_POI_1054=0beb85bda23e7b7fe5a4f6255dca73f712550e4cb4d20cfeceb276eb150b997d
OEM_TR_1115=a71e0cfb2cee43de2a90332add4dca72aee826564bacceaa57683610de1ca0ab
OEM_TR_1054=47266138efef32a5045e35e60f6839040eff01afe6924ab5377392df662a2cb5
BEGIN="# GE-GATE-V2F BEGIN"
FLAGDIR=$SD/mibr-flagdump
RESTART="sync; sync; on -f rcc /usr/apps/mib2_ioc_flash reboot"

LOGOK=0
log(){ print -r -- "$*"; [ "$LOGOK" = 1 ] && print -r -- "$*" >> "$LOG"; }
die(){ log "FEHLER: $*"; mount -ur /mnt/app 2>/dev/null; exit 1; }

sd_log(){ mount -uw $SD 2>/dev/null; mkdir -p "$PKG" 2>/dev/null; if : >> "$LOG" 2>/dev/null; then LOGOK=1; else LOGOK=0; fi; }
sd_rw(){ mount -uw $SD || die "SD nicht schreibbar"; mkdir -p $STATE 2>/dev/null; : >> "$LOG" || die "Log auf SD nicht schreibbar"; LOGOK=1; }
fsize(){ ls -lL "$1" 2>/dev/null | $AWK '{print $5}'; }
shaof(){ if [ -x $SHABIN ]; then $SHABIN "$1" | $AWK '{print $1}'; else print -r -- NOSHA; fi; }

# Gewinner-Version wie arc.launcher.BundleLoader (identisch zu v2f-gate.ksh). $1 = Symbolname, $2 = optional zusaetzlicher (hypothetischer) Dateiname.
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

# bekannte OEM-Dateien eines Bundles: $1 = Symbolname-Praefix, $2/$3 = erwartete SHAs (-1115, -1054). Eigene Dateien (mibr1/mibr2) werden uebersprungen.
oem_ok(){
  ok=0; bad=0
  for f in $(ls $BUNDLES 2>/dev/null | grep "^$1_"); do
    case $f in $OLDPOI|$OLDTR|$NEWPOI|$NEWTR) continue ;; esac
    s=$(shaof $BUNDLES/$f)
    if [ "$s" = "$2" ] || [ "$s" = "$3" ]; then ok=$((ok+1)); log "  OEM $f: sha ok (bekannte Variante)"; else bad=$((bad+1)); log "  OEM $f: sha UNBEKANNT ($s)"; fi
  done
  [ $ok -ge 1 ] && [ $bad = 0 ]
}

# Paketdatei pruefen: $1 = Pfad, $2 = Groesse, $3 = SHA
pkg_ok(){
  [ -f $1 ] || die "Paketdatei fehlt: $1"
  [ "$(fsize $1)" = "$2" ] || die "Groesse falsch: $1 ($(fsize $1) statt $2)"
  [ "$(shaof $1)" = "$3" ] || die "SHA256 falsch: $1"
}

# Zustand: v2f = mibr1 beide mit bekanntem SHA + Boot-JAR v2d3, kein mibr2; v2f1 = mibr2 beide + Boot-JAR v2d4, kein mibr1; leer = keine eigenen Bundles; sonst "unbekannt"
state_of(){
  have1=0; have2=0
  { [ -f $BUNDLES/$OLDPOI ] || [ -f $BUNDLES/$OLDTR ]; } && have1=1
  { [ -f $BUNDLES/$NEWPOI ] || [ -f $BUNDLES/$NEWTR ]; } && have2=1
  cur=$(shaof $JAR)
  if [ $have1 = 1 ] && [ $have2 = 0 ] && [ -f $BUNDLES/$OLDPOI ] && [ -f $BUNDLES/$OLDTR ] && [ "$(shaof $BUNDLES/$OLDPOI)" = "$OLDPOISHA" ] && [ "$(shaof $BUNDLES/$OLDTR)" = "$OLDTRSHA" ] && [ "$cur" = "$OLDJARSHA" ]; then print v2f
  elif [ $have1 = 0 ] && [ $have2 = 1 ] && [ -f $BUNDLES/$NEWPOI ] && [ -f $BUNDLES/$NEWTR ] && [ "$(shaof $BUNDLES/$NEWPOI)" = "$POISHA" ] && [ "$(shaof $BUNDLES/$NEWTR)" = "$TRSHA" ] && [ "$cur" = "$JARSHA" ]; then print v2f1
  elif [ $have1 = 0 ] && [ $have2 = 0 ]; then print leer
  else print unbekannt; fi
}

check(){
  log "== check (rein lesend)"
  [ -x $AWK ] || die "awk fehlt ($AWK)"
  [ -x $SHABIN ] || die "SHA-256-Werkzeug fehlt ($SHABIN), fail-closed"
  pkg_ok $SRCJAR $JARSIZE $JARSHA
  pkg_ok $POISRC $POISIZE $POISHA
  pkg_ok $TRSRC $TRSIZE $TRSHA
  log "Paket ok: $NEWPOI $POISIZE B, $NEWTR $TRSIZE B, MIBR-GoogleEarthGate.jar (v2d4) $JARSIZE B (Groesse+SHA geprueft)"
  [ -d $BUNDLES ] || die "Bundle-Verzeichnis fehlt: $BUNDLES"
  [ -f $LSD ] || die "lsd.sh fehlt"
  log "lsd.sh: v2f-Block (GE-GATE-V2F): $(grep -c "^$BEGIN" $LSD) (wird nicht veraendert)"
  [ "$(grep -c "^$BEGIN" $LSD)" = 1 ] || log "WARNUNG: lsd.sh hat keinen v2f-Block - das Boot-JAR wird nur ueber andere Bloecke geladen (v2f pruefen)"
  if [ -f $V2FSTATE/installed ]; then log "v2f-Zustand: installed-Marker da"; else log "WARNUNG: $V2FSTATE/installed fehlt (v2f nicht ueber v2f-gate.ksh installiert?)"; fi
  log "Bundle-JARs poi/onlinetraffic in $BUNDLES:"
  ls -l $BUNDLES 2>/dev/null | grep -E "service\.(dsi\.poi|onlinetraffic)_" | while read l; do log "  $l"; done
  st=$(state_of)
  log "Zustand: $st (v2f = Ausgangszustand fuer upgrade; v2f1 = schon aufgeruestet)"
  log "Gewinner jetzt: $(winner service.dsi.poi) / $(winner service.onlinetraffic)"
  log "Gewinner nach upgrade: $(winner service.dsi.poi $NEWPOI) / $(winner service.onlinetraffic $NEWTR)"
  [ "$(winner service.dsi.poi $NEWPOI)" = "$NEWPOI" ] || die "v2f.1-poi wuerde NICHT gewinnen (hoehere Version im Verzeichnis?)"
  [ "$(winner service.onlinetraffic $NEWTR)" = "$NEWTR" ] || die "v2f.1-onlinetraffic wuerde NICHT gewinnen (hoehere Version im Verzeichnis?)"
  oem_ok service.dsi.poi $OEM_POI_1115 $OEM_POI_1054 || die "service.dsi.poi: OEM-Datei(en) unbekannt/fehlen, fail-closed"
  oem_ok service.onlinetraffic $OEM_TR_1115 $OEM_TR_1054 || die "service.onlinetraffic: OEM-Datei(en) unbekannt/fehlen, fail-closed"
  log "Boot-JAR: $(fsize $JAR) B sha $(shaof $JAR)"
  need=$(( (POISIZE + TRSIZE + JARSIZE) / 1024 + 64 ))
  free=$(df -k /mnt/app 2>/dev/null | $AWK 'END{print $4}')
  log "Flash-Bedarf (Spitze: mibr1 + mibr2 gleichzeitig) ca. $need kB, frei: $free kB"
  case $free in ''|*[!0-9]*) log "WARNUNG: freier Flash nicht lesbar" ;; *) [ $free -ge $need ] || die "zu wenig freier Flash ($free kB < $need kB)" ;; esac
  df -k $SD 2>/dev/null | $AWK 'END{print "  SD frei (kB): " $4}'
  if [ -d $V2FSTATE ]; then log "Status-Verzeichnis $V2FSTATE: vorhanden (Java schreibt dort runtime-<komponente>.txt)"; else log "WARNUNG: $V2FSTATE fehlt - die Java-Statusdateien koennen nicht geschrieben werden"; fi
  if [ -d /ramdisk ]; then log "/ramdisk: vorhanden (Route-Dump-Ziel; sonst /tmp)"; else log "WARNUNG: /ramdisk fehlt (Route-Dump faellt auf /tmp zurueck)"; fi
  log "check OK"
}

# kopiert $1 (SD) nach $BUNDLES/$2 ueber .new (endet nicht auf .jar -> vom BundleLoader ignoriert) mit Groessen-/SHA-Pruefung; $3 = size, $4 = sha
put_bundle(){
  cp $1 $BUNDLES/$2.new || { rm -f $BUNDLES/$2.new; return 1; }
  if [ "$(fsize $BUNDLES/$2.new)" != "$3" ] || [ "$(shaof $BUNDLES/$2.new)" != "$4" ]; then rm -f $BUNDLES/$2.new; return 1; fi
  mv $BUNDLES/$2.new $BUNDLES/$2 || { rm -f $BUNDLES/$2.new; return 1; }
  return 0
}

# Boot-JAR ersetzen: $1 = Quelle, $2 = size, $3 = sha
put_jar(){
  cp $1 $JAR.new || { rm -f $JAR.new; return 1; }
  if [ "$(fsize $JAR.new)" != "$2" ] || [ "$(shaof $JAR.new)" != "$3" ]; then rm -f $JAR.new; return 1; fi
  mv $JAR.new $JAR || { rm -f $JAR.new; return 1; }
  return 0
}

# Abbruch mitten im upgrade (mibr1 ist noch unangetastet): mibr2 wieder weg, Boot-JAR zurueck auf v2d3; /mnt/app ist dann noch rw
undo_partial(){
  log "upgrade abgebrochen - mache die bisherigen Schritte rueckgaengig"
  rm -f $BUNDLES/$NEWPOI $BUNDLES/$NEWTR $BUNDLES/$NEWPOI.new $BUNDLES/$NEWTR.new
  if [ "$(shaof $JAR)" != "$OLDJARSHA" ] && [ -f $STATE/MIBR-GoogleEarthGate.jar.v2d3 ]; then put_jar $STATE/MIBR-GoogleEarthGate.jar.v2d3 $OLDJARSIZE $OLDJARSHA; fi
  rm -f $JAR.new
}

upgrade(){
  sd_rw; check
  [ ! -f $STATE/upgraded ] || die "schon aufgeruestet (erst rollback)"
  [ "$(state_of)" = v2f ] || die "Zustand ist nicht der exakte v2f-Zustand ($(state_of)): fail-closed, nichts geaendert"
  # Sicherungen nur auf der SD, vor dem ersten Schreibzugriff auf /mnt/app
  cp $BUNDLES/$OLDPOI $STATE/$OLDPOI.bak || die "Sicherung $OLDPOI"
  cp $BUNDLES/$OLDTR $STATE/$OLDTR.bak || die "Sicherung $OLDTR"
  cp $JAR $STATE/MIBR-GoogleEarthGate.jar.v2d3 || die "Sicherung Boot-JAR"
  { [ "$(shaof $STATE/$OLDPOI.bak)" = "$OLDPOISHA" ] && [ "$(shaof $STATE/$OLDTR.bak)" = "$OLDTRSHA" ] && [ "$(shaof $STATE/MIBR-GoogleEarthGate.jar.v2d3)" = "$OLDJARSHA" ]; } || die "Sicherung weicht ab"
  ls -l $BUNDLES > $STATE/bundles.pre-v2f1.ls 2>/dev/null
  ls $BUNDLES > $STATE/bundles.pre-v2f1.names 2>/dev/null
  print -r -- "$(shaof $LSD)" > $STATE/lsd.sh.sha
  sync
  mount -uw /mnt/app || die "mount -uw /mnt/app"
  put_bundle $POISRC $NEWPOI $POISIZE $POISHA || { undo_partial; die "Bundle-JAR $NEWPOI kopieren/pruefen"; }
  put_bundle $TRSRC $NEWTR $TRSIZE $TRSHA || { undo_partial; die "Bundle-JAR $NEWTR kopieren/pruefen"; }
  log "mibr2-JARs installiert: $(ls -l $BUNDLES/$NEWPOI) / $(ls -l $BUNDLES/$NEWTR)"
  put_jar $SRCJAR $JARSIZE $JARSHA || { undo_partial; die "Boot-JAR v2d4 ersetzen/pruefen"; }
  log "Boot-JAR v2d4: $(ls -l $JAR)"
  # genau unsere mibr1-Dateien weg (SHA direkt davor nochmals geprueft); schlaegt das fehl, gewinnt mibr2 trotzdem
  for pair in "$OLDPOI $OLDPOISHA" "$OLDTR $OLDTRSHA"; do
    set -- $pair
    if [ "$(shaof $BUNDLES/$1)" = "$2" ]; then
      if rm -f $BUNDLES/$1; then log "geloescht: $BUNDLES/$1"; else : > $STATE/upgraded; die "loeschen $1 fehlgeschlagen (mibr2 gewinnt trotzdem; rollback/status pruefen)"; fi
    else
      : > $STATE/upgraded; die "$BUNDLES/$1 hat nicht mehr den erwarteten SHA - nicht geloescht (manuell pruefen; mibr2 gewinnt)"
    fi
  done
  mount -ur /mnt/app
  : > $STATE/upgraded
  sync
  log "upgrade fertig. Gewinner jetzt: $(winner service.dsi.poi) / $(winner service.onlinetraffic)"
  log "Kein Neustart durch dieses Skript. Voller Neustart noetig: $RESTART"
}

rollback(){
  sd_rw
  log "== rollback (v2f.1 -> v2f)"
  if [ ! -f $STATE/upgraded ] && [ ! -f $BUNDLES/$NEWPOI ] && [ ! -f $BUNDLES/$NEWTR ]; then log "nichts aufgeruestet"; return 0; fi
  # 1) alles pruefen, bevor irgendetwas geschrieben wird
  for pair in "$NEWPOI $POISHA" "$NEWTR $TRSHA"; do
    set -- $pair
    [ -f $BUNDLES/$1 ] && [ "$(shaof $BUNDLES/$1)" != "$2" ] && die "$BUNDLES/$1 hat nicht den erwarteten SHA - nicht geloescht, nichts geaendert (manuell pruefen)"
  done
  for pair in "$OLDPOI $OLDPOISHA" "$OLDTR $OLDTRSHA"; do
    set -- $pair
    if [ -f $BUNDLES/$1 ]; then
      [ "$(shaof $BUNDLES/$1)" = "$2" ] || die "$BUNDLES/$1 liegt schon da, aber mit unbekanntem SHA - nichts geaendert"
    else
      [ -f $STATE/$1.bak ] || die "Sicherung $1.bak fehlt auf der SD"
      [ "$(shaof $STATE/$1.bak)" = "$2" ] || die "Sicherung $1.bak beschaedigt (sha)"
    fi
  done
  if [ "$(shaof $JAR)" != "$OLDJARSHA" ]; then
    [ -f $STATE/MIBR-GoogleEarthGate.jar.v2d3 ] || die "Boot-JAR-Sicherung (v2d3) fehlt auf der SD"
    [ "$(shaof $STATE/MIBR-GoogleEarthGate.jar.v2d3)" = "$OLDJARSHA" ] || die "Boot-JAR-Sicherung beschaedigt (sha)"
  fi
  mount -uw /mnt/app || die "mount -uw /mnt/app"
  # 2) zuerst mibr1 zurueck (es ist immer mindestens eine eigene Version da), dann mibr2 weg, dann Boot-JAR
  if [ ! -f $BUNDLES/$OLDPOI ]; then put_bundle $STATE/$OLDPOI.bak $OLDPOI $OLDPOISIZE $OLDPOISHA || die "Wiederherstellen $OLDPOI"; fi
  if [ ! -f $BUNDLES/$OLDTR ]; then put_bundle $STATE/$OLDTR.bak $OLDTR $OLDTRSIZE $OLDTRSHA || die "Wiederherstellen $OLDTR"; fi
  log "mibr1 vorhanden: $(ls -l $BUNDLES/$OLDPOI) / $(ls -l $BUNDLES/$OLDTR)"
  for n in $NEWPOI $NEWTR; do
    if [ -f $BUNDLES/$n ]; then
      if rm -f $BUNDLES/$n; then log "geloescht: $BUNDLES/$n"; else die "loeschen $n"; fi
    else
      log "schon weg: $BUNDLES/$n"
    fi
    rm -f $BUNDLES/$n.new
  done
  if [ "$(shaof $JAR)" != "$OLDJARSHA" ]; then
    put_jar $STATE/MIBR-GoogleEarthGate.jar.v2d3 $OLDJARSIZE $OLDJARSHA || die "Zurueckkopieren des Boot-JAR v2d3"
  fi
  log "Boot-JAR zurueck: $(ls -l $JAR) sha $(shaof $JAR)"
  mount -ur /mnt/app
  if [ -f $STATE/bundles.pre-v2f1.names ]; then
    ls $BUNDLES > $STATE/bundles.post-rollback.names 2>/dev/null
    if [ "$(shaof $STATE/bundles.post-rollback.names)" = "$(shaof $STATE/bundles.pre-v2f1.names)" ]; then log "Bundle-Verzeichnis: Dateiliste identisch zum v2f-Zustand"; else log "WARNUNG: Bundle-Verzeichnis weicht in der Dateiliste vom v2f-Zustand ab (anderweitig geaendert?)"; fi
  fi
  rm -f $STATE/upgraded $STATE/bundles.post-rollback.names
  sync
  log "rollback fertig (Zustand v2f; dessen rollback: ksh $V2FPKG/v2f-gate.ksh rollback). Gewinner: $(winner service.dsi.poi) / $(winner service.onlinetraffic). Voller Neustart noetig: $RESTART"
}

# Notloesung Connect-Wizard-Filter (Gate v2d4): Datei vorhanden = Registrierungsstatus 1/2 -> 4 (Popup 333 unterdrueckt); Datei fehlt = OEM-Verhalten (Standard). Wird zur Laufzeit gelesen (kein Neustart noetig, wirkt ab dem naechsten Statuswechsel).
WFILTER=/mnt/app/root/mibr/config/features/connect-wizard-filter.conf
wizard_filter(){
  case $1 in
    on) sd_rw; mount -uw /mnt/app || die "mount -uw /mnt/app"; mkdir -p /mnt/app/root/mibr/config/features 2>/dev/null; print -r -- "MIBR_CONNECT_WIZARD_FILTER/1" > $WFILTER || die "Schalter schreiben"; mount -ur /mnt/app; log "Connect-Wizard-Filter: AN ($WFILTER angelegt); wirkt zur Laufzeit ab dem naechsten Statuswechsel, sicher nach Neustart" ;;
    off) sd_rw; mount -uw /mnt/app || die "mount -uw /mnt/app"; rm -f $WFILTER; mount -ur /mnt/app; log "Connect-Wizard-Filter: AUS ($WFILTER entfernt) = OEM-Verhalten" ;;
    *) print -r -- "wizard-filter on|off"; exit 2 ;;
  esac
}

status(){
  log "== status"
  log "Connect-Wizard-Filter (Notloesung, Standard aus): $([ -f $WFILTER ] && print AN || print aus) ($WFILTER; zur Laufzeit gelesen; an: ksh $0 wizard-filter on, aus: ksh $0 wizard-filter off)"
  log "Zustand: $(state_of)  upgraded-Marker: $([ -f $STATE/upgraded ] && print ja || print nein)  v2f-installed-Marker: $([ -f $V2FSTATE/installed ] && print ja || print nein)"
  log "Boot-JAR: $(ls -l $JAR 2>&1)  sha: $(shaof $JAR)"
  for n in $OLDPOI $OLDTR $NEWPOI $NEWTR; do
    if [ -f $BUNDLES/$n ]; then log "Bundle $n: $(fsize $BUNDLES/$n) B sha $(shaof $BUNDLES/$n)"; else log "Bundle $n: nicht vorhanden"; fi
  done
  log "Gewinner: $(winner service.dsi.poi) / $(winner service.onlinetraffic)"
  log "lsd.sh v2f-Block: $(grep -c "^$BEGIN" $LSD 2>/dev/null)"
  if [ -f /ramdisk/mibr-traffic-route.json ]; then log "Route-Dump: /ramdisk/mibr-traffic-route.json $(fsize /ramdisk/mibr-traffic-route.json) B"; elif [ -f /tmp/mibr-traffic-route.json ]; then log "Route-Dump: /tmp/mibr-traffic-route.json $(fsize /tmp/mibr-traffic-route.json) B (Ausweichziel)"; else log "Route-Dump: keine Datei"; fi
}

postboot(){
  status
  log "== postboot"
  if [ -f $STATE/upgraded ]; then
    for n in $NEWPOI $NEWTR; do
      [ -f $BUNDLES/$n ] || log "WARNUNG: v2f.1 aufgeruestet, aber $BUNDLES/$n fehlt (Update/UOTA hat Bundles veraendert?)"
    done
    [ "$(winner service.dsi.poi)" = "$NEWPOI" ] || log "WARNUNG: service.dsi.poi-Gewinner ist nicht v2f.1 ($(winner service.dsi.poi))"
    [ "$(winner service.onlinetraffic)" = "$NEWTR" ] || log "WARNUNG: service.onlinetraffic-Gewinner ist nicht v2f.1 ($(winner service.onlinetraffic))"
    [ "$(shaof $JAR)" = "$JARSHA" ] || log "WARNUNG: Boot-JAR ist nicht v2d4 ($(shaof $JAR))"
    [ "$(grep -c "^$BEGIN" $LSD 2>/dev/null)" = 1 ] || log "WARNUNG: lsd.sh-Block GE-GATE-V2F fehlt (lsd.sh zurueckgesetzt?): die Boot-Klassen (Gate + RegState-Log) laden dann nur ueber andere Bloecke"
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
  last=""; for f in $FLAGDIR/flags-*.txt; do [ -f "$f" ] && last=$f; done
  if [ -n "$last" ]; then
    log "Flag-Dump $last:"
    $AWK '/^idx=(187|188|189|193|196) /' $last | while read l; do log "  $l"; done
  else
    log "kein Flag-Dump in $FLAGDIR"
  fi
  td=""; for d in $SD/esotrace_SD/[0-9]*; do [ -d "$d" ] && td=$d; done
  [ -n "$td" ] || { log "kein esotrace-Ordner"; return 0; }
  log "Trace-Ordner $td"
  for f in $td/*.esotrace; do
    [ -f "$f" ] || continue
    # v2f.1-Zeilen (OEM-Logger info): "[MIBR] PoiOnlineSearchImpl v2f.1 loaded", hook/precheck/startSelection, "[MIBR] RouteDump: run() called ...", "[MIBR] RegState: ...", "[MIBR] ServiceGate: ..."; dazu Bundle-Startfehler
    $AWK 'BEGIN{RS="[^ -~]+"} /\[MIBR\]|FuelPoi|ServiceGate|PoiOnlineSearchImpl|RouteDump|RegState|DSIPoiOnlineSearch|gasstations|service_dsi_poi|DYNAMICPOI|precheckDynamic|exception starting bundle|NoClassDefFoundError|AbstractDSIImpl|OTEvent/ {if (length($0) > 6 && n < 120) {print substr($0,1,220); n++}}' "$f" | while read l; do log "  ${f##*/}: $l"; done
  done
}

case $1 in
  check) sd_log; check ;;
  upgrade) upgrade ;;
  rollback) rollback ;;
  status) sd_log; status ;;
  postboot) sd_log; postboot ;;
  wizard-filter) wizard_filter $2 ;;
  *) print -r -- "Aufruf: $0 check|upgrade|rollback|status|postboot|wizard-filter on|off"; exit 2 ;;
esac
