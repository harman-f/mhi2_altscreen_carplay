#!/bin/ksh
# Street-View-URL-Patch MU1440 P4526 (PRIVATE, nicht veroeffentlichen). Offline gebaut, auf der Unit noch NICHT gelaufen.
# Aufruf auf der MMX:  ksh /fs/sda0/mibr-svpatch/sv-binpatch.ksh check|install|rollback|status
#
# Belegt 2026-12-08: /mnt/app/streetview ist ein Symlink -> /mnt/app/streetview.factory (OEM-Verzeichnis), /streetview -> /mnt/app/streetview.
# Der Launcher startet /mnt/app/streetview/streetview und setzt bei einer Crash-Schleife selbst zurueck:
#   mount -u /mnt/app; rm /mnt/app/streetview; ln -s /mnt/app/streetview.factory /mnt/app/streetview; mount -ru /mnt/app
# Darum wird das OEM-Verzeichnis NICHT angefasst: install legt /mnt/app/streetview.mibr an (gepatchtes streetview + Symlinks auf
# res, streetview.cfg, streetview_launcher der Factory) und biegt nur den Symlink um. Reset durch den Launcher = automatisch Original.
# Kein /etc/hosts-Eingriff. Original-Binary und alter Symlink-Stand werden auf der SD gesichert. Danach Neustart noetig.
PATH=/bin:/usr/bin:/sbin:/usr/sbin:/proc/boot:/mnt/app/armle/bin:/mnt/app/armle/sbin:/mnt/app/armle/usr/bin:/mnt/app/armle/usr/sbin
LD_LIBRARY_PATH=/lib:/eso/lib:/mnt/app/usr/lib:/mnt/app/armle/lib:/mnt/app/armle/lib/dll:/mnt/app/armle/usr/lib
export PATH LD_LIBRARY_PATH
unset LD_PRELOAD

SD=/fs/sda0
PKG=$SD/mibr-streetview
STATE=$PKG/state
LOG=$PKG/sv-binpatch.log
AWK=/mnt/app/armle/usr/bin/awk
SHABIN=$SD/esd/isotx2-gate/sha256sum
SRCBIN=$PKG/streetview.patched
FACT=/mnt/app/streetview.factory
LINK=/mnt/app/streetview
NEWD=/mnt/app/streetview.mibr
FACTSHA=4c83295806e6abba875c2c10815cbb3f8c4a160fc4741ad10ce1afeed8597e14
PATSIZE=1116388
PATSHA=ba66f583185e3b3fee0a0823efdd7eca8e14ea8f461f1ef01628f820bb960a8d
PORT=8181
RESTART="sync; sync; on -f rcc /usr/apps/mib2_ioc_flash reboot"

log(){ print -r -- "$*"; print -r -- "$*" >> "$LOG"; }
die(){ log "FEHLER: $*"; mount -ur /mnt/app 2>/dev/null; exit 1; }
sd_rw(){ mount -uw $SD || die "SD nicht schreibbar"; mkdir -p $STATE 2>/dev/null; : >> "$LOG" || die "Log auf SD nicht schreibbar"; }
fsize(){ ls -lL "$1" 2>/dev/null | $AWK '{print $5}'; }
shaof(){ $SHABIN "$1" | $AWK '{print $1}'; }
linkof(){ ls -ld "$1" 2>/dev/null | $AWK '/^l/ {print $NF}'; }

check(){
  log "== check"
  [ -x $AWK ] || die "awk fehlt ($AWK)"
  [ -x $SHABIN ] || die "SHA-Werkzeug fehlt ($SHABIN), fail-closed"
  whence ln >/dev/null || die "ln fehlt"
  [ -f $SRCBIN ] || die "Paket-Binary fehlt: $SRCBIN"
  [ "$(fsize $SRCBIN)" = "$PATSIZE" ] || die "Paket-Binary Groesse falsch"
  [ "$(shaof $SRCBIN)" = "$PATSHA" ] || die "Paket-Binary SHA256 falsch"
  [ -f $FACT/streetview ] || die "$FACT/streetview fehlt"
  [ "$(shaof $FACT/streetview)" = "$FACTSHA" ] || die "Factory-streetview ist nicht P4526 4c832958 - Patch passt nicht"
  for f in res streetview.cfg streetview_launcher; do [ -e $FACT/$f ] || die "$FACT/$f fehlt"; done
  t=$(linkof $LINK)
  [ -n "$t" ] || die "$LINK ist kein Symlink (unerwartet, Abbruch)"
  case $t in $FACT|$NEWD) log "Symlink: $LINK -> $t";; *) die "Symlink zeigt auf unerwartetes Ziel: $t";; esac
  df -k /mnt/app 2>/dev/null | $AWK 'END{print "  /mnt/app frei (kB): " $4; if ($4 < 4096) exit 1}' || die "zu wenig Platz auf /mnt/app"
  n=$(netstat -an 2>/dev/null | grep -c "127.0.0.1.$PORT .*LISTEN")
  log "Port $PORT: $n LISTEN-Zeile(n) (1 = mibmqtt streetview laeuft, 0 = Schalter aus oder mibmqtt alt)"
  log "check OK"
}

restore_link(){ # Ziel
  rm -f $LINK; ln -s "$1" $LINK
}

install(){
  sd_rw; check
  [ -f $STATE/installed ] && die "schon installiert (erst rollback)"
  t=$(linkof $LINK)
  [ "$t" = "$FACT" ] || die "Symlink zeigt nicht auf Factory ($t)"
  print -r -- "$t" > $STATE/link-target
  cp $FACT/streetview $STATE/streetview.factory || die "Sicherung auf SD"
  [ "$(shaof $STATE/streetview.factory)" = "$FACTSHA" ] || die "Sicherung weicht ab"
  sync
  mount -uw /mnt/app || die "mount -uw /mnt/app"
  [ -e $NEWD ] && { mount -ur /mnt/app; die "$NEWD existiert schon (Rest eines alten Laufs? erst rollback)"; }
  mkdir $NEWD || die "mkdir $NEWD"
  : > $STATE/newd-created
  cp $SRCBIN $NEWD/streetview.new || die "Binary kopieren"
  [ "$(shaof $NEWD/streetview.new)" = "$PATSHA" ] || die "Binary auf Flash: SHA falsch"
  mv $NEWD/streetview.new $NEWD/streetview || die "mv"
  chmod 755 $NEWD/streetview
  for f in res streetview.cfg streetview_launcher; do ln -s $FACT/$f $NEWD/$f || die "ln $f"; done
  restore_link $NEWD
  if [ "$(linkof $LINK)" != "$NEWD" ]; then restore_link $FACT; die "Symlink umbiegen fehlgeschlagen, Factory-Link wiederhergestellt"; fi
  mount -ur /mnt/app
  : > $STATE/installed
  sync
  log "install fertig: $(ls -ld $LINK)"
  log "Jetzt voller Neustart: $RESTART"
}

rollback(){
  sd_rw
  log "== rollback"
  mount -uw /mnt/app || die "mount -uw /mnt/app"
  restore_link $FACT
  [ "$(linkof $LINK)" = "$FACT" ] || die "Factory-Link nicht gesetzt"
  if [ -d $NEWD ] && [ -f $STATE/newd-created ]; then
    rm -f $NEWD/streetview $NEWD/streetview.new $NEWD/res $NEWD/streetview.cfg $NEWD/streetview_launcher
    rmdir $NEWD || log "WARNUNG: $NEWD nicht leer, bleibt stehen"
  fi
  mount -ur /mnt/app
  rm -f $STATE/installed $STATE/newd-created
  sync
  log "rollback fertig: $(ls -ld $LINK). Jetzt voller Neustart: $RESTART"
}

status(){
  log "== status"
  t=$(linkof $LINK)
  log "installed: $([ -f $STATE/installed ] && print ja || print nein)  Symlink: $LINK -> $t"
  [ -f $NEWD/streetview ] && log "  $NEWD/streetview sha $(shaof $NEWD/streetview) (soll $PATSHA)"
  if [ -f $STATE/installed ] && [ "$t" = "$FACT" ]; then
    log "  WARNUNG: installiert, aber Symlink zeigt auf Factory: der Launcher hat zurueckgesetzt (Crash-Schleife des gepatchten Binarys?)"
  fi
  log "  Port $PORT: $(netstat -an 2>/dev/null | grep -c "127.0.0.1.$PORT .*LISTEN") LISTEN-Zeile(n)"
  pidin -F '%a %N' 2>/dev/null | grep -i streetview | while read l; do log "  Prozess: $l"; done
}

case $1 in
  check) sd_rw; check ;;
  install) install ;;
  rollback) rollback ;;
  status) sd_rw; status ;;
  *) print -r -- "Aufruf: $0 check|install|rollback|status"; exit 2 ;;
esac
