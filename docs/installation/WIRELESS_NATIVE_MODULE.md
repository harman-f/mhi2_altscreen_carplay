# Wireless CarPlay (Beta) - native module

This describes the optional wireless CarPlay module for the MU1440 as it exists in the source tree. The menu, the control
contract and the shell runtime are host-tested; the binary payload (below) is delivered by a separate private build and is
not part of this repository. The module is **not tested on a vehicle** and never enabled by an install. Without the payload
it stays stock and reports why in its status file.

## Menu

When the module is installed, the root menu shows **Wireless CarPlay (Beta)** with five pages:

- **Status** - overall state, connection phase (Bluetooth, iAP2, WLAN, session), connected iPhone, channel, last error.
- **Verbindung** - Wireless CarPlay on/off (default off, applies after a restart), USB CarPlay on/off, connect automatically,
  disconnect (only while connected), forget the remembered iPhone (tap twice).
- **Bedienung** - console keys open CarPlay, touchpad mode (cursor or D-pad), cursor speed.
- **Netzwerk** - internet for devices on the car WLAN.
- **Diagnose** - collect logs to the SD card, debug level.

Rows whose function the runtime does not report yet are hidden, and a page without a visible row is hidden too. Until the
runtime reports more capabilities only the status page, the connection page (switch, USB, automatic connect, forget) and the
diagnostics page (logs, debug level) are visible.

## Persistent state

Choices are broker switches under `config/features/` (`wireless*.conf`). Everything the module keeps lives in
`/mnt/persist/mibr/wireless/` (small files only; backups and logs go to the SD card or `/tmp`, never to internal flash):

| path | content |
| --- | --- |
| `policy.conf` | the menu policy, rendered from the broker switches before the module starts |
| `identity.bin` | the accessory pairing identity (owned by the daemon, never copied into logs) |
| `peers/peer-<hex40>` | one file per paired iPhone, owned by the hook (several iPhones are supported; the most recently used one, `last_used=bt:<MAC>` in `policy.conf`, is tried first) |

The directory is created by the shell runtime as root with mode 0700 (the hook only tightens it). "Forget remembered iPhone" removes `peers/peer-*` (one or all) and clears `last_used`; `identity.bin` is deleted only by the explicit SSH verb `mibr-wireless.ksh reset-identity`.

## Switching off

`mibr-wireless.ksh off` (SSH), the menu switch plus a restart, or the MIBR kill switch. Uninstalling the package runs `off`
first and removes the module's files, the connectivity variant and the lsd.sh gate.

See `modules/wireless/runtime/README.md` for the file contract.

## Payload layout

The private build delivers these files below `$MIBR_ROOT/addons/wireless/` (`MIBR_ROOT=/mnt/app/root/mibr`); the shell
runtime (`bin/mibr-wireless.ksh`, `bin/mibr-wireless-btstack.ksh`, `bin/mibr-wireless-dio.ksh`) comes from this repository:

| path | content |
| --- | --- |
| `bin/wireless-daemon` | iAP2 / WLAN session daemon (ARMv7 QNX) |
| `bin/wireless-autoconf` | helper that derives the hotspot parameters and the daemon environment (`ap.env`) from the OEM state; read-only, no radio commands |
| `lib/libcarplay_hook.so` | AirPlay hook, preloaded into `dio_manager` before `libmibr_carplay111.so` |
| `lib/libaac*.so` | optional AAC plugin loaded by the hook; verified only when present, and then it must be listed |
| `btstack/btstack.patched` | patched copy of the OEM btstack; the stock program is never modified |
| `btstack/btstack.stock.sha256`, `btstack/btstack.patched.sha256` | hash of the stock build the copy was made from, and of the copy |
| `MANIFEST.sha256` | `<sha256>  <relative path>` for every payload file |

Before anything is activated the runtime verifies the manifest: every listed file must exist and match, the five required
files (daemon, hook, patched btstack and its two hash files) must be listed, an unlisted optional file is refused, the
programs must be executable. **Any doubt leaves the unit stock** (fail closed) and the reason is written to
`last_error` in `/tmp/mibr-wireless.status` (`PAYLOAD_MISSING`, `PAYLOAD_HASH_MISMATCH`, `PAYLOAD_INCOMPLETE`, ...).
`mibr-wireless.ksh selftest` performs the same verification, plus a check that the unit's btstack is the stock build the
patched copy belongs to, without side effects.

## Enabling, disabling, activation

Enabling (menu switch, or `mibr-wireless.ksh enable` over SSH) only writes the switch, the marker and the policy. Nothing is
started and nothing changes in the running system; the module activates at the **next boot** (`boot` verb, called from
`boot.ksh`, started in the background so the HMI boot never waits for it). Activation then does, in this order:

1. verify the payload (above);
2. run `bin/wireless-autoconf --output /mnt/persist/mibr/wireless/ap.env` (with the OEM library path; `--install-cache` while
   `/tmp/carplay_bdaddr` is absent). The result is the complete daemon environment (hotspot SSID/passphrase/channel, Bluetooth
   address, identity); `CP_MANUAL=1` inside it is a manual override the helper leaves untouched. Exit 75 (not ready) is retried
   with growing pauses for about two minutes. `AP_NOT_READY`, `AP_DISABLED` (hotspot off in the persistence),
   `AP_CONFIG_INVALID`, `AP_WRITE_FAILED` and `AP_CONFIG_MISSING` leave the unit stock; the next boot or enable tries again.
   The file is 0600 in a 0700 directory and its content is never logged;
3. write `/tmp/mibr-wireless.env` and the stand-down marker `/tmp/mibr-wireless.active`;
4. start the daemon detached, with that environment and without any preload (pid file in `/tmp`, log in
   `/tmp/mibr-wireless-daemon.log`, both RAM).

The patched btstack is selected by the launcher wrapper `bin/mibr-wireless-btstack.ksh` (the `btstack` row of
`connectivity.json` points to it through `connectivity-btstack.awk`). It execs the patched copy only when the marker is on,
the stock btstack hash equals `btstack.stock.sha256` and the patched copy hash equals `btstack.patched.sha256`; in every
other case it execs the stock program unchanged.

`dio_manager` preload: the launcher environment array of the CarPlay child is full, so the preload and owner-mode variables
are written to `/tmp/mibr-wireless.env` (`LD_PRELOAD=<hook>:<libmibr_carplay111.so>`, `MIBR_WIRELESS_OWNER=1`,
`ALTSCREEN111_AUTO_SHOW=0`). `bin/mibr-wireless-dio.ksh` reads that file (it never sources it), validates it and execs the real
`dio_manager`; without the active marker it execs it unchanged. **Open item:** routing the `carplay` child's `exec` of
`smartphone_integrator.json` through that wrapper needs a transform of the stock `exec` entry, which is not in this
repository yet; until it exists the wrapper is shipped but not wired.

**Beta limitation:** while the module is enabled and active, `/tmp/mibr-wireless.active` exists and `libmibr_carplay111`
stands down globally: it is a pure pass-through for sessions it does not already own, so wired CarPlay runs **without the MIBR
AltScreen features** (cluster/zoom/etc.) as long as wireless is on. Disabling removes the marker.

Disabling (`disable`, menu switch plus restart, kill switch) stops the daemon and removes `/tmp/mibr-wireless.env` and
`/tmp/mibr-wireless.active`, clears marker and switch, and needs no payload file: the btstack row and the preload are back
to stock even when the payload is missing or corrupt. Pairing state in `/mnt/persist/mibr/wireless/` survives disable.

## Verbs

`enable|on`, `disable|off`, `boot`, `status`, `selftest`, `forget [peer-<hex40>]`, `reset-identity`, `set <opt> <value>`,
`collect-logs <dir> [<mount>]`, `start`, `start-bg`, `stop`, `reconcile`, `disconnect` (needs the runtime; not supported yet).
