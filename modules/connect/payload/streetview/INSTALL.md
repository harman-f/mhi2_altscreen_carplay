# Paket mibr-streetview (MU1440 P4526) - PRIVAT, nicht veroeffentlichen

Stand 2026-12-09. Offline gebaut und im Mock (`tests/run-mock-test.sh`) geprueft, **auf der Unit nicht gelaufen**. Das Skript startet die Unit nicht neu und loescht nichts vom OEM.

## Zweck / Bestandteile
Street View der MU1440 laeuft ueber den mibmqtt-Proxy `127.0.0.1:8181` (Branch `work/192-sv-quota`, baut auf `work/192-go127-qnx` auf) statt direkt gegen Google.
1. **Binaerpatch** (`sv-binpatch.ksh` + `streetview.patched`, Details `../binpatch/README.md`): die vier URLs im nativen `/mnt/app/streetview.factory/streetview` (sha 4c832958...) zeigen auf `http://127.0.0.1:8181/...`. Es entsteht `/mnt/app/streetview.mibr/` (gepatchtes Binary + Symlinks auf res/streetview.cfg/streetview_launcher der Factory), nur der Symlink `/mnt/app/streetview` wird umgebogen. Das OEM-Verzeichnis bleibt unberuehrt; setzt der Launcher in einer Crash-Schleife zurueck, laeuft automatisch das Original.
2. **Schalter-Default AN**: `/mnt/app/root/mibr/config/features/google-streetview.conf` (`MIBR_STREETVIEW/1`, `revision=1`, `value=on`) wird nur angelegt, wenn sie fehlt. Vorhandene Dateien (auch `value=off`) werden nie veraendert; Rollback loescht die Datei nur, wenn sie noch exakt unser Stand ist. Gelesen von Java-Gate und mibmqtt (dort ist Street View ohnehin Default an, nur eine kaputte Datei = aus).
3. **Java-Gate**: `MibrStreetViewGate` steckt im Boot-JAR **v2d4** (`/mnt/app/eso/hmi/lsd/jars/MIBR-GoogleEarthGate.jar`, SHA-256 `814ad82b4798eec38d7fde56062b5a94d384247fc42e7e757e2fc25930f87339`, v2c enthaelt dieselben Street-View-Klassen). Wird hier **nicht** installiert oder gebaut, `check`/`postboot` melden nur, ob das JAR da ist.
4. **Key**: `/fs/sda0/mibr/google_maps_api_key` (nur Existenzpruefung, Inhalt wird nie gelesen oder ausgegeben).

## Voraussetzungen
- mibmqtt mit Street-View-Modul und Kontingent (`work/192-sv-quota`) laeuft und lauscht auf 127.0.0.1:8181 (Telemetrie an, Street View nicht per Konfigurator/Schalter ausgeschaltet).
- Key-Datei auf der SD; Boot-JAR v2d4; Earth-Gate aktiv (Street View haengt an der Google-Earth-Karte).
- `install` verweigert ohne Listener (Ausnahme `install force`, dann bleibt Street View bis zum Proxy ohne Bild).

## Installation (SD-Ordner `/fs/sda0/mibr-streetview/`)
```
ksh /fs/sda0/mibr-streetview/mibr-streetview.ksh check      # aendert nichts ausser dem SD-Log
ksh /fs/sda0/mibr-streetview/mibr-streetview.ksh install    # Binaer-Patch + ggf. Schalter; Sicherungen auf der SD (state/)
# voller Neustart: sync; sync; on -f rcc /usr/apps/mib2_ioc_flash reboot
ksh /fs/sda0/mibr-streetview/mibr-streetview.ksh postboot   # rc 0 = Symlink, Binary, Listener ok
```
`status` zeigt den Zustand jederzeit. Alle Pruefungen sind fail-closed (SHA-256 von Paketdateien, Factory-Binary P4526, Symlink-Ziel). `/mnt/app` ist nur waehrend des Schreibens rw.

## Rollback
```
ksh /fs/sda0/mibr-streetview/mibr-streetview.ksh rollback   # Symlink auf Factory, streetview.mibr weg, eigener Schalter weg
# danach voller Neustart
```
Von Hand (Notfall): `mount -uw /mnt/app; rm /mnt/app/streetview; ln -s /mnt/app/streetview.factory /mnt/app/streetview; mount -ur /mnt/app`.
Street View nur stummschalten (ohne Rollback): `value=off` in der Schalterdatei (Konfigurator) bzw. Key-Datei entfernen; dann liefert der Proxy "kein Panorama".

## Kontingent / Diagnose (mibmqtt, siehe `tools/g0e/mibmqtt/STREETVIEW.md`)
- Zaehler `/fs/sda0/mib-telemetry/state/google-counter.json` (`month_n` = abgerechnete Google-Aufrufe diesen UTC-Monat, Kacheln + Static; Cache-Treffer und Metadata zaehlen nicht).
- Limit `streetview_monthly` (options.conf `telemetry_streetview_monthly`, Default und Maximum 90000): bei Erreichen pausiert der Proxy wie ohne Key (`paused_reason=google_monthly`).
- Menue-Diagnose `google=ok|err|never` in `/tmp/mibr-connect.status`.

## Risiken (ungeprueft auf der Unit)
- Ob das gepatchte `streetview` auf der Unit startet und `127.0.0.1:8181` verwendet, ist unbelegt (keine Emulation).
- `/mnt/app/root/mibr/config/features` muss auf der Unit existieren; fehlt das Verzeichnis, legt `install` es an (nur dort, nichts OEM).
- connect-apply.ksh schreibt `/tmp/mibr-connect.status` komplett neu; `google=` fehlt dann bis zu 60 s (mibmqtt setzt die Zeile nach).
- Ein Update/UOTA, das /mnt/app neu schreibt, kann Symlink/Schalter zuruecksetzen (`postboot` meldet das).
