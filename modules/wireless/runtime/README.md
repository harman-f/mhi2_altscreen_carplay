# wireless runtime contract (native)

`mibr-wireless.ksh` is the only thing the menu, the broker and the installer know about the module.

## Verbs

`on | off | enable | disable | status | boot | reconcile | start | start-bg | stop | disconnect | forget [peer] | reset-identity | set <opt> <value> | collect-logs <dir> [<mount>] | selftest`

`boot` (from `boot.ksh`) makes the applied state follow the menu switch and starts the runtime in the background when the
switch is on. `on`/`off` set both the switch and the applied state (SSH, emergency off). `forget [peer-<hex40>]` removes the remembered
phone (the `peers/peer-*` entries, one or all; `last_used`; `identity.bin` stays). `disconnect` needs the runtime and answers `DISCONNECT=NOT_RUNNING`
until it exists. The broker passes only `collect-logs`, `disconnect` and `forget` (operation `WIRELESS_CTL`).

## Files

| path | content |
| --- | --- |
| `/mnt/app/root/mibr/config/features/wireless.conf` | menu switch (`MIBR_WIRELESS/1`, broker durable switch, default off) |
| `/mnt/app/root/mibr/config/features/mibr-wireless.enabled` | applied marker (`1` = on) |
| `/mnt/app/root/mibr/config/features/wireless-{usb,auto,keys,padmode,speed,internet,follow,debug}.conf` | option switches (same format) |
| `/mnt/persist/mibr/wireless/policy.conf` | rendered policy: `last_used`, `wireless_carplay`, `usb_carplay`, `auto_connect`, `console_keys`, `touchpad_mode`, `cursor_speed`, `wifi_internet`, `wifi_follow_client`, `debug_level` |
| `/mnt/persist/mibr/wireless/identity.bin` | accessory pairing identity, owned by the daemon; never copied into logs |
| `/mnt/persist/mibr/wireless/peers/peer-<hex40>` | one file per paired iPhone, hook-owned (multiple supported, priority `last_used`); never copied into logs |
| `/mnt/persist/mibr/wireless/ap.env` | hotspot parameters and daemon environment written by `wireless-autoconf` (0600); never logged or copied |
| `/mnt/app/root/mibr/addons/wireless/config/hmi-jars.list` | HMI jars the lsd.sh block adds to the boot class path (absent until the hook exists) |
| `/etc/pf.conf`, `pf.ecm0.conf`, `pf.mlan0.conf`, `pf.ppp0.conf` | read-only source on the MU1440 (flash via `/mnt/system/etc`), never written. The transformed live profile (five inbound `uap0` allowances, `bin/mibr-wireless-pf.awk`) is only loaded with `pfctl -f` and re-applied by the `pf-watch` background job after a reboot or profile switch; disable loads the stock profile |
| `/ramdisk/mibr-wireless-pf/` (`WCP_PF_DIR`) | work directory of the transform (RAM, 0700) |
| `/tmp/mibr-wireless.env` (`WCP_HOOK_ENV`) | `CP_WIRELESS_FPS=30\|60` for the wireless hook (option `fps`), RAM, 0600; created only while the runtime runs and only when absent (a file of somebody else is never touched), removed on stop; the hook re-reads it every 2 s |
| `/tmp/mibr-wireless-uap.saved` | uAP channel and BSS state before the first `follow` change (restored by stop/off), RAM |
| `/tmp/mibr-wireless-pfwatch.pid` | pid file of the `pf-watch` job |
| `/tmp/mibr-wireless.status` | status for the menu (below) |
| `/tmp/mibr-wireless-dio.pid`, `/tmp/mibr-wireless-dio.log` | pid file and log of the payload's owner chain (`wireless-dio-ctl`), RAM |
| `/tmp/mibr-wireless-si.mode`, `/tmp/mibr-wireless-si.log` | decision and log of the SI launcher wrapper (`armed rearm\|armed norearm\|stock <reason>`), RAM |
| `/tmp/mibr-wireless-rgi.pid` | pid of the `mibr-rgi --sink` helper this module started (only that one is ever stopped), RAM |

Options and defaults: `usb on`, `auto on`, `keys on`, `padmode cursor|dpad` (cursor), `speed veryslow|slow|normal|fast`
(normal), `internet off`, `lteopen on|off` (on; menu page Netzwerk, "Internet über LTE für Navi/Earth": while LTE (`ecm0`) is the uplink the OEM pf anchors `mmi_data`/`dns_data` block new outbound connections, so with this option the pf transform also inserts `anchor "mibr_uplink"` in front of the first `anchor dns_data` line (own markers, `-v uplink=1`) and loads DNS, 80/443 and 3478/41641 outbound rules into that anchor, RAM only; independent of the wireless switch: `pf-watch` also runs for this option alone and re-applies after OEM profile reloads; the menu change is picked up by a running watcher within 20 s, otherwise at the next boot or `set lteopen on`), `wlansim on|off` (off; menu page Netzwerk, "WLAN parallel zur SIM": per `pf-watch` tick adds the first network block of `/ramdisk/wpa_supplicant.conf` to `mlan0` while the SIM link has a real address, starts `dhcp.client -i mlan0 -R -n`, and loads `pass out quick on ecm0 route-to (mlan0 GW) from (mlan0) to any keep state` into the anchor `mibr_wlan` (`-v wlan=1`); network, DHCP client and anchor are removed when the SIM address goes, the option goes off or the module stops; RAM only, uap0 untouched), `follow on|off` (on; policy key `wifi_follow_client`, uAP follows the client channel, see below), `fps 30|60` (30; frame-rate ceiling advertised to the phone for every display of the wireless `/info`, hook file above, not part of `policy.conf`), `rearm on|off` (on; policy key `si_usb_rearm`, selects the patched SI with or without the USB re-arm
behaviour), `debug off|normal|intense` (off). They mirror the CarPlay settings model; the script renders them
into `policy.conf` when the module is switched on or started, `last_used` is carried over unchanged.

Pairing directories: the CarPlay receiver hook opens its pairing store in `/mnt/persist/mibr/wireless` and requires both that
directory and `peers/` to be directories owned by the effective uid with no group/other bits (0700). Otherwise it fails with
EACCES (`status=13`) and every CarPlay connection is refused (seen on the unit with a 0755 `peers/`). `render_policy` therefore
creates both with `mkdir -p` and then sets them to 0700 on every start and policy render, also when they already exist.

## uAP follows the client channel (`follow`)

One radio: `uap0` (hotspot) and `mlan0` (client) need the same channel. With `follow on` (default) the runtime reads the client
channel from `ifconfig mlan0` (`status: active`, `chan C`) and `uaputl -i uap0 sys_config` (`BSS status`, `Primary channel`); when
they differ it runs `bss_stop`, `sys_cfg_channel C`, `bss_start` and sets `CP_CHANNEL=C` in `ap.env` after the `wireless-autoconf`
run (the helper is a private payload, so there is no override variable yet; a payload-side `CP_CHANNEL_OVERRIDE` would be
cleaner). At start before the daemon, afterwards every `pf-watch` tick (20 s); a changed phone channel restarts the chain, never
while `state=connected`. No client: BSS started on the configured channel. Option off: no `uaputl` write. `CP_MANUAL=1`: feature
off. 5 GHz client (channel above 14): uAP untouched, note in the log. `stop`/`off` restore the saved uAP state. Details:
`docs/installation/WIRELESS_NATIVE_MODULE.md`.

## Status file

Plain `key=value` lines, written as tmp + rename: `state` (starting, ready, connected, error, stopped), `phase` (bluetooth,
iap2, wlan, session), `phone`, `channel`, `receiver_pid`, `backend` (`native`), `capabilities`, `last_error`. The menu
believes `starting/ready/connected` only while the file is fresh, hides every row whose capability is not listed, and
bounds and strips the phone name.

Capabilities implemented now: `policy`, `forget`, `logs`. Reserved for the runtime: `disconnect`, `keys`, `touchpad`,
`cursor_speed`, `hotspot_internet`.

## Start order

`boot` (from `boot.ksh`) makes the applied state follow the menu switch and starts the worker when the policy is on; `enable`
starts it at once (no restart). The detached worker (`start_runtime`): payload verification, `/mnt/persist/mibr/wireless`
(0700, remount handling), `wireless-autoconf` writes `ap.env` (retry on exit 75, `AP_*` statuses otherwise), then
`wireless-dio-ctl start [--si] --addon-dir <addon>` (`--si` when `mibr-wireless-si.ksh --decide` says armed; exit 78 `DIO_ADDON_MISSING`, other failures `DIO_START_FAILED`). The chain in
the payload runs, in SI mode, only the mDNS runtime and the daemon (the unit's smartphone_integrator, started through
`mibr-wireless-si.ksh`, launches the wireless child), and in the standalone fallback a separate wireless `dio_manager` with
only the hook preloaded plus `mdnsd` handling and the daemon; it yields to any foreign SI/USB `dio_manager` (USB CarPlay has
priority). The shell runtime does not touch `smartphone_integrator.json` or the wired CarPlay hook. Then it starts
`mibr-rgi --sink` when the route guidance kit is enabled. `disable`/`off` and `stop` run `wireless-dio-ctl stop` (SIGTERM, up
to 40 s) and never need the payload. The btstack row (`mibr-wireless-btstack.ksh`) runs the patched copy only when marker,
stock hash and patched hash agree; the SI row (`mibr-wireless-si.ksh`, `framework.json`) runs the patched SI only when marker,
stock SI hash and the hashes of launcher, adapter, patched SI and hook agree.

Payload `bin/`: `wireless-dio-ctl`, `wireless_runtime`, `wireless_dio_supervisor`, `dio_owner_exec`, `mdns_probe`,
`wireless-dio-start.sh`, `wireless-autoconf`, `wireless-daemon`; `lib/libcarplay_hook.so`; `btstack/*`; `MANIFEST.sha256`
(layout in `docs/installation/WIRELESS_NATIVE_MODULE.md`). Limitation: no HMI presentation yet.

## Safety

Never auto-enabled; an install leaves marker and switch absent. The scripts follow the QNX shell contract (no external
`printf`, no GNU-only options) and are gated by `tools/check_mu1440_target_shell.py`. Only processes started by the script
(own pid files) are signalled. Persistent writes remount only the filesystem they need and restore it. Emergency off:
`mibr-wireless.ksh off`, or the MIBR kill switch (`state/boot/disabled`), which stops everything including `boot.ksh`.

## Stale Wi-Fi control marker (`/tmp/carplay_wifi_control.pending`)

Cause: the Rust `wireless-daemon` wraps every `uaputl` call in this marker (content
`uaputl pending, daemon pid=<n>; recover HU before clearing`). If `off`/`stop` kills the daemon during such a call, the
marker stays. Every later daemon then aborts at the first bridge connect of the Bluetooth graft with `cannot acquire
/tmp/carplay_wifi_control.pending: File exists`, nothing is logged, and wireless pairing is refused.

Recovery (`wifi_marker_recover`, run before the runtime starts and after it is stopped; path `WCP_WIFI_MARKER`, tool
`WCP_UAPUTL`): the pid is read from the marker. A live pid leaves it alone. A dead pid clears it only if
`uaputl -i uap0 sys_cfg_custom_ie` prints `Querying custom IE successful`; otherwise it is kept (`note` in the log either way).

Known upstream point (LuKa daemon): on an error in `main()` the process hangs instead of exiting, because dropping the
`ReceiverWorker` joins a worker that `settings_client` keeps alive through its `policy_sender`. Hence no log line and no
exit; not fixed here.
