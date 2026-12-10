# Street View - Testliste fuer den Autotest (MU1440 P4526)

Alles unter `/fs/sda0/mibr-streetview/` (Paket). Skript: `K=/fs/sda0/mibr-streetview/mibr-streetview.ksh`, Aufruf `ksh $K <befehl>`. Log des Skripts: `/fs/sda0/mibr-streetview/mibr-streetview.log`, `sv-binpatch.log`. **Der Google-Key darf in keinem Log, keiner Ausgabe und keinem Bericht auftauchen** (Test T11 prueft das).
Alle Werte unten sind Soll-Werte; Abweichung = FAIL und im Bericht festhalten (nichts nachbessern ohne Rueckfrage). Google-Aufrufe kosten Kontingent, daher kleine Mengen (< 100) und kein Dauerlauf.

## T0 Vorbedingungen (rein lesend)
| Pruefung | Soll |
|---|---|
| mibmqtt-Build `work/192-sv-quota` laeuft | mibmqtt-Log enthaelt `INFO streetview: enabled` und `INFO streetview: listening on 127.0.0.1:8181` |
| Key-Datei | `ls -l /fs/sda0/mibr/google_maps_api_key` Groesse > 0 (Inhalt NICHT anzeigen) |
| Boot-JAR | `ksh $K check` meldet `Boot-JAR MIBR-GoogleEarthGate.jar = v2d4` |
| Uhr | UTC-Jahr >= 2026 (sonst zaehlt/ruft der Proxy nicht: `paused_reason=clock`) |
| Zaehler vorher notieren | `cat /fs/sda0/mib-telemetry/state/google-counter.json` (kann fehlen = 0) |

## T1 check
`ksh $K check` -> rc 0; Zeilen: `check OK`, `Port 8181: 1 LISTEN-Zeile(n)`, `Google-Key-Datei: vorhanden`, `Schalter ...: fehlt -> install legt ihn mit value=on an` (bzw. `on`). Gegenprobe: ohne mibmqtt/Port -> WARNUNG `nichts hoert auf 127.0.0.1:8181`.

## T2 install (kein Reboot)
`ksh $K install` -> rc 0. Erwartet: `install fertig: ...streetview -> /mnt/app/streetview.mibr`, `Schalter angelegt: ... (MIBR_STREETVIEW/1 | revision=1 | value=on | )` bzw. `Schalter unveraendert`, am Ende `Voller Neustart noetig`. Kontrolle: `ls -ld /mnt/app/streetview` zeigt auf `streetview.mibr`; `/mnt/app/streetview.factory/streetview` unveraendert (sha 4c832958...); `state/streetview.factory` auf der SD vorhanden. Gegenprobe: zweites `install` -> rc 1 `schon installiert`.

## T3 Neustart + postboot
Voller Neustart (`sync; sync; on -f rcc /usr/apps/mib2_ioc_flash reboot`). Dann `ksh $K postboot` -> rc 0 und `postboot: OK`. Erwartet: `OK    Symlink ... -> /mnt/app/streetview.mibr`, `OK    gepatchtes Binary SHA ba66f583...` (Port-8181-Build), `OK    Proxy hoert auf 127.0.0.1:8181`, `OK    Schalter on`, `OK    Key-Datei vorhanden`. `Prozess streetview laeuft` erst nach der ersten Street-View-Nutzung moeglich (sonst `WARN`, kein FAIL). Zaehler `noch nicht vorhanden` ist vor dem ersten Google-Aufruf normal.
Diagnose: `Diagnose google=never` (oder `ok`, wenn schon Aufrufe liefen).

## T4 Street View im Navi (Hauptfunktion)
1. Earth-Karte oeffnen, Fadenkreuz (Crosshair) auf eine Strasse mit Street-View-Abdeckung (Testort Brilon 51.396 N / 8.571 E), Street-View-Button.
2. Soll: Panorama erscheint (Bild, Drehen/Ziehen geht). mibmqtt-Log: `INFO streetview: ...` ohne `WARN`/`ERROR`; HTTP-Pfade des OEM-Clients gehen an 127.0.0.1:8181 (Metadata `output=xml`, danach Kacheln `output=tile`).
3. `cat /fs/sda0/mib-telemetry/state/google-counter.json` -> `{"v":1,"day":"<heute UTC>","day_n":N,"month":"<YYYY-MM>","month_n":M,...}` mit N, M um die Zahl der geladenen Kacheln groesser als vorher (ca. 15 je Panorama, plus ggf. 1 je Thumbnail); `day_n == month_n`, wenn der Zaehler heute begann.
4. MQTT/HA (falls erreichbar): `streetview_requests_today/_month` steigen mit, `streetview_paused_reason=none`.
5. Diagnose: `google=ok` in `/tmp/mibr-connect.status` (kann bis ~60 s nach dem ersten Abruf dauern; `cat /tmp/mibr-connect.status` zeigt weiter state/server/registration/error).
6. Offene Messpunkte (dokumentieren, kein FAIL): Kachel-Raster/Zoom (KONZEPT T4), Heading/Tilt, Thumbnail-Groesse, Ladezeit.

## T5 Cache (Gegenprobe Zaehler)
Dasselbe Panorama gleich nochmals oeffnen. Soll: Bild kommt, `month_n` und `day_n` **aendern sich nicht** (Cache-Treffer zaehlen nicht), Google-Aufrufe nur fuer neue Kacheln. `du -sk /fs/sda0/mib-telemetry/state/streetview-cache` waechst, Deckel 200 MB.

## T6 Menue
quota.google.month zeigt `M von 90000` (bzw. das gesetzte Limit); diag.google zeigt `antwortet` (ok) / `noch kein Abruf` (never) / `Fehler` (err). Nach UTC-Mitternacht bzw. Monatswechsel springt `day_n` bzw. `month_n` auf 0 (nur beobachten, nicht erzwingen).

## T7 Gegenproben (jede einzeln, danach Zustand zuruecksetzen)
| Test | Aktion | Soll |
|---|---|---|
| Kein Key | Key-Datei umbenennen (`mv`; zurueck nach dem Test, Inhalt nie anzeigen) | OEM bekommt "kein Panorama"; mibmqtt `streetview_paused_reason=nokey`; `month_n` aendert sich nicht; kein Google-Aufruf |
| Schalter aus | `value=off` in `google-streetview.conf` (Konfigurator, nicht von Hand ohne Backup) | innerhalb 15 s `INFO streetview: disabled`/`listener closed`, Port 8181 zu; Navi: kein Street View; wieder `on` -> `enabled`/`listening` |
| Monatslimit | options.conf `telemetry_streetview_monthly=100` (Minimum), mibmqtt neu starten, ca. 100 Kacheln laden (oder `google_month` in `streetview-counter.json` + `.bak` auf 99 setzen) | ab `month_n >= 100`: `streetview_paused_reason=google_monthly`, keine weiteren Google-Aufrufe (auch kein Metadata), Navi: kein Panorama, Cache-Treffer weiter; danach Option entfernen und neu starten |
| Netz weg | Uplink aus (Telemetrie-Uplink-Menue) | Panorama-Anfrage endet ohne Bild, `google=err`, nach Netz zurueck + naechstem Abruf wieder `ok`; Zaehler zaehlt den Fehlversuch (wie abgerechnet) |
| Falscher Port | (nur Mock) | Binary mit Port != Proxy: kein Bild; nicht auf der Unit testen |
| Zaehler kaputt | `google-counter.json` loeschen | wird beim naechsten Aufruf/innerhalb 5 min aus `streetview-counter.json` neu geschrieben; Quelle der Wahrheit ist `streetview-counter.json` |

## T8 Launcher-Reset (nur beobachten)
Falls `streetview` abstuerzt: Launcher setzt den Symlink auf `streetview.factory` zurueck. `ksh $K postboot` -> rc 1, Zeile `FEHLT Symlink zeigt auf '/mnt/app/streetview.factory'`. Dann Rollback + Befund (core/Log) sichern.

## T9 Wiederholbarkeit
`rollback` -> Neustart -> `install` -> Neustart -> `postboot` rc 0. Schalter-Gegenproben: vorhandene Datei `value=off` bleibt bei install/rollback unveraendert (WARNUNG bei install).

## T10 Rollback
`ksh $K rollback` -> rc 0: `Schalter entfernt (war von uns angelegt, unveraendert)` (nur wenn von uns), `rollback fertig. Symlink: ... -> /mnt/app/streetview.factory`. Voller Neustart; danach Street View wie OEM (kein Proxy-Bezug). Kontrolle: `/mnt/app/streetview.mibr` weg, Factory-SHA unveraendert, `state/pkg-installed` weg.

## T11 Hygiene
`grep -c` der Key-Datei-Inhaltszeichen ist nicht moeglich/noetig; stattdessen Sichtkontrolle: `mibr-streetview.log`, `sv-binpatch.log`, mibmqtt-Log, `google-counter.json`, `streetview-counter.json`, `streetview-cache/session.json` enthalten weder `key=` mit Wert noch den Key (mibmqtt schwaerzt `key=***`, `session=***`). Der Autotest darf den Key nicht in den Bericht uebernehmen.
