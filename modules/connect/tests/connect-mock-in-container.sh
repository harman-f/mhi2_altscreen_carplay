set -u
# Mock-Test connect-apply.ksh + connect-module.ksh (mksh als ksh). Container: mibr-hosttest:latest (Ubuntu, mksh, mawk, python3, sha256sum).
# Mounts: /m = module/ (ro), /pay = packages/mibr-v2f1 (ro, echte JARs). Aufruf: run-tests.sh
PASS=0; FAIL=0; t(){ if eval "$2"; then PASS=$((PASS+1)); echo "PASS $1"; else FAIL=$((FAIL+1)); echo "FAIL $1"; fi; }
mkdir -p /t /usr/local/bin; cp -r /m/runtime /t/; sed -i 's/\r$//' /t/runtime/*.ksh
AP=/t/runtime/connect-apply.ksh; CMOD=/t/runtime/connect-module.ksh
# mount-Stub: protokolliert, aendert nichts
cat > /usr/local/bin/mount <<'M'
#!/bin/sh
echo "$*" >> /tmp/mount.log
exit 0
M
chmod +x /usr/local/bin/mount; for d in /bin /usr/bin /sbin /usr/sbin; do [ -e $d/mount ] && cp /usr/local/bin/mount $d/mount; done; export PATH=/usr/local/bin:$PATH
export CA_ROOT=/r CA_SD=/sd CA_AWK=$(command -v awk) CA_OPTIONS=/sd/mibr-config/options.conf CA_TMP=/tmp/ca CA_STATEDIR=/sd/mib-telemetry/state/connect
cat > /usr/local/bin/ns-stub <<'N'
#!/bin/sh
[ -f /tmp/ns.listen ] && echo "tcp        0      0  127.0.0.1.443          *.*                    LISTEN"
echo "tcp        0      0  127.0.0.1.8181         *.*                    LISTEN"
exit 0
N
chmod +x /usr/local/bin/ns-stub
export CA_NETSTAT=/usr/local/bin/ns-stub CA_WAIT=0 CA_CERTSRC=/sd/certs-in CA_MIBMQTT=/tmp/mibmqtt-stub
export CM_ROOT=/r CM_SD=/sd CM_AWK=$(command -v awk) CM_SHA=$(command -v sha256sum) CA_SHA=$(command -v sha256sum) CM_PKG=/sd/mibr-v2f1 CM_APPLY=/t/wrap-apply.ksh
reset(){ rm -rf /r /sd /tmp/ca /tmp/mount.log; mkdir -p /r/mnt/system/etc /r/eso/hmi /r/mnt/app/root/mibr/config/features /sd/mibr-config /tmp/ca /sd/mib-telemetry/state/connect; rm -f /tmp/mibmqtt-stub /tmp/mibmqtt-stub.args
  touch /tmp/ns.listen; for f in server.crt server.key ca.crt; do echo "FAKE-$f-PRIVKEYSECRET" > /sd/mib-telemetry/state/connect/$f; done
  printf '127.0.0.1 localhost\n198.51.100.10 er-mib2high-mbbservices.audi-connect.de\n' > /r/mnt/system/etc/hosts; : > /tmp/mount.log; H0=$(sha256sum < /r/mnt/system/etc/hosts)
  printf 'MIBR_OPTIONS/1\ntankerkoenig_api_key=secretkey123\ncrc32=00000000\n' > $CA_OPTIONS; }
opts(){ printf 'MIBR_OPTIONS/1\ntankerkoenig_api_key=secretkey123\n' > $CA_OPTIONS; for kv in "$@"; do echo "$kv" >> $CA_OPTIONS; done; echo crc32=00000000 >> $CA_OPTIONS; }
hc(){ awk 'index($0,"MIBR-CONNECT-LOCAL"){n++} END{print n+0}' /r/mnt/system/etc/hosts; }
uw(){ grep -c -e '-uw' /tmp/mount.log; }; ur(){ grep -c -e '-ur' /tmp/mount.log; }
snap(){ ( cd /r && find . -type f | sort | xargs sha256sum ) | sha256sum | cut -c1-64; }
WF=/r/mnt/app/root/mibr/config/features/connect-wizard-filter.conf; FL=/r/eso/hmi/no-ssl-cert-check

echo "## connect-apply"
reset; opts telemetry_connect_server=off connect_hosts=off connect_wizard_filter=off; S0=$(snap)
out=$(ksh $AP apply 2>&1); t "alles aus: rc0, nichts geaendert, kein mount-Aufruf, kein Restart-Hinweis" '[ $? = 0 ] && [ "$(snap)" = "$S0" ] && [ ! -s /tmp/mount.log ] && [ ! -f /tmp/ca/mibr-connect.restart-needed ]'
reset; S0=$(snap); ksh $AP apply >/dev/null 2>&1; t "options.conf ohne Connect-Schluessel: Defaults aus, nichts geaendert" '[ "$(snap)" = "$S0" ] && [ ! -s /tmp/mount.log ]'
rm -f $CA_OPTIONS; ksh $AP apply >/dev/null 2>&1; t "options.conf fehlt: Defaults aus, rc0" '[ $? = 0 ] && [ "$(snap)" = "$S0" ]'
reset; opts telemetry_connect_server=on; ksh $AP apply >/dev/null 2>&1
t "Server an, connect_nossl fehlt: Flag folgt dem Server (angelegt), Marker created auf SD" '[ -f $FL ] && [ "$(cat /sd/mibr-connect/state/noverify)" = created ]'
t "Server an, hosts aus: hosts unveraendert, connect_wizard_filter fehlt: Filter folgt dem Server (Datei angelegt)" '[ "$(sha256sum < /r/mnt/system/etc/hosts)" = "$H0" ] && [ -f $WF ]'
reset; opts telemetry_connect_server=on connect_wizard_filter=off; ksh $AP apply >/dev/null 2>&1
t "Server an, connect_wizard_filter=off ausdruecklich: Wizard-Datei fehlt (Wert gewinnt)" '[ ! -f $WF ]'
t "mount: jedes -uw hat ein -ur, letzter Aufruf ist -ur" '[ "$(uw)" = "$(ur)" ] && [ "$(uw)" -ge 1 ] && [ "$(tail -1 /tmp/mount.log | cut -d" " -f1)" = -ur ]'
t "Restart-Hinweis geschrieben (pending=yes)" 'grep -q pending=yes /tmp/ca/mibr-connect.restart-needed'
opts telemetry_connect_server=on connect_hosts=on; : > /tmp/mount.log; ksh $AP apply >/dev/null 2>&1
t "hosts an: genau eine Zeile, Rest unveraendert" '[ "$(hc)" = 1 ] && grep -q "^198.51.100.10 er-mib2high" /r/mnt/system/etc/hosts && grep -q "^127.0.0.1 localhost" /r/mnt/system/etc/hosts'
t "hosts-Backup auf SD = Original" '[ "$(sha256sum < /sd/mibr-connect/backup/hosts.orig)" = "$H0" ]'
t "mount fuer hosts auf /mnt/system, danach ro" 'grep -q "^-uw /r/mnt/system" /tmp/mount.log && grep -q "^-ur /r/mnt/system" /tmp/mount.log'
S1=$(snap); : > /tmp/mount.log; ksh $AP apply >/dev/null 2>&1; t "idempotent: zweiter Lauf aendert nichts, kein mount-Aufruf" '[ "$(snap)" = "$S1" ] && [ ! -s /tmp/mount.log ] && [ "$(hc)" = 1 ]'
printf '127.0.0.1 x # MIBR-CONNECT-LOCAL\n' >> /r/mnt/system/etc/hosts; ksh $AP apply >/dev/null 2>&1; t "doppelte eigene Zeile wird auf genau eine reduziert" '[ "$(hc)" = 1 ]'
opts telemetry_connect_server=on connect_hosts=on connect_wizard_filter=on; ksh $AP apply >/dev/null 2>&1
t "Wizard an: Datei mit Magic MIBR_CONNECT_WIZARD_FILTER/1 (SD-Option gespiegelt auf Flash)" '[ "$(cat $WF)" = MIBR_CONNECT_WIZARD_FILTER/1 ]'
S1=$(snap); ksh $AP apply >/dev/null 2>&1; t "Wizard idempotent" '[ "$(snap)" = "$S1" ]'
opts telemetry_connect_server=on connect_hosts=on connect_wizard_filter=off; ksh $AP apply >/dev/null 2>&1; t "Wizard aus: Datei entfernt" '[ ! -f $WF ]'
opts telemetry_connect_server=on connect_hosts=on connect_nossl=off; ksh $AP apply >/dev/null 2>&1; t "connect_nossl=off explizit: Flag (von uns) entfernt, Marker weg" '[ ! -f $FL ] && [ ! -f /sd/mibr-connect/state/noverify ]'
opts telemetry_connect_server=off connect_hosts=on; ksh $AP apply >/dev/null 2>&1; t "Aussperrschutz: hosts=on bei Server aus -> Zeile entfernt/nicht gesetzt, Hinweis im Log" '[ "$(hc)" = 0 ] && grep -q "WARNUNG: connect_hosts=on ohne laufenden" /sd/mibr-connect/connect-apply.log'
t "nach Entfernen: hosts identisch zum Original" '[ "$(sha256sum < /r/mnt/system/etc/hosts)" = "$H0" ]'
opts telemetry_connect_server=on connect_hosts=on; touch /sd/mib-telemetry/state/connect/disable; ksh $AP apply >/dev/null 2>&1; t "Kill-Datei vorhanden: hosts nicht gesetzt" '[ "$(hc)" = 0 ]'; rm -f /sd/mib-telemetry/state/connect/disable
reset; : > $FL; opts telemetry_connect_server=on; ksh $AP apply >/dev/null 2>&1; t "vorhandenes Fremd-Flag: Marker preexisting" '[ "$(cat /sd/mibr-connect/state/noverify)" = preexisting ]'
opts telemetry_connect_server=off; ksh $AP apply >/dev/null 2>&1; t "Fremd-Flag wird nie entfernt" '[ -f $FL ]'; ksh $AP off >/dev/null 2>&1; t "off: Fremd-Flag bleibt auch hier" '[ -f $FL ]'
reset; opts telemetry_connect_server=on connect_hosts=on connect_wizard_filter=on; ksh $AP apply >/dev/null 2>&1; ksh $AP off >/dev/null 2>&1
t "off: hosts = Original, Flag + Wizard-Datei weg, Marker weg" '[ "$(sha256sum < /r/mnt/system/etc/hosts)" = "$H0" ] && [ ! -f $FL ] && [ ! -f $WF ] && [ ! -f /sd/mibr-connect/state/noverify ]'
S1=$(snap); : > /tmp/mount.log; ksh $AP off >/dev/null 2>&1; t "off idempotent: kein Schreibzugriff, kein mount" '[ "$(snap)" = "$S1" ] && [ ! -s /tmp/mount.log ]'
reset; opts telemetry_connect_server=maybe connect_hosts=1 "connect_wizard_filter=ON"; S0=$(snap); ksh $AP apply >/dev/null 2>&1; t "ungueltige Werte (maybe/1/ON) = Default aus, nichts geaendert" '[ "$(snap)" = "$S0" ]'
printf 'MIBR_OPTIONS/1\r\ntelemetry_connect_server=on\r\ncrc32=0\r\n' > $CA_OPTIONS; ksh $AP apply >/dev/null 2>&1; t "CRLF in options.conf toleriert" '[ -f $FL ]'
reset; opts telemetry_connect_server=on connect_hosts=on; out=$(ksh $AP apply 2>&1); t "Schluessel/Fremdwerte tauchen weder in Ausgabe noch Log auf" '! echo "$out" | grep -q secretkey && ! grep -rq secretkey /sd/mibr-connect'
t "Logs/Backups/Marker nur unter /sd/mibr-connect (nichts Fremdes auf /r ausser Zielen)" '[ -z "$(find /r -type f ! -path "*/etc/hosts" ! -path "*/no-ssl-cert-check" ! -name "connect-wizard-filter.conf")" ]'
# status
reset; opts telemetry_connect_server=on; printf 'listening=yes\nregistered=yes\nlast_error=none\n' > /sd/mib-telemetry/state/connect/status; out=$(ksh $AP status 2>&1)
t "status: listening/registered/none -> state=OK" 'grep -q "^state=OK" /tmp/ca/mibr-connect.status && grep -q "^server=listening" /tmp/ca/mibr-connect.status && grep -q "^registration=registered" /tmp/ca/mibr-connect.status && grep -q "^error=none" /tmp/ca/mibr-connect.status'
printf 'listening=yes\nregistered=no\nlast_error=err16\n' > /sd/mib-telemetry/state/connect/status; ksh $AP status >/dev/null 2>&1; t "status: err16 -> state=ERROR, registration=waiting (kein Rohtext)" 'grep -q "^state=ERROR" /tmp/ca/mibr-connect.status && grep -q "^error=err16" /tmp/ca/mibr-connect.status && grep -q "^registration=waiting" /tmp/ca/mibr-connect.status'
printf 'last_error=VIN WVWZZZ12345 secret\n' > /sd/mib-telemetry/state/connect/status; ksh $AP status >/dev/null 2>&1; t "status: Fremdtext wird zu other, nie durchgereicht" 'grep -q "^error=other" /tmp/ca/mibr-connect.status && ! grep -q WVWZZZ /tmp/ca/mibr-connect.status'
opts telemetry_connect_server=off; ksh $AP status >/dev/null 2>&1; t "status Server aus: state=NA server=off" 'grep -q "^state=NA" /tmp/ca/mibr-connect.status && grep -q "^server=off" /tmp/ca/mibr-connect.status'
touch /sd/mib-telemetry/state/connect/disable; opts telemetry_connect_server=on; ksh $AP status >/dev/null 2>&1; t "status Kill-Datei: server=killed" 'grep -q "^server=killed" /tmp/ca/mibr-connect.status'
t "status aendert nichts an Zielen" '[ "$(sha256sum < /r/mnt/system/etc/hosts)" = "$H0" ] && [ ! -f $FL ]'

echo "## connect-apply: Zertifikate + Listener-Sicherheitsnetz"
CS=/sd/mib-telemetry/state/connect
rmcerts(){ rm -f $CS/server.crt $CS/server.key $CS/ca.crt; }
stub(){ cat > /tmp/mibmqtt-stub <<S
#!/bin/sh
if [ "\$1" = connect-certs ] && [ "\$2" = -dir ]; then
  echo "\$*" > /tmp/mibmqtt-stub.args; for f in server.crt server.key ca.crt; do echo "GEN-\$f-PRIVKEYSECRET" > "\$3/\$f"; done; exit 0
fi
echo "usage: mibmqtt version | selftest | $1" >&2; exit 2
S
chmod +x /tmp/mibmqtt-stub; }
reset; opts telemetry_connect_server=on connect_hosts=on; rmcerts; ksh $AP apply >/dev/null 2>&1; rc=$?
t "Zertifikate fehlen, Server an, kein Weg: rc1, hosts NICHT gesetzt, error=tls, state=ERROR" '[ $rc = 1 ] && [ "$(hc)" = 0 ] && grep -q "^error=tls" /tmp/ca/mibr-connect.status && grep -q "^state=ERROR" /tmp/ca/mibr-connect.status && [ "$(sha256sum < /r/mnt/system/etc/hosts)" = "$H0" ]'
t "kein Weg: Flag folgt weiter der Option (nicht angefasst), Log nennt fehlenden Weg" '[ -f $FL ] && grep -q "kein Erzeugungsweg" /sd/mibr-connect/connect-apply.log && [ ! -f $CS/server.key ]'
reset; opts telemetry_connect_server=off connect_hosts=on; rmcerts; ksh $AP apply >/dev/null 2>&1; t "Server aus: keine Zertifikatspruefung, kein Erzeugen, rc0" '[ $? = 0 ] && [ ! -f $CS/server.key ]'
reset; opts telemetry_connect_server=on connect_hosts=on; rmcerts; mkdir -p /sd/certs-in; for f in server.crt server.key ca.crt; do echo "STAGED-$f-PRIVKEYSECRET" > /sd/certs-in/$f; done
out=$(ksh $AP apply 2>&1); rc=$?
t "bereitgestellte Dateien (certs-in) werden uebernommen: rc0, alle drei da, server.key = 600" '[ $rc = 0 ] && [ -s $CS/server.crt ] && [ -s $CS/ca.crt ] && [ "$(stat -c %a $CS/server.key)" = 600 ] && grep -q STAGED-server.key $CS/server.key'
t "danach hosts gesetzt (Zertifikate da + Listener da), status OK/listening" '[ "$(hc)" = 1 ] && grep -q "^state=OK" /tmp/ca/mibr-connect.status && grep -q "^server=listening" /tmp/ca/mibr-connect.status'
t "Schluesselinhalt weder in Ausgabe noch im Log noch im Status" '! echo "$out" | grep -q PRIVKEYSECRET && ! grep -rq PRIVKEYSECRET /sd/mibr-connect /tmp/ca'
S1=$(snap); ksh $AP apply >/dev/null 2>&1; t "Zertifikate vorhanden: zweiter Lauf aendert nichts (kein Neuerzeugen)" '[ "$(snap)" = "$S1" ]'
reset; opts telemetry_connect_server=on connect_hosts=on; rmcerts; stub connect-certs; ksh $AP apply >/dev/null 2>&1; rc=$?
t "mibmqtt connect-certs (Usage nennt es): erzeugt, Aufruf -dir <State-Dir>, rc0, key 600, hosts gesetzt" '[ $rc = 0 ] && grep -q "GEN-server.key" $CS/server.key && [ "$(cat /tmp/mibmqtt-stub.args)" = "connect-certs -dir $CS" ] && [ "$(stat -c %a $CS/server.key)" = 600 ] && [ "$(hc)" = 1 ]'
reset; opts telemetry_connect_server=on connect_hosts=on; rmcerts; stub "connect-nope"; ksh $AP apply >/dev/null 2>&1; rc=$?
t "mibmqtt ohne connect-certs in der Usage wird NICHT aufgerufen -> FAIL tls" '[ $rc = 1 ] && [ ! -f /tmp/mibmqtt-stub.args ] && [ "$(hc)" = 0 ]'
reset; opts telemetry_connect_server=on connect_hosts=on; rmcerts; stub connect-certs; mkdir -p /sd/certs-in; for f in server.crt server.key ca.crt; do echo "STAGED-$f" > /sd/certs-in/$f; done; ksh $AP apply >/dev/null 2>&1
t "Reihenfolge: mibmqtt vor bereitgestellten Dateien" 'grep -q GEN-server.key $CS/server.key'
reset; opts telemetry_connect_server=on; rmcerts; stub connect-certs; S0=$(snap); ksh $AP certs dry >/dev/null 2>&1; rc=$?; t "certs dry: Weg da -> rc0, aendert nichts" '[ $rc = 0 ] && [ ! -f $CS/server.key ]'
rmcerts; rm -f /tmp/mibmqtt-stub; ksh $AP certs dry >/dev/null 2>&1; t "certs dry: kein Weg -> rc1" '[ $? = 1 ]'
# Listener
reset; opts telemetry_connect_server=on connect_hosts=on; rm -f /tmp/ns.listen; ksh $AP apply >/dev/null 2>&1; rc=$?
t "kein Listener: rc3, hosts NICHT gesetzt, error=bind, Log-Hinweis" '[ $rc = 3 ] && [ "$(hc)" = 0 ] && grep -q "^error=bind" /tmp/ca/mibr-connect.status && grep -q "kein Listener auf 127.0.0.1:443" /sd/mibr-connect/connect-apply.log'
t "kein Listener: Flag + Wizard-Filter weiter nach Option (Flag da), hosts-Backup nicht noetig" '[ -f $FL ]'
touch /tmp/ns.listen; ksh $AP apply >/dev/null 2>&1; rc=$?; t "Listener da: spaeterer apply holt hosts nach (rc0, genau eine Zeile, error=none)" '[ $rc = 0 ] && [ "$(hc)" = 1 ] && grep -q "^error=none" /tmp/ca/mibr-connect.status'
rm -f /tmp/ns.listen; ksh $AP apply >/dev/null 2>&1; rc=$?; t "Listener weg: apply entfernt die Zeile wieder (rc3), hosts = Original" '[ $rc = 3 ] && [ "$(hc)" = 0 ] && [ "$(sha256sum < /r/mnt/system/etc/hosts)" = "$H0" ]'
touch /tmp/ns.listen; ksh $AP apply >/dev/null 2>&1; rm -f /tmp/ns.listen; ksh $AP status >/dev/null 2>&1; t "status bei gesetzter Zeile ohne Listener: error=bind, aendert hosts nicht, Warnung" '[ "$(hc)" = 1 ] && grep -q "^error=bind" /tmp/ca/mibr-connect.status && grep -q "naechster apply entfernt sie" /sd/mibr-connect/connect-apply.log'
# boot race (beta10.3): hosts=pending in the status = redirect wanted, certificates there, line missing -> the supervisor runs "apply nowait"
reset; opts telemetry_connect_server=on connect_hosts=on; ksh $AP status >/dev/null 2>&1
t "status: Server an, hosts gewuenscht, Zertifikate da, Zeile fehlt -> hosts=pending" 'grep -q "^hosts=pending" /tmp/ca/mibr-connect.status && [ "$(hc)" = 0 ]'
ksh $AP apply nowait >/dev/null 2>&1; t "apply nowait mit Listener: Zeile gesetzt, hosts=set" '[ "$(hc)" = 1 ] && grep -q "^hosts=set" /tmp/ca/mibr-connect.status'
reset; opts telemetry_connect_server=on connect_hosts=on; rm -f /tmp/ns.listen; ksh $AP apply nowait >/dev/null 2>&1; rc=$?; touch /tmp/ns.listen
t "Boot-Rennen: apply vor dem Listener -> rc3, Zeile fehlt, hosts=pending" '[ $rc = 3 ] && [ "$(hc)" = 0 ] && grep -q "^hosts=pending" /tmp/ca/mibr-connect.status'
ksh $AP status >/dev/null 2>&1; t "Listener kam zwischen zwei apply-Laeufen: status zeigt weiter hosts=pending, error=none (kein bind)" 'grep -q "^hosts=pending" /tmp/ca/mibr-connect.status && grep -q "^error=none" /tmp/ca/mibr-connect.status'
ksh $AP apply nowait >/dev/null 2>&1; rc=$?; t "naechster Supervisor-Versuch (apply nowait): Zeile gesetzt, rc0, genau eine Zeile" '[ $rc = 0 ] && [ "$(hc)" = 1 ] && grep -q "^hosts=set" /tmp/ca/mibr-connect.status'
reset; opts telemetry_connect_server=on connect_hosts=off; ksh $AP status >/dev/null 2>&1; t "hosts nicht gewuenscht: hosts=off" 'grep -q "^hosts=off" /tmp/ca/mibr-connect.status'
reset; opts telemetry_connect_server=on connect_hosts=on; rmcerts; ksh $AP status >/dev/null 2>&1; t "Zertifikate fehlen: hosts=nocerts (kein Retry-Sturm)" 'grep -q "^hosts=nocerts" /tmp/ca/mibr-connect.status'
reset; opts telemetry_connect_server=on connect_hosts=on; touch /sd/mib-telemetry/state/connect/disable; ksh $AP status >/dev/null 2>&1; t "Kill-Datei: hosts=off" 'grep -q "^hosts=off" /tmp/ca/mibr-connect.status'; rm -f /sd/mib-telemetry/state/connect/disable
reset; opts telemetry_connect_server=on connect_hosts=on; rm -f /tmp/ns.listen; ( sleep 2; touch /tmp/ns.listen ) & CA_WAIT=6 ksh $AP apply >/dev/null 2>&1; rc=$?; wait
t "Boot-Reihenfolge: Listener kommt nach 2 s, apply mit Wartezeit setzt hosts (rc0)" '[ $rc = 0 ] && [ "$(hc)" = 1 ]'
reset; opts telemetry_connect_server=on connect_hosts=on; rm -f /tmp/ns.listen; T0=$(date +%s); CA_WAIT=30 ksh $AP apply nowait >/dev/null 2>&1; rc=$?; T1=$(date +%s)
t "apply nowait: wartet nicht (< 5 s), rc3" '[ $rc = 3 ] && [ $((T1 - T0)) -lt 5 ] && [ "$(hc)" = 0 ]'
reset; opts telemetry_connect_server=on connect_hosts=on; CA_NETSTAT=/nonexistent/netstat ksh $AP apply >/dev/null 2>&1; rc=$?
t "ohne netstat: Statusdatei listening=yes fehlt -> kein Listener, rc3" '[ $rc = 3 ] && [ "$(hc)" = 0 ]'
printf 'listening=yes\n' > $CS/status; CA_NETSTAT=/nonexistent/netstat ksh $AP apply >/dev/null 2>&1; rc=$?; t "ohne netstat: Statusdatei listening=yes -> hosts gesetzt" '[ $rc = 0 ] && [ "$(hc)" = 1 ]'
reset; opts telemetry_connect_server=on connect_hosts=on; rm -f /tmp/ns.listen; printf 'listening=yes\n' > $CS/status; ksh $AP apply >/dev/null 2>&1; rc=$?; t "mit netstat entscheidet netstat (veraltete Statusdatei listening=yes genuegt nicht)" '[ $rc = 3 ] && [ "$(hc)" = 0 ]'
reset; opts telemetry_connect_server=on connect_hosts=on; ksh $AP off >/dev/null 2>&1; rm -f /tmp/ns.listen; ksh $AP off >/dev/null 2>&1; t "off ist unabhaengig von Zertifikaten/Listener (rc0)" '[ $? = 0 ]'

ksh $AP bogus >/dev/null 2>&1; t "falscher Aufruf: rc2" '[ $? = 2 ]'
t "kein openssl-Aufruf in den Skripten (auf der MU1440 nicht belegt)" '! awk "/^[ \t]*#/ {next} /openssl/" /t/runtime/*.ksh | grep -q .'
t "QNX-Regeln: kein grep -A, tr, wc, printf als Befehl in den Skripten (Kommentare ausgenommen)" '! awk "/^[ \t]*#/ {next} /grep -A|(^|[|;(] *)(tr|wc) |(^|[ \t;|(])printf /" /t/runtime/*.ksh | grep -q .'
t "awk nur ueber \$AWK (kein nacktes awk als Befehl)" '! awk "/^[ \t]*#/ {next} /(^|[|;(] *)awk /" /t/runtime/*.ksh | grep -q .'
t "kein Neustart-Befehl ausser als Hinweistext (RESTART-Variable nur in say)" '! awk "/^[ \t]*#/ {next} /on -f rcc|reboot/" /t/runtime/connect-apply.ksh | grep -q .'

echo "## nav_destinations_ha (beta10.2)"
ND=/r/mnt/app/root/mibr/config/features/nav-destinations-ha.conf
reset; opts nav_destinations_ha=off; ksh $AP apply >/dev/null 2>&1; t "nav_destinations_ha=off ohne Datei: keine Datei angelegt" '[ ! -e $ND ]'
reset; opts nav_destinations_ha=on; ksh $AP apply >/dev/null 2>&1; t "nav_destinations_ha=on: Datei mit Magic, value=on, Defaults" '[ "$(sed -n 1p $ND)" = MIBR_NAV_DESTINATIONS_HA/1 ] && grep -q "^value=on$" $ND && grep -q "^order_prefix=on$" $ND && grep -q "^max_jobs_per_cycle=5$" $ND'
printf 'MIBR_NAV_DESTINATIONS_HA/1
revision=1
value=on
order_prefix=off
max_jobs_per_cycle=9
' > $ND; opts nav_destinations_ha=off; ksh $AP apply >/dev/null 2>&1; t "nav_destinations_ha=off: value=off, uebrige Schluessel bleiben" 'grep -q "^value=off$" $ND && grep -q "^order_prefix=off$" $ND && grep -q "^max_jobs_per_cycle=9$" $ND'
S1=$(snap); ksh $AP apply >/dev/null 2>&1; t "nav_destinations_ha erneut: idempotent" '[ "$(snap)" = "$S1" ]'
reset; opts telemetry_connect_server=off; ksh $AP apply >/dev/null 2>&1; t "Option fehlt: Datei bleibt unberuehrt (keine angelegt)" '[ ! -e $ND ]'
echo "## connect-module (v2f1-gate als Stub, echte JARs)"
mkpkg0(){ rm -rf /sd/mibr-v2f1; mkdir -p /sd/mibr-v2f1 /sd/mibr-connect; cp /pay/*.jar /sd/mibr-v2f1/
cat > /sd/mibr-v2f1/v2f1-gate.ksh <<'G'
#!/bin/ksh
S=/sd/stubstate; C=/sd/calls
echo "gate $1" >> $C
case $1 in
  status) print -r -- "Zustand: $(cat $S)  upgraded-Marker: x" ;;
  check) [ -f /sd/stubfail ] && { echo "FEHLER stub check"; exit 1; }; echo "check OK" ;;
  upgrade) [ -f /sd/stubfail2 ] && exit 1; [ "$(cat $S)" = v2f ] || exit 1; echo v2f1 > $S ;;
  rollback) [ -f /sd/stubfail3 ] && exit 1; echo v2f > $S ;;
  postboot) echo "postboot stub" ;;
esac
G
cat > /t/wrap-apply.ksh <<'W'
#!/bin/ksh
echo "apply $1" >> /sd/calls
[ -f /sd/applyfail ] && exit 1
exec ksh /t/runtime/connect-apply.ksh "$@"
W
echo v2f > /sd/stubstate; : > /sd/calls; }
# beta10.2 sub-packages (v2f.3, Street View): fake packages with their own pinned file lists (CM_V3FILES/CM_SVFILES), behaviour switched by flags on /sd
mksub(){ rm -rf /pk3 /pks; mkdir -p /pk3 /pks
cat > /pk3/v2f3-gate.ksh <<'G3'
#!/bin/ksh
echo "v3 $1" >> /sd/calls3
case $1 in
  status) echo "Zustand: $( [ -f /sd/v3state ] && cat /sd/v3state || echo v2f1)" ;;
  check) [ -f /sd/v3fail ] && exit 1; echo ok ;;
  install) [ -f /sd/v3fail2 ] && exit 1; echo v2f3 > /sd/v3state ;;
esac
G3
printf 'data3
' > /pk3/a.txt
cat > /pks/mibr-streetview.ksh <<'GS'
#!/bin/ksh
echo "sv $* key=$(ls /sd/mibr/google_maps_api_key 2>/dev/null | wc -l)" >> /sd/calls3
case $1 in
  check) [ -f /sd/svfail ] && exit 1; echo ok ;;
  install) [ -f /sd/svfail2 ] && exit 1; [ "$2" = force ] || exit 1; mkdir -p /sd/mibr-streetview/state; echo x > /sd/mibr-streetview/state/pkg-installed ;;
esac
GS
printf 'datas
' > /pks/a.txt
export CM_V3SRC=/pk3 CM_V3DST=/sd/mibr-v2f3 CM_SVSRC=/pks CM_SVDST=/sd/mibr-streetview
export CM_V3FILES="v2f3-gate.ksh:$(sha256sum < /pk3/v2f3-gate.ksh | cut -c1-64) a.txt:$(sha256sum < /pk3/a.txt | cut -c1-64)"
export CM_SVFILES="mibr-streetview.ksh:$(sha256sum < /pks/mibr-streetview.ksh | cut -c1-64) a.txt:$(sha256sum < /pks/a.txt | cut -c1-64)"
: > /sd/calls3; }
mkpkg(){ mkpkg0; mksub; }
MK=/r/mnt/app/root/mibr/modules/connect.installed
reset; mkpkg; S0=$(snap); out=$(ksh $CMOD check 2>&1); t "check: rc0, Paket-JARs (Groesse+SHA) ok, Zustand v2f" '[ $? = 0 ] && echo "$out" | grep -q "Paket ok: MIBR-GoogleEarthGate.jar 81927 B" && echo "$out" | grep -q "v2f.1-Zustand: v2f"'
t "check rein lesend: /r unveraendert, kein mount, kein upgrade-Aufruf" '[ "$(snap)" = "$S0" ] && [ ! -s /tmp/mount.log ] && ! grep -q "gate upgrade" /sd/calls'
printf x >> /sd/mibr-v2f1/service.dsi.poi_1.0.1.mibr2.jar; ksh $CMOD check >/dev/null 2>&1; t "check: veraenderte JAR (Groesse) -> Fehler" '[ $? != 0 ]'
cp /pay/service.dsi.poi_1.0.1.mibr2.jar /sd/mibr-v2f1/; head -c 244080 /dev/zero > /sd/mibr-v2f1/service.dsi.poi_1.0.1.mibr2.jar; ksh $CMOD check >/dev/null 2>&1; t "check: gleiche Groesse, falscher Inhalt (SHA) -> Fehler" '[ $? != 0 ]'
cp /pay/service.dsi.poi_1.0.1.mibr2.jar /sd/mibr-v2f1/; touch /sd/stubfail; ksh $CMOD check >/dev/null 2>&1; t "check: Gate-check scheitert -> Fehler" '[ $? != 0 ]'; rm -f /sd/stubfail
echo bogus > /sd/stubstate; ksh $CMOD install >/dev/null 2>&1; t "install aus unbekanntem Zustand: abgelehnt, kein upgrade, kein Marker" '[ $? != 0 ] && ! grep -q "gate upgrade" /sd/calls && [ ! -f $MK ]'; echo v2f > /sd/stubstate
reset; mkpkg; opts; ksh $CMOD install >/dev/null 2>&1
EC=/r/mnt/app/root/mibr/config/features/google-earth.conf; ES=/r/mnt/app/root/mibr/state/google_earth_enabled
t "install: Standard earth.enabled=an gesetzt (Broker-Format), nur wo kein Wert da war" '[ "$(cat $EC)" = "MIBR_GOOGLE_EARTH/1
revision=1
value=on" ] && [ "$(cat $ES)" = on ] && [ ! -e /r/mnt/app/root/mibr/config/features/nav-fuelprices.conf ]'
reset; mkpkg; opts; mkdir -p /r/mnt/app/root/mibr/state; printf 'MIBR_GOOGLE_EARTH/1
revision=7
value=off
' > $EC; S0=$(cat $EC); ksh $CMOD install >/dev/null 2>&1
t "install: vorhandener earth-Wert (aus, revision 7) bleibt unveraendert, kein Zustandsspiegel angelegt" '[ "$(cat $EC)" = "$S0" ] && [ ! -e $ES ]'
reset; mkpkg; opts; ksh $CMOD install >/dev/null 2>&1
t "install aus v2f: rc0, genau ein upgrade, Zustand v2f1, Marker + SD-Marker" '[ $? = 0 ] && [ "$(grep -c "gate upgrade" /sd/calls)" = 1 ] && [ "$(cat /sd/stubstate)" = v2f1 ] && [ -f $MK ] && [ -f /sd/mibr-connect/state/installed ]'
t "Marker-Inhalt klein (3 Zeilen, Magic MIBR_MODULE_CONNECT/1)" '[ "$(sed -n 1p $MK)" = MIBR_MODULE_CONNECT/1 ] && [ "$(awk "END{print NR}" $MK)" = 3 ]'
t "install: mount -uw/-ur gepaart, kein Schalter geaendert (hosts/Flag/Wizard unberuehrt)" '[ "$(uw)" = "$(ur)" ] && [ "$(sha256sum < /r/mnt/system/etc/hosts)" = "$H0" ] && [ ! -f $FL ] && [ ! -f $WF ]'
: > /sd/calls; ksh $CMOD install >/dev/null 2>&1; t "install idempotent: kein zweites upgrade, rc0" '[ $? = 0 ] && ! grep -q "gate upgrade" /sd/calls'
echo "## connect-module Teilpakete (v2f.3, Street View)"
reset; mkpkg; opts; touch /sd/mibr/google_maps_api_key 2>/dev/null; mkdir -p /sd/mibr; echo "KEYSECRET" > /sd/mibr/google_maps_api_key; out=$(ksh $CMOD install 2>&1); RC=$?
t "install: v2f.1, dann v2f.3, dann Street View (force), rc0, Reihenfolge" '[ $RC = 0 ] && [ "$(cat /sd/v3state)" = v2f3 ] && [ -f /sd/mibr-streetview/state/pkg-installed ] && [ "$(grep -c "gate upgrade" /sd/calls)" = 1 ] && grep -q "^v3 install" /sd/calls3 && grep -q "^sv install force" /sd/calls3'
t "Street View: nur check und install force, Key-Datei nie gelesen oder ausgegeben" '[ "$(grep -c "^sv " /sd/calls3)" = 2 ] && ! echo "$out" | grep -q KEYSECRET && ! grep -rq KEYSECRET /sd/mibr-v2f3 /sd/mibr-streetview /sd/mibr-connect 2>/dev/null && ! grep -q KEYSECRET /sd/calls3'
: > /sd/calls3; ksh $CMOD install >/dev/null 2>&1; t "install erneut: idempotent, kein v2f.3-install, kein Street-View-install" '[ $? = 0 ] && ! grep -q "^v3 install" /sd/calls3 && ! grep -q "^sv install" /sd/calls3'
reset; mkpkg; opts; touch /sd/v3fail; out=$(ksh $CMOD install 2>&1); RC=$?
t "v2f.3 scheitert: rc1 TEILWEISE, Street View wird trotzdem versucht, v2f.1 bleibt" '[ $RC = 1 ] && echo "$out" | grep -q "TEILWEISE" && [ "$(cat /sd/stubstate)" = v2f1 ] && [ -f /sd/mibr-streetview/state/pkg-installed ] && [ -f $MK ]'
reset; mkpkg; opts; touch /sd/svfail; ksh $CMOD install >/dev/null 2>&1; RC=$?
t "Street View scheitert: rc1, v2f.3 bleibt installiert" '[ $RC = 1 ] && [ "$(cat /sd/v3state)" = v2f3 ] && [ ! -f /sd/mibr-streetview/state/pkg-installed ]'
reset; mkpkg; opts; echo bad > /pk3/a.txt; ksh $CMOD install >/dev/null 2>&1; RC=$?
t "v2f.3-Paketdatei mit falscher SHA: nichts kopiert, kein v2f.3-install, rc1" '[ $RC = 1 ] && ! grep -q "^v3 install" /sd/calls3 && [ ! -f /sd/v3state ]'
rm -f $MK; ksh $CMOD status >/dev/null 2>&1; out=$(ksh $CMOD postboot 2>&1); t "postboot: warnt bei fehlendem Marker; ruft apply" 'echo "$out" | grep -q "WARNUNG: Modul installiert, aber Marker" && grep -q "^apply apply" /sd/calls'
ksh $CMOD install >/dev/null 2>&1; out=$(ksh $CMOD postboot 2>&1); t "postboot gesund: keine WARNUNG" '! echo "$out" | grep -q WARNUNG'
# certs im Modul
reset; mkpkg; opts telemetry_connect_server=on; rmcerts; S0=$(snap); ksh $CMOD check >/dev/null 2>&1; t "module check: Server an, Zertifikate fehlen, kein Weg -> FAIL, rein lesend, kein upgrade" '[ $? != 0 ] && ! grep -q "gate upgrade" /sd/calls && [ "$(snap)" = "$S0" ] && [ ! -f $CS/server.key ]'
ksh $CMOD install >/dev/null 2>&1; t "module install: bricht vor dem upgrade ab (fail-closed), kein Marker" '[ $? != 0 ] && ! grep -q "gate upgrade" /sd/calls && [ ! -f $MK ]'
mkdir -p /sd/certs-in; for f in server.crt server.key ca.crt; do echo "STAGED-$f" > /sd/certs-in/$f; done; ksh $CMOD check >/dev/null 2>&1; t "module check: Weg vorhanden (certs-in) -> OK, noch nichts erzeugt" '[ $? = 0 ] && [ ! -f $CS/server.key ]'
ksh $CMOD certs >/dev/null 2>&1; t "module certs: erzeugt, key 600" '[ $? = 0 ] && [ "$(stat -c %a $CS/server.key)" = 600 ]'
reset; mkpkg; opts telemetry_connect_server=on connect_hosts=on connect_wizard_filter=on connect_nossl=on; rmcerts; mkdir -p $CS /sd/certs-in; for f in server.crt server.key ca.crt; do echo "HAND-$f" > $CS/$f; echo "HAND-$f" > /sd/certs-in/$f; done; chmod 600 $CS/server.key; H0=$(cat $CS/server.crt $CS/server.key $CS/ca.crt | cksum); ksh $CMOD check >/dev/null 2>&1; t "module check: Zertifikate von Hand im Zustandsordner (wie auf der Einheit) -> OK, Dateien unveraendert" '[ $? = 0 ] && [ "$(cat $CS/server.crt $CS/server.key $CS/ca.crt | cksum)" = "$H0" ] && [ "$(stat -c %a $CS/server.key)" = 600 ]'
reset; mkpkg; opts telemetry_connect_server=off; rmcerts; ksh $CMOD check >/dev/null 2>&1; t "module check: Server aus -> Zertifikate nicht noetig, OK" '[ $? = 0 ]'
# rollback
reset; mkpkg; opts; ksh $CMOD install >/dev/null 2>&1; opts telemetry_connect_server=on connect_hosts=on connect_wizard_filter=on; ksh $AP apply >/dev/null 2>&1; : > /sd/calls; ksh $CMOD rollback >/dev/null 2>&1
t "rollback: Reihenfolge apply off VOR gate rollback" '[ "$(sed -n 1p /sd/calls)" = "apply off" ] && grep -n "gate rollback" /sd/calls | grep -q "^[0-9]*:" && [ "$(awk "/^apply off/{a=NR} /^gate rollback/{g=NR} END{print (a<g)}" /sd/calls)" = 1 ]'
t "rollback: hosts = Original, Flag weg, Wizard weg, Zustand v2f, Marker weg" '[ "$(sha256sum < /r/mnt/system/etc/hosts)" = "$H0" ] && [ ! -f $FL ] && [ ! -f $WF ] && [ "$(cat /sd/stubstate)" = v2f ] && [ ! -f $MK ] && [ ! -f /sd/mibr-connect/state/installed ]'
t "rollback: mount gepaart" '[ "$(uw)" = "$(ur)" ]'
: > /sd/calls; ksh $CMOD rollback >/dev/null 2>&1; t "rollback idempotent: rc0, kein zweites gate rollback" '[ $? = 0 ] && ! grep -q "gate rollback" /sd/calls'
rm -f /sd/v3state; ksh $CMOD install >/dev/null 2>&1; touch /sd/applyfail; : > /sd/calls; ksh $CMOD rollback >/dev/null 2>&1; t "rollback: apply off scheitert -> Abbruch, kein gate rollback, Marker bleibt" '[ $? != 0 ] && ! grep -q "gate rollback" /sd/calls && [ -f $MK ] && [ "$(cat /sd/stubstate)" = v2f1 ]'; rm -f /sd/applyfail
touch /sd/stubfail3; ksh $CMOD rollback >/dev/null 2>&1; t "rollback: gate rollback scheitert -> Marker bleibt (Zustand nachvollziehbar)" '[ $? != 0 ] && [ -f $MK ]'; rm -f /sd/stubfail3
ksh $CMOD rollback >/dev/null 2>&1; t "rollback danach sauber" '[ ! -f $MK ] && [ "$(cat /sd/stubstate)" = v2f ]'
t "kein Neustartbefehl ausser Hinweistext: Skript ruft reboot nie aus" '! awk "/^[ \t]*#/ {next} /^[^\"]*(^|[;&|] *)on -f/" /t/runtime/connect-module.ksh | grep -q .'
t "Logs nur auf SD" '[ -f /sd/mibr-connect/connect-module.log ] && [ -z "$(find /r -name "*.log")" ]'
echo "== $PASS PASS, $FAIL FAIL"
[ $FAIL = 0 ]
