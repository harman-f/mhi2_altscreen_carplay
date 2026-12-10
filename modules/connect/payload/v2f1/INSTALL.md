# Gate v2f.1 - Diagnose-Upgrade von v2f (nur Logging, kein neues Verhalten)

PRIVAT. Offline gebaut und im Mock-/Loader-Test geprueft, **auf der Unit noch NICHT gelaufen**. Das Skript startet die Unit nicht neu.

## Zweck
Die bisherigen `[MIBR] ...`-Zeilen gingen nach `System.out` des J9 - das wird nirgends erfasst. v2f.1 schreibt sie zusaetzlich ueber den OEM-Logger (`de.eso.util.logging.Logger`, Stufe info; Trace-Format `<thread> | <logger>: <text>`) bzw. im Boot-JAR ueber den lsd-Logger (`ServiceManager.logger2.info(16384)`, wie die OEM-`CoreServiceController`-Zeilen) und pflegt je Komponente eine kleine Statusdatei auf der SD. Zusaetzlich (nur Log): `CoreServiceModelHandler.setCarNetRegistrationState` meldet jeden Wert (Property 1310029, vermutet = Datapool 72065, Guard des "erster Online-Dienst / Start-Assistent"-Popups 333).

## Inhalt von `/fs/sda0/mibr-v2f1/` (SD)
- `service.dsi.poi_1.0.1.mibr2.jar` - 244080 B, SHA-256 `c5d659ecd18c3848c39f25634c2bc4930d525dffab0304f472ba057e2ba0ce78`
- `service.onlinetraffic_1.0.1.mibr2.jar` - 96792 B, SHA-256 `9099cd279848e497ee5bc08ebf0a4008f92a8cc72c57e0e2b5e1c1e29ba4de5d`
- `MIBR-GoogleEarthGate.jar` - 81927 B, SHA-256 `814ad82b4798eec38d7fde56062b5a94d384247fc42e7e757e2fc25930f87339` (Boot-JAR **v2d4** = v2d3 + Diagnose + `CoreServiceModelHandler`; weiterhin ohne `de.eso.*`-Klassen)
- `v2f1-gate.ksh` (check | upgrade | rollback | status | postboot), `INSTALL.md`, `SHA256SUMS`

Versionsregel (BundleLoader): `1.0.1.mibr2` > `1.0.1.mibr1` > `1.0.0.20190225-11xx`.

## Upgrade-Pfad (Voraussetzung: v2f ist installiert, exakt wie ausgeliefert)
```
ksh /fs/sda0/mibr-v2f1/v2f1-gate.ksh check      # rein lesend; verlangt Paket-SHA, bekannte OEM-SHAs, mibr1 + Boot-JAR v2d3 im Sollzustand
ksh /fs/sda0/mibr-v2f1/v2f1-gate.ksh upgrade    # Sicherung auf der SD (state/), mibr2 per .new+SHA+mv, Boot-JAR v2d4, dann genau die 2 mibr1-Dateien loeschen
```
Dann **voller Neustart** (`sync; sync; on -f rcc /usr/apps/mib2_ioc_flash reboot`) und `ksh /fs/sda0/mibr-v2f1/v2f1-gate.ksh postboot`. Jeder andere Ausgangszustand (unbekannter SHA, Boot-JAR nicht v2d3, mibr2 schon da) -> Abbruch ohne Aenderung. `lsd.sh`, der v2f-Block und `/fs/sda0/mibr-v2f/state/installed` bleiben unberuehrt; OEM-Dateien werden nie angefasst. Schalter (`nav-fuelprices.conf`, `telemetry-traffic.conf`) wie bisher ueber `v2f-gate.ksh switch-on|...`.

## Erwartete Zeilen
Esotrace (`postboot` listet sie; Format `... | <Logger-Name>: <Text>`):
- `[MIBR] PoiOnlineSearchImpl v2f.1 loaded` (beim Start des POI-Bundles, auch ohne Schalter)
- `[MIBR] PoiOnlineSearchImpl v2f.1: hook precheckDynamicPOICategory category=<n> -> OEM|local (switch on)` bei jedem Hook-Aufruf (auch Schalter aus), danach wie bisher `precheck ...`, `startSelection ...`, `valueList ...`
- `[MIBR] RouteDump: run() called wayPoints=<n> result=<r> switch/outcome=off|written|written-fallback|write-failed [-> <dir>/mibr-traffic-route.json]` - bei **jedem** `GetNewDataResultEvent.run()` (auch Schalter aus), hoechstens 1 Zeile / 10 s, Ergebniswechsel sofort. Ziel `/ramdisk`, sonst `/tmp`, nie die SD.
- `[MIBR] ServiceGate: ...` (Schalterzustand, mapStatus, precheck) und `[MIBR] RegState: carNetRegistrationState(1310029) original=<n> sent=<m> filter=ON|off rawAuthStatus=<r> (raw 1->1, 2->2, 3->0, else 4 ...)` bei jedem Setzen des Status (raw -99 = nicht lesbar).
Statusdateien (ueberschreibend, nie wachsend, hoechstens alle 10 s; `postboot` gibt sie aus): `/fs/sda0/mibr-v2f/state/runtime-poi.txt`, `runtime-route.txt`, `runtime-gate.txt` mit `component`, `ts` (ms), `lastEvent`, `events`, `count.*`, `lastError`. Fehlt eine Datei, lief die Komponente nicht oder die SD ist read-only gemountet (Java remountet nie).
`postboot` meldet **WARNUNG**, wenn eine mibr2-Datei fehlt, ein anderer Gewinner laeuft, das Boot-JAR nicht v2d4 ist oder der lsd.sh-Block fehlt.

## Notloesung: Connect-Wizard-Filter (Schalter, Standard AUS)
`CoreServiceModelHandler.setCarNetRegistrationState(n)` (Boot-JAR v2d4) schreibt `n` nach Property 1310029. **Nur wenn** `/mnt/app/root/mibr/config/features/connect-wizard-filter.conf` existiert, wird `n` = 1 oder 2 durch 4 ersetzt (vermuteter Guard des Popups 333 / Datapool 72065 ==1||==2); alle anderen Werte und der Zustand "Datei fehlt" (Standard) = unveraendertes OEM-Verhalten.
```
ksh /fs/sda0/mibr-v2f1/v2f1-gate.ksh wizard-filter on     # legt die Datei an (schreibt kurz /mnt/app rw)
ksh /fs/sda0/mibr-v2f1/v2f1-gate.ksh wizard-filter off    # entfernt sie = OEM-Verhalten
ksh /fs/sda0/mibr-v2f1/v2f1-gate.ksh status               # zeigt "Connect-Wizard-Filter ...: AN|aus"
```
Der Schalter wird bei **jedem** Aufruf frisch gelesen (nicht statisch): Wirkung zur Laufzeit ab dem naechsten Statuswechsel; ein bereits geschriebener Wert aendert sich nicht rueckwirkend - fuer einen sicheren Stand voller Neustart. Voraussetzung ist v2d4 im Bootclasspath (nach upgrade + Neustart). Der Schalter ist unabhaengig von upgrade/rollback und bleibt liegen; vor einem Rollback nach v2f ggf. `wizard-filter off`.
Log (immer, auch Filter aus): `[MIBR] RegState: carNetRegistrationState(1310029) original=<n> sent=<m> filter=ON|off rawAuthStatus=<r> ...`; `runtime-gate.txt` zaehlt `count.carNetRegistrationState` und `count.filtered`.

## Rollback (zurueck nach v2f)
```
ksh /fs/sda0/mibr-v2f1/v2f1-gate.ksh rollback   # mibr1 aus der SD-Sicherung (SHA-geprueft) zurueck, genau die 2 mibr2-Dateien loeschen, Boot-JAR v2d3 zurueck
```
Danach voller Neustart; es gilt wieder v2f (dessen eigener Rollback `ksh /fs/sda0/mibr-v2f/v2f-gate.ksh rollback` stellt wie bisher v2d2 her). **Nicht** `v2f-gate.ksh rollback` vor dem v2f.1-Rollback ausfuehren (es loescht nur mibr1, mibr2 bliebe liegen). Von Hand: `mount -uw /mnt/app; rm /mnt/app/eso/bundles/*mibr2.jar; mount -ur /mnt/app` (mibr1 muss vorher aus `state/*.bak` zurueckkopiert werden, sonst gewinnt OEM).

## Risiken (ungeprueft auf der Unit)
- Der OEM-Logger-Pfad ist nur ueber Bytecode/Stub belegt (info liegt ueber der Standardstufe `fine` aus `logger.properties`); falls die Unit-Konfiguration abweicht, bleiben die Statusdateien als zweiter Kanal.
- `ServiceManager.logger2.info(16384)` im Boot-JAR: Klassenmaske 16384 und Sichtbarkeit im Trace nur aus den OEM-Zeilen abgeleitet.
- Statusdateien brauchen eine schreibbare SD; ohne sie bleibt nur das Trace.
