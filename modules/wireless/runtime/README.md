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
| `/mnt/app/root/mibr/config/features/wireless-{usb,auto,keys,padmode,speed,internet,debug}.conf` | option switches (same format) |
| `/mnt/persist/mibr/wireless/policy.conf` | rendered policy: `last_used`, `wireless_carplay`, `usb_carplay`, `auto_connect`, `console_keys`, `touchpad_mode`, `cursor_speed`, `wifi_internet`, `debug_level` |
| `/mnt/persist/mibr/wireless/identity.bin` | accessory pairing identity, owned by the daemon; never copied into logs |
| `/mnt/persist/mibr/wireless/peers/peer-<hex40>` | one file per paired iPhone, hook-owned (multiple supported, priority `last_used`); never copied into logs |
| `/mnt/persist/mibr/wireless/ap.env` | hotspot parameters and daemon environment written by `wireless-autoconf` (0600); never logged or copied |
| `/mnt/app/root/mibr/addons/wireless/config/hmi-jars.list` | HMI jars the lsd.sh block adds to the boot class path (absent until the hook exists) |
| `/tmp/mibr-wireless.status` | status for the menu (below) |
| `/tmp/mibr-wireless.active`, `/tmp/mibr-wireless.env` | stand-down marker and hook arming file, only while active |

Options and defaults: `usb on`, `auto on`, `keys on`, `padmode cursor|dpad` (cursor), `speed veryslow|slow|normal|fast`
(normal), `internet off`, `debug off|normal|intense` (off). They mirror the CarPlay settings model; the script renders them
into `policy.conf` when the module is switched on or started, `last_used` is carried over unchanged.

## Status file

Plain `key=value` lines, written as tmp + rename: `state` (starting, ready, connected, error, stopped), `phase` (bluetooth,
iap2, wlan, session), `phone`, `channel`, `receiver_pid`, `backend` (`native`), `capabilities`, `last_error`. The menu
believes `starting/ready/connected` only while the file is fresh, hides every row whose capability is not listed, and
bounds and strips the phone name.

Capabilities implemented now: `policy`, `forget`, `logs`. Reserved for the runtime: `disconnect`, `keys`, `touchpad`,
`cursor_speed`, `hotspot_internet`.

## Start order

`boot` (from `boot.ksh`): the preload entry of `smartphone_integrator.json` (wireless form only when on and verified) is kept
in step; when the hook is in the entry this start was launched with, `/tmp/mibr-wireless.active` and `/tmp/mibr-wireless.env`
are written at once. The detached worker (`start_runtime`) then: payload verification, `wireless-autoconf` writes `ap.env`
(retry on exit 75, `AP_*` statuses otherwise), `mdnsd` if none runs (pid marker `/tmp/carplay_mdns_managed`), the daemon.
The btstack row (`mibr-wireless-btstack.ksh`) runs the patched copy only when marker, stock hash and patched hash agree.
`disable`/`off` and `stop` remove everything the runtime created and never need the payload.

## Safety

Never auto-enabled; an install leaves marker and switch absent. The scripts follow the QNX shell contract (no external
`printf`, no GNU-only options) and are gated by `tools/check_mu1440_target_shell.py`. Only processes started by the script
(own pid files) are signalled. Persistent writes remount only the filesystem they need and restore it. Emergency off:
`mibr-wireless.ksh off`, or the MIBR kill switch (`state/boot/disabled`), which stops everything including `boot.ksh`.
