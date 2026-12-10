# MIB-Konfigurator – Projektdatei und SD-Export (P0.5)

## Projekt speichern oder SD exportieren?

Die globale Kopfzeile bietet drei getrennte Aktionen:

- **Projekt laden**: `mibr-project.json` öffnen und den gesamten Editorzustand wiederherstellen
- **Projekt speichern**: versioniertes, editierbares JSON-Projekt; Zielordner wird vom Browser festgelegt beziehungsweise vom Benutzer gewählt
- **Auf SD-Karte exportieren**: nur die derzeit mit Fahrzeug-Runtime belegte Datei `/mibr-menu/mibr-menu.txt`

Die automatische Browser-Sicherung unter `localStorage["mibr-project/1:autosave"]` ist keine Projektdatei. Sie ersetzt keine regelmäßige Dateisicherung. Der Editor darf nicht ohne ausdrückliche Freigabe in den Ordner der HTML-Datei oder auf die SD-Karte schreiben.

## Projektformat

`schema: "mibr-project/1"`, `version: 1`:

```json
{
  "schema": "mibr-project/1",
  "version": 1,
  "vehicle": {
    "brand": "skoda",
    "headUnit": "MU1440",
    "cluster": "AID10"
  },
  "menu": {
    "v": 2,
    "build": "v2",
    "brand": "skoda",
    "name": "",
    "rootDe": "",
    "rootEn": "",
    "tree": [],
    "unused": []
  },
  "viewProfiles": {
    "schema": "mibr.nav-view-profiles/3",
    "version": 3,
    "vehicle": {
      "brand": "skoda",
      "headUnit": "MU1440",
      "cluster": "AID10"
    },
    "global": {},
    "views": {
      "center": {},
      "wide": {},
      "full": {}
    },
    "meta": {"runtimeCompatible": false, "extra": {}}
  }
}
```

Optional (seit P0.10) kommen zwei Top-Level-Objekte hinzu, `options` und `keys` (seit Katalog 11 / beta10.2 ein drittes, `switches`, siehe „Schalterdateien“) (Systemeinstellungen der Einheit, siehe Abschnitt „Systemeinstellungen“). Schema und Version bleiben `mibr-project/1` / `1`; fehlen die Felder (ältere Projektdateien), gelten die Standardwerte der Einheit.

Das Beispiel zeigt **nur die Struktur**, keine vollständige oder gültig installierbare Konfiguration: `menu.tree`, `viewProfiles.global` und die drei Views benötigen konkrete Werte. Ein echter Export enthält sie. Bei Import werden die drei Fahrzeugkontexte gegeneinander geprüft. Der Menüeditor verwendet sein bewährtes JSON-Modell mit den ursprünglichen IDs und Funktionen; die View-Profile enthalten die Safe Areas `{x,y,w,h}` (x/y Ursprung links oben, Pixel, in der derzeitigen Referenz `1010×376`).

### Migration und Quellformate

- Die vorhandenen Browser-Daten des Menü-Editors und der Nav-Views bleiben erhalten und werden beim ersten P0.5-Start in den gemeinsamen Projekt-Autospeicher übernommen.
- Bisherige Menüdateien `MIBR_MENU/1` mit CRC32 können weiterhin im Menü-Editor (erweiterte Dateiaktionen) gelesen werden.
- View-Profil-JSON und `.conf` v1/v2 bleiben als Einzelformate im erweiterten View-Bereich erhalten. P0.5 erweitert das interne v2-Profil um optionale, abschaltbare Center-HUD-Elemente und den nur für die Vorschau gedachten Kartenhintergrund.
- Es gibt keine automatische Installation von View-Profilen ins Fahrzeug.
- Ab P0.9.8 gilt `mibr.nav-view-profiles/3`. v1- und v2-Dateien (JSON und `.conf`) werden weiterhin importiert und beim Import durch Ergänzen von Standardwerten auf v3 angehoben; gespeicherte v2-Daten im Browser (`mibr-nav-view-mockup/2`) werden beim Laden migriert. Projekt-Dateien (`mibr-project/1`) mit v2-Profilen bleiben importierbar.

## Ausgabe auf die SD-Karte

Die native Menüdatei ist bereits definiert und wird über **Erweitert → Menü laden** vom Fahrzeug eingelesen:

```text
SD-Karten-Stammverzeichnis/
└── mibr-menu/
    └── mibr-menu.txt
```

Die Datei wird im unveränderten `MIBR_MENU/1`-Format mit `catalog=11`, `brand=skoda`, Zeilenstruktur und CRC32 erstellt.

Der aktuelle SD-Export ist ausdrücklich für **Škoda / MU1440 / AID10** freigegeben. Andere Hardwarekombinationen werden bis zu einer belegten Kompatibilität abgewiesen. Menüfehler verhindern den Export.

**Direct-write:** In Chromium-basierten Browsern mit `showDirectoryPicker` wählt der Benutzer das **Stammverzeichnis der SD-Karte**; der Editor legt `mibr-menu/` bei Bedarf an. Bei bereits vorhandener Menüdatei fragt er nach, bevor er überschreibt.

**Fallback:** Ohne Verzeichniszugriff erstellt der Editor `mibr-sd-menu.zip`; es enthält **nur** `mibr-menu/mibr-menu.txt`. Das ZIP muss manuell in das Stammverzeichnis der SD-Karte entpackt werden.

**Nicht enthalten:** `mibr.nav-view-profiles/3` und Safe-Area-Konfigurationen besitzen derzeit **keinen nachgewiesenen fahrzeugseitigen Loader**. Der Editor schreibt die View-Profile weiterhin nicht automatisch auf die SD-Karte. Siehe Abschnitt „View-Profile /3“ für den geplanten Zielpfad.

## View-Profile /3 (P0.9.8)

`viewProfiles.schema` ist `mibr.nav-view-profiles/3` mit `version: 3`. Gegenüber /2 kommen hinzu:

| JSON | `.conf`-Schlüssel | Werte, Standard |
| --- | --- | --- |
| `views.<center\|wide\|full>.geometry.zoom` | `view.<id>.geometry.zoom` | String `inherit`, `70`, `85`, `100`, `125`, `150`; Standard `inherit` (globaler CarPlay-Cockpit-Zoom) |
| `global.transition.enabled` | `global.transition.enabled` | Boolean; in `.conf` **`1`/`0`**, nicht `true`/`false`; Standard `0` |
| `global.transition.mode` | `global.transition.mode` | `cycle` oder `panels`; Standard `cycle` |
| `global.transition.gap_ms` | `global.transition.gap_ms` | Ganzzahl 100..3000; Standard 500 |
| `global.transition.min_interval_ms` | `global.transition.min_interval_ms` | Ganzzahl 500..60000; Standard 3000 |

Die Geometrie ist eine Eigenschaft der View und wird für jede View ausgegeben, unabhängig davon, ob der Modus `inherit` oder `custom` ist (wie `safeArea`). Kopieren und Zurücksetzen eines Profils verändern weder Safe Area noch `geometry`. Ungültige Werte (z. B. Zoom `90`, `gap_ms` 50) werden beim Import abgelehnt.

**`.conf`-Aufbau:** Erste Zeile `MIBR_NAV_VIEW_PROFILES/3`, dann `version=3`, Fahrzeugkontext, `global.*`, `global.transition.*`, je View `mode`, `safeArea.*`, `geometry.zoom` und (nur bei `custom`) `carplay.*`, `native.*`, `guidance.*`, danach unbekannte Schlüssel und zuletzt `crc32=<8 hex>`. Die Prüfsumme ist CRC32 über alle Zeilen vor der `crc32`-Zeile (jeweils inklusive `\n`).

**Unbekannte Schlüssel bleiben erhalten:** Beim `.conf`-Import wird jeder Schlüssel, den der Editor nicht kennt (z. B. vom Head Unit geschrieben), unverändert in `viewProfiles.meta.extra` (`{schlüssel: wert}`) übernommen und beim Export sortiert vor der `crc32`-Zeile wieder ausgegeben. Schlüssel dürfen nur `A-Za-z0-9_.-` enthalten, Werte keine Zeilenumbrüche, und sie dürfen keinen vom Editor verstandenen Schlüssel überdecken.

**Geplanter Fahrzeugpfad (Loader noch nicht vorhanden):** Die Head Unit soll genau diese Datei lesen:

```text
/mnt/app/root/mibr/config/cockpit/view-profiles.conf
SD-Transport: /mibr-config/view-profiles.conf
```

Der Fahrzeug-Loader ist für r13 geplant und **noch nicht vorhanden**. Bis dahin ist die Datei nur ein Editor-Austauschformat; `meta.runtimeCompatible` bleibt `false`.

## Systemeinstellungen (P0.10)

Projektweite Einstellungen der Einheit, im Reiter „View-Konfigurator“ unter „System (Einheit)“. Gespeichert als optionale Top-Level-Felder `options` und `keys`; fehlende Teile werden mit den Standardwerten ergänzt, ungültige Werte lehnt der Import ab. Der SD-Export schreibt sie nach `/mibr-config/keys.conf` und `/mibr-config/options.conf` (s. „SD-Export“). Die Unit lädt diese Dateien noch nicht, die Oberfläche zeigt „Fahrzeugseite folgt“.

| JSON | Einheit-Schlüssel | Werte, Standard |
| --- | --- | --- |
| `options.viewConfigMode` | Modus der CarPlay-/Navi-Einstellungen (Fahrzeugseite folgt) | `global` (wie bisher, im Auto-Menü einstellbar) oder `perView` (Werte je Ansicht nur aus den Editor-Dateien); `global` |
| `options.carplayNav` | `carplay_nav` (MIBR_CARPLAY_NAV/1) | Boolean, `false` |
| `options.language` | Menüsprache | `AUTO`, `de`, `en`; `AUTO` |
| `options.expertMode` | `expert_mode` | Boolean, `false` |
| `options.sdLog` | `sd_log` | Boolean, `false` |
| `options.telemetry` | `telemetry_enabled` | Boolean, `false`; startet den Telemetrie-Dienst von der SD-Karte (MQTT, r17) |
| `options.audioUpmix` | `audio_upmix` | `off`, `normal`, `intense`; `off`. CarPlay UpMix, Aus / Normal / Intensiv; wirkt ab der nächsten Wiedergabe |
| `options.cockpitPhone` | `cockpit_phone_mode` | `vehicle`, `carplay`; `vehicle`. Cockpit-Telefon: Fahrzeug / CarPlay, welches Telefon das Cockpit zeigt, solange CarPlay verbunden ist; wirkt ohne Neustart |
| `options.devVncEnabled` | `dev_vnc_enabled` | Boolean, `false`. Entwicklerwerkzeug Bildschirm-Fernansicht (VNC), Zugang nur über SSH-Tunnel. Geplante Einheitendatei `features/dev-vnc.conf` (`MIBR_DEV_VNC/1`, Schlüssel `enabled=0\|1`), wird vom SD-Export noch nicht geschrieben |
| `options.devVncFps` | `dev_vnc_fps` | `1`, `2`, `5` (Bilder/s); `2`. Schlüssel `fps` derselben Datei |
| `options.devVncAutoOffMin` | `dev_vnc_autooff_min` | `10`, `30`, `60` (min); `30`. Schlüssel `autooff_min` |
| `options.devVncKombi` | `dev_vnc_kombi` | Boolean, `false`. Zweiter VNC-Bildschirm mit der Kombi-Karte; Schlüssel `kombi=0\|1` |
| `options.devVncAllowLte` | `dev_vnc_allow_lte` | Boolean, `true`. VNC auch über LTE (verbraucht Datenvolumen); Schlüssel `allow_lte=0\|1` |
| `options.devVncLteFps` / `devVncLteAutoOffMin` / `devVncLteKombi` / `devVncInput` | `dev_vnc_lte_fps` (`1`/`2`/`5`; `1`) / `dev_vnc_lte_autooff_min` (`10`/`30`/`60`; `10`) / `dev_vnc_lte_kombi` (Boolean, `false`) / `dev_vnc_input` (Boolean, `true`) | LTE-Profil und Eingabe-Weiterleitung; Schlüssel `lte_fps`, `lte_autooff_min`, `lte_kombi`, `input` |
| `options.googleEarth` | `google_earth_enabled` | Boolean, `false`; Ein/Aus der Satellitenkarte, nur wirksam mit installiertem Zusatzmodul, wirkt nach vollständigem Neustart |
| `options.scaling.mainZoom` / `clusterZoom` | `scaling.main.zoomFactor` / `scaling.cluster.zoomFactor` | `AUTO`, `70`, `85`, `100`, `125`, `150`; `AUTO` |
| `options.scaling.mainPhysical` / `clusterPhysical` | `scaling.main.physicalSize` / `scaling.cluster.physicalSize` | 50–200 % in 10-%-Schritten (r15j): 100/120/130/150 % als `BASE`/`P20`/`P30`/`P50`, alle anderen Stufen als Zahl `50` … `200`; `BASE` |
| `keys.viewStep` | `key.view_step` | Taste aus der Tabelle, `4/40` |
| `keys.viewResyncLong` | `key.view_resync_long` | nur Tasten mit langem Druck (`4/40`, `4/41`, `4/44`), `4/40` |
| `keys.carplaySwitchLong` | `key.carplay_switch_long` | wie oben, `4/44` |
| `keys.menu` | `key.menu` | OEM-KeyListener-Code (dezimal) 16 MENU, 1 MEDIA, 2 TELEFON, 3 NAVIGATION, 5 CAR, 6 SETTINGS, 17 KLIMA, 33 HOME, 34 SMARTPHONE; `16` |
| `keys.zoomWheelSource` | `zoom.wheel_source` | Encoder-ID `40` (rechts) oder `44` (links); `40` |
| `keys.zoomWheelAuto` | `zoom.wheel_auto` | Boolean, `false` |

Die Tastentabelle (Keyboard/Key) steht einmal im HTML (`KEYS` im Skript `mibr-system-settings`) und ist dort erweiterbar: 4/40 Lenkrad rechts Rollen-Druck, 4/41 rechts Zurück, 4/53 rechts Telefon, 4/46 links oben, 4/47 links unten, 4/44 links Rollen-Druck, 4/50 Sprache, 13/116 Home, 13/78 Menü. Die Power-Taste wird nicht angeboten.

### Neue View-Schlüssel (P0.10)

Pro View (`views.<id>`), wie die übrigen Schlüssel nur im Modus `custom` in der `.conf` (`view.<id>.…`); fehlen sie in älteren Dateien, gelten die Standardwerte (`guidance.display`/`line` aus den globalen Legacy-Werten):

| JSON | Werte, Standard |
| --- | --- |
| `carplay.speedLimit` | `yes`, `no`, `user`; `user` |
| `carplay.compass` | `yes`, `no`, `user`; `user` |
| `carplay.mapNight` | `auto`, `light`, `dark`; `auto` |
| `guidance.display` | `side`, `top`, `both` (nav_display); `side` |
| `guidance.line` | `dist`, `street`, `off` (nav_line); `dist` |

Fahrzeugseitig werden diese Werte je View noch nicht ausgewertet („Fahrzeugseite folgt“).

## Qualitätssicherung

Die GitHub-Action `menu-editor-p04-smoke.yml` prüft mit jsdom und JSZip den bisherigen Menüeditor, vier Hauptreiter, das modulare Center-Mockup, View-/Safe-Area-Einstellungen, gemeinsame JSON-Autosicherung, den nativen CRC32-Menütext, den ZIP-Inhalt und den simulierten Schreibpfad unter `mibr-menu/mibr-menu.txt`.

Es handelt sich um einen Browser-Mock-up-Test, **nicht** um einen Fahrzeugtest. Änderungen an BAP-/RGI-Navigation oder Java-Native-Runtime werden hierdurch nicht implementiert.

## SD-Export (P0.12)

„Auf SD-Karte exportieren“ schreibt in das gewählte SD-Stammverzeichnis. Ohne Ordnerzugriff wird ein ZIP mit derselben Struktur erzeugt. Der Export ist nur für Škoda MU1440/AID10 freigegeben, und Prüffehler im Menü verhindern ihn.

| SD-Datei | Inhalt | Lädt die Unit heute |
| --- | --- | --- |
| `/mibr-menu/mibr-menu.txt` | `MIBR_MENU/1`, unverändert (kein `export.id`, das Format ist streng) | ja |
| `/mibr-config/view-profiles.conf` | `MIBR_NAV_VIEW_PROFILES/3` wie der `.conf`-Export, plus Zeile 3 `export.id=` | nein, Fahrzeugseite folgt |
| `/mibr-config/keys.conf` | `MIBR_KEYS/1`: `version=1`, `export.id`, `key.view_step`, `key.view_resync_long`, `key.carplay_switch_long`, `key.menu`, `zoom.wheel_source`, `zoom.wheel_auto` (`0`/`1`) | nein |
| `/mibr-config/options.conf` | `MIBR_OPTIONS/1`: `version=1`, `export.id`, `view_config_mode` (`global`/`per_view`), `carplay_nav`, `expert_mode`, `sd_log`, `telemetry_enabled` (`on`/`off`), `google_earth_enabled` (`on`/`off`), `audio_upmix` (`off`/`normal`/`intense`), `cockpit_phone_mode` (`vehicle`/`carplay`), `dev_vnc_enabled` (`on`/`off`), `dev_vnc_fps` (`1`/`2`/`5`), `dev_vnc_autooff_min` (`10`/`30`/`60`), `dev_vnc_kombi` (`on`/`off`), `dev_vnc_allow_lte` (`on`/`off`), `dev_vnc_lte_fps` (`1`/`2`/`5`), `dev_vnc_lte_autooff_min` (`10`/`30`/`60`), `dev_vnc_lte_kombi` (`on`/`off`), `dev_vnc_input` (`on`/`off`), `menu.language` (`AUTO`/`de`/`en`), `scaling.{main,cluster}.zoomFactor`, `scaling.{main,cluster}.physicalSize` | nein |
| `/mibr-config/mibr-project.json` | Projektdatei mit `exportId`, nur zum Zurückladen in den Editor | wird ignoriert |

Alle `/mibr-config/*.conf` enden mit `crc32=<8 hex>`, berechnet über alle Bytes davor. Jede Datei ist höchstens 16384 Byte groß. Alle Dateien eines Exports tragen dieselbe `export.id=<JJJJMMTTThhmmssZ>-<8 hex>`. Eine `export.id`, die beim Import eines Profils als unbekannter Schlüssel übernommen wurde, ersetzt der nächste Export.

## SEAT-Testprofil (MU1409/MU1447)

Steht die Head Unit auf MU1409 oder MU1447, verwendet der Editor die Vorgaben des SEAT-Plattform-Testprofils (`modules/navigation/source/platform-defaults/seat-mu1409.conf`/`seat-mu1447.conf`). Diese Werte sind nicht im Auto vermessen.

- Safe Areas (x,y,w,h): Voll 264,56,482,244; Wide 151,56,708,244; Center 377,56,256,244.
- `zoom.wheel_auto=1`. Die Tasten sind wie bei Škoda, eine eigene SEAT-Tastenkarte ist nicht dokumentiert.

Die Menüvorschau zeigt die Regler wie bei Škoda. Im Auto sind sie für SEAT noch gesperrt (Profil-Gate in `MibrSafeSliderSource`).

## Menü-Reiter und neue Schlüssel (beta10.2, Katalog 11)

Das Menü-Editor-Fenster hat drei Reiter am oberen Rand: MIBR-Hauptmenü (118 Zeilen), Connect-Langdruckmenü (22) und Erweiterungen nativer Skoda-Menüs (16); Zuordnung und Quelle siehe `MENU_FILE_FORMAT.md`. Das Projektformat bleibt `mibr-project/1` / `1`; ältere Projektdateien laden unverändert, fehlende Werte nehmen die Standardwerte.

Neue Werte im Projekt:

| JSON | Einheit | Werte, Standard |
| --- | --- | --- |
| `options.cockpitPhone` | `options.conf`: `cockpit_phone_mode` | `vehicle`, `carplay`; `vehicle` (schon im Export) |
| `options.devVncEnabled` / `devVncKombi` / `devVncLteKombi` | `options.conf`: `dev_vnc_enabled` / `dev_vnc_kombi` / `dev_vnc_lte_kombi` | Boolean; `false` (Entwicklerwerkzeug, Funktion noch nicht im Paket) |
| `options.devVncAllowLte` / `devVncInput` | `options.conf`: `dev_vnc_allow_lte` / `dev_vnc_input` | Boolean; `true` |
| `options.devVncFps` / `devVncAutoOffMin` | `options.conf`: `dev_vnc_fps` / `dev_vnc_autooff_min` | `1`, `2`, `5`; `2` / `10`, `30`, `60`; `30` |
| `options.devVncLteFps` / `devVncLteAutoOffMin` | `options.conf`: `dev_vnc_lte_fps` / `dev_vnc_lte_autooff_min` | `1`, `2`, `5`; `1` / `10`, `30`, `60`; `10` |
| `options.connectPin` | `options.conf`: `connect_pin` | 4–8 Ziffern; `1234` |
| `options.navDestinationsHa` | `options.conf`: `nav_destinations_ha` | Boolean; `false`. Wirkt erst mit dem Gate-Starter |
| `switches.popupInternet` | Schalterdatei `features/popup-internet.conf` | `ask`, `allow`, `deny`; `ask` |
| `switches.popupSimInserted` / `popupSimDataonly` / `popupSimSap` / `popupCarplayMedia` / `popupBtAudioQuality` | `popup-sim-inserted.conf`, `popup-sim-dataonly.conf`, `popup-sim-sap.conf`, `popup-carplay-media.conf`, `popup-bt-audio-quality.conf` | `show`, `hide`; `show` |
| `switches.simModeOnCarplay` | `sim-mode-on-carplay.conf` | `stock`, `keep`; `stock` (nur Live-Test) |

### Schalterdateien

Die Pop-up-Schalter und der SIM-Modus sind dauerhafte Schalter des Brokers, **keine** `options.conf`-Schlüssel (die Unit weist unbekannte Schlüssel in `options.conf` ab). Der SD-Export schreibt je Schalter `/mibr-config/features/<Datei>` in dem Format, das die Unit liest (`mibr_durable_switch.c`): Zeile 1 Magic (z. B. `MIBR_POPUP_INTERNET/1`), Zeile 2 `revision=1`, Zeile 3 `value=<Wert>`. Es gibt noch keinen Lader, der diese Dateien von der SD-Karte übernimmt; auf der Unit schreibt nur der Broker (`POPUP_*_SET`). Der Export enthält immer alle sieben Dateien.

`mibr-config/mibr-project.json` im SD-Export trägt zusätzlich `configuratorBuild` (Build-Id der Seite, z. B. `1.5.0-beta.27+wireless10.2 / catalog 11`); dieselbe Id steht im Seitenkopf und als JS-Konstante `MIBR_BUILD_ID`.

