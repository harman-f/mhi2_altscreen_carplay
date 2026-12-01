# Wireless CarPlay add-on installer (experimental, MU1440 only)

**Status: installer and test scaffolding. The wireless runtime itself is not part of this document and is not vehicle-qualified.** The add-on is an optional layer on top of an installed MIBR base package for the Skoda MU1440 profile `skoda-mu1440-p4526`. After the install it is **OFF**: no feature marker is written and the Bluetooth wrapper starts the stock program unchanged until the runtime script is switched on explicitly.

Entry point: `installer/mibr-addon-wireless.ksh` (QNX 6.5 ksh; same tool rules as `mibr-install.ksh`, shared helpers from `installer/lib/mibr-common.ksh`, sha256 through the package helper).

```text
ksh installer/mibr-addon-wireless.ksh [--check] [--addon DIR] [--manifest FILE]   read-only plan (default)
ksh installer/mibr-addon-wireless.ksh --apply [--addon DIR] [--manifest FILE]
ksh installer/mibr-addon-wireless.ksh --uninstall
ksh installer/mibr-addon-wireless.ksh --status                                    read-only report
```

## Preconditions (otherwise refusal, nothing is written)

1. The MIBR base package is installed and complete (`version/installed-version.properties` with `identity_stage=INSTALLED_VERIFIED`, complete install receipt). Exit 6 otherwise.
2. The profile is re-selected like the base installer does it (EEPROM train plus `lsd.jxe` hash) and must be `skoda-mu1440-p4526` and equal the base profile. Exit 3 or 6.
3. The base install uses the SD backup root (`MIBR-Backup/<unit-key>/backup`). That SD must be inserted; backups never go to flash.
4. The core package (`PACKAGE.sha256`) and the add-on package verify. Exit 4.

## Inputs

| Input | Content |
| --- | --- |
| `--addon DIR` | Project-owned files `bin/*.ksh`, `bin/mibr-wcp-alt-bridge`, ... with `PACKAGE.sha256` (`sha256  path`, every file listed, none unlisted, no symlink). `bin/mibr-wireless-btstack.ksh` is mandatory. Allowed top-level directories: `bin/` and `config/`. Default `<package parent>/wireless-addon`. |
| `--manifest FILE` | External manifest of opaque runtime inputs, delivered next to the files on the SD (not part of this repository). Default `<addon dir>/../wireless-opaque.manifest`. |

Manifest row (whitespace separated, `#` comments allowed):

```text
target  size  sha256  mode  source
```

`target` is `carplaymaps/<name>` with one of the eight fixed names (executables `wireless-receiver-exec`, `wireless-video-exec`, `wcp_video_stock`, `wcp_video_tap`, `wcp_receiver` at mode 755; libraries `libomonob-wireless-maps.so`, `libv75-transport.so`, `libv75-wireless-video-tap.so` at mode 644), or exactly `ota/libbtwcp.so`. Anything else is rejected. `source` is relative to the manifest directory. Size and SHA-256 of every file are verified before the first write; an unknown target, a missing or a changed file ends the run with exit 4 and no write. The repository contains only the format and dummy fixtures (`tests/installer/test_addon_wireless.py`).

## What `--apply` writes

| Target | Rule |
| --- | --- |
| `/mnt/app/root/mibr/addons/wireless/{bin,config}` | the add-on's own files, tmp + chmod + mv + read-back. An existing file is replaced only if it is recorded in the add-on receipt and still has the recorded bytes; anything else is a BLOCK. |
| `/mnt/app/carplaymaps/<fixed names>` | opaque runtime inputs at the fixed paths that the third-party launchers check. If the directory already holds any file that is not in the add-on receipt it is a foreign pre-installation: BLOCK, nothing is overwritten. The directory is created by the add-on only if absent (receipt `carplaymaps_created=1`) and removed on uninstall only then, and only when empty. |
| `/mnt/ota/libbtwcp.so` | the only file below `/mnt/ota`. A file there that this add-on did not write (even with identical bytes) is a BLOCK. |
| `/mnt/system/etc/eso/production/connectivity.json` | the only stock-file edit: the btstack exec value `"/eso/bin/apps/btstack"` becomes `"/mnt/app/root/mibr/addons/wireless/bin/mibr-wireless-btstack.ksh"`. The transform needs exactly one such value in an exec entry; zero or several matches are a BLOCK and the file stays untouched. The result hash is computed in advance. |
| `/mnt/app/root/mibr/version/addon-wireless.{receipt,files}`, `version/ownership/<connectivity>.owned` | receipts (state `pending` first, `complete` last) and an ownership receipt in the base installer's format. |
| SD `MIBR-Backup/<unit-key>/backup/addon-wireless/<pre12>/connectivity.json` | exact pre-bytes of the stock file (content addressed) plus a `MANIFEST`. |

Order: SD backup, receipt (pending), files, `/mnt/ota`, `connectivity.json` last, receipt (complete). The wrapper therefore exists before anything points to it. A stopped run is continued by repeating `--apply` or undone with `--uninstall`. The installer remounts only what it writes (`/mnt/app`, `/mnt/system`, the SD, and `/mnt/ota` or `/mnt/persist` only when they are read-only), restores read-only afterwards and fails with exit 21 if that cannot be confirmed. The installer never sets a feature marker (`config/features/*`) or a runtime flag.

## `--uninstall`

Needs the same SD (backup) when `connectivity.json` carries the add-on entry. Plan first (a BLOCK writes nothing): the current bytes of `connectivity.json` must equal what the add-on wrote, or already be the original. Then: stop the runtime (`mibr-wireless.ksh stop`, bounded wait; the runtime's `stop` is expected to reload the stock packet-filter rules), restore the original `connectivity.json` bytes from the SD, remove `/mnt/ota/libbtwcp.so` (only with the installed bytes), the `/mnt/app/carplaymaps` files and (if the add-on created it) the directory, the add-on tree, the runtime flags `btwcp_enable btwcp_off btwcp_present_target wcp_autostart wcp_cp_stage wcp_cp_off wcp_si_off wcp_touch_off wcp_alt_off wcp_pfwatch_off wcp_hs_off` under `/mnt/persist`, the directory `/mnt/persist/wcp` (only if it did not exist before the install) and the receipts. SD backups stay.

**Order with the base package:** uninstall the add-on before uninstalling the base package. The base uninstaller does not know the add-on's `connectivity.json` entry.

## Exit codes and messages

| Code | Meaning |
| --- | --- |
| 0 | ok (`MIBR_WCP_ADDON=OK`, `CHECK_OK`, `UNINSTALLED`, `NOT_INSTALLED`, `STATUS`) |
| 2 | usage, work directory |
| 3 | profile selection (train unreadable, unknown hash, not `skoda-mu1440-p4526`) |
| 4 | package or input verification: `PACKAGE_*`, `ADDON_*`, `MANIFEST_*`, `OPAQUE_MISSING`, `OPAQUE_SIZE_MISMATCH`, `OPAQUE_SHA_MISMATCH` |
| 5 | required tool missing |
| 6 | MIBR base missing or incompatible: `BASE_MISSING`, `BASE_INCOMPLETE`, `BASE_PROFILE` |
| 10 | BLOCK, nothing written: foreign or modified file, connectivity transform refused, `BACKUP_SD_MISSING`, low space, `connectivity.json` changed before an uninstall |
| 11 | lock busy (shared with the base installer) |
| 12 | mount failed or SD not writable |
| 21 | a persistent filesystem could not be confirmed read-only |
| 30 | write or read-back failure |

## SD launcher (GEM/ESD)

`deployment/wireless-addon/esd/` holds a launcher screen and its scripts for the SD-backed launcher slot `esd/Launcher-sda0.esd`. Menu entries: Wireless Status, Stage A on, Stage A2 (VC) on, WIRELESS OFF (emergency stop), Collect logs to SD, Add-on Check, Add-on Install, Add-on Uninstall. Expected SD layout:

```text
esd/Launcher-sda0.esd
esd/scripts/wcp-*.sh                 (wcp-common.sh is sourced by every script)
esd/bin/tee                          bundled logging helper
esd/mibr-pkg/                        extracted MIBR package (installer/, PACKAGE.sha256, ...)
esd/wireless-addon/                  add-on files + PACKAGE.sha256
esd/wireless-opaque.manifest         external manifest; the opaque files sit next to it
esd/logs/wireless/                   logs
```

Every script prepares PATH, remounts the SD read-write, proves it with a write test and logs through the bundled logging helper. Install, uninstall and the stage actions refuse to start without a proven log. Check and status fall back to `/tmp` (labelled not durable) and the emergency stop never depends on the SD. Every script works as the first action after a boot. Runtime commands used (contract with the runtime script): `status`, `stage-a on`, `stage-a2 on`, `off`, `stop`, `collect-logs <dir>`.
