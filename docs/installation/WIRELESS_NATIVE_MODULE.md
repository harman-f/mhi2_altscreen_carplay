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
runtime (`bin/mibr-wireless.ksh`, `bin/mibr-wireless-btstack.ksh`) comes from this repository:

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

**Preload.** The CarPlay child of `smartphone_integrator.json` keeps its ten environment entries. Only the value of its
`LD_PRELOAD` entry changes: `<mibr hook>` when wireless is off, `<addon>/lib/libcarplay_hook.so:<mibr hook>` (wireless hook
first) when it is on **and the payload verifies**. `mibr-wireless.ksh` rewrites exactly these two forms into each other
(remounting `/mnt/system` only for the write); a stock, missing or foreign file is never touched. The system reads the file at
start, so the change takes effect at the **next restart**. `enable`, `disable` and the `boot` verb keep the entry in step;
`patch_carplay.sh` generates the same value through `mibr-wireless.ksh preload-value`, and `verify_carplay111_boot.sh` accepts
both forms. The installer lists the wireless form as a known derived state, so reinstall and uninstall work from it.

**Enabling** (menu switch, or `mibr-wireless.ksh enable` over SSH) writes the switch, the marker and the policy and puts the
hook into the preload entry. Nothing is started. With the menu switch the entry is changed by the `boot` verb of the next
start (reported as `RESTART_REQUIRED`), so the module is active from the start after that; `enable` over SSH changes the entry
at once, one restart is enough.

**Boot.** The `boot` verb (from `boot.ksh`, never blocking the HMI boot) activates only when the hook IS in the preload entry
this start was launched with. Then, before any CarPlay session can run, it writes `/tmp/mibr-wireless.active` (stand-down
marker of `libmibr_carplay111`) and `/tmp/mibr-wireless.env` (mode 0644: `CARPLAY_DIO_OWNER_MODE=wireless`,
`IAP2_VEHICLE_STATUS=1`, `IAP2_VEHICLE_SPEED=1`; arms the hook in `dio_manager`), after a payload hash verification. The
detached worker then proceeds in this order:

1. run `bin/wireless-autoconf --output /mnt/persist/mibr/wireless/ap.env` (with the OEM library path; `--install-cache` while
   `/tmp/carplay_bdaddr` is absent). The result is the complete daemon environment (hotspot SSID/passphrase/channel, Bluetooth
   address, identity); `CP_MANUAL=1` inside it is a manual override the helper leaves untouched. Exit 75 (not ready) is retried
   with growing pauses for about two minutes. `AP_NOT_READY`, `AP_DISABLED` (hotspot off in the persistence),
   `AP_CONFIG_INVALID`, `AP_WRITE_FAILED` and `AP_CONFIG_MISSING` leave the unit stock; the next boot or enable tries again.
   The file is 0600 in a 0700 directory and its content is never logged;
2. start `mdnsd` (`/mnt/app/armle/usr/sbin/mdnsd`) if none is running, and write its pid to `/tmp/carplay_mdns_managed` (the
   hook uses that marker to keep `dio_manager` from killing it). It is stopped again only when the module started it;
3. start the daemon detached with exactly the environment of `ap.env` and without any preload (pid file in `/tmp`, log in
   `/tmp/mibr-wireless-daemon.log`, both RAM).

Any failure removes the activation files and stops what the worker started: the unit behaves as it did before.

The patched btstack is selected by the launcher wrapper `bin/mibr-wireless-btstack.ksh` (the `btstack` row of
`connectivity.json` points to it through `connectivity-btstack.awk`). It execs the patched copy only when the marker is on,
the stock btstack hash equals `btstack.stock.sha256` and the patched copy hash equals `btstack.patched.sha256`; in every
other case it execs the stock program unchanged.

**Beta limitations.**

- While the module is enabled and active, `libmibr_carplay111` stands down globally: wired CarPlay runs **without the MIBR
  AltScreen features** as long as wireless is on.
- HMI presentation of a wireless session needs an adaptation of the smartphone integrator that is not part of this beta;
  only a standalone session is supported.
- If the payload stops verifying while the preload entry is in the wireless form, the next start has the hook preloaded
  without activation files (inert); the `boot` verb puts the MIBR-only value back for the start after that.

**Disabling** (`disable`, menu switch plus restart, kill switch) stops the daemon (and mdnsd if the module started it),
removes `/tmp/mibr-wireless.active`, `/tmp/mibr-wireless.env` and the mdnsd marker, clears marker and switch, and puts the
MIBR-only preload value back. It needs no payload file: this works when the payload is missing or corrupt. The pairing state in
`/mnt/persist/mibr/wireless/` survives.

## Verbs

`enable|on`, `disable|off`, `boot`, `status`, `selftest`, `forget [peer-<hex40>]`, `reset-identity`, `preload-ok`, `preload-value`, `set <opt> <value>`,
`collect-logs <dir> [<mount>]`, `start`, `start-bg`, `stop`, `reconcile`, `disconnect` (needs the runtime; not supported yet).
