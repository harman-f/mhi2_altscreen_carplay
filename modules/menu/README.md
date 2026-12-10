# Menu module

The menu module owns its Java adapter source, build scripts, tests, and owned scroll assets under `source/`.

## Source, editor, and runtime

- [OEM menu source, build scripts, and tests](../../modules/menu/source/)
- [Menu editor](../../tools/menu-editor/mibr-menu-editor.html)
- [Menu format and loader contract](../../tools/menu-editor/MENU_FILE_FORMAT.md)
- [Shared runtime menu loader](../../modules/broker/runtime/mibr-control/mibr-menu.ksh)
- [Menu, controller, and RGI build guide](../../docs/build/MU1440_MENU_RGI_SOURCE.md)
- [Owned scrollbar asset provenance](../../modules/menu/source/assets/scroll/README.md)

## Status and limits

- [Published source coverage](../../docs/status/PUBLISHED_SOURCE_COVERAGE.md)
- [Multi-profile status](../../docs/testing/MULTI_PROFILE_TESTING.md)
- [Native HMI and control-plane architecture](../../docs/architecture/NATIVE_HMI_AND_CONTROL_PLANE_2026-10-21.md)

The repository contains project-owned menu code and a neutral editor preview. Exact J9 rebuild inputs include external OEM/SDK material; some OEM-derived assets are excluded. Menu source/build evidence does not establish cross-profile appearance or vehicle acceptance.

## Vehicle values page (catalog 7)

The fixed menu page "Fahrzeugwerte" / "Vehicle values" (`vehicle.values`, last entry of the main level in the standard menu, removable like any entry) shows measured vehicle values as text with numbers: engine speed, speed, gear, accelerator position, absolute boost pressure, power and rated power, torque, longitudinal and lateral acceleration, oil and coolant temperature. Min/Max of engine speed, boost, power, torque, both accelerations, oil and coolant temperature run since the page was opened; the last row "Min/Max zurücksetzen" starts them again.

- **Only measured values.** A value is shown only when the DSI callback marks it valid (for oil and coolant: when the factory on-board computer marks it valid, see below), its view option says normal operation and, where the structure has one, its own value state is valid. Anything else, including a value the vehicle does not have, shows "–". There are no simulated, estimated or substitute values (no coolant as oil, no boost from the pedal). Values outside a plausible range are dropped, not clamped. When no high-frequent vehicle-state event arrived for more than 3 s (`MibrVehicleValues.HF_STALE_MS`), the high-frequent values (engine speed, speed, boost, power, torque, accelerations, pedal) show "–" instead of the last number; Min/Max stay.
- **Source and load.** The page listens to the vehicle-state DSI attributes (`DSICarVehicleStates`) in the HMI JVM and subscribes only while it is visible; leaving the page or closing the menu clears the subscription. **Oil and coolant temperature use no DSI registration of their own.** A second `DSICarKombi` registration is deliberately not made: the vehicle finding documented in `MibrVstatusSource` is that it never delivered data and can displace the factory listener, and the factory on-board computer must not be disturbed. Instead the page only *reads* the values that the factory on-board computer already publishes in the ASL datapool (`de.vw.mib.datapool.ASLDatapool` from the OSGi service registry via the ASL framework bundle context, the same way the factory navigation debug flags reach it; public ids 10535/10536/10537 oil value/unit/valid and 10538/10539/10540 coolant, unit 0 = Celsius, 1 = Fahrenheit), once per page tick on the HMI event thread, with the `getInteger(id)`/`getBoolean(id)` variants that write nothing. No observer is registered. The factory clamps to 50..150 °C (oil) and 50..130 °C (coolant) and sets "valid" to false outside; the page then shows "–", never a clamped value. This datapool access is STOCK-FIRMWARE STATIC (decompiled factory sources), not yet seen on a vehicle. It calls no set or request method, uses no network and writes no file. The page redraws every 500 ms (`MibrVehicleValues.REFRESH_MS`); callbacks only copy numbers into a small synchronized snapshot. Every failure ends in an error line on the page, not in an HMI fault.
- **Units** are those of the DSI structures as the factory sport page treats them (rpm, bar absolute, kW, Nm, percent, g, degrees Celsius); they are documented in the source comment of `MibrVehicleValues` and are **not yet confirmed on a vehicle**.
- **Evidence:** HOST-ONLY TEST (snapshot, formatting, Min/Max, menu integration, configurator preview). The J9 JAR build and any vehicle run are NOT TESTED here. Whether the factory on-board computer fills the oil and coolant datapool values on every unit is open; without them (or while the factory says "not valid") those rows stay "–".
- **Diagnostic lines** (two rows before the action row) for the vehicle test: `DSI HF n · MF n · SS n · Gang<state> · Öl dp:<x> Kü dp:<x>` shows event counters since the page was opened (HighFrequent, MidFrequent, semi-static), the gear view-option state and the datapool read state of oil/coolant (`ok`, `–` = factory says not valid, `n/a` = not readable); `VO rpm<s> v<s> bst<s> kW<s> Nm<s> lg<s> qg<s> ped<s>` shows the view-option state of each high-frequent value (2 = normal operation, -1 = not received yet).
- Source: `MibrVehicleValues` (logic), `MibrVehicleSource` (DSI vehicle states and read-only datapool access) and `MibrVehicleAdapter` (DSI listener), page wiring in `MibrMenuLayout`, `MibrCarPlayMenuModel`, `MibrOwnedSsmRows`; host tests `MibrVehicleValuesTest` and the menu model test run by [`run_view_model_test.sh`](source/tests/run_view_model_test.sh). An existing menu file of an older catalog gets the page under "Erweitert" until it is moved in the [configurator](../../tools/menu-editor/MENU_FILE_FORMAT.md).

## beta6 additions (catalog 8)

- `cockpit_phone_mode` (vehicle|carplay, default vehicle; `features/cockpit-phone.conf`): CarPlay page row "Cockpit-Telefon" and configurator option. `MibrNativePhone` logs to `/tmp/mibr-native-phone-hmi.log`.
- Live traffic (HERE): switches `telemetry_traffic` and `telemetry_traffic_tfp` (default on, `features/telemetry-traffic.conf`, `features/telemetry-traffic-tfp.conf`, precedence switch file > options.conf > telemetry.json) on the Netzwerk page. The limits (`telemetry_traffic_interval_min`, `_daily`, `_monthly`, `_mb`, `_tfp_profile`) are dropdown rows on the Netzwerk page (shown while Telemetrie is on) and configurator options. The menu never writes the SD card itself: `MibrTrafficOptions` builds the full options.conf (crc32 line included) into the RAM request `/tmp/mibr-traffic-options.new`; the supervisor in `mibr-telemetry.ksh` copies it to `/fs/sda0/mibr-config/options.conf` (SD remounted writable) and restarts mibmqtt at once without counting a crash (mibmqtt reads options.conf only at start). Read-only rows "Heute: N / M", "Diesen Monat: N / M" and "Pausengrund" come from `/fs/sda0/mib-telemetry/state/traffic-counter.json`, the limits in options.conf and `logs/status.json` (`MibrTrafficStatus`); they exist only while `/fs/sda0/mib-telemetry` exists.
- `nav_fuelprices` and `google_streetview` (default off): shown only with the gate JAR `MIBR-GoogleEarthGate.jar`.
- `sm-journal`: research recorder, see [sm-journal/README.md](sm-journal/README.md); active only with `/fs/sda0/mibr-debug/sm-journal.on`.

## beta8 additions (catalog 9)

- DEPRECATED (owner decision 2026-12-10, the OEM class override `StateWLANMain` is dropped; no menu or configurator row any more, registry entry kept only for stored values, no effect from the HMI): `wireless_wlansim` (on|off, default off; `features/wireless-wlansim.conf`): Netzwerk page row "WLAN parallel zur SIM" (`network.wlansim`, since 9) and configurator entry; `mibr-wireless.ksh` option `wlansim`, see `modules/wireless/runtime/README.md`. Catalog raised 8 -> 9 so that saved menu files of catalog 8 get the new row appended.
