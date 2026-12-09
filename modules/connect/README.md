# Connect-Modul fuer beta9 (Earth-Thread, kein eigenes Paket)

Stand 2026-12-09. Auftrag: `handoff/BETA9_CONNECT_AUFTRAG.md` @ 1d29da8de (Abschnitt "Schnittstelle Connect-Modul"), Inhalt laut `../AUFTRAG_CONNECT_PAKET_2026-12-09.md`. Integrator/Builder: Wireless-Thread. Bezug: CaneTLOTW/M.I.B._Research#194. Offline erstellt, auf der Unit NICHT gelaufen, nicht committet.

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

`sh tests/run-tests.sh` (Docker-Image `mibr-hosttest:latest`: Ubuntu, mksh als ksh, mawk, sha256sum, Container mit `--rm`; Abweichung zur Vorgabe "alpine": das vorhandene Image ist das bestehende Host-Test-Image). Ergebnis: Registry 281 Pruefungen PASS; ksh-Mock 59 PASS, 0 FAIL (siehe `tests/results-*.txt`). `v2f1-gate.ksh` ist im Modul-Test ein Stub (Aufrufreihenfolge, Marker, Fehlerpfade, echte JARs fuer Groesse/SHA); der echte Gate hat seine eigenen 65 Mock-Tests (`java-gate-patch/tests/results-v2f1-installer-mock.txt`). Nicht getestet: echte QNX-ksh/awk-Eigenheiten, echte Mounts.

## Offene Punkte

1. **Langdruck-Hook-Stelle:** Wo die CarPlay-Vorlage den Langdruck auslost und wie die Connect-Kachel-ID uebergeben wird, liegt beim Builder (Kachel-Langdruck existiert nicht im lsd-Java, `../KONZEPT.md` Abschn. 8b). Das Modul liefert nur die Seite `connect` (Registry).
2. **`connect_nossl`-Kopplung:** Folgen-Logik nur, solange der Options-Anwender den Schluessel nicht mit Default schreibt (siehe oben); Builder entscheidet.
3. **Status-Quelle:** Datei `<state_dir>/connect/status` (`listening`, `registered`, `last_error`) oder MQTT `mib/mib/connect/status` muss der Telemetrie-Thread liefern; bis dahin zeigt die Zeile nur "Gestartet (wartet)".
4. **`module:google-earth`-Marker:** Vorschlag `/fs/sda0/mibr-v2f/state/installed` (SD); Builder bestaetigt.
5. **Zertifikat/TLS:** reguelaerer Weg ist das Flag (Entscheidung Mathias); eigene CA (`install-ca` der Vorlage) ist bewusst nicht uebernommen. Flag gilt fuer ALLE Java-TLS-Verbindungen.
6. **Mount-Rueckfall:** `mount -ur` wie in der Vorlage/v2f1-gate (nicht "vorheriger Zustand" gemerkt); /mnt/system und /mnt/app sind im Normalbetrieb ro.
7. Der Registry-Eintrag `streetview.enabled` verlangt `switch:earth.enabled=on`; wie der Builder diese Querbedingung aus der Marker-Datei `state/google_earth_enabled` liest, ist offen.
8. Nicht auf der Unit geprueft: Pfade `/mnt/system/etc/hosts`, `/eso/hmi/no-ssl-cert-check` (aus Vorlage/KONZEPT uebernommen), `/fs/sda0/mibr-config/options.conf`.
