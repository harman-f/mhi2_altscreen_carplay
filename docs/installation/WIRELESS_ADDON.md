# Wireless CarPlay module (optional, experimental, MU1440 only)

**Status: experimental beta. The wireless runtime is not vehicle-qualified.** Wireless CarPlay is an **optional module of the regular MIBR package** for the Skoda MU1440 profile `skoda-mu1440-p4526`. It has no installer and no SD menu of its own: it is installed by the normal `installer/mibr-install.ksh` (check / apply / uninstall / rollback, SD backups, receipts, ownership) and switched on or off by one entry in the MIBR menu. It is **off** after the installation.

The file name of this page is kept for existing links.

## What is in the package

A package carries the module only if its build had the private inputs (below). Without them the module is skipped, the package is complete without it and nothing in the installation changes:

| Part | Where in the package | Target on the unit |
| --- | --- | --- |
| project scripts (`mibr-wireless.ksh`, `-btstack`, `-pf`, `-pfwatch`, `-chansync`) | `profiles/skoda-mu1440-p4526/wireless/bin/` | `/mnt/app/root/mibr/addons/wireless/bin/` |
| bridge `mibr-wcp-alt-bridge` (QNX build of `modules/wireless/bridge`) | same | same |
| third-party runtime files, opaque private inputs | `profiles/skoda-mu1440-p4526/wireless/opaque/` | `/mnt/app/carplaymaps/<name>`, `/mnt/app/carplaymaps/jars/<name>` and exactly `/mnt/ota/libbtwcp.so` |
| `stock-btstack.expect` (private input) | same | `/mnt/app/root/mibr/addons/wireless/config/` |
| connectivity.json transform `integration/connectivity-btstack.awk` | profile `integration/` | applied by the installer as a regular `variants.list` row |

The payload rows are in the profile's `payload.manifest`; the connectivity row is added to the profile's `variants.list` only when the module is built in. SEAT profiles never get any of it.

## Installation (SSH, like the base package)

Install with the module's package exactly like any MIBR package (see the installation README of the package):

```text
ksh installer/mibr-install.ksh --check
ksh installer/mibr-install.ksh --apply
```

What the installer does for the module, with the same guarantees as for every other target (plan first, any BLOCK writes nothing; backups of every replaced stock file on the SD; hash-verified writes; receipts; read-only restore):

* `/mnt/app/carplaymaps` is a payload root **only for this module**. The directory may be absent, empty or hold files that this package (or an earlier install of it) wrote. Any other file in it is a foreign pre-installation: BLOCK, nothing is overwritten. A directory the installer created is recorded and removed again by `--uninstall`.
* `/mnt/ota/libbtwcp.so` is the only file allowed in `/mnt/ota`. A foreign file there, even with identical bytes, is a BLOCK. `/mnt/ota` is remounted read-write only for the write and restored read-only (exit 21 if that cannot be confirmed).
* `/mnt/system/etc/eso/production/connectivity.json`: the btstack exec value `"/eso/bin/apps/btstack"` becomes `"/mnt/app/root/mibr/addons/wireless/bin/mibr-wireless-btstack.ksh"` through the regular variant mechanism. The file must be in the measured stock state, and the transform needs exactly one match in an exec entry; anything else is a BLOCK and the file is not touched. The wrapper starts the stock program unchanged unless the module is switched on.
* `/mnt/app/eso/hmi/lsd/lsd.sh`: there is **no second block**. The one MIBR-RUNTIME block (`installer/config/lsd-block.txt`) carries a gate: with `MIBR_LOAD=1` and the marker `config/features/mibr-wireless.enabled` = `1` it appends `-Xbootclasspath/p:<jar>` for every readable path in `addons/wireless/config/hmi-jars.list` to `BOOTCLASSPATH`. Without the module the gate does nothing; it contains no `exit` and no unguarded failing command.
* An install never switches the module on.

`--uninstall` stops the module's runtime, clears its flags and markers, restores `connectivity.json` and `lsd.sh` byte-identically from the SD backup, removes the payload (including `carplaymaps` and the `/mnt/ota` file) and the module's config. `--rollback <id>` is the one-step-back tool as for every package. The SD folder `MIBR-Backup/<unit-key>` must be inserted for both.

A package without the module must not be installed over an installation that has it: the installer refuses (BLOCK, "this package does not ship it") because `connectivity.json` would then point to files the new install removes. Uninstall first.

## Switching (menu)

The root menu has its own page **Wireless CarPlay (Beta)** (it exists only while the module is installed). Row 1 is the checkbox for the broker's durable switch `wireless` (`config/features/wireless.conf`, format `MIBR_WIRELESS/1`, `revision`, `value=on|off`, default `off`), followed by the note "applies after restart". The other rows appear only while row 1 is on: status (off / restart needed / starting / ready, waiting for iPhone / connected / error, plus the hotspot channel), connect automatically, remember last iPhone, disconnect (only while connected), map in the cluster (`alt111`, default on), touch over wireless (`touch`, default off, with a warning), steering wheel zoom of the cluster map (`cluster_keys`, default off), switch the hotspot on automatically (default on; off sets the flag `wcp_hs_off`), internet for hotspot devices (`hotspot_internet`, default off: hotspot clients reach only the unit) and save logs to SD (`/esd/carplay-test/logs/mibr-wireless-logs`). The option rows are broker switches `wireless-{alt111,touch,keys,hotspot,internet}.conf` read by the module scripts and apply after a restart. The page knows the receiver only through the status file `/tmp/mibr-wireless.status` (including its `backend=` and `capabilities=` lines: rows the backend cannot serve are hidden), the broker and the fixed verbs of `mibr-wireless.ksh`; see `modules/wireless/runtime/README.md`. Forgetting a remembered phone is not offered by the current (omonob) backend.

The switch is the choice of the user; the module applies it at the next restart:

1. `boot.ksh` runs `mibr-wireless.ksh boot` before the lsd.sh block reads the marker. `boot` makes the **applied state** follow the switch (marker `mibr-wireless.enabled`, the Omonob flags under `/mnt/persist`, `hmi-jars.list`) and, when on, starts the runtime in the background.
2. The btstack wrapper does the same reconcile before it decides, so it does not matter which of the two starts first.

The menu entry needs the matching HMI JAR (this repository's menu source plus the private OEM inputs); a package whose JAR was built before this change has no entry, the SSH commands below work regardless.

## Options, emergency stop (SSH)

`/mnt/app/root/mibr/addons/wireless/bin/mibr-wireless.ksh`:

```text
on | off | status | boot | reconcile | start | start-bg | stop | selftest | collect-logs <dir>
```

* `on`: switch, marker, flags and jar list on (effective after the next unit restart). `off`: everything back; stops the runtime, restores the stock packet-filter rules. **`off` is the emergency stop**: it also sets the menu switch to `off`, so a restart does not turn it on again. It works with the module partly broken.
* `status` prints `switch=`, the applied state, the HMI jars, processes and flags.
* Sub-settings can also stay in `addons/wireless/config/wireless.conf` (digits only; the menu option files above win): `touch=0|1` (default 0), `alt111=1|0` (default 1), `cluster_keys=0|1` (default 0), plus the geometry keys of `modules/wireless/runtime/README.md`.

**Touch warning.** The touch jar replaces the OEM class `TouchInputDeviceImpl` for the whole touch screen and was rebuilt from a decompilation. Set `touch=1` only after a successful test without it.

### Known gaps

* No route-guidance arrows (RGI) in the cluster; no album art or now-playing display in the HMI or cluster; media keys, Siri and voice key are not served in wireless mode (only the steering-wheel map zoom with `cluster_keys=1`). Wired CarPlay behaviour is unchanged.
* The runtime itself is not vehicle-qualified; the pf-rule handling and the hotspot start are manual or timing dependent (see the runtime README).
* Menu editor (HTML) and project format know the new entry only through the catalog; there is no editor-specific option for it.
* The old SD launcher (`deployment/wireless-addon`) and the separate add-on installer are removed; a unit that still has a state written by them (add-on receipts under `version/addon-wireless.*`) is not migrated: remove it with the old add-on's `--uninstall` first.

## Private build inputs (for builders)

The third-party files and the lock live **outside** this repository, next to the OEM-derived HMI inputs:

```text
<private dir>/WIRELESS_INPUTS.lock.json
<private dir>/files/<name>           one flat file per lock entry
```

Lock schema 1 (`tools/release/wireless_inputs.py` is the contract; it holds the allowed names, their targets and modes, but no hashes):

```json
{ "schema": 1, "module": "wireless", "profile": "skoda-mu1440-p4526",
  "files": { "<name>": { "sha256": "<hex>", "size": 0 } },
  "connectivity_json": { "stock_sha256": "<hex>", "patched_sha256": "<hex>" } }
```

Allowed `<name>`: `wireless-receiver-exec`, `wireless-video-exec`, `wcp_video_stock`, `wcp_receiver`, `wcp_video_tap` (optional), `libomonob-wireless-maps.so`, `libv75-transport.so`, `libv75-wireless-video-tap.so` (optional), `libbtwcp.so`, the optional HMI jars `MIBR-WcpTouch-MU1440.jar`, `CarPlayWireless-SI.jar`, `CarPlayWireless-CP.jar`, `MIBR-OmonobPhone-MU1440.jar`, `CarPlayClusterControls-MU1440.jar`, and `stock-btstack.expect`. `stock_sha256` is the measured stock `connectivity.json` of the unit; `patched_sha256` is what the committed awk transform makes of it. Create or refresh the lock with

```text
python3 tools/release/wireless_inputs.py make-lock --dir <private dir> --stock-connectivity <stock connectivity.json>
python3 tools/release/wireless_inputs.py check --dir <private dir> [--lock-sha256 <pin>]
```

`tools/release/build_modular.py --wireless-dir <private dir> [--wireless-lock-sha256 <pin>]` (and `MIBR_WIRELESS_INPUT_DIR` / `MIBR_WIRELESS_LOCK_SHA256` for `tools/release/build_hmi_and_package.sh`) include the module. The build also needs the bridge from the QNX build at `<native dir>/bin/wireless/mibr-wcp-alt-bridge`. Without `--wireless-dir` the build logs `WIRELESS_MODULE=SKIPPED` and is unchanged; with it every problem (unknown, missing, changed or unlisted file, lock mismatch, wrong profile) is a hard error. `package.json` records the outcome under `optional_modules.wireless`; `tools/validate_modular_package.py` accepts only a complete or an absent module.

## Exit codes of the installer

The regular ones of `installer/mibr-install.ksh` (see its header). Module-specific BLOCK messages: `foreign file in /mnt/app/carplaymaps`, `foreign file at /mnt/ota/libbtwcp.so`, `OEM variant ... this package does not ship it`, `transform failed` / `foreign state` for `connectivity.json`.
