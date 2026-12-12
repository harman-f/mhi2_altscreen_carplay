# MIBR menu file

The file the editor saves and the unit loads. `function-catalog.json` lists the function IDs of a build.

- SD card: `/mibr-menu/mibr-menu.txt`. On the unit after loading: `/mnt/app/root/mibr/config/menu/layout.conf`.
- UTF-8, LF line ends, at most 16384 bytes.

```text
MIBR_MENU/1
catalog=1
brand=skoda
name=Free text
viewarea.selected<TAB>root<TAB>-<TAB><TAB>
nav_hints<TAB>root<TAB>-<TAB>Pfeile<TAB>Arrows
nav_source<TAB>nav_hints<TAB>x<TAB><TAB>
page.1<TAB>root<TAB>-<TAB>Neue Ebene<TAB>New level
hint.1<TAB>page.1<TAB>-<TAB>Text<TAB>Text
crc32=1a2b3c4d
```

Header lines in this order: `MIBR_MENU/1`, `catalog=<number>`, `brand=<skoda|vw|seat|audi>`, `name=<text>`.

Entry lines have five tab-separated fields: `id`, `parent`, `flags`, `de`, `en`.

- `id`: a catalog ID, `page.<n>` for a new level, `hint.<n>` for a free note. Characters `A-Za-z0-9_.`.
- `parent`: `root`, or the ID of a page listed earlier in the file. A `fixedpage` takes no children.
- `flags`: `-`, or `x` for expert only. Expert status applies to everything below a page. `menu.load` and `version` must not be expert only, not even through a page above them.
- `de`, `en`: titles, at most 60 characters, no tabs. Empty means the standard title of the catalog ID. `page.<n>` and `hint.<n>` need both.
- The optional line `root<TAB>-<TAB>-<TAB>de<TAB>en` renames the menu itself.
- File order is display order within a parent. IDs must be unique. Depth below root at most 5.
- A catalog ID that is not in the file is unused and does not appear. `menu.load` and `version` must be in the file; the unit adds them if they are missing, and `expert.mode` when the file has expert entries.

Last line: `crc32=<8 lower-case hex digits>`, CRC-32 (IEEE, as in zip) of all bytes before that line, including the LF before it. Nothing may follow it except one LF.

The unit refuses a file with a wrong checksum, wrong magic or broken structure and keeps the stored one. It skips unknown IDs and reports how many. A catalog function that a later catalog moved to another page (`moved` in `function-catalog.json`, from the module registry `moves`) is moved in an older file: only when it is still on its old page, the new page is in the file, and the file lists it at all (a row left out stays out, a row the user placed elsewhere stays there). It is never duplicated. Catalog functions added in a later catalog than the file names are appended under `advanced`. Catalog 3 adds `telemetry` (toggle under `advanced`, after `expert.mode`). Catalog 6 (beta4) adds `google.earth` (toggle under `advanced`) together with the CarPlay, wireless, network and vehicle-data rows. Catalog 7 (beta5) adds `auxheater.plan` (toggle under `network`, after the telemetry rows) and the fixed page `vehicle.values` ("Fahrzeugwerte" / "Vehicle values": live measured values as text rows, Min/Max since opening, one action row "Min/Max zurücksetzen"; it takes no entries). In `standard-menu.txt` it is the last entry of the main level; an older file without it gets the page appended under `advanced`. Catalog 7 also adds `audio.upmix` (choice under `root`, after `carplay_nav`: Aus / Normal / Intensiv). Catalog 8 (beta6) adds `cp.phone` (choice under `carplay_cp`, after `cp.cover`: "Cockpit-Telefon", Fahrzeug / CarPlay).

`standard-menu.txt` is the full menu an installation ships as `config/mibr-menu.conf`. The JAR holds only a basic menu (Version, Erweitert > Menü laden) for a missing or damaged file.

## Slider rows in the preview

The file format does not change: the safe-area edges stay `number` and the zoom factors stay `list`. The unit adds the OEM slider rows when it renders the page (r15), and the configurator preview shows them the same way:

- **Safe-area edges** (`safe_voll|safe_wide|safe_center` `.x/.y/.w/.h`): collapsed, the row shows the label and a small slider with a green fill. Tapping a row opens it: the value is on the right, and below it is a row with −, the track with a ring thumb, and +, closed off by a bracket line. Only one row is open at a time. The track snaps to 10 px, and −/+ move 1 px. Left/right range over 0–1010 and top/bottom over 0–376. The area stays at least 100 × 60 px. The reset row shows “Standard”/“Geändert” and restores the view default.
- **Zoom** (`scaling.main|cluster.zoomFactor`): a slider with the fixed steps Automatisch, 70, 85, 100, 125, 150. The vehicle side follows.
- **SEAT** (MU1409/MU1447): the same rows are shown. The SEAT firmwares contain the same OEM slider parts, but the brand look is not documented, so the preview stays neutral. In the car the sliders are still disabled for SEAT (profile gate), and the previous rows with a dropdown appear until they are released.

Preview values are for demonstration only. They do not change the safe areas in the configuration.

## Three menus in the configurator (catalog 11)

The file format and the tree model stay one menu. The Menü-Editor shows three tabs at the top; each tab shows one scope of the same tree, taken from the embedded `row-meta.json` (generated by `tools/menu-editor/build-row-meta.py` from `function-catalog.json` and the module registries). Every catalog row belongs to exactly one tab; a page that only hosts rows of another tab is shown dimmed as context.

| tab | scope | rows |
| --- | --- | --- |
| MIBR-Hauptmenü | the standard menu: CarPlay, Navigation, Connect (entry only), Netzwerk, Fahrzeug, System | 118 |
| Connect-Langdruckmenü | page `connect` with the sections Server / Kontingente / Diagnose | 22 |
| Erweiterungen nativer Skoda-Menüs | rows MIBR adds inside native menus: Netzwerk > Pop-ups group (six popup rows and `sim_mode_on_carplay`), `network.wlansim`, `network.lteopen`; Navigation: `nav.fuelprices`, `fuel.type`, `google.earth`, `google.streetview`, `streetview.radius`, `nav.destinations_ha` | 16 |

Below the tree a table lists the rows of the tab with label (de/en), kind, allowed values, default, store (switch file or `options.conf` key) and, where the project holds the value, an editor. The page header shows the build id (`MIBR_BUILD_ID`, also written to `mibr-project.json` as `configuratorBuild`).

