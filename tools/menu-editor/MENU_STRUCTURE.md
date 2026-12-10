# Menu structure, catalog 11 (beta10.1)

Owner decision 2026-12-10: the rows `network.wlansim`, `network.popup_internet`, `network.popup_sim_inserted`, `network.popup_sim_dataonly`, `network.popup_sim_sap` and `network.sim_mode_on_carplay` are removed from the menu and the configurator (their OEM class overrides were dropped); the registry switches stay marked deprecated.

Note for this branch: `editor-catalog.json` and `editor-standard-menu.txt` are the catalog-11 copies used by the configurator (embedded in the HTML). `function-catalog.json` and `standard-menu.txt` stay the files the Java menu of this branch is generated from and tested against.

Owner rule: nothing is deleted; every row is sorted by topic. Six main entries: CarPlay, Navigation, Connect, Netzwerk, Fahrzeug, System (the German pages are named CarPlay, Navigation, Connect, Netzwerk, Fahrzeug, System).

Mechanism: `structure` of `modules/menu/menu.registry.json` (parent and order per page, optional `labels`), applied by `menu_blocks.apply_structure`. A row or page that was already in catalog 10 and changes its page gets `moved{since:11,from:<old parent>}` in the generated catalog (MOVED_* arrays of MibrMenuCatalog). A saved menu of catalog <= 10 is migrated by `MibrMenuLayout.build`: a row moves only while it still sits on its old page, never duplicates, a row the user left out stays out, a page moves with everything below it. `MibrMenuMoveTest` proves that the catalog-10 standard menu migrates to exactly the catalog-11 standard menu.

New pages (since 11): Navigation (`nav_main`), Cockpit (`cp_cockpit`), Telefon/Anrufe/Cover (`cp_media`), Pop-ups (`popups`), Fahrzeug (`vehicle_page`). Renamed (same id): Erweitert -> System (`advanced`), Wireless CarPlay (Beta) -> Wireless-Verbindung (`wireless_cp`, now below CarPlay), `cp.zoom` -> Drehrad-Zoom im Cockpit, `cp.fps` -> FPS Hauptdisplay (Wireless), `maxFPS` -> FPS Virtual Cockpit.

| id | label (new) | label (old) | old place | new place |
|---|---|---|---|---|
| `nav_source` | Quelle | Quelle | Pfeile im Cockpit | CarPlay > Pfeile im Cockpit |
| `nav_display` | Anzeige | Anzeige | Pfeile im Cockpit | CarPlay > Pfeile im Cockpit |
| `nav_line` | Text über der Karte | Text über der Karte | Pfeile im Cockpit | CarPlay > Pfeile im Cockpit |
| `nav_bottom` | Unten | Unten | Pfeile im Cockpit | CarPlay > Pfeile im Cockpit |
| `nav_side` | Seitenstraßen | Seitenstraßen | Pfeile im Cockpit | CarPlay > Pfeile im Cockpit |
| `nav_lanes` | Spurempfehlung | Spurempfehlung | Pfeile im Cockpit | CarPlay > Pfeile im Cockpit |
| `nav_night` | Karte Tag/Nacht | Karte Tag/Nacht | Pfeile im Cockpit | CarPlay > Pfeile im Cockpit |
| `nav_demo` | Demo-Route | Demo-Route | Pfeile im Cockpit | CarPlay > Pfeile im Cockpit |
| `view.follow` | Bildbereich folgt Cockpit-Ansicht | Bildbereich folgt Cockpit-Ansicht | Ansichten | CarPlay > Cockpit > Ansichten |
| `view.now` | Cockpit-Ansicht jetzt | Cockpit-Ansicht jetzt | Ansichten | CarPlay > Cockpit > Ansichten |
| `view.resync` | Resync-Ansicht (Langdruck rechts) | Resync-Ansicht (Langdruck rechts) | Ansichten | CarPlay > Cockpit > Ansichten |
| `view.area_voll` | Bildbereich bei Voll | Bildbereich bei Voll | Ansichten | CarPlay > Cockpit > Ansichten |
| `view.area_wide` | Bildbereich bei Wide | Bildbereich bei Wide | Ansichten | CarPlay > Cockpit > Ansichten |
| `view.area_center` | Bildbereich bei Center | Bildbereich bei Center | Ansichten | CarPlay > Cockpit > Ansichten |
| `view.sport` | Sporttacho vorhanden | Sporttacho vorhanden | Ansichten | CarPlay > Cockpit > Ansichten |
| `safe_voll.x` | Linke Kante | Linke Kante | CarPlay > Safe Area Voll | CarPlay > Cockpit > Safe Area Voll |
| `safe_voll.y` | Obere Kante | Obere Kante | CarPlay > Safe Area Voll | CarPlay > Cockpit > Safe Area Voll |
| `safe_voll.w` | Rechte Kante | Rechte Kante | CarPlay > Safe Area Voll | CarPlay > Cockpit > Safe Area Voll |
| `safe_voll.h` | Untere Kante | Untere Kante | CarPlay > Safe Area Voll | CarPlay > Cockpit > Safe Area Voll |
| `safe_voll.reset` | Zurücksetzen | Zurücksetzen | CarPlay > Safe Area Voll | CarPlay > Cockpit > Safe Area Voll |
| `safe_voll.hint` | Wirkt nach Neuverbinden | Wirkt nach Neuverbinden | CarPlay > Safe Area Voll | CarPlay > Cockpit > Safe Area Voll |
| `safe_wide.x` | Linke Kante | Linke Kante | CarPlay > Safe Area Wide | CarPlay > Cockpit > Safe Area Wide |
| `safe_wide.y` | Obere Kante | Obere Kante | CarPlay > Safe Area Wide | CarPlay > Cockpit > Safe Area Wide |
| `safe_wide.w` | Rechte Kante | Rechte Kante | CarPlay > Safe Area Wide | CarPlay > Cockpit > Safe Area Wide |
| `safe_wide.h` | Untere Kante | Untere Kante | CarPlay > Safe Area Wide | CarPlay > Cockpit > Safe Area Wide |
| `safe_wide.reset` | Zurücksetzen | Zurücksetzen | CarPlay > Safe Area Wide | CarPlay > Cockpit > Safe Area Wide |
| `safe_wide.hint` | Wirkt nach Neuverbinden | Wirkt nach Neuverbinden | CarPlay > Safe Area Wide | CarPlay > Cockpit > Safe Area Wide |
| `safe_center.x` | Linke Kante | Linke Kante | CarPlay > Safe Area Center | CarPlay > Cockpit > Safe Area Center |
| `safe_center.y` | Obere Kante | Obere Kante | CarPlay > Safe Area Center | CarPlay > Cockpit > Safe Area Center |
| `safe_center.w` | Rechte Kante | Rechte Kante | CarPlay > Safe Area Center | CarPlay > Cockpit > Safe Area Center |
| `safe_center.h` | Untere Kante | Untere Kante | CarPlay > Safe Area Center | CarPlay > Cockpit > Safe Area Center |
| `safe_center.reset` | Zurücksetzen | Zurücksetzen | CarPlay > Safe Area Center | CarPlay > Cockpit > Safe Area Center |
| `safe_center.hint` | Wirkt nach Neuverbinden | Wirkt nach Neuverbinden | CarPlay > Safe Area Center | CarPlay > Cockpit > Safe Area Center |
| `wireless.status` | Status | Status | Wireless CarPlay (Beta) > Status | CarPlay > Wireless-Verbindung > Status |
| `wireless.phase` | Phase | Phase | Wireless CarPlay (Beta) > Status | CarPlay > Wireless-Verbindung > Status |
| `wireless.phone` | iPhone | iPhone | Wireless CarPlay (Beta) > Status | CarPlay > Wireless-Verbindung > Status |
| `wireless.channel` | Kanal | Kanal | Wireless CarPlay (Beta) > Status | CarPlay > Wireless-Verbindung > Status |
| `wireless.error` | Letzter Fehler | Letzter Fehler | Wireless CarPlay (Beta) > Status | CarPlay > Wireless-Verbindung > Status |
| `wireless.keys` | Konsolentasten öffnen CarPlay | Konsolentasten öffnen CarPlay | Wireless CarPlay (Beta) > Bedienung | CarPlay > Wireless-Verbindung > Bedienung |
| `wireless.padmode` | Touchpad-Modus | Touchpad-Modus | Wireless CarPlay (Beta) > Bedienung | CarPlay > Wireless-Verbindung > Bedienung |
| `wireless.speed` | Cursor-Geschwindigkeit | Cursor-Geschwindigkeit | Wireless CarPlay (Beta) > Bedienung | CarPlay > Wireless-Verbindung > Bedienung |
| `wireless.hookmode` | Hook-Modus | Hook-Modus | Wireless CarPlay (Beta) > Bedienung | CarPlay > Wireless-Verbindung > Bedienung |
| `wireless.internet` | Car-WLAN-Internet | Car-WLAN-Internet | Wireless CarPlay (Beta) > Netzwerk | Netzwerk > Netzwerk |
| `wireless.logs` | Logs auf SD sammeln | Logs auf SD sammeln | Wireless CarPlay (Beta) > Diagnose | System > Diagnose |
| `wireless.debug` | Debug-Stufe | Debug-Stufe | Wireless CarPlay (Beta) > Diagnose | System > Diagnose |
| `scaling.main.zoomFactor` | Zoomfaktor Hauptdisplay | Zoomfaktor Hauptdisplay | CarPlay > Skalierung | CarPlay > Cockpit > Skalierung |
| `scaling.cluster.zoomFactor` | Zoomfaktor Virtual Cockpit | Zoomfaktor Virtual Cockpit | CarPlay > Skalierung | CarPlay > Cockpit > Skalierung |
| `scaling.cluster.physicalSize` | Physische Displaygröße Virtual Cockpit | Physische Displaygröße Virtual Cockpit | CarPlay > Skalierung | CarPlay > Cockpit > Skalierung |
| `scaling.main.physicalSize` | Physische Displaygröße Hauptdisplay | Physische Displaygröße Hauptdisplay | CarPlay > Skalierung | CarPlay > Cockpit > Skalierung |
| `scaling.hint` | Mehr % = kleinere Darstellung. Wirkt nach Neuverbinden | Mehr % = kleinere Darstellung. Wirkt nach Neuverbinden | CarPlay > Skalierung | CarPlay > Cockpit > Skalierung |
| `connect.pin` | Wizard-PIN (Besitzer) | (new) | (new) | Connect |
| `nav_main` | Navigation | (new) | (new) | (Hauptebene) |
| `network` | Netzwerk | Netzwerk | Erweitert | (Hauptebene) |
| `vehicle_page` | Fahrzeug | (new) | (new) | (Hauptebene) |
| `advanced` | System | Erweitert | (Hauptebene) | (Hauptebene) |
| `wireless_cp` | Wireless-Verbindung | Wireless CarPlay (Beta) | (Hauptebene) | CarPlay |
| `cp_cockpit` | Cockpit | (new) | (new) | CarPlay |
| `nav_hints` | Pfeile im Cockpit | Pfeile im Cockpit | (Hauptebene) | CarPlay |
| `cp_media` | Telefon, Anrufe, Cover | (new) | (new) | CarPlay |
| `audio.upmix` | CarPlay UpMix | CarPlay UpMix | (Hauptebene) | CarPlay |
| `wireless_status` | Status | Status | Wireless CarPlay (Beta) | CarPlay > Wireless-Verbindung |
| `wireless_conn` | Verbindung | Verbindung | Wireless CarPlay (Beta) | CarPlay > Wireless-Verbindung |
| `wireless_ctl` | Bedienung | Bedienung | Wireless CarPlay (Beta) | CarPlay > Wireless-Verbindung |
| `wireless` | Wireless CarPlay | Wireless CarPlay | Wireless CarPlay (Beta) > Verbindung | CarPlay > Wireless-Verbindung > Verbindung |
| `wireless.hint` | Wirkt nach Neustart | Wirkt nach Neustart | Wireless CarPlay (Beta) > Verbindung | CarPlay > Wireless-Verbindung > Verbindung |
| `wireless.usb` | USB CarPlay | USB CarPlay | Wireless CarPlay (Beta) > Verbindung | CarPlay > Wireless-Verbindung > Verbindung |
| `wireless.auto` | Automatisch verbinden | Automatisch verbinden | Wireless CarPlay (Beta) > Verbindung | CarPlay > Wireless-Verbindung > Verbindung |
| `cp.follow` | Hotspot folgt WLAN-Kanal | Hotspot folgt WLAN-Kanal | CarPlay | CarPlay > Wireless-Verbindung > Verbindung |
| `wireless.disconnect` | Verbindung trennen | Verbindung trennen | Wireless CarPlay (Beta) > Verbindung | CarPlay > Wireless-Verbindung > Verbindung |
| `wireless.forget` | Gemerktes iPhone vergessen | Gemerktes iPhone vergessen | Wireless CarPlay (Beta) > Verbindung | CarPlay > Wireless-Verbindung > Verbindung |
| `cp.forget` | iPhone-Kopplung löschen | iPhone-Kopplung löschen | CarPlay | CarPlay > Wireless-Verbindung > Verbindung |
| `carplay.enabled` | CarPlay im Cockpit | CarPlay im Cockpit | Erweitert | CarPlay > Cockpit |
| `viewarea.selected` | Ansicht | Ansicht | (Hauptebene) | CarPlay > Cockpit |
| `cp.altscreen` | Alt-Screen | Alt-Screen | CarPlay | CarPlay > Cockpit |
| `cp.zoom` | Drehrad-Zoom im Cockpit | Zoom | CarPlay | CarPlay > Cockpit |
| `cp.fps` | FPS Hauptdisplay (Wireless) | Stream-FPS | CarPlay | CarPlay > Cockpit |
| `maxFPS` | FPS Virtual Cockpit | Bildrate | Erweitert | CarPlay > Cockpit |
| `views` | Ansichten | Ansichten | (Hauptebene) | CarPlay > Cockpit |
| `scaling` | Skalierung | Skalierung | CarPlay | CarPlay > Cockpit |
| `safe_voll` | Safe Area Voll | Safe Area Voll | CarPlay | CarPlay > Cockpit |
| `safe_wide` | Safe Area Wide | Safe Area Wide | CarPlay | CarPlay > Cockpit |
| `safe_center` | Safe Area Center | Safe Area Center | CarPlay | CarPlay > Cockpit |
| `cp.calls` | Anrufe im Cockpit | Anrufe im Cockpit | CarPlay | CarPlay > Telefon, Anrufe, Cover |
| `cp.cover` | Titel und Cover im Cockpit | Titel und Cover im Cockpit | CarPlay | CarPlay > Telefon, Anrufe, Cover |
| `cp.phone` | Cockpit-Telefon | Cockpit-Telefon | CarPlay | CarPlay > Telefon, Anrufe, Cover |
| `navigation.surface` | Kartenanzeige | Kartenanzeige | (Hauptebene) | Navigation |
| `navigation.ETA` | Ankunftszeit | Ankunftszeit | (Hauptebene) | Navigation |
| `navigation.speedLimit` | Tempolimit | Tempolimit | (Hauptebene) | Navigation |
| `navigation.compass` | Kompass | Kompass | (Hauptebene) | Navigation |
| `navigation.maneuver` | Abbiegehinweis | Abbiegehinweis | (Hauptebene) | Navigation |
| `carplay_nav` | CarPlay-Navigation | CarPlay-Navigation | (Hauptebene) | Navigation |
| `nav.fuelprices` | Spritpreise (Navigation) | Spritpreise (Navigation) | Erweitert | Navigation |
| `fuel.type` | Kraftstoffsorte | Kraftstoffsorte | Erweitert > Netzwerk | Navigation |
| `google.earth` | Google Earth (Satellitenkarte) | Google Earth (Satellitenkarte) | Erweitert | Navigation |
| `google.streetview` | Street View | Street View | Erweitert | Navigation |
| `streetview.radius` | Street View: Suchradius | Street View: Suchradius | Erweitert > Netzwerk | Navigation |
| `navi.quick` | Navi-Schnelltasten (experimentell) | Navi-Schnelltasten (experimentell) | Connect | Navigation |
| `network.lteopen` | Internet über LTE für Navi/Earth | Internet über LTE für Navi/Earth | Erweitert > Netzwerk | Netzwerk |
| `popups` | Pop-ups | (new) | (new) | Netzwerk |
| `wireless_net` | Netzwerk | Netzwerk | Wireless CarPlay (Beta) | Netzwerk |
| `telemetry` | Telemetrie (MQTT) | Telemetrie (MQTT) | Erweitert > Netzwerk | Netzwerk |
| `telemetry.ssh` | SSH über Tailnet | SSH über Tailnet | Erweitert > Netzwerk | Netzwerk |
| `telemetry.uplink` | Telemetrie-Verbindung | Telemetrie-Verbindung | Erweitert > Netzwerk | Netzwerk |
| `telemetry.traffic` | Live-Verkehr (HERE) | Live-Verkehr (HERE) | Erweitert > Netzwerk | Netzwerk |
| `telemetry.traffic.tfp` | Verkehrsfluss (TFP) | Verkehrsfluss (TFP) | Erweitert > Netzwerk | Netzwerk |
| `traffic.interval` | Verkehr: Abrufintervall | Verkehr: Abrufintervall | Erweitert > Netzwerk | Netzwerk |
| `traffic.daily` | Verkehr: Tageslimit | Verkehr: Tageslimit | Erweitert > Netzwerk | Netzwerk |
| `traffic.monthly` | Verkehr: Monatslimit | Verkehr: Monatslimit | Erweitert > Netzwerk | Netzwerk |
| `traffic.mb` | Verkehr: Datenlimit pro Tag | Verkehr: Datenlimit pro Tag | Erweitert > Netzwerk | Netzwerk |
| `traffic.profile` | Verkehr: Flussprofil | Verkehr: Flussprofil | Erweitert > Netzwerk | Netzwerk |
| `traffic.incidents` | Verkehr: Ereignisse (Unfall, Baustelle) | Verkehr: Ereignisse (Unfall, Baustelle) | Erweitert > Netzwerk | Netzwerk |
| `network.popup_carplay_media` | Hinweis: Verbindung über CarPlay | (new) | (new) | Netzwerk > Pop-ups |
| `network.popup_bt_audio_quality` | Hinweis: Bluetooth-Audioqualität | (new) | (new) | Netzwerk > Pop-ups |
| `vehicle.values` | Fahrzeugwerte | Fahrzeugwerte | (Hauptebene) | Fahrzeug |
| `vehicle_data` | Fahrzeugdaten ans iPhone | Fahrzeugdaten ans iPhone | (Hauptebene) | Fahrzeug |
| `engine.type` | Motorart | Motorart | Erweitert | Fahrzeug |
| `auxheater.plan` | Standheizung aus HA planen | Standheizung aus HA planen | Erweitert > Netzwerk | Fahrzeug |
| `vehicle.arrow_jump` | Pfeil-Sprung Sport | (new) | (new) | Fahrzeug |
| `version` | Version | Version | (Hauptebene) | System |
| `menu.language` | Menüsprache | Menüsprache | Erweitert | System |
| `sd_log` | Logs auf SD-Karte | Logs auf SD-Karte | Erweitert | System |
| `wireless_diag` | Diagnose | Diagnose | Wireless CarPlay (Beta) | System |
| `diagnostics` | Diagnose | Diagnose | Erweitert | System |
| `calib.image` | Kalibrierbild | Kalibrierbild | Ansichten | System |
| `sourceVersion` | Quellversion | Quellversion | Erweitert | System |
| `expert.mode` | Expertenmodus | Expertenmodus | Erweitert | System |
| `menu.load` | Menü laden | Menü laden | Erweitert | System |

## Stores behind the rows (state of beta10.1, scope D)

Structure, labels, values, defaults and the configurator catalog of every row come from the registries (`modules/*/menu.registry.json`) through `MibrBlockTable` / `MibrMenuCatalog` / `function-catalog.json`. The value read and write is not yet one adapter; each block type still has its own path, which this build keeps (nothing was rewired blind, no unit access):

| store | rows | path in the HMI |
|---|---|---|
| durable switch (CAS file, broker verbs `*_GET`/`*_SET`) | all switch and most dropdown rows (50 switches, incl. 6 popup filter rows, SIM mode) | `MibrPopupEditorModel.durable()` -> `MibrDurableSwitch` constants + `MibrDraftChoiceModel` labels (`<id>.v.<value>`) |
| options.conf (SD, applied by the telemetry supervisor) | traffic limits, fuel type, Street View radius, Connect rows, `connect_pin` | `MibrTrafficOptions` (slots 0..12, request file in place, ack file) |
| 48 registry keys | the nine native settings | `MibrSettingsCatalog` / broker v3 |
| virtual keys (`SAFE_END+N`) | every row without a registry key | `MibrPopupEditorModel` constants, `MibrMenuFunctions.VIRTUAL` id -> key table |
| status rows | wireless, traffic, Connect status | `MibrWirelessMenu`, `MibrTrafficStatus`, `MibrConnectMenu` (file sources) |

Special cases that remain: `MibrTrafficOptions` (not contiguous for `connect_pin`, slot 12), the virtual-index constants of `MibrPopupEditorModel`, the `MibrDurableSwitch` constant list (hand-kept next to the generated `MibrBlockTable`; `MibrMenuBlocksTest` proves they agree), and the broker v3 service for scaling, view and safe-area values.

## Additions of beta10.2 (catalog 11 stays, new rows since 11)

| id | page | store | default |
|---|---|---|---|
| `nav.destinations_ha` | Navigation | options.conf `nav_destinations_ha`, mirrored by the Connect apply hook to `features/nav-destinations-ha.conf` | off (effective only with the gate starter of a later gate update) |
| `quota.fuel.today` | Connect > Kontingente | status from `fuel-counter.json#day_n`, limit `telemetry_fuel_daily` (options.conf, default 500, UTC day, 1 to 5000, configurator only) | - |
| `cp.phone` (`cockpit_phone_mode`) | CarPlay > Telefon/Anrufe/Cover | durable switch vehicle or carplay | vehicle |
| `dev_tools` | System (Erweitert) > Entwickler | page that groups the developer tools; since 11, not in the standard menu | - |
| `dev.vnc_enabled` | Entwickler | screen mirroring (VNC), developer tool, access only through an SSH tunnel. options.conf `dev_vnc_enabled`; planned unit file `features/dev-vnc.conf`, magic `MIBR_DEV_VNC/1`, key `enabled` | off |
| `dev.vnc_fps` | Entwickler | options.conf `dev_vnc_fps` (1, 2, 5 frames per second), file key `fps` | 2 |
| `dev.vnc_autooff_min` | Entwickler | options.conf `dev_vnc_autooff_min` (10, 30, 60 min), file key `autooff_min` | 30 |
| `dev.vnc_kombi` | Entwickler | second VNC screen with the cluster map. options.conf `dev_vnc_kombi`, file key `kombi` | off |
| `dev.vnc_allow_lte` | Entwickler | allow VNC over LTE (uses data volume). options.conf `dev_vnc_allow_lte`, file key `allow_lte` | on |
| `dev.vnc_lte_fps` | Entwickler | frames per second in the LTE profile. options.conf `dev_vnc_lte_fps` (1, 2, 5), file key `lte_fps` | 1 |
| `dev.vnc_lte_autooff_min` | Entwickler | auto-off in the LTE profile. options.conf `dev_vnc_lte_autooff_min` (10, 30, 60 min), file key `lte_autooff_min` | 10 |
| `dev.vnc_lte_kombi` | Entwickler | cluster map screen in the LTE profile. options.conf `dev_vnc_lte_kombi`, file key `lte_kombi` | off |
| `dev.vnc_input` | Entwickler | forward mouse clicks and selected keys of the viewer (touch, Home, Menu, rotary; emergency call and eject blocked). options.conf `dev_vnc_input`, file key `input` | on |
| `dev.vnc_status` | Entwickler | status line "VNC" (display only): field `state` of `/tmp/mibr-vnc-main.status` (`listening` = waits for a client, `connected`); no file = `aus` | - |

The planned unit file `features/dev-vnc.conf` has the first line `MIBR_DEV_VNC/1`, then `enabled=0|1`, `fps=1|2|5`, `autooff_min=10|30|60`, `kombi=0|1` (WLAN profile), `lte_fps=1|2|5`, `lte_autooff_min=10|30|60`, `lte_kombi=0|1` (LTE profile), `allow_lte=0|1` (default 1), `input=0|1` (default 1). The SD export does not write it yet; the configurator only writes the options.conf keys.

A new page of the catalog is now created before the rows that belong below it when a saved menu of an older catalog is migrated (`MibrMenuLayout.build`, pages first), so a new row on a new page appears there regardless of the catalog order.
