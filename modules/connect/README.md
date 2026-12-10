# Connect-Modul fuer beta9 (Earth-Thread, kein eigenes Paket)

Stand 2026-12-09. Auftrag: `handoff/BETA9_CONNECT_AUFTRAG.md` @ 1d29da8de (Abschnitt "Schnittstelle Connect-Modul"), Inhalt laut `../AUFTRAG_CONNECT_PAKET_2026-12-09.md`. Integrator/Builder: Wireless-Thread. Bezug: Forschungs-Issue 194. Offline erstellt, auf der Unit NICHT gelaufen, nicht committet.

## Inhalt

| Pfad | Zweck |
|---|---|
| `menu.registry.json` | Zeilen der Seite `connect` (Langdruck-Grundmenue der Connect-Kachel), Felder nach MENU_BLOCKS_CONCEPT (5c29ad1e8) Abschn. 2/3/7 |
| `runtime/connect-apply.ksh` | Hook fuer den bestehenden Supervisor: `apply` / `off` / `status`. hosts-Zeile, Flag `/eso/hmi/no-ssl-cert-check`, Wizard-Filter-Datei, Statusdatei |
| `runtime/connect-module.ksh` | `check|install|status|rollback|postboot` fuer den Teil v2f.1 (ruft `v2f1-gate.ksh` auf der SD) und den Modul-Marker |
| `payload/MANIFEST.md`, `payload/SHA256SUMS` | Verweise (Quelle, Ziel, Groesse, SHA-256) auf die drei JARs in `packages/mibr-v2f1`; mibmqtt nur Verweis |
| `tests/` | `run-tests.sh` (Docker `mibr-hosttest`), `validate_registry.py`, `connect-mock-in-container.sh`, `results-registry.txt`, `results-ksh-mock.txt` |
| `REGRESSION.md` | Regressionsliste fuer die Unit |

## Schnittstelle zum Builder

- **Marker `module:connect`:** `/mnt/app/root/mibr/modules/connect.installed` (3 Zeilen, `MIBR_MODULE_CONNECT/1`), angelegt von `connect-module.ksh install` (kurz rw auf /mnt/app), entfernt von `rollback`. `module:google-earth` = bestehender v2f-Marker `/fs/sda0/mibr-v2f/state/installed` (Vorschlag; steht in `marker_vocabulary`, Builder bestaetigt oder nennt einen anderen).
- **Options-Schluessel** (alle `on|off`, Standard aus): `telemetry_connect_server`, `connect_hosts`, `connect_nossl`, `connect_wizard_filter`. `connect_nossl` fehlt in options.conf = folgt `telemetry_connect_server` ("an sobald Server an"). Schreibt der generische Options-Anwender immer alle Schluessel mit Default, entfaellt dieses Folgen; dann muss der Anwender beim Einschalten des Servers `connect_nossl=on` mitschreiben (offener Punkt 2).
- **Apply-Hook:** nach jedem erfolgreichen Options-Apply (und einmal nach Boot, `connect-module.ksh postboot` ruft es) `ksh <bin>/connect-apply.ksh apply`. Der Hook liest nur `options.conf` (SD, `/fs/sda0/mibr-config/options.conf`), schreibt sie nie. Quittung/Ack bleibt Sache des generischen Anwenders; Exit-Code 0 = Sollzustand erreicht, 1 = Fehler (Log `/fs/sda0/mibr-connect/connect-apply.log`).
- **Wizard-Filter:** Quelle der Wahrheit ist `connect_wizard_filter` (SD). Das Gate v2d4 liest weiter die Flash-Datei `/mnt/app/root/mibr/config/features/connect-wizard-filter.conf` (Magic `MIBR_CONNECT_WIZARD_FILTER/1`, vorhanden = an); der Hook spiegelt den Options-Wert dorthin (mount -uw nur fuer das Schreiben). Gate-Umstellung auf direktes Lesen der SD waere spaeter ein eigener Schritt (Gate-JAR, nicht Teil dieses Moduls).
- **Zertifikate (Fix 2026-12-09):** connectsrv startet ohne `server.crt`, `server.key`, `ca.crt` im State-Dir (`/fs/sda0/mib-telemetry/state/connect/`) nie ("connectsrv: missing ...", Port 443 bleibt leer; mibmqtt erzeugt sie laut Code nicht, `devcerts` ist nur Test/Dev). Bei `telemetry_connect_server=on` stellt `connect-apply.ksh apply` (und `connect-module.ksh certs`/`install`) sie sicher. Reihenfolge: (1) `mibmqtt connect-certs -dir <State-Dir>`, nur wenn die Usage des Binarys (`/mnt/app/root/mibr/telemetry/bin/mibmqtt`, sonst SD-Kopie) `connect-certs` nennt (existiert heute NICHT, siehe Patch-Vorschlag unten); (2) vorbereitete Dateien unter `/fs/sda0/mibr-connect/certs-in/` (z. B. `make-ca.sh`-Ausgabe `sd/connect/*`, pro Unit eigenes Paar); (3) sonst FEHLER. openssl ist auf der MU1440 nicht belegt (nur libssl/libcrypto) und wird nicht benutzt. `server.key` 600, nur SD, nie Log/Repo. `connect-module.ksh check` und damit `install` scheitern, solange Server an, Dateien fehlen und kein Weg da ist (rein lesend; install bricht vor dem v2f.1-Upgrade ab).
- **Listener-Sicherheitsnetz hosts:** die hosts-Zeile wird nur gesetzt, wenn Zertifikate da sind und auf 127.0.0.1:443 wirklich ein Listener ist (`netstat -an`, Zeile `127.0.0.1.443 ... LISTEN`, Muster wie `mibr-streetview.ksh`; ohne netstat die connectsrv-Statusdatei `listening=yes`; ist netstat da, entscheidet es allein). Sonst wird die Zeile nicht gesetzt bzw. wieder entfernt; Flag `no-ssl-cert-check` und Wizard-Filter bleiben unangetastet (folgen den Optionen). Status `error=tls` (Zertifikate fehlen) bzw. `error=bind` (kein Listener). Exit von `apply`: 0 ok, 1 Fehler (tls), 3 wartet auf Listener (bind).
- **Wer ruft wann (Bootreihenfolge):** `apply` kann vor mibmqtt laufen. Entscheidung: `apply` wartet nach dem Zertifikatsschritt bis zu 20 s (`CA_WAIT`) auf den Listener und setzt hosts erst danach; kommt keiner, bleibt hosts aus (Aussperrschutz hat Vorrang vor Komfort) und rc=3. Der Supervisor/Watchdog ruft `connect-apply.ksh apply nowait` periodisch (z. B. alle 30-60 s, solange `status` error=bind zeigt) und nach jedem Options-Apply; `connect-module.ksh postboot` ruft `apply` (mit Wartezeit). `apply` ist idempotent und holt hosts nach, sobald der Listener lauscht, und entfernt die Zeile wieder, wenn er verschwindet. Grund: ein festes Warten allein reicht bei langsamem mibmqtt-Start nicht, ein reiner Einmalaufruf wuerde die Umleitung dauerhaft verpassen; das periodische, billige `nowait` deckt beides ab. Nach dem ersten Setzen der Zeile ist laut Ablauf ein Neustart noetig (OEM liest hosts beim Start).
- **Status:** `connect-apply.ksh status` schreibt `/tmp/mibr-connect.status` (`state=OK|NA|ERROR`, `server=off|on|listening|killed`, `registration=unknown|registered|waiting`, `error=none|tls|bind|err16|other`); nur feste Werte, nie Rohtext. `listening/registered/last_error` liest er aus einer Datei `<state_dir>/connect/status` (key=value) von connectsrv; **diese Datei ist noch nicht belegt** (offener Punkt 3). Der Neustart-Hinweis liegt in `/tmp/mibr-connect.restart-needed` (`pending=yes`).
- **Bestehende Zeilen (nicht doppelt angelegt):** `traffic.live`, `fuel.online`, `streetview.enabled`, `earth.enabled` sind Registry-Zeilen auf bestehenden Dateien/Schaltern und tragen `configurator_id`; `fuel.type`, `streetview.radius`, `telemetry` stehen unter `references`. Der Generator muss diese Zeilen mit den bestehenden Zeilen/Konfigurator-Eintraegen **zusammenfuehren**, nicht neu erzeugen (Kollisionsliste siehe unten).
- **Konfigurator:** neue Eintraege nur `connect.local_server`, `connect.hosts_redirect`, `connect.nossl` (neu gegenueber `../CONFIGURATOR_ENTRIES.md`), `connect.wizard_filter`, `navi.quick`; Rest existiert (`telemetry.traffic`, `nav.fuelprices`, `google.streetview`, `google.earth`). Der Text in CONFIGURATOR_ENTRIES.md nennt Speicherorte (Flash-Datei fuer wizard_filter, `connect_hosts` getrennt) - die Registry hier hat Vorrang.

## Defaults und Abweichungen zum Bestand

| Zeile | Modul-Default | Bestand (Konfigurator) |
|---|---|---|
| fuel.online | an | nav.fuelprices: aus (Konfigurator-Text) |
| earth.enabled | an | google.earth: Zeile existiert, Default laut Beschreibung nicht genannt |
| traffic.live | an | telemetry.traffic: ein (gleich) |
| streetview.enabled | aus | google.streetview: aus (gleich) |

Die an-Defaults gelten nur, wenn das Modul installiert ist; der Builder entscheidet, ob er sie als Modul-Default beim Installieren schreibt oder nur in der Anzeige annimmt. `connect-module.ksh install` aendert **keinen** Schalter.

## Installationsablauf (Builder/Slot)

1. Paketordner `/fs/sda0/mibr-v2f1/` auf der SD (siehe `payload/MANIFEST.md`), Skripte nach z. B. `/mnt/app/root/mibr/modules/connect/bin/` (Builder-Paket).
2. `connect-module.ksh check` (lesend), `install` (v2f1-gate upgrade + Marker), **ein** Neustart durch den Wireless-Thread, `postboot`.
3. Schalter ueber das Menue/den Options-Anwender; `connect-apply.ksh apply` setzt hosts/Flag/Wizard. Reihenfolge fuer Server-Test: Server an (Listener vor HMI-Start, sonst bis 15 Min. Registrierungssperre), dann Umleitung, dann Neustart.
4. Rollback: `connect-module.ksh rollback` (Reihenfolge fest: `apply off` -> `v2f1-gate rollback` -> Marker). `v2f-gate.ksh rollback` nie davor. mibmqtt-Rueckweg (prev25 6e16d060) und `telemetry_connect_server=off` macht die Telemetrie/das Menue.

## Tests (offline)

`sh tests/run-tests.sh` (Docker-Image `mibr-hosttest:latest`: Ubuntu, mksh als ksh, mawk, sha256sum, Container mit `--rm`; Abweichung zur Vorgabe "alpine": das vorhandene Image ist das bestehende Host-Test-Image). Ergebnis: Registry 281 Pruefungen PASS; ksh-Mock 89 PASS, 0 FAIL (inkl. Zertifikate fehlen/Erzeugungswege gemockt, Listener da/weg/spaet, nowait, netstat-Fallback) (siehe `tests/results-*.txt`). `v2f1-gate.ksh` ist im Modul-Test ein Stub (Aufrufreihenfolge, Marker, Fehlerpfade, echte JARs fuer Groesse/SHA); der echte Gate hat seine eigenen 65 Mock-Tests (`java-gate-patch/tests/results-v2f1-installer-mock.txt`). Nicht getestet: echte QNX-ksh/awk-Eigenheiten, echte Mounts.

## Patch-Vorschlag fuer mibmqtt (Telemetrie-Thread; besserer Dauerfix)

Befund (`work/192-go127-qnx`, FETCH_HEAD): `connectsrv.New` verlangt die drei Dateien und erzeugt nichts ("create with tools/make-ca.sh, not generated here"); `connectsrv/devcerts.Write(dir, host)` existiert, ist aber 24-h-Dev-Zertifikat und nur von `cmd/connectsrv-dev` benutzt; mibmqtt hat kein Subcommand dafuer; `make-ca.sh` braucht openssl >= 3.4 am PC. Vorschlag:
1. Neues Subcommand `mibmqtt connect-certs -dir <State-Dir>` (in `usage()` aufnehmen, das Modul erkennt es daran) und/oder beim Start von connectsrv: fehlt eines der drei Dateien, alle drei gemeinsam neu erzeugen (erst in `*.new` schreiben, dann umbenennen; vorhandene vollstaendige Triple nie anfassen), `server.key` 0600, Log nur "generated", nie Inhalt/Fingerprint des Schluessels.
2. Dafuer eine Produktivvariante von `devcerts` (eigene Funktion, `Write` bleibt Dev): RSA-2048, CA `CN=MIBR local connect CA` (CA:TRUE pathlen 0, keyCertSign), Server `CN=er-mib2high-mbbservices.audi-connect.de`, SAN DNS=Host + IP=127.0.0.1, serverAuth. Gueltigkeit wie `make-ca.sh`: notBefore 1970-01-01, notAfter 2049-12-31 (die MMX-Uhr kann vor dem RCC-Abgleich auf 1970 stehen; 24 h ab "jetzt" waere dann "not yet valid").
3. Statusdatei `<State-Dir>/connect/status` (key=value: `listening=yes|no`, `registered=yes|no`, `last_error=none|tls|bind|err16`) schreiben; heute nur MQTT `connect/status`, die Datei ist noch nicht belegt. `tls` = Zertifikate fehlen/ungueltig (statt Rohtext), `bind` = Listen scheitert.
Mit (1) entfaellt die Abhaengigkeit von `certs-in`; das Modul braucht dann nichts zu aendern.

## Offene Punkte

1. **Langdruck-Hook-Stelle:** Wo die CarPlay-Vorlage den Langdruck auslost und wie die Connect-Kachel-ID uebergeben wird, liegt beim Builder (Kachel-Langdruck existiert nicht im lsd-Java, `../KONZEPT.md` Abschn. 8b). Das Modul liefert nur die Seite `connect` (Registry).
2. **`connect_nossl`-Kopplung:** Folgen-Logik nur, solange der Options-Anwender den Schluessel nicht mit Default schreibt (siehe oben); Builder entscheidet.
3. **Status-Quelle:** Datei `<state_dir>/connect/status` (`listening`, `registered`, `last_error`) oder MQTT `mib/mib/connect/status` muss der Telemetrie-Thread liefern; bis dahin zeigt die Zeile nur "Gestartet (wartet)". `listening` ermittelt das Modul inzwischen selbst per netstat; `registered`/`err16` bleiben auf die Datei angewiesen.
4. **`module:google-earth`-Marker:** Vorschlag `/fs/sda0/mibr-v2f/state/installed` (SD); Builder bestaetigt.
5. **Zertifikat/TLS:** reguelaerer Weg ist das Flag (Entscheidung des Maintainers); eigene CA (`install-ca` der Vorlage) ist bewusst nicht uebernommen. Flag gilt fuer ALLE Java-TLS-Verbindungen.
6. **Mount-Rueckfall:** `mount -ur` wie in der Vorlage/v2f1-gate (nicht "vorheriger Zustand" gemerkt); /mnt/system und /mnt/app sind im Normalbetrieb ro.
7. Der Registry-Eintrag `streetview.enabled` verlangt `switch:earth.enabled=on`; wie der Builder diese Querbedingung aus der Marker-Datei `state/google_earth_enabled` liest, ist offen.
8. Nicht auf der Unit geprueft: Pfade `/mnt/system/etc/hosts`, `/eso/hmi/no-ssl-cert-check` (aus Vorlage/KONZEPT uebernommen), `/fs/sda0/mibr-config/options.conf`.

## Keine Schluessel, Zertifikate oder Zugangsdaten im Repository

Dieses Repository liefert fuer das Connect-Modul **kein** Zertifikat, keinen privaten Schluessel, kein Token, keine Broker-Zugangsdaten und keine Netzadresse eines Tailnets. Alles davon entsteht oder liegt erst auf der Unit bzw. der SD-Karte und ist zur Laufzeit konfigurierbar:

| Platzhalter / Laufzeitwert | Wo gesetzt | Standard / Hinweis |
|---|---|---|
| `server.crt`, `server.key`, `ca.crt` | `<State-Dir>/connect/` auf der SD (`/fs/sda0/mib-telemetry/state/connect/`), vom Telemetrie-Dienst erzeugt oder ueber `certs-in/` bereitgestellt | nie im Repo, nie im Log oder Status (Tests pruefen das) |
| `<TAILNET_HOST>` (Hostname der Unit im eigenen Tailnet) | Konfiguration des Telemetrie-Dienstes auf der SD (nicht Teil dieses Repos) | leer = kein Tailnet |
| `<BROKER_HOST>`, `<BROKER_USER>`, `<BROKER_PASSWORD>` (MQTT) | Konfiguration des Telemetrie-Dienstes auf der SD | leer = kein Upload |
| Connect-PIN (4 bis 8 Ziffern) | `options.conf`: `connect_pin` | Standard 1234, wird nie geloggt |
| Google-Maps-API-Schluessel | Datei `/fs/sda0/mibr/google_maps_api_key` auf der SD | nur Existenzpruefung, Inhalt wird nie gelesen oder ausgegeben |
