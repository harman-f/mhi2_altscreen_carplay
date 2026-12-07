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

## Vehicle values page (catalog 5)

The fixed menu page "Fahrzeugwerte" / "Vehicle values" (`vehicle.values`, last entry of the main level in the standard menu, removable like any entry) shows measured vehicle values as text with numbers: engine speed, speed, gear, accelerator position, absolute boost pressure, power and rated power, torque, longitudinal and lateral acceleration, oil and coolant temperature. Min/Max of engine speed, boost, power, torque, both accelerations, oil and coolant temperature run since the page was opened; the last row "Min/Max zurücksetzen" starts them again.

- **Only measured values.** A value is shown only when the DSI callback marks it valid, its view option says normal operation and, where the structure has one, its own value state is valid. Anything else, including a value the vehicle does not have, shows "–". There are no simulated, estimated or substitute values (no coolant as oil, no boost from the pedal). Values outside a plausible range are dropped, not clamped.
- **Source and load.** The page reads the vehicle-state and on-board-computer DSI attributes in the HMI JVM and subscribes only while it is visible; leaving the page or closing the menu clears the subscription. It calls no set or request method, uses no network and writes no file. The page redraws every 500 ms (`MibrVehicleValues.REFRESH_MS`); callbacks only copy numbers into a small synchronized snapshot. Every failure ends in an error line on the page, not in an HMI fault.
- **Units** are those of the DSI structures as the factory sport page treats them (rpm, bar absolute, kW, Nm, percent, g, degrees Celsius); they are documented in the source comment of `MibrVehicleValues` and are **not yet confirmed on a vehicle**.
- **Evidence:** HOST-ONLY TEST (snapshot, formatting, Min/Max, menu integration, configurator preview). The J9 JAR build and any vehicle run are NOT TESTED here. Whether a second DSI listener on the on-board computer delivers oil and coolant on every unit is open; without data those rows stay "–".
- Source: `MibrVehicleValues` (logic), `MibrVehicleSource` and `MibrVehicleAdapter` (DSI), page wiring in `MibrMenuLayout`, `MibrCarPlayMenuModel`, `MibrOwnedSsmRows`; host tests `MibrVehicleValuesTest` and the menu model test run by [`run_view_model_test.sh`](source/tests/run_view_model_test.sh). An existing menu file of an older catalog gets the page under "Erweitert" until it is moved in the [configurator](../../tools/menu-editor/MENU_FILE_FORMAT.md).
