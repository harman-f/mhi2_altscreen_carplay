# Gate v2f.3 - Tankpreise im Navi (Preis im Listennamen, Sortierung nach Entfernung)

PRIVAT. Offline gebaut, im Host-/Loader-/Installer-Mock-Test geprueft, **auf der Unit noch NICHT gelaufen**. Das Skript startet die Unit nicht neu.

## Zweck
Die Tankstellenliste der Navi-Online-POI-Kategorie 1 (Cache `/fs/sda0/mibr/cache/fuelprices.json` von mibmqtt) zeigt den Preis im Namen, z. B. `1,729 E10 · Aral Brilon` (`· zu` bei geschlossen, fehlender Preis = nur Name), sortiert nach Entfernung. Details siehe `FUEL_NAVI.md` im Quellbaum.

## Inhalt von `/fs/sda0/mibr-v2f3/` (SD)
- `service.dsi.poi_1.0.1.mibr3.jar` - 244810 B, SHA-256 `d4d32ea682250f84ead55e0812a53530dc5c07ec0a543ef576666561f66a369a` (nur das poi-Bundle; traffic-Bundle mibr2 und Boot-JAR v2d4 bleiben)
- `v2f3-gate.ksh` (check | install | rollback | status | postboot), `INSTALL.md`, `SHA256SUMS`

Versionsregel (BundleLoader): `1.0.1.mibr3` > `1.0.1.mibr2` > `1.0.1.mibr1` > `1.0.0.x`.

## Installation (Voraussetzung: v2f.1 exakt wie ausgeliefert, Boot-JAR v2d4)
```
ksh /fs/sda0/mibr-v2f3/v2f3-gate.ksh check      # rein lesend; verlangt Paket-SHA, v2f.1-Zustand, bekannte OEM-SHAs
ksh /fs/sda0/mibr-v2f3/v2f3-gate.ksh install    # mibr2-poi-Sicherung auf der SD, mibr3 per .new+SHA+mv; mibr2 bleibt liegen
```
Dann **voller Neustart** (`sync; sync; on -f rcc /usr/apps/mib2_ioc_flash reboot`) und `ksh /fs/sda0/mibr-v2f3/v2f3-gate.ksh postboot`. Jeder andere Ausgangszustand -> Abbruch ohne Aenderung (fail-closed). Ein spaeteres Boot-JAR kann ueber `/fs/sda0/mibr-v2f3/bootjar.accepted` (eine SHA-256 je Zeile) zugelassen werden.

Voraussetzung fuer sichtbare Wirkung: Schalter `/mnt/app/root/mibr/config/features/nav-fuelprices.conf` (value=on, optional `fuel=e10|e5|diesel`, `sort=dist|price|hmi`; Standard dist) und ein aktueller Cache (max. 12 h alt, Mitte max. 40 km entfernt).

## Rollback (zurueck nach v2f.1)
```
ksh /fs/sda0/mibr-v2f3/v2f3-gate.ksh rollback   # loescht genau die mibr3-Datei (SHA-geprueft); mibr2-poi bleibt/wird aus der SD-Sicherung wiederhergestellt
```
Danach voller Neustart; es gilt wieder v2f.1. Von Hand: `mount -uw /mnt/app; rm /mnt/app/eso/bundles/service.dsi.poi_1.0.1.mibr3.jar; mount -ur /mnt/app`.

## Erwartete Trace-Zeilen
Siehe `FUEL_NAVI.md` (Autotest-Liste). `postboot` extrahiert sie aus dem neuesten esotrace-Ordner.

## Risiken (ungeprueft auf der Unit)
- Namenslaenge 40 und das Zeichen U+00B7 im HMI-Font sind Schaetzungen; erst der Autotest bestaetigt sie.
- Die Detailansicht kann einen nativen POI-Namen an gleicher Stelle anzeigen statt unseres Namens mit Preis.
