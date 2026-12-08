# sm-journal: lesender Mitschnitt der HMI-State-Machine (Forschungswerkzeug)

Stand 2026-12-08. Privates Research-Repo; im öffentlichen Repo nichts ändern.

## Zweck

Am Fahrzeug die Event-IDs von ◀/▶ im Menü „Sport information" und die State-IDs der Sport-/Stoppuhr-Seiten
(Top-SM 553, Unter-SM 4) ermitteln. Hintergrund: `PFEIL_SPRUNG_KONZEPT_2026-12-08.md`, Schritt 0 / Variante (d).
Das Werkzeug ändert nichts am HMI; es hört nur zu.

## Verwendete API

- `de.vw.mib.sm.journal.SmJournals.registerSmJournalEx(SmJournalEx)` / `unregisterSmJournalEx` (öffentliche Journal-API,
  Registrierung läuft intern über den `hmiThreadInvoker`).
- Unsere Klasse `MibrSmJournal extends de.vw.mib.sm.journal.SmJournalExEmpty` überschreibt nur:
  `eventProcessing(int,short)`, `eventForwardingToStatemachine(int top,int event)`,
  `internal|triggered|untriggeredTransitionPerforming(int top,int sub,short state,short trans)`,
  `stateEntryActing(int,int,short,boolean)`, `stateExitActing(int,int,short)`.
- Zusatzwerte je Eintrag (nur lesend): `ServiceManagerStatemachine.statemachineManager.getCurrentStateIdForTopSmId(553)`
  sowie Datapool 69888 (Tab) und 14780 (Unter-View). 69888/14780 sind Modell-Datapool-IDs, daher zuerst
  `de.vw.mib.datapool.ModelDatapool` (OSGi-Dienst), dann Rückfall `ASLDatapool` (wie `MibrVehicleSource`). Nicht lesbar: `?` im Log.
  Nach einem Lesefehler wird die Quelle 500 Einträge lang nicht erneut versucht (keine Exception-Flut).

## Verhalten und Grenzen

- Aktiv NUR wenn `/fs/sda0/mibr-debug/sm-journal.on` beim Start von `MibrSmJournal.start()` existiert (einmalige Prüfung,
  kein Menüschalter). Sonst: eine Dateiprüfung, danach nichts.
- Callbacks (HMI-Thread) kopieren nur Zahlen in einen RAM-Ringpuffer (4096 Einträge; voll = ältester wird überschrieben,
  im Log als `# dropped=N`). Ein Daemon-Thread schreibt alle 2 s gebündelt.
- Log: `/fs/sda0/mibr-debug/sm-journal.log` (SD, nie Flash). Bei 2 MB Rotation auf `sm-journal.log.1` (ein alter `.1` wird
  gelöscht), also höchstens ca. 4 MB. Datei wird je Schreibvorgang geöffnet und geschlossen.
- Laufzeit max. 15 min ab Aktivierung, dann Journal abmelden, Rest schreiben, Ende. Neustart = neue Sitzung (Log wird angehängt).
- Jede Exception wird gefangen; Registrierung wird bis zu 30× im Abstand von 2 s wiederholt (HMI-Thread evtl. noch nicht bereit).
- Das Journal sieht ALLE Events und Transitionen der HMI (nicht nur Top-SM 553). Bei viel Verkehr kann der Ring überlaufen
  und die 2-MB-Rotation Altes verdrängen; deshalb nur kurz und gezielt bedienen (siehe `FAHRZEUG_ANLEITUNG.md`).

## Logformat (eine Zeile je Eintrag, Zeit in ms seit Start)

```
t=12345 k=trans-trg top=553 sub=4 st=93 tr=77 ev=- c553=93 tab=3 sv=0
```

| Feld | Bedeutung |
|---|---|
| `k` | `event` (jeder HMI-Event, nur `ev`), `fwd` (Event an Top-SM weitergeleitet: `top`,`ev`), `trans-int` / `trans-trg` / `trans-unt` (Transition, `top` `sub` `st` `tr`), `enter` / `exit` (State-Eintritt/-Austritt: `top` `sub` `st`) |
| `top` / `sub` | Top-SM-ID / Unter-SM-ID |
| `st` / `tr` | State- bzw. Transitionsnummer, so wie die SM sie meldet (ohne Klartextnamen) |
| `ev` | öffentliche Event-ID |
| `c553` | aktueller State von Top-SM 553 zum Zeitpunkt des Eintrags |
| `tab` / `sv` | Datapool 69888 / 14780 |
| `-` / `?` | Feld gilt nicht für diese Art / nicht lesbar |

Kopfzeilen: `# sm-journal start epoch=<ms>` (Wanduhr für t=0), `# registered`, `# dropped=N`, `# sm-journal end`.

## Log auslesen

SD-Karte entnehmen, am Rechner `mibr-debug/sm-journal.log` (und `.log.1`) kopieren. Auswertung z. B.:
`grep -E "k=(fwd|trans-trg|enter)" sm-journal.log`, ◀/▶-Kandidaten sind `ev=`-Werte, die nach jedem Tastendruck
auftauchen, State-IDs der Seiten stehen in `c553` und den `enter`-Zeilen. Danach `.on`-Datei löschen.

## Build (im Menü-JAR)

Der Einhängepunkt ist `MibrHomeCio.activate` (Start) und `deactivate` (Stopp), je ein `try/catch Throwable`.
`patches/mibr-sm-journal-hook.patch` enthält den Diff gegen `/tmp/fw` (Branch `claude/project-thread-ni7cli`, Stand
`fa276b3`; `git apply --check` geprüft):

1. `MibrHomeCio.java`: Aufruf `MibrSmJournal.start()` bzw. `.stop()`.
2. `toolchain/build_carplay_settings_home.sh`: drei neue Quellen in der javac-Liste, VOR `MibrHomeCio.java`:
   `MibrSmJournalLog.java`, `MibrSmJournalSink.java`, `MibrSmJournal.java`.
3. Die drei Dateien aus `java/` nach `modules/menu/source/java/de/mibr/hmi/` kopieren (nur lokal für den Build; nicht ins
   öffentliche Repo committen). `modules/menu/source/build.sh` sammelt `java/de/mibr/hmi/*.java` per `find`, dort genügt das Kopieren.
   Die Jar-Zeile (`jar cf ... de/mibr/hmi ...`) nimmt die Klassen automatisch mit.

Kompilierbar nur mit J9 (`-source 1.2 -target 1.2`) gegen die exakte MU1440-`lsd.jar`; `MibrSmJournal` benutzt
`de.vw.mib.sm.internal.ServiceManagerStatemachine` (internal, wie andere Klassen im Projekt `...widgets.internal.ServiceManager`).
Gegen `/tmp/cfr` (CFR-Quellen) wurde mit modernem javac übersetzt (keine Fehler), das ersetzt den J9-Build nicht.

## Tests

```
javac -d /tmp/smj-t java/MibrSmJournalLog.java java/MibrSmJournalSink.java tests/MibrSmJournalLogTest.java
java -cp /tmp/smj-t de.mibr.hmi.MibrSmJournalLogTest      # MIBR_SM_JOURNAL_LOG_TEST_PASS
python3 modules/menu/source/check_java12_syntax.py java/*.java tests/MibrSmJournalLogTest.java
```

Getestet: Format (inkl. `-`/`?`), Reihenfolge, Überlauf/Drop-Zähler, Laufzeitgrenze, Dateirotation und Größenschranke,
nicht beschreibbares Ziel. Nicht hostgetestet: `MibrSmJournal` selbst (braucht OEM-Klassen und das Fahrzeug).

## Rückbau

JAR wieder ohne diese Klassen bauen, oder einfach die `.on`-Datei nicht anlegen (Standardzustand).

## Einbindung im Produkt (beta6)

Quellen: `modules/menu/source/java/de/mibr/hmi/MibrSmJournal*.java`, Test `modules/menu/source/tests/MibrSmJournalLogTest.java`
(nur das Logformat; `MibrSmJournal` selbst braucht die OEM-Klassen und ist nicht hosttestbar). Hook: `MibrHomeCio.activate`
(`MibrSmJournal.start()` am Ende) und `MibrHomeCio.deactivate` (`MibrSmJournal.stop()` zuerst). Ohne `sm-journal.on` auf der SD
passiert nichts ausser einer Dateipruefung; es gibt keinen Menue- oder Konfigurator-Schalter. Herkunft: Research
`claude/project-thread-ni7cli` @9ae2357, `patches/mibr-sm-journal-hook.patch` von Hand angewandt (Kontext wich ab).
