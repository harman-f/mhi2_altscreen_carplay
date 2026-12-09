# Regressionsliste Connect-Modul (Unit, nur mit Slot vom Coordinator; Transfers mit -C, gefiltert)

Stand 2026-12-09. Jede Zeile: Aktion -> erwartet. "Aus" = Standardzustand des Moduls (alle Connect-Schalter aus). Fehler = Abbruch + Rollback des betroffenen Teils.

## A. Vor dem Slot (Baseline, lesend)
1. Stock-Navi: Zielsuche, Karte 2D/3D, Zielfuehrung kurz, Verkehr in der Karte -> Ausgangsbild festhalten.
2. Tankstellen-Dialog (Navi -> Tankstellen -> Weltkugel): Verhalten aus Baseline (Connect-Dialog erscheint ja/nein).
3. Connect-Kachel Kurzdruck: Skoda-Seite/Fehlerbild laut Baseline; Langdruck: heutiges Verhalten (kein Menue).
4. `connect-module.ksh check`: Paket-SHA ok, Zustand v2f; hosts, Flag, Wizard-Datei, Marker laut Baseline (alle "nein").

## B. Nach Install, vor Schaltern (alles aus, ein Neustart)
5. Stock-Navi unveraendert (Punkt 1): Karte, Suche, Zielfuehrung, keine neuen HMI-Neustarts (`hmi` stabil, Trace ohne NoClassDefFoundError).
6. Tankstellen-Dialog **fuel.online aus**: wie Baseline; **an** (Standard, E10 + Preis): Liste mit Preisen, kein Connect-Dialog; Sorte ueber `fuel.type` wechseln -> E5/Diesel.
7. Verkehr **ohne Netz** (WLAN/LTE aus): Navi bleibt bedienbar, keine Fehlermeldung, Verkehrsflaeche leer/Stock, `traffic.live` an/aus ohne Absturz.
8. Verkehr mit Netz: `traffic.live` an -> Meldungen/Fluss erscheinen; aus -> verschwinden beim naechsten Abruf.
9. Connect-Kachel **kurz**: Verhalten wie Baseline (Server aus); **lang**: Seite `connect` mit den Zeilen aus `menu.registry.json`, Standardwerte stimmen, Statuszeilen zeigen "Aus"/"Kein Neustart noetig".
10. `connect-module.ksh postboot`: keine WARNUNG, Marker da, `module:connect`-Zeilen sichtbar; ohne Marker ausgeblendet.
11. Earth/Street View: `earth.enabled` an -> Satellitenkarte; aus -> Stock-Karte; `streetview.enabled` aus -> kein Street-View-Button; an (nur mit Earth + Telemetrie) -> Ansicht, Radius ueber `streetview.radius`.

## C. Connect-Schalter einzeln (je ein Teil, Reihenfolge)
12. `connect.wizard_filter` an -> Datei `connect-wizard-filter.conf` auf Flash, Dialog ab naechstem Statuswechsel weg (sicher nach Neustart); aus -> Datei weg, OEM-Verhalten. Kein Neustart noetig fuer die Datei.
13. `connect.local_server` an (Kill-Datei darf nicht existieren) -> Status "Gestartet (wartet)", nach Neustart "Lauscht" (Listener 127.0.0.1:443 vor HMI-Start). `connect.nossl` folgt (Flag `/eso/hmi/no-ssl-cert-check` da, SD-Marker `created`).
13a. Zertifikate (Fix 2026-12-09): bei Server an liegen `server.crt`, `server.key` (Modus 600), `ca.crt` in `/fs/sda0/mib-telemetry/state/connect/` (nach `apply`/`connect-module.ksh certs`); ohne Erzeugungsweg meldet `connect-module.ksh check` FAIL und `status` `error=tls`; Schluesselinhalt nirgends in Logs. `netstat -an` zeigt `127.0.0.1.443 LISTEN`.
13b. Listener-Netz: mibmqtt gestoppt -> `connect-apply.ksh apply nowait` rc 3, hosts-Zeile weg, `error=bind`; mibmqtt gestartet -> naechster `apply nowait` setzt die Zeile (rc 0). Ohne Listener nie eine hosts-Umleitung (sonst OEM-Dialog "network connection is required" bei allen Online-Funktionen).
14. `connect.hosts_redirect` an: nur mit Server an; Server aus + hosts an -> Umleitung wird NICHT gesetzt (Log-WARNUNG). Mit Server: hosts-Zeile genau einmal, Backup `/fs/sda0/mibr-connect/backup/hosts.orig` = Original. Neustart.
15. Registrierung: kein Wizard, **kein ErrorCode 16** im Trace; bei Fehler: Registrierungssperre bis 15 Min. beachten (nicht in Schleife neu starten), Status zeigt `err16`/"Registrierung abgelehnt (Sperre bis 15 Min.)", Rohcode nur im Log.
16. Online-Dienste (Tankstellen, Traffic, Satellitenkarten) bei laufendem Server verfuegbar; Anfrage-Log `state/connect/requests.jsonl` auf SD ohne VIN/Zugangsdaten.
17. Kill-Datei `connect/disable` -> Status "Per Kill-Datei gestoppt", hosts-Umleitung wird beim naechsten apply entfernt.
18. `navi.quick` (experimentell): Standard aus, Zeile nur im Expertenmodus; Wert setzen -> Gate liest Datei, bei Fehler Stock.

## D. Rollback je Teil (Neustart nach Freigabe; danach Status pruefen)
19. hosts: Schalter aus (oder `connect-apply.ksh off`) -> hosts byte-gleich Original, Online-Dienste wie Baseline.
20. Flag: Schalter aus -> Flag nur entfernt, wenn von uns (`created`); Fremd-Flag bleibt.
21. Wizard-Datei: aus -> Datei weg, Dialog wie Baseline.
22. v2f.1: `connect-module.ksh rollback` -> Reihenfolge `apply off` -> `v2f1-gate rollback` (Zustand v2f, mibr1 + Gate v2d3) -> Marker weg; Navi/Tankstellen wie nach v2f; `v2f-gate.ksh rollback` nie davor.
23. Server/mibmqtt: `telemetry_connect_server=off`; mibmqtt-Rueckweg prev25 6e16d060 (Telemetrie-Thread).
24. Gesamt: nach Rollback `connect-module.ksh status` -> Marker fehlt, hosts/Flag/Wizard "nein", Stock-Navi wie Punkt 1.

## E. Abbruch sofort
HMI-Neustartschleife, TLS-Fehler im Log trotz Flag, Wizard bleibt und Registrierung scheitert nach 20 Min., Backup-Hash-Abweichung, `mount` bleibt rw, unbekannter SHA im Gate-check.
