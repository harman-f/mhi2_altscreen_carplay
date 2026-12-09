#!/bin/ksh
# connect-apply.ksh - Options-Anwender des Connect-Moduls (Hook fuer den bestehenden Supervisor, kein eigenes Bootskript)
#   connect-apply.ksh apply [nowait] | off | status | certs [dry]
# apply  : liest options.conf (SD) und bringt hosts-Zeile, Flag /eso/hmi/no-ssl-cert-check und Wizard-Filter-Datei auf den Sollzustand. Idempotent.
# off    : Sollzustand "alles aus" (Rollback-Teil 1), unabhaengig von options.conf. Entfernt nur, was dieses Modul angelegt hat.
# certs  : stellt server.crt/server.key/ca.crt im State-Dir sicher (siehe ensure_certs); "dry" aendert nichts (intern: 0 da, 2 fehlen aber Weg da, 1 fehlen ohne Weg).
# status : schreibt $TMPD/mibr-connect.status (state/server/registration/error) und gibt es aus. Aendert nichts.
# Regeln: Logs/Backups/Marker NUR auf der SD ($SD/mibr-connect). Kein Neustart. mount -uw nur kurz je Schreibvorgang, danach mount -ur.
#   Kein grep -A, tr, wc, printf. awk = /mnt/app/armle/usr/bin/awk. Hosts-Umleitung nur bei laufwilligem lokalem Server (Aussperrschutz).
# Options-Schluessel (options.conf, MIBR_OPTIONS/1, zeilenweise key=value, Werte on|off):
#   telemetry_connect_server, connect_hosts, connect_nossl (fehlt = folgt telemetry_connect_server), connect_wizard_filter
# Rueckgabe apply: 0 = Sollzustand erreicht, 1 = Fehler (inkl. Zertifikate fehlen bei Server an, error=tls), 3 = hosts wartet auf Listener 127.0.0.1:443 (error=bind, Zeile NICHT gesetzt; spaeterer apply holt nach).
# Zertifikate (Server an): fehlen sie, in dieser Reihenfolge: (1) mibmqtt "connect-certs -dir <State-Dir>" (nur wenn die Usage des Binarys es nennt), (2) vorbereitete Dateien unter $SD/mibr-connect/certs-in/, sonst FEHLER.
#   openssl wird bewusst nicht benutzt: auf der MU1440 nicht belegt (nur libssl/libcrypto). Schluessel 600, nur im State-Dir auf der SD, nie im Log.
# Listener-Pruefung: netstat -an (Muster wie mibr-streetview.ksh, Zeile 127.0.0.1.443 ... LISTEN); ohne netstat die connectsrv-Statusdatei (listening=yes).
# Test-Overrides (nur Mock): CA_ROOT (Praefix fuer /mnt,/eso), CA_SD, CA_AWK, CA_SHA, CA_OPTIONS, CA_TMP, CA_STATEDIR (connectsrv-State),
#   CA_NETSTAT, CA_MIBMQTT, CA_CERTSRC, CA_WAIT (Sekunden Wartezeit auf den Listener, Standard 20), CA_PORT
PATH=/bin:/usr/bin:/sbin:/usr/sbin:/proc/boot:/mnt/app/armle/bin:/mnt/app/armle/sbin:/mnt/app/armle/usr/bin:/mnt/app/armle/usr/sbin:$PATH
export PATH

R="${CA_ROOT:-}"
SD="${CA_SD:-/fs/sda0}"
AWK="${CA_AWK:-/mnt/app/armle/usr/bin/awk}"
SHA="${CA_SHA:-/fs/sda0/esd/isotx2-gate/sha256sum}"
OPTF="${CA_OPTIONS:-$SD/mibr-config/options.conf}"
TMPD="${CA_TMP:-/tmp}"
NETSTAT="${CA_NETSTAT:-netstat}"
PORT="${CA_PORT:-443}"
WAIT="${CA_WAIT:-20}"
MIBMQTT="${CA_MIBMQTT:-}"
CSTATE="${CA_STATEDIR:-$SD/mib-telemetry/state/connect}"
WORK="$SD/mibr-connect"
BK="$WORK/backup"
CERTSRC="${CA_CERTSRC:-$WORK/certs-in}"
CERTFILES="server.crt server.key ca.crt"
MK="$WORK/state"
LOG="$WORK/connect-apply.log"
HOSTS="$R/mnt/system/etc/hosts"
FLAG="$R/eso/hmi/no-ssl-cert-check"
WFILE="$R/mnt/app/root/mibr/config/features/connect-wizard-filter.conf"
WMAGIC="MIBR_CONNECT_WIZARD_FILTER/1"
HOSTLINE="127.0.0.1 er-mib2high-mbbservices.audi-connect.de # MIBR-CONNECT-LOCAL"
TAG="MIBR-CONNECT-LOCAL"
STATUSF="$TMPD/mibr-connect.status"
RESTARTF="$TMPD/mibr-connect.restart-needed"

CHANGED=""
mkdir -p "$WORK" "$BK" "$MK" 2>/dev/null
# the unit has no date binary (car test beta10): a time stamp only where one exists
stamp() { if whence date >/dev/null 2>&1; then date '+%Y-%m-%d %H:%M:%S'; else print -r -- "ohne-Uhr"; fi; }
say() { print -r -- "$*"; print -r -- "$*" >> "$LOG" 2>/dev/null; }
RW_OPEN=""
rorestore() { for m in $RW_OPEN; do sync; mount -ur "$m" && say "mount -ur $m (wiederhergestellt)" || say "WARNUNG: mount -ur $m fehlgeschlagen"; done; RW_OPEN=""; }
die() { say "FEHLER: $*"; rorestore; exit 1; }
trap 'rorestore' EXIT
rwopen() { mount -uw "$1" || die "mount -uw $1 fehlgeschlagen"; RW_OPEN="$RW_OPEN $1"; say "mount -uw $1"; }

hashof() {
  if [ -x "$SHA" ]; then "$SHA" "$1" 2>/dev/null | $AWK '{print $1}'
  else print -r -- NOSHA; fi
}

# opt <key> <default>: letzter Wert des Schluessels; nur on|off gueltig, sonst Default. Nie mehr als den Wert ausgeben.
opt() {
  v=""
  [ -f "$OPTF" ] && v=$($AWK -F= -v k="$1" '{ sub(/\r$/, "") } $1 == k { v = $2 } END { print v }' "$OPTF")
  case $v in on|off) print -r -- "$v" ;; *) print -r -- "$2" ;; esac
}
opt_present() { [ -f "$OPTF" ] && [ "$($AWK -F= -v k="$1" '{ sub(/\r$/, "") } $1 == k { n++ } END { print n + 0 }' "$OPTF")" != 0 ]; }

hosts_count() { [ -f "$HOSTS" ] && $AWK -v t="$TAG" 'index($0, t) { n++ } END { print n + 0 }' "$HOSTS" || print 0; }
note_change() { CHANGED="$CHANGED $1"; }

# ---- Zertifikate (connectsrv startet ohne server.crt/server.key/ca.crt im State-Dir nie) ---------------------------
certs_ok() { for f in $CERTFILES; do [ -s "$CSTATE/$f" ] || return 1; done; return 0; }
BIN_FLASH=${MIBR_TELEMETRY_BIN_FLASH:-${MIBR_ROOT:-/mnt/app/root/mibr}/telemetry/bin/mibmqtt}
mibmqtt_bin() {
  for b in "$MIBMQTT" "$BIN_FLASH" "$SD/mib-telemetry/bin/mibmqtt"; do
    [ -n "$b" ] && [ -x "$b" ] && { print -r -- "$b"; return 0; }
  done
  return 1
}
# Faehigkeit ohne Seiteneffekt: nur wenn die Usage (Aufruf ohne Argument, rc 2) "connect-certs" nennt
mibmqtt_cap() { "$1" 2>&1 </dev/null | $AWK 'index($0, "connect-certs") { f = 1 } END { exit !f }'; }
staged_ok() { for f in $CERTFILES; do [ -s "$CERTSRC/$f" ] || return 1; done; return 0; }
# ensure_certs gen|dry: 0 = vorhanden/erzeugt, 1 = fehlt ohne Weg bzw. Erzeugen gescheitert, 2 = (nur dry) fehlt, Weg vorhanden
ensure_certs() {
  certs_ok && return 0
  route=""
  mb=$(mibmqtt_bin) && mibmqtt_cap "$mb" && route=mibmqtt
  [ -z "$route" ] && staged_ok && route=staged
  if [ -z "$route" ]; then
    say "Zertifikate: fehlen in $CSTATE und kein Erzeugungsweg (mibmqtt ohne connect-certs, nichts unter $CERTSRC; auf der MU1440 ist kein Zertifikatswerkzeug belegt)"
    return 1
  fi
  if [ "$1" = dry ]; then say "Zertifikate: fehlen in $CSTATE, Erzeugungsweg: $route (apply/certs erzeugt)"; return 2; fi
  mkdir -p "$CSTATE" || { say "Zertifikate: State-Dir $CSTATE nicht anlegbar"; return 1; }
  case $route in
    mibmqtt)
      "$mb" connect-certs -dir "$CSTATE" >/dev/null 2>&1; say "Zertifikate: mibmqtt connect-certs rc=$?" ;;
    staged)
      for f in $CERTFILES; do cp "$CERTSRC/$f" "$CSTATE/$f.new" && mv "$CSTATE/$f.new" "$CSTATE/$f" || { rm -f "$CSTATE/$f.new"; say "Zertifikate: Kopieren von $f fehlgeschlagen"; return 1; }; done
      say "Zertifikate: aus $CERTSRC uebernommen" ;;
  esac
  [ -f "$CSTATE/server.key" ] && chmod 600 "$CSTATE/server.key"
  certs_ok || { say "Zertifikate: nach Erzeugen ($route) weiter unvollstaendig in $CSTATE"; return 1; }
  say "Zertifikate: bereit (Weg $route, server.key 600, Inhalt nie im Log)"
  return 0
}
do_certs() {
  srv=$(opt telemetry_connect_server off)
  if [ "$srv" != on ]; then say "certs: Server aus - nichts zu tun"; return 0; fi
  ensure_certs "${1:-gen}"
  rc=$?
  [ $rc = 1 ] && return 1
  return 0
}

# ---- Listener 127.0.0.1:PORT --------------------------------------------------------------------------------------
listener_up() {
  if command -v "$NETSTAT" >/dev/null 2>&1; then
    n=$("$NETSTAT" -an 2>/dev/null | $AWK -v p="127.0.0.1.$PORT" '/LISTEN/ { for (i = 1; i <= NF; i++) if ($i == p) n++ } END { print n + 0 }')
    [ "$n" != 0 ]; return
  fi
  [ "$(kv listening)" = yes ]
}
wait_listener() {  # wartet bis WAIT Sekunden; 0 = belegt
  i=0
  while :; do
    listener_up && return 0
    [ "$i" -ge "$WAIT" ] && return 1
    sleep 1; i=$((i + 1))
  done
}

# ---- hosts -------------------------------------------------------------------------------------------------------
hosts_set() {  # $1 on|off
  [ -f "$HOSTS" ] || { say "hosts: $HOSTS fehlt - uebersprungen"; return 0; }
  cnt=$(hosts_count)
  if [ "$1" = on ]; then
    if [ "$cnt" = 1 ]; then say "hosts: Zeile schon da (ok)"; return 0; fi
    if [ ! -f "$BK/hosts.orig" ]; then
      cp "$HOSTS" "$BK/hosts.orig" || die "Backup hosts nach SD fehlgeschlagen"
      [ "$(hashof "$BK/hosts.orig")" = "$(hashof "$HOSTS")" ] || die "Backup hosts: Hash weicht ab"
      say "Backup: $BK/hosts.orig"
    fi
    # eine Zeile genau: bestehende (auch doppelte) eigene Zeilen raus, dann eine anhaengen
    $AWK -v t="$TAG" '!index($0, t)' "$HOSTS" > "$WORK/hosts.new" || die "awk hosts"
    print -r -- "$HOSTLINE" >> "$WORK/hosts.new"
    rwopen "$R/mnt/system"
    cp "$WORK/hosts.new" "$HOSTS" || die "hosts schreiben"
    sync
    [ "$(hosts_count)" = 1 ] || die "hosts-Zeile nicht verifizierbar"
    rorestore
    rm -f "$WORK/hosts.new"
    print -r -- done > "$MK/hosts-installed"
    say "hosts: Zeile gesetzt"; note_change hosts
  else
    if [ "$cnt" = 0 ]; then say "hosts: keine eigene Zeile (ok)"; rm -f "$MK/hosts-installed"; return 0; fi
    $AWK -v t="$TAG" '!index($0, t)' "$HOSTS" > "$WORK/hosts.new" || die "awk hosts"
    rwopen "$R/mnt/system"
    cp "$WORK/hosts.new" "$HOSTS" || die "hosts schreiben"
    sync
    [ "$(hosts_count)" = 0 ] || die "hosts-Zeile nicht entfernt"
    rorestore
    rm -f "$WORK/hosts.new" "$MK/hosts-installed"
    if [ -f "$BK/hosts.orig" ] && [ "$(hashof "$HOSTS")" = "$(hashof "$BK/hosts.orig")" ]; then say "hosts: Zeile entfernt, identisch zum Backup"; else say "hosts: Zeile entfernt (Rest weicht vom Backup ab: Hinweis)"; fi
    note_change hosts
  fi
}

# ---- Flag /eso/hmi/no-ssl-cert-check -----------------------------------------------------------------------------
flag_set() {  # $1 on|off
  if [ "$1" = on ]; then
    if [ -f "$FLAG" ]; then
      [ -f "$MK/noverify" ] || { print -r -- preexisting > "$MK/noverify"; say "Flag: bestand schon vorher (nicht von uns), wird nie entfernt"; }
      say "Flag: vorhanden (ok)"; return 0
    fi
    rwopen "$R/mnt/app"
    : > "$FLAG" || die "Flag anlegen"
    sync
    rorestore
    print -r -- created > "$MK/noverify"
    say "Flag: angelegt (wirkt nach Neustart der Java-Seite)"; note_change flag
  else
    if [ ! -f "$FLAG" ]; then say "Flag: nicht vorhanden (ok)"; rm -f "$MK/noverify"; return 0; fi
    if [ "$(cat "$MK/noverify" 2>/dev/null)" = created ]; then
      rwopen "$R/mnt/app"
      rm -f "$FLAG" || die "Flag entfernen"
      sync
      rorestore
      rm -f "$MK/noverify"
      say "Flag: entfernt"; note_change flag
    else
      say "Flag: nicht von diesem Modul angelegt - bleibt (manuell pruefen)"
    fi
  fi
}

# ---- Wizard-Filter-Datei (Gate v2d4 liest sie Flash-seitig; Quelle der Wahrheit = options.conf) -------------------
wizard_set() {  # $1 on|off
  if [ "$1" = on ]; then
    l=""; [ -f "$WFILE" ] && read l < "$WFILE"
    if [ "$l" = "$WMAGIC" ]; then say "Wizard-Filter: Datei schon da (ok)"; return 0; fi
    rwopen "$R/mnt/app"
    mkdir -p "${WFILE%/*}" 2>/dev/null
    print -r -- "$WMAGIC" > "$WFILE" || die "Wizard-Filter-Datei schreiben"
    sync
    rorestore
    say "Wizard-Filter: Datei angelegt (wirkt ab naechstem Statuswechsel, sicher nach Neustart)"; note_change wizard
  else
    if [ ! -f "$WFILE" ]; then say "Wizard-Filter: Datei nicht vorhanden (ok)"; return 0; fi
    rwopen "$R/mnt/app"
    rm -f "$WFILE" || die "Wizard-Filter-Datei entfernen"
    sync
    rorestore
    say "Wizard-Filter: Datei entfernt (OEM-Verhalten)"; note_change wizard
  fi
}

# nav_destinations_ha (beta10.2): option -> features file read by MIBR-NavZiele every 15 s (live, no restart). Only an existing option is
# mirrored; a missing option leaves the file alone (missing file = off). The other keys of the file (order_prefix, max_jobs_per_cycle,
# backup_paths) survive.
NDFILE="$R/mnt/app/root/mibr/config/features/nav-destinations-ha.conf"
NDMAGIC="MIBR_NAV_DESTINATIONS_HA/1"
navdest_set() {  # $1 on|off
  cur=""; ndrest=""
  if [ -f "$NDFILE" ]; then
    while IFS= read -r l || [ -n "$l" ]; do
      case "$l" in "$NDMAGIC"|revision=*) ;; value=*) cur=${l#value=} ;; *) ndrest="$ndrest$l
" ;; esac
    done < "$NDFILE"
  fi
  if [ "$cur" = "$1" ]; then say "Navi-Ziele HA: Datei schon $1 (ok)"; return 0; fi
  if [ -z "$cur" ] && [ "$1" = off ] && [ ! -f "$NDFILE" ]; then say "Navi-Ziele HA: aus, keine Datei (ok)"; return 0; fi
  [ -n "$ndrest" ] || ndrest="order_prefix=on
max_jobs_per_cycle=5
"
  rwopen "$R/mnt/app"
  mkdir -p "${NDFILE%/*}" 2>/dev/null
  { print -r -- "$NDMAGIC"; print -r -- "revision=1"; print -r -- "value=$1"; print -rn -- "$ndrest"; } > "$NDFILE.new" || die "Navi-Ziele-Datei schreiben"
  { mv "$NDFILE.new" "$NDFILE" 2>/dev/null || { cat "$NDFILE.new" > "$NDFILE"; rm -f "$NDFILE.new"; }; }
  sync
  rorestore
  say "Navi-Ziele HA: Datei value=$1 (wirkt ohne Neustart, nur mit Gate-Starter)"
}

restart_hint() {
  if [ -n "$CHANGED" ]; then
    print -r -- "pending=yes" > "$RESTARTF"; print -r -- "changed=$CHANGED" >> "$RESTARTF"
    say "Neustart noetig fuer:$CHANGED (kein Neustart durch dieses Skript)"
  fi
}

do_apply() {
  say "== apply $(stamp) options=$OPTF"
  srv=$(opt telemetry_connect_server off)
  hst=$(opt connect_hosts off)
  # beta10.3: key unset = follows the local server (the real registration wizard cannot complete against it); an explicit value always wins
  if opt_present connect_wizard_filter; then wiz=$(opt connect_wizard_filter off); else wiz=$srv; fi
  if opt_present connect_nossl; then nsl=$(opt connect_nossl off); else nsl=$srv; fi
  killf=no; [ -f "$CSTATE/disable" ] && killf=yes
  say "Soll: server=$srv hosts=$hst nossl=$nsl wizard=$wiz kill=$killf"
  # Aussperrschutz: Umleitung auf 127.0.0.1 nur, wenn der lokale Server laufen soll und nicht per Kill-Datei gestoppt ist
  if [ "$hst" = on ] && { [ "$srv" != on ] || [ $killf = yes ]; }; then
    say "WARNUNG: connect_hosts=on ohne laufenden lokalen Server (server=$srv kill=$killf) - Umleitung wird NICHT gesetzt (bzw. entfernt)"
    hst=off
  fi
  # Zertifikate: ohne sie startet connectsrv nie -> keine Umleitung; Flag und Wizard-Filter bleiben wie konfiguriert
  certfail=0; nolisten=0
  if [ "$srv" = on ] && [ $killf = no ]; then
    ensure_certs gen || certfail=1
  fi
  if [ "$hst" = on ] && [ $certfail = 1 ]; then
    say "WARNUNG: connect_hosts=on, aber Zertifikate fehlen (error=tls) - Umleitung wird NICHT gesetzt (bzw. entfernt)"
    hst=off
  fi
  # Listener-Sicherheitsnetz: Umleitung auf 127.0.0.1 nur, wenn dort wirklich etwas lauscht (bis WAIT s, Boot-Reihenfolge)
  if [ "$hst" = on ]; then
    if ! wait_listener; then
      say "WARNUNG: connect_hosts=on, aber kein Listener auf 127.0.0.1:$PORT (nach ${WAIT}s, error=bind) - Umleitung wird NICHT gesetzt (bzw. entfernt); spaeterer apply holt nach"
      hst=off; nolisten=1
    fi
  fi
  hosts_set $hst
  flag_set $nsl
  wizard_set $wiz
  if opt_present nav_destinations_ha; then ndh=$(opt nav_destinations_ha off); case $ndh in on|off) navdest_set $ndh ;; esac; fi
  restart_hint
  do_status >/dev/null 2>&1
  say "apply fertig"
  [ $certfail = 1 ] && exit 1
  [ $nolisten = 1 ] && exit 3
  return 0
}

do_off() {
  say "== off $(stamp) (Rollback-Teil 1, Reihenfolge: hosts, Flag, Wizard-Filter)"
  hosts_set off
  flag_set off
  wizard_set off
  restart_hint
  say "off fertig. Zusaetzlich telemetry_connect_server=off in options.conf (Menue/Konfigurator)"
}

# state: ok | off | error; server: off|on|killed|listening; registration: unknown|registered|waiting; error: none|tls|bind|err16|other
kv() {  # $1 key aus connectsrv-Statusdatei (nur Werte aus fester Menge werden uebernommen, nie Rohtext)
  [ -f "$CSTATE/status" ] && $AWK -F= -v k="$1" '{ sub(/\r$/, "") } $1 == k { v = $2 } END { print v }' "$CSTATE/status"
}
do_status() {
  srv=$(opt telemetry_connect_server off)
  server=off; [ "$srv" = on ] && server=on
  [ -f "$CSTATE/disable" ] && server=killed
  reg=unknown; err=none; state=NA
  # F9 (beta10.1): the page row "Neustart noetig" reads this key; set while a hosts/flag/wizard change waits for a restart (file lives in /tmp, gone after the reboot)
  rst=no; [ -f "$RESTARTF" ] && rst=yes
  if [ "$server" = on ]; then
    state=OK
    listener_up && server=listening
    case $(kv registered) in yes) reg=registered ;; no) reg=waiting ;; esac
    case $(kv last_error) in ''|none) ;; tls) err=tls ;; bind) err=bind ;; err16) err=err16 ;; *) err=other ;; esac
    if [ "$err" = none ]; then
      if ! certs_ok; then err=tls
      elif ! listener_up; then err=bind; fi
    fi
    [ "$err" = none ] || state=ERROR
  fi
  # beta10.3 boot race: hosts=pending = the redirect is wanted (server on, connect_hosts=on, no kill file, certificates present) but the line is not
  # set; the supervisor (mibr-telemetry connect_tick) then runs "apply nowait" until the listener is up and the line is set, also when no
  # error=bind was recorded (listener came up between two apply runs). set = line present, off = not wanted, nocerts = wanted but certificates missing.
  hk=off
  if [ "$srv" = on ] && [ ! -f "$CSTATE/disable" ] && [ "$(opt connect_hosts off)" = on ]; then
    if [ "$(hosts_count)" != 0 ]; then hk=set; elif certs_ok; then hk=pending; else hk=nocerts; fi
  fi
  { print -r -- "state=$state"; print -r -- "server=$server"; print -r -- "registration=$reg"; print -r -- "error=$err"; print -r -- "restart=$rst"; print -r -- "hosts=$hk"
    # lines of other writers (mibmqtt: google=, here=, fuel=) survive the rewrite
    if [ -f "$STATUSF" ]; then
      while IFS= read -r l; do case "$l" in google=*|here=*|fuel=*) print -r -- "$l";; esac; done < "$STATUSF"
    fi; } > "$STATUSF.tmp" && { mv "$STATUSF.tmp" "$STATUSF" 2>/dev/null || { cat "$STATUSF.tmp" > "$STATUSF"; rm -f "$STATUSF.tmp"; }; }   # MMX /tmp is /dev/shmem: no rename
  say "status: state=$state server=$server registration=$reg error=$err hosts=$hk"
  if [ "$(hosts_count)" != 0 ] && ! listener_up; then say "WARNUNG: hosts-Zeile gesetzt, aber kein Listener auf 127.0.0.1:$PORT - naechster apply entfernt sie"; fi
  say "hosts-Zeile: $(hosts_count)x  Flag: $([ -f "$FLAG" ] && print ja || print nein) ($(cat "$MK/noverify" 2>/dev/null))  Wizard-Datei: $([ -f "$WFILE" ] && print ja || print nein)"
}

case $1 in
  apply) [ "$2" = nowait ] && WAIT=0; do_apply ;;
  certs) do_certs "$2" ;;
  off) do_off ;;
  status) do_status ;;
  *) print -r -- "Aufruf: $0 apply [nowait]|off|status|certs [dry]"; exit 2 ;;
esac
