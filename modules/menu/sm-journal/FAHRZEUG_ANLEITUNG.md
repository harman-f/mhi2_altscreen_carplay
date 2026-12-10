# Fahrzeug-Anleitung: HMI-Mitschnitt für Pfeil-Events (Beifahrer, Fahrzeug steht, Zündung an)

Voraussetzung: Menü-JAR mit sm-journal ist installiert (siehe README). SD-Karte im Fahrzeug, kein Eingriff am Flash.

1. SD-Karte am Rechner: Ordner `mibr-debug` anlegen (falls nicht vorhanden), darin eine leere Datei `sm-journal.on`. Alte `sm-journal.log*` löschen.
2. SD-Karte ins Auto, Zündung aus, wieder an, Neustart des Infotainments abwarten (Start = Beginn der 15 Minuten).
3. Direkt danach: Fahrzeugmenü, Seite „Sport information" (Rundinstrumente) öffnen.
4. ◀ drücken, 3 s warten, ◀ drücken, 3 s warten, ◀ drücken, 3 s warten.
5. ▶ drücken, 3 s warten, ▶ drücken, 3 s warten, ▶ drücken, 3 s warten.
6. Stoppuhr-Seite aufrufen (Pfeil ▶ bzw. so, wie sie ab Werk erreichbar ist), Stoppuhr einmal starten und stoppen, 3 s warten.
7. „Zurück" (Zurück-Taste/Menü), 3 s warten.
8. Notizen auf Papier: Reihenfolge und Zeit der Tasten (z. B. „◀ ◀ ◀ ▶ ▶ ▶ Stoppuhr Zurück"), welche Seite nach welchem Druck sichtbar war.
9. Zwei bis drei Minuten nach dem letzten Druck warten, damit der letzte Block geschrieben ist (alle 2 s); Zündung aus.
10. SD-Karte entnehmen, `mibr-debug/sm-journal.log` (und `.log.1`, falls vorhanden) kopieren und zurückschicken. Die Datei `sm-journal.on` löschen, damit der Mitschnitt beim nächsten Start aus ist.

Hinweise: nicht länger als die 15 Minuten ab Start trödeln, sonst endet der Mitschnitt vor den Tastendrücken.
Nicht während der Fahrt bedienen. Weitere Menüs bitte nicht durchklicken (der Log wird sonst unnötig voll).
