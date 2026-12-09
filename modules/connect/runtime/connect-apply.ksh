#!/bin/ksh
# connect-apply.ksh - Options-Anwender des Connect-Moduls (Hook fuer den bestehenden Supervisor, kein eigenes Bootskript)
#   connect-apply.ksh apply | off | status
# apply  : liest options.conf (SD) und bringt hosts-Zeile, Flag /eso/hmi/no-ssl-cert-check und Wizard-Filter-Datei auf den Sollzustand. Idempotent.
# off    : Sollzustand "alles aus" (Rollback-Teil 1), unabhaengig von options.conf. Entfernt nur, was dieses Modul angelegt hat.
# status : schreibt $TMPD/mibr-connect.status (state/server/registration/error) und gibt es aus. Aendert nichts.
# Regeln: Logs/Backups/Marker NUR auf der SD ($SD/mibr-connect). Kein Neustart. mount -uw nur kurz je Schreibvorgang, danach mount -ur.
#   Kein grep -A, tr, wc, printf. awk = /mnt/app/armle/usr/bin/awk. Hosts-Umleitung nur bei laufwilligem lokalem Server (Aussperrschutz).
# Options-Schluessel (options.conf, MIBR_OPTIONS/1, zeilenweise key=value, Werte on|off):
#   telemetry_connect_server, connect_hosts, connect_nossl (fehlt = folgt telemetry_connect_server), connect_wizard_filter
# Test-Overrides (nur Mock): CA_ROOT (Praefix fuer /mnt,/eso), CA_SD, CA_AWK, CA_SHA, CA_OPTIONS, CA_TMP, CA_STATEDIR (connectsrv-State)
PATH=/bin:/usr/bin:/sbin:/usr/sbin:/proc/boot:/mnt/app/armle/bin:/mnt/app/armle/sbin:/mnt/app/armle/usr/bin:/mnt/app/armle/usr/sbin:$PATH
export PATH

R="${CA_ROOT:-}"
SD="${CA_SD:-/fs/sda0}"
AWK="${CA_AWK:-/mnt/app/armle/usr/bin/awk}"
SHA="${CA_SHA:-/fs/sda0/esd/isotx2-gate/sha256sum}"
OPTF="${CA_OPTIONS:-$SD/mibr-config/options.conf}"
TMPD="${CA_TMP:-/tmp}"
CSTATE="${CA_STATEDIR:-$SD/mib-telemetry/state/connect}"
WORK="$SD/mibr-connect"
BK="$WORK/backup"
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
  wiz=$(opt connect_wizard_filter off)
  if opt_present connect_nossl; then nsl=$(opt connect_nossl off); else nsl=$srv; fi
  killf=no; [ -f "$CSTATE/disable" ] && killf=yes
  say "Soll: server=$srv hosts=$hst nossl=$nsl wizard=$wiz kill=$killf"
  # Aussperrschutz: Umleitung auf 127.0.0.1 nur, wenn der lokale Server laufen soll und nicht per Kill-Datei gestoppt ist
  if [ "$hst" = on ] && { [ "$srv" != on ] || [ $killf = yes ]; }; then
    say "WARNUNG: connect_hosts=on ohne laufenden lokalen Server (server=$srv kill=$killf) - Umleitung wird NICHT gesetzt (bzw. entfernt)"
    hst=off
  fi
  hosts_set $hst
  flag_set $nsl
  wizard_set $wiz
  if opt_present nav_destinations_ha; then ndh=$(opt nav_destinations_ha off); case $ndh in on|off) navdest_set $ndh ;; esac; fi
  restart_hint
  do_status >/dev/null 2>&1
  say "apply fertig"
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
    case $(kv listening) in yes) server=listening ;; esac
    case $(kv registered) in yes) reg=registered ;; no) reg=waiting ;; esac
    case $(kv last_error) in ''|none) ;; tls) err=tls ;; bind) err=bind ;; err16) err=err16 ;; *) err=other ;; esac
    [ "$err" = none ] || state=ERROR
  fi
  { print -r -- "state=$state"; print -r -- "server=$server"; print -r -- "registration=$reg"; print -r -- "error=$err"; print -r -- "restart=$rst"
    # lines of other writers (mibmqtt: google=, here=, fuel=) survive the rewrite
    if [ -f "$STATUSF" ]; then
      while IFS= read -r l; do case "$l" in google=*|here=*|fuel=*) print -r -- "$l";; esac; done < "$STATUSF"
    fi; } > "$STATUSF.tmp" && { mv "$STATUSF.tmp" "$STATUSF" 2>/dev/null || { cat "$STATUSF.tmp" > "$STATUSF"; rm -f "$STATUSF.tmp"; }; }   # MMX /tmp is /dev/shmem: no rename
  say "status: state=$state server=$server registration=$reg error=$err"
  say "hosts-Zeile: $(hosts_count)x  Flag: $([ -f "$FLAG" ] && print ja || print nein) ($(cat "$MK/noverify" 2>/dev/null))  Wizard-Datei: $([ -f "$WFILE" ] && print ja || print nein)"
}

case $1 in
  apply) do_apply ;;
  off) do_off ;;
  status) do_status ;;
  *) print -r -- "Aufruf: $0 apply|off|status"; exit 2 ;;
esac
