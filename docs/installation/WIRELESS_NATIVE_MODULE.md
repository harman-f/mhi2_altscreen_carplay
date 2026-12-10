# Wireless CarPlay (in progress) - native module

This describes the optional wireless CarPlay module for the MU1440 as it exists in the source tree. The menu, the control
contract and the shell runtime are host-tested; the binary payload (see "Build and unpublished parts") is not part of this
repository. The module is never enabled by an install. Without the payload it stays stock and reports why in its status file.

## Status

Proof of concept; it has run in the Škoda MU1440 reference vehicle (a development build with the unpublished payload).

- **Working in the vehicle:** picture and touch, audio, Siri, phone calls (AirPlay telephony), route-guidance arrows in the cockpit.
- **In progress, not yet accepted in the vehicle:** cover art and title in the cockpit media tab, call details in the cockpit,
  Alt-Screen video over wireless (experimental, default off), automatic reconnect after a restart.
- **Not tested on a vehicle:** the CarPlay menu page in this exact form, hotspot channel follow after a channel change, the
  firewall watcher after a profile switch, the SEAT profiles (the module is only offered for the Škoda MU1440 P4526 profile).

Evidence in this repository is host-only (shell, C and Java tests); see the labels in [WIRELESS_PARITY_AUDIT.md](WIRELESS_PARITY_AUDIT.md).

## Menu

When the module is installed, the root menu shows **Wireless CarPlay (Beta)** with five pages. The separate **CarPlay** page
collects the CarPlay options (wireless switch, hotspot follow, frame rate, Alt-Screen, zoom, cockpit calls and cover, forget, scaling, safe areas):

- **Status** - overall state, connection phase (Bluetooth, iAP2, WLAN, session), connected iPhone, channel, last error.
- **Verbindung** - Wireless CarPlay on/off (default off), USB CarPlay on/off, connect automatically,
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

`mibr-wireless.ksh off` (SSH), the menu switch (applied at the next boot or by `reconcile`), or the MIBR kill switch. Uninstalling the package runs `off`
first and removes the module's files, the connectivity variant and the lsd.sh gate.

See `modules/wireless/runtime/README.md` for the file contract.

## Payload layout

The private build delivers these files below `$MIBR_ROOT/addons/wireless/` (`MIBR_ROOT=/mnt/app/root/mibr`); the shell
runtime (`bin/mibr-wireless.ksh`, `bin/mibr-wireless-btstack.ksh`, `bin/mibr-wireless-si.ksh`) comes from this repository:

| path | content |
| --- | --- |
| `bin/wireless-dio-ctl` | start / stop / status of the wireless owner chain (`start\|stop\|status\|run [--si] [--addon-dir DIR]`; `--si` = SI mode, only the mDNS runtime and the daemon, see "SI mode"); exit 0 ok or already running, 1 failure, 2 usage, 3 status: not running, 78 addon file or `ap.env` missing; pid file `/tmp/mibr-wireless-dio.pid`, log `/tmp/mibr-wireless-dio.log` |
| `bin/wireless_runtime`, `bin/wireless_dio_supervisor`, `bin/dio_owner_exec`, `bin/mdns_probe`, `bin/wireless-dio-start.sh` | parts of the owner chain (supervisor, `dio_manager` launcher, mDNS handling); started only by `wireless-dio-ctl` |
| `bin/wireless-daemon` | iAP2 / WLAN session daemon (ARMv7 QNX), started by the chain |
| `bin/wireless-autoconf` | helper that derives the hotspot parameters and the daemon environment (`ap.env`) from the OEM state; read-only, no radio commands |
| `lib/libcarplay_hook.so` | AirPlay hook, preloaded only into the separate wireless `dio_manager` of the chain |
| `lib/libaac*.so` | optional AAC plugin loaded by the hook; verified only when present, and then it must be listed |
| `btstack/btstack.patched` | patched copy of the OEM btstack; the stock program is never modified |
| `btstack/btstack.stock.sha256`, `btstack/btstack.patched.sha256` | hash of the stock build the copy was made from, and of the copy |
| `si/smartphone_integrator`, `si/norearm/smartphone_integrator` | patched copies of the OEM smartphone_integrator (SI): the default keeps the stock USB re-arm behaviour, the `norearm` copy is the selectable fallback |
| `si/libsi_adapter.so`, `si/si_startup`, `si/si_startup_norearm` | the adapter preloaded into the patched SI, and the two exec-only launchers (fixed paths below `addons/wireless`, no environment override) |
| `si/si.stock.sha256` | hash of the stock SI build the patched copies were made from |
| `MANIFEST.sha256` | `<sha256>  <relative path>` for every payload file |

Before anything is started the runtime verifies the manifest: every listed file must exist and match, the required files
(`wireless-dio-ctl`, daemon, autoconf helper, hook, patched btstack and its two hash files) must be listed, an unlisted
file below `bin/` or `lib/` is refused, the programs must be executable; the same holds for `si/` and `si/norearm/`. **Any doubt leaves the unit stock** (fail closed)
and the reason is written to `last_error` in `/tmp/mibr-wireless.status` (`PAYLOAD_MISSING`, `PAYLOAD_HASH_MISMATCH`,
`PAYLOAD_INCOMPLETE`, ...). `mibr-wireless.ksh selftest` performs the same verification, plus a check that the unit's btstack
is the stock build the patched copy belongs to (and, when `si/` exists, that the unit's smartphone_integrator is the stock build
the patched SI belongs to), without side effects.

## Architecture

`smartphone_integrator.json` and the wired CarPlay hook are not changed by the module; wired CarPlay keeps the MIBR hook.
There are two ways to run the wireless session; the runtime picks one with the decision of the SI launcher wrapper:

- **SI mode (default).** The unit's own smartphone_integrator (SI) launches the wireless carplay child. The module ships a
  patched SI copy plus an adapter library below `addons/wireless/si/` (the OEM file under `/mnt/app/eso/bin/apps` is never
  modified) and switches the SI launch entry of `/mnt/system/etc/eso/production/framework.json` to
  `bin/mibr-wireless-si.ksh` (installer variant row, stock hash checked, byte-identical rollback). The wrapper execs the stock
  SI with the original arguments unless the marker is on, the stock SI hash equals `si/si.stock.sha256` and the launcher,
  adapter, patched SI and hook all match their `MANIFEST.sha256` entries; then it execs `si/si_startup`, which preloads
  `libsi_adapter.so` into the patched SI (same pid, same arguments). The adapter marks WLAN children as wireless: only those
  get the wireless hook as `LD_PRELOAD` and the pairing directory; wired USB children keep the environment of
  `smartphone_integrator.json`. The runtime then starts only `wireless_runtime` (mDNS) with the daemon
  (`wireless-dio-ctl start --si`): **no standalone `dio_manager`, owner or supervisor**.
- **Standalone fallback.** Whenever the wrapper says "stock" (module off, hash differences, files missing) the payload's own
  owner chain runs: a separate wireless `dio_manager` with only the wireless hook preloaded, `mdnsd` handling and the daemon,
  started and supervised by `wireless-dio-ctl`; it yields whenever a foreign SI/USB `dio_manager` exists.

`mibr-wireless.ksh status` shows the decision (`si=armed variant=rearm|norearm` or `si=stock reason=<why>`). The runtime and
the wrapper use the same code (`mibr-wireless-si.ksh --decide`), so they cannot disagree.

**USB re-arm variant.** The default patched SI keeps the stock USB re-arm behaviour, so USB CarPlay keeps working next to
wireless. The option `rearm off` (policy key `si_usb_rearm=0`, effective with the next SI start) selects the `norearm` copy.

**Route guidance.** With the route guidance kit enabled (`config/features/rgi.on`) and `bin/mibr-rgi` installed, the runtime
starts `mibr-rgi --sink` for wireless-only sessions (there is no mm-ipod then) and stops only that helper. The helper reads the
wireless frames from `/dev/shmem/mibr-rgi.wireless`; a wired helper (child of mm-ipod) takes over the snapshot while it lives.

## Enabling, disabling, start order

**Enabling** (menu switch, or `mibr-wireless.ksh enable` over SSH) writes the switch, the marker and the policy. The `enable`
verb takes effect **at once**, no restart: it starts the runtime in a detached worker. The menu switch alone is picked up by
the `boot` verb at the next start (or by `reconcile`); the `boot` verb (from `boot.ksh`, never blocking the HMI boot) starts
the worker whenever the policy is on. The worker proceeds in this order:

1. verify the payload (see above);
2. create `/mnt/persist/mibr/wireless` as root with mode 0700 (remounting only if a write test fails, and restoring);
3. run `bin/wireless-autoconf --output /mnt/persist/mibr/wireless/ap.env` (with the OEM library path; `--install-cache` while
   `/tmp/carplay_bdaddr` is absent). The result is the complete daemon environment (hotspot SSID/passphrase/channel, Bluetooth
   address, identity); `CP_MANUAL=1` inside it is a manual override the helper leaves untouched. Exit 75 (not ready) is retried
   with growing pauses. `AP_NOT_READY`, `AP_DISABLED` (hotspot off in the persistence), `AP_CONFIG_INVALID`, `AP_WRITE_FAILED`
   and `AP_CONFIG_MISSING` leave the unit stock; the next boot or enable tries again. The file is 0600 in a 0700 directory and
   its content is never logged;
4. `bin/wireless-dio-ctl start [--si] --addon-dir <addon>` (`--si` when the SI wrapper decides "armed"). Exit 78 is reported
   as `DIO_ADDON_MISSING`, any other failure as `DIO_START_FAILED`;
5. the route guidance sink helper (see above), when the kit is enabled.

The shell runtime itself starts neither `mdnsd` nor the daemon any more; the chain does.

The patched btstack is selected by the launcher wrapper `bin/mibr-wireless-btstack.ksh` (the `btstack` row of
`connectivity.json` points to it through `connectivity-btstack.awk`). It execs the patched copy only when the marker is on,
the stock btstack hash equals `btstack.stock.sha256` and the patched copy hash equals `btstack.patched.sha256`; in every
other case it execs the stock program unchanged.

## Hotspot follows the client channel (option `follow`)

The MU1440 WLAN chip (Marvell) has one radio and runs `uap0` (car hotspot, CarPlay) and `mlan0` (client into a home WLAN or a
foreign hotspot) at the same time, which only works on **one common channel**. Stock configures `uap0` for channel 11, keeps
its BSS stopped while the client is active, and the daemon still sends the iPhone `CP_CHANNEL` from `ap.env`.

Option `follow on|off` (default **on**, `mibr-wireless.ksh set follow on|off`, policy key `wifi_follow_client`, switch file
`wireless-follow.conf`). With it on, at start (after `wireless-autoconf`, before the owner chain) and then every 20 s from the
`pf-watch` job:

- `ifconfig mlan0` shows `status: active` and `chan C` (1 to 14): if `uaputl -i uap0 sys_config` reports another `Primary channel`
  or `BSS status = stopped`, the runtime runs `bss_stop` (when started), `sys_cfg_channel C`, `bss_start`, and writes `CP_CHANNEL=C`
  into `ap.env` (all other lines unchanged, 0600, content never logged) so the iPhone is sent the channel the hotspot uses. If the
  channel for the phone changed while the chain runs, the chain is restarted (`wireless-dio-ctl stop`, then `start`).
- Client not active: the BSS is started (if stopped) on the configured `ap.env` channel, so wireless CarPlay works without a home WLAN.
- Option off: no `uaputl` write call at all.
- `CP_MANUAL=1` in `ap.env` switches the feature off (manual override wins).
- The uAP state (channel, BSS) before the first change is kept in `/tmp/mibr-wireless-uap.saved` and put back by `stop`/`off`.

Limits: while a session is connected (`state=connected` in the status file) nothing is changed and the chain is never
restarted, so a client that switches channel during a ride is followed only after the session ended. A client above channel 14
(5 GHz) leaves `uap0` untouched and logs a note (not verified whether `uaputl` accepts a 5 GHz primary channel on this chip, so
no attempt is made); the hotspot then does not start in parallel. Not verified on a car: the restart path and the watcher.
`wireless-autoconf` rewrites `ap.env` at every start, hence the channel is set again after each run; a clean solution would be an
override honoured by the helper itself (for example `CP_CHANNEL_OVERRIDE`), which is a payload change, not part of this repository.
No menu row, broker verb or HTML configurator entry exists for this option yet (like `rearm`: SSH/`set` only).

## Firewall (packet filter)

The stock ruleset blocks WLAN-to-WLAN traffic (`block in quick on $wlan_if ... to ($wlan_if)`), which would stop the phone on
the hotspot from reaching the receiver. When the module starts (after the hotspot parameters are known, before the owner
chain), `mibr-wireless.ksh` inserts five inbound `uap0` allowances (IPv4/IPv6 mDNS multicast, AirPlay/CarPlay TCP and UDP
ports) immediately before that rule with `bin/mibr-wireless-pf.awk`. The transform needs exactly one match of the block rule
and no earlier block, otherwise nothing is written.

- **Live ruleset only, no file is written.** On the MU1440 `/etc/pf*.conf` is served from `/mnt/system/etc` (flash, read-only; creating or
  overwriting fails with ENOENT), so `/etc` is only the source. The live profile (identified by the external interface in
  `pfctl -s queue`; no `altq on` line means `pf.conf`) is transformed into `<WCP_PF_DIR | WCP_TMP | /ramdisk>/mibr-wireless-pf/<profile>.new`
  (RAM), syntax-checked with `pfctl -nf` and loaded with `pfctl -f`. A failed load loads the stock profile again. If the profile is
  unclear (several external interfaces) nothing is loaded (`PF_PROFILE_UNCLEAR`).
- **Reboot / profile switches = stock again, the watcher re-applies.** A reboot or the connection manager (`pfctl -f /etc/pf.<x>.conf`
  on a data-profile switch) discards the rules. After a successful runtime start `mibr-wireless.ksh pf-watch` runs detached (pid file
  `/tmp/mibr-wireless-pfwatch.pid`, one instance): every 20 s, while the wireless marker is on, it applies again when the rules
  (`224.0.0.251`) are not in `pfctl -s rules`. It logs only state changes to `/tmp/mibr-wireless.log` and ends itself when wireless is off.
  This covers the boot path too, because the runtime (`start-bg`) starts it.
- **Disable / stop.** The watcher is stopped and, when our rules are live, the stock profile (`/etc/pf.<live profile>.conf`) is loaded
  (`PF_RESTORED`). A unit that never had the module on makes no `pfctl` call.
- **Soft failure.** Missing `pfctl` or `awk`, a profile that does not match, a syntax or load failure leave the stock firewall;
  the module still starts and the reason is in `/tmp/mibr-wireless.log` (`pf: PF_...`). `status` reports `pf=allowances|stock` (from the
  live ruleset) and `pf-watch=running|stopped`.

**Beta limitations.**

- No HMI presentation of a wireless session yet: this needs an adaptation of the smartphone integrator that is not part of
  this beta; only a standalone session is supported.
- A USB CarPlay connection takes priority: the chain yields to a foreign SI/USB `dio_manager` and wireless stays stopped
  until the phone is unplugged.

**Disabling** (`disable`/`off`, or the menu switch applied by `reconcile`, kill switch) runs `wireless-dio-ctl stop` (SIGTERM
only, waits up to 40 s), clears marker and switch and rewrites the status as stopped. It needs no payload file: without a
verifying payload only the pid in the module's own pid file is signalled. The pairing state in
`/mnt/persist/mibr/wireless/` survives.

## Co-installed user-owned parts (beta6)

The installer never writes, replaces or removes these, whatever a package row says (payload and variant rows for them are a BLOCK):
the Audio-UpMix hook `/mnt/app/eso/hooks/libmhi2_audio_hook.so` (SD kit `mibr-audio-upmix`), the Google Earth gate JAR
`/mnt/app/eso/hmi/lsd/jars/MIBR-GoogleEarthGate.jar` (SD kit v2d), `mibmqtt` and the `mib-telemetry` kit on the SD.

The Audio-UpMix kit also appends its hook to `LD_PRELOAD` in `children.carplay.envs` of `smartphone_integrator.json`. For the OEM
variant of that file the installer strips this entry for the classification (the remaining bytes must be stock or the package
state), rewrites the file from the package transform and puts the entry back; a file that already matches is left untouched. At
`--uninstall` the file goes back to stock with the hook entry kept (the hook belongs to the SD kit, `audio.ksh uninstall` removes it).
beta5 reset the file and dropped the entry. A file whose bytes differ for any other reason is still a foreign state (BLOCK).

Status file and route guidance helper (beta6): the status sync reads the chain log with grep and ksh only (no awk), logs each state
change (`status: starting -> connected (streaming)`); `mibr-rgi --sink` is launched detached (`on -d ... rgi-run`, double fork
without `on`), must still live 2 s later (`rgi sink: start failed` otherwise) and is restarted by the pf-watch loop while the chain
lives (at most one try per 30 s, one per 5 min after 5 failures, logged).

## Verbs

`enable|on`, `disable|off`, `boot`, `status` (includes `dio=running|stopped`), `selftest`, `forget [peer-<hex40>]`,
`reset-identity`, `set <opt> <value>`, `collect-logs <dir> [<mount>]`, `start`, `start-bg`, `stop`, `reconcile`,
`disconnect` (needs the runtime; not supported yet).

## Build and unpublished parts

The payload listed under "Payload layout" is **not built from this repository**, and this repository contains neither its sources nor its binaries.

- **Pairing / Apple SDK part.** The accessory pairing (including the MFi authentication path) is built from an SDK that is not
  published, in the same way as in [luka-dev/mib2q-carplay-rgi](https://github.com/luka-dev/mib2q-carplay-rgi). No SDK
  source, certificate, key or derived binary is part of this repository, and none will be accepted as a contribution.
- **Daemon, hook, patched system programs.** The iAP2/WLAN session daemon, the AirPlay hook, the autoconf helper, the owner chain
  and the patched copies of the OEM programs are built privately against the unit's own libraries and delivered as the payload
  with a `MANIFEST.sha256`. Their design follows the public work credited in [ACKNOWLEDGEMENTS.md](../../ACKNOWLEDGEMENTS.md).
  The AAC plugin, when present, is likewise not distributed here.
- **What is published.** The shell runtime, wrappers and transforms (`modules/wireless/`), the menu and settings, the installer
  integration, the route-guidance and cover helpers (`modules/navigation/source/`, including the vendored third-party parts listed
  in [THIRD_PARTY_NOTICES.md](../../THIRD_PARTY_NOTICES.md)) and the host tests. Everything is GPL-3.0-or-later unless a file says otherwise.
- **Consequence.** Nobody can build a working wireless payload from this repository alone. A clone gives the menu and the
  control contract; the module stays stock until a verified payload is placed under `addons/wireless/`.
- **Not distributed in any case:** Apple SDK material, FDK-AAC, MFi certificates or keys, OEM firmware files.
