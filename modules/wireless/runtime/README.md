# Wireless CarPlay add-on: unit runtime scripts

Optional, default **off**. With the feature marker absent or `0` the stock system runs unchanged: the
`btstack` wrapper execs the stock binary without any preload, no process is started and no pf rule is
changed. These scripts contain only project code; the third-party runtime inputs (receiver, video
process, preload libraries) are placed under `opaque/` by the add-on installer and are never part of this
repository.

## Layout on the unit (fixed)

| Path | Content |
| --- | --- |
| `/mnt/app/root/mibr/addons/wireless/bin/` | the scripts below and `mibr-wcp-alt-bridge` |
| `.../wireless/lib/` | extra libraries (prepended to `LD_LIBRARY_PATH`) |
| `/mnt/app/carplaymaps/` | vendor inputs placed by the installer: `wireless-receiver-exec`, `wireless-video-exec`, `libomonob-wireless-maps.so`, `libv75-transport.so`, `wcp_video_stock`, `wcp_receiver` (source of the copy to `/dev/shmem`), optional `wcp_video_tap`, `libv75-wireless-video-tap.so` |
| `.../wireless/config/` | `stock-btstack.expect`, `opaque.sha256` (optional, names relative to `/mnt/app/carplaymaps`), `wireless.conf` (optional), `receiver.env` (optional), `use-transport` (optional) |
| `/mnt/ota/libbtwcp.so` | Bluetooth interposer, hard path |
| `/mnt/app/root/mibr/config/features/mibr-wireless.enabled`, `mibr-wireless-alt111.enabled` | stage markers (content `1` = on) |

| Script | Purpose |
| --- | --- |
| `mibr-wireless-btstack.ksh` | exec target for the `btstack` entry of `connectivity.json`; fail-safe to stock |
| `mibr-wireless.ksh` | control: `start`, `start-bg`, `stop`, `status`, `stage A|A2|off`, `selftest`, `collect-logs <dir>` |
| `mibr-wireless-pf.ksh` | `on`, `off`, `check`, `status` for the uap0 pass rules |
| `mibr-wireless-pfwatch.ksh` | re-applies the rules after an OEM pf reload (3 s loop) |
| `mibr-wireless-chansync.ksh` | `once`/`watch`: keeps `Channel=` in `/tmp/uaputl.cfg` equal to the live uap0 channel |

## Stages

* **off** (default): marker `0`/absent, none of the flags below, nothing running.
* **A** main display: `mibr-wireless.enabled=1`. The btstack wrapper preloads `libbtwcp.so`
  (`BTWCP_PRESENT=1`) and starts the runtime detached with an empty `LD_PRELOAD`. The runtime waits for
  `uap0` (up, `inet 10.`; `UAP_WAIT` seconds, default 300), copies `wcp_receiver` and `wcp_video` to `/dev/shmem`,
  runs the vendor launcher `wireless-video-exec` (`WCP_VIDEO_DMDT=1`), then `wireless-receiver-exec`,
  both with an empty `LD_PRELOAD` (the receiver launcher requires it, then verifies hashes, creates
  `/ramdisk/.v75-native-*` and sets `V75_*`, the preloads and `WCP_FPS`). The launchers do not call
  `clearenv`, so our `WCP_*` variables (`WCP_ALT_*`, `WCP_LOG_PATH`, `WCP_DATA`) reach the receiver. Then it applies the pf rules and starts pfwatch. Bluetooth pairing
  and enabling the hotspot stay manual.
* **A2** adds the cluster stream: `mibr-wireless-alt111.enabled=1`, receiver gets `WCP_ALT_FEED_PORT=9997`
  and `WCP_ALT_W/H` (default 1010x376), and `mibr-wcp-alt-bridge --in-port 9997 --out-port 19822 --state-prefix /tmp/mibr-wcp-alt111 --log /tmp/mibr-wcp-alt-bridge.log` is started (before the receiver) and
  forwards the stream into the existing type-111 pipeline. `WCP_ALT_NO_SHOWUI` is deliberately not set.
  No safe area or zoom: the receiver advertises one full-size view area.

`stage <X>` changes markers and flags (remounting `/mnt/app` and `/mnt/persist` only when a write test
fails, and restoring read-only only what it changed). It does not restart a running runtime
(`stop`, then `start-bg`); btstack picks the add-on up at its next start. `stage off` stops the runtime.
`start` re-applies the flags when they do not match the stage.

## Flags under /mnt/persist (set and removed only by `stage`)

| Flag | A | A2 | off |
| --- | --- | --- | --- |
| `btwcp_enable` | set | set | removed |
| `btwcp_off` | removed | removed | untouched |
| `wcp_cp_off`, `wcp_si_off`, `wcp_touch_off` | set | set | removed |
| `wcp_alt_off` | set | removed | removed |

Every other file below `/mnt/persist` (pairing data in `wcp/`, licence file, `wcp_pfwatch_off`) is never
modified.

## Configuration (optional, digits only)

`config/wireless.conf`: `WCP_WIDTH`, `WCP_HEIGHT`, `WCP_WIDTH_MM`, `WCP_HEIGHT_MM` (defaults
1264x640, 210x106 mm), `WCP_ALT_W`, `WCP_ALT_H` (1010x376), `WCP_FPS`, `WCP_VIDEO_FPS` (30),
`UAP_WAIT`. `config/receiver.env`: extra `WCP_*`/`V75_*` variables for the receiver (`KEY=value`).
`config/use-transport` = `1` adds `libv75-transport.so` to the btstack preload (off by default; the receiver launcher always loads it itself).
`config/stock-btstack.expect`: `sha256=<hex>` and `size=<bytes>` of the stock btstack the add-on was
qualified against. With a `sha256sum` helper in `bin/` the hash decides; without one only the size is
checked (logged `size-only-unverified`).

## Network

* Ports opened (TCP 5000, 5001, 6030, 6031; UDP 5020, 6000, 6003, 6004, 6011, 6020) only as
  `on uap0 from (uap0:network) to (uap0)`, inserted before the stock `block in quick on <if> from any
  to (<if>)` rule of a **copy** of the active stock pf file (chosen from `pfctl -s nat`: `pf.mlan0.conf`,
  `pf.ecm0.conf`, `pf.conf`, `pf.ppp0.conf`). Nothing under `/etc` is written, `pf.mlan0.conf` is never
  forced, rules for `mlan0` and SSH are not touched. Unknown active file, missing or duplicate anchor,
  CRLF lines or a failed `pfctl -n -f` check: nothing is loaded (fail closed).
* `off` reloads the stock file the copy was based on, only if our rules are live.
* chansync only rewrites the number in the first `Channel=` line; it also publishes
  `/dev/shmem/wcp_chan_stable` once the channel is stable.

## Logs and files (all under /tmp unless noted)

`mibr-wireless.log` (control), `mibr-wireless-{receiver,video,bridge}.log`, `mibr-wireless-receiver.out`,
`mibr-wireless-btstack.log`, `mibr-wireless-pf.log`, `mibr-wireless-pfwatch.log`,
`mibr-wireless-chansync.log`; pid files `mibr-wireless-*.pid`. `collect-logs <dir>` copies them, the
btstack interposer logs, `pfctl -s rules/-s nat` and `ifconfig uap0` into `<dir>/mibr-wireless-logs`
(remounting the destination if needed). `/tmp/uaputl.cfg` contains the hotspot password and is never
collected.

## Emergency off

1. `mibr-wireless.ksh stage off` stops everything in reverse order (pfwatch, pf back to stock, receiver,
   bridge, video, chansync), removes `/ramdisk/.v75-native-*` once no receiver is left, restores the display context, removes the staged files and clears markers
   and flags.
2. If the control script itself is unusable: set the marker `mibr-wireless.enabled` to `0` (pfwatch and
   chansync end by themselves, the btstack wrapper execs stock at its next start) and reboot.
3. Create `/tmp/mibr-wireless-pfwatch.off` or `/mnt/persist/wcp_pfwatch_off` to stop only the pf watcher.

Only processes started by these scripts (own pid files) are signalled; no process is ever stopped by name.

## Tests and gates

`python3 -B tests/wireless/test_wireless_runtime.py` (stubbed `pfctl`, `ifconfig`, `pidin`, `on`, `mount`;
set `WCP_TEST_SHELL` to run it under `ksh`; tests that start the runtime need a host where an
unloadable `LD_PRELOAD` is not fatal, i.e. Linux). `python3 tools/check_mu1440_target_shell.py --check
modules/wireless/runtime/*.ksh`.
