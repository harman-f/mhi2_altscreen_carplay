# Wireless CarPlay: staged enablement of the USB comfort functions (MU1440)

Status: all stages up to 3 are built behind switches (default off); stage 4 is analysis only, stage 5 is design plus a
sketch. With every switch off the unit behaves exactly like the basic wireless package (stage 1).

All commands run as root on the unit. `W=/mnt/app/root/mibr/addons/wireless/bin/mibr-wireless.ksh`.
`set` only writes the switch file; **`ksh $W start` renders it into `policy.conf`**, and the SI adapter reads
`/mnt/persist/mibr/wireless/policy.conf` when it spawns the wireless child, so a change is seen by the **next phone
connection** (a running session keeps what it has).

## Switches

| Option | Default | Policy key | Effect |
| --- | --- | --- | --- |
| `altscreen on\|off` | off | `wireless_altscreen` | Stage 2b: the wireless `dio_manager` gets `LD_PRELOAD=<hook>:/mnt/app/eso/lib/libmibr_carplay111.so` plus the seven `ALTSCREEN111_*` values (port 6031, tee 19820, 1010x376@30, no auto show, `maps:/car/instrumentcluster`). Needs a package whose `si/libsi_adapter.so` contains the stage-2b code (beta3d or newer); an older adapter ignores the key. |
| `zoom on\|off` | off | `wireless_zoom` | Stage 3: only with `altscreen on`; creates `/tmp/mibr-alt111-zoom-v1.enabled` while the runtime runs, removes it on stop (only if this script created it). |

The option `fps 30|60` (default 30) and the parity findings (including the open type-111 SETUP question of the MU1440 hook build) are in
`docs/installation/WIRELESS_PARITY_AUDIT.md`. The CarPlay menu page exposes altscreen, zoom, fps and follow.

Safety built into stage 2b (host-tested, `si_childenv_alt`): wired children are never touched; the policy must say exactly
`wireless_altscreen=1` (absent, `0`, garbage, NUL bytes, oversized file = off); the library must be readable, otherwise
the spawn continues without it (`refused` in the log); the injection list is not modified on any error. Ports and state
files are those of the wired path on purpose: a wired and a wireless `dio_manager` normally do not run at the same time.

## Stage 1 - basic wireless (built)
Check: `ksh $W status`; `cat /tmp/mibr-wireless-si.mode` (`armed ...`); `pidin ar | grep -E "smartphone_integrator|dio_manager"`;
`tail -20 /tmp/mibr-wireless-dio.log /tmp/mibr-wireless.log`. Way back: `ksh $W off`.

## Stage 2a - option only, no behaviour change
`ksh $W set altscreen on; ksh $W start; grep wireless_altscreen /mnt/persist/mibr/wireless/policy.conf` -> `=1`.
With an adapter without the stage-2b code nothing else changes. Reference measurements during a wireless session:
`netstat -an | grep -E "19820|19821|6031"` (free while only wireless runs), `pidin ar | grep dio_manager` (one process),
`ls /tmp/mibr-carplay111.* /tmp/mibr-alt111-* 2>/dev/null` (none). Way back: `ksh $W set altscreen off; ksh $W start`.

## Stage 2b - AltScreen on the wireless session
Prerequisite: beta3d package installed, `ls -l /mnt/app/eso/lib/libmibr_carplay111.so` present (r17), stage 1 accepted.
1. `ksh $W set altscreen on; ksh $W start`, then connect the phone wirelessly (new session).
2. `grep "altscreen chain" /tmp/si-startup.log | tail -3` -> `on` (`refused` = library unreadable or list error, `off` = policy not read as 1).
3. `P=$(pidin ar | grep dio_manager | awk '{print $1}'); pidin -p $P environment | grep -E "LD_PRELOAD|ALTSCREEN111|CARPLAY_DIO_OWNER_MODE"`
   -> `LD_PRELOAD=...libcarplay_hook.so:...libmibr_carplay111.so`, mode `wireless`.
4. `cat /tmp/mibr-carplay111.state /tmp/mibr-alt111-gen2.status; tail -30 /tmp/altscreen111.log; netstat -an | grep -E "19820|6031"`.
5. Cockpit: `cat /tmp/mibr-parity-session.state /tmp/mibr-parity-ts.status`; the CarPlay card appears in the Virtual Cockpit.
Abort criteria: phone session fails to start, `altscreen111.log` shows SETUP errors or no key, instability. Way back:
`ksh $W set altscreen off; ksh $W start` and reconnect the phone (`off` is read at the next spawn); hard way back:
`ksh $W off`. Open risks (untested): the library patches `libairplay` prologues while the wireless hook interposes the same
entry points; the wireless pairing key must reach the library's key capture; both want `displays`/`suggestUI`.
Fallback if this fails: hook-side alt stream (LuKa ALTSCREEN bit, output to the MIBR tee). Not part of this repository.

### Stage 2b bridge (experimental, needs the alt111 hook build AND the matching library)
Design: variant c (paired source in the alt library, receiver in the unpublished payload). With `altscreen on` the runtime also writes `CP_WIRELESS_ALT=1` into
`/tmp/mibr-wireless.env` (default off; wired CarPlay never sees it). The wireless hook (built with `-DCARPLAY_WIRELESS_ALT=1
-DMIBR_WIRELESS_ALT_BRIDGE=1`, `HOOK_ALTSCREEN=0`) then accepts stream type 111 only if `CP_WIRELESS_ALT=1` AND the library's
marker `mibr_alt111_wireless_ready` is loaded, and exports a key/crypto service (`mibr_wl_alt_abi/_stream_open/_frame_open/
_stream_close`, the pairing key never leaves the hook). The library uses it only when no legacy master key exists and all four
exports are present (paired source in its own receive thread); the cluster advert (displays, displayPanels, extendedFeatures,
`enabledFeatures`) is withheld unless the hook reports abi 1 (`gen2_wl_advert_allowed`), and the hook strips it again from
`/info` when alt is not available (stage 0). Cable behaviour is unchanged (no exports, abi -1 or master key captured).
Diagnostics (RAM only, no key material): `/tmp/altscreen111.log` lines `WL111 ...` (first 8 packet headers, decrypt result,
frame counters, opcode summary) and `/tmp/mibr-wireless-dio.log` lines `alt stream_open|frame ok|frame FAILED|alt probe|stream_close`.

## Stage 3 - convenience functions on the wireless session
Works only when stage 2b works. Per function:
- ViewAreas / display scaling / safe areas: read the shared MIBR config (`config/carplay/*`, `config/cockpit/*`); no switch.
- KEY40/44 view step, pause/resync: the `mibr-key40d` daemon is independent of `dio_manager`; no switch. Check: press the key,
  `tail -f /tmp/altscreen111.log` and `cat /tmp/mibr-parity-drive.state`.
- Rotary zoom: `ksh $W set zoom on; ksh $W start` (needs `altscreen on`); `ls -l /tmp/mibr-alt111-zoom-v1.enabled`;
  turn the knob in the cockpit view, `grep -i zoom /tmp/altscreen111.log | tail`. Way back: `ksh $W set zoom off; ksh $W stop; ksh $W start`
  (or remove the marker: `rm /tmp/mibr-alt111-zoom-v1.enabled`). The marker is global to the library, a wired session sees it too while it exists.
- SEAT wheel auto zoom (`ALTSCREEN111_SEAT_WHEEL_ZOOM`/settings `wheel_auto`) is a persisted library setting shared with the wired path; not touched here.

## Stage 4 - vehicle data over wireless (analysis only, not implemented)
Findings: the LuKa hook already contains a vehicle module (`hook/vehicle/vehicle_hook.c`, in the MU1440 hook build): iAP2 Identify
growth, VehicleStatusUpdate (0xA101) and `$PASCD` wheel speed (0xFFFB), switches `IAP2_VEHICLE_STATUS`, `IAP2_VEHICLE_SPEED`,
`IAP2_VEHICLE_ENGINE` (all in the whitelist of `private-build/src/mibr_env.c`, i.e. settable through `/tmp/mibr-wireless.env`).
Its data source is the LuKa Java `VehicleDataModule` (`CMD_VEHICLE` snapshot over the hook bus, 5 Hz), which does not exist on
the MU1440. MIBR's own source is `modules/carplay/source/vehicle-data` (`mibr_vdata*`, ring `/tmp/mibr-vdata-speed.ring`, fed by the
HMI/DSI side) and it works by interposing `iap2_gps_data_send` inside the alt library. Interface to build (belongs to the vehicle-data
work): either (a) a bus-compatible feeder that writes the `CMD_VEHICLE` snapshot from the MIBR ring into the hook, or (b) a small
reader inside the hook's vehicle module that polls the ring file; plus the `nmea` bit 0x08 in `dio_manager.json` (installer-managed OEM
file) so Identify carries VehicleSpeedData. Open: whether the wireless path has the same `iap2_gps_data_send` point (the hook's own
vehicle module avoids needing it).

## Stage 5 - wired/wireless handover (design, not shipped)
Not changed in code because the places are hash-pinned vehicle-tested r17 payload files and the package rule is "only wireless files
differ from r17". Findings and design:
1. `modules/carplay/runtime/auto-direct/verify_carplay111_boot.sh:26-27` and `common.sh:100-122` (`process_line`, `carplay_stack_health`) take the
   first `dio_manager`. Sketch: choose by owner mode, which every matched child carries in its environment
   (`CARPLAY_DIO_OWNER_MODE=wired|wireless`):
   ```
   dio_pid_by_mode(){ for p in $(pidin ar | awk '/[d]io_manager/ {print $1}'); do
       pidin -p $p environment 2>/dev/null | grep -q "CARPLAY_DIO_OWNER_MODE=$1" && { echo $p; return 0; }; done; return 1; }
   DIO=$(dio_pid_by_mode wired || dio_pid_by_mode wireless)
   ```
2. State files `/tmp/mibr-carplay111.state|heartbeat`, `/tmp/mibr-alt111-*`, `/tmp/altscreen111.log`, tee 19820/19821, listener 6031 are
   per-library-instance and unqualified; supervisor and `parity_session` read exactly these. Because the library cannot be rebuilt
   without a new vehicle qualification, the handover rule stays "wired wins": a wired child bound to 19820 makes a later wireless
   library instance fail closed (tee bind fails, alt disabled for that session) and a wireless session that is still bound when a
   USB phone arrives must be torn down by the SI (`si_control` already yields wireless to wired). Verify on the unit with the
   handover test below before changing any file.
3. Handover test (stage 5): wireless session with `altscreen on`, then plug a USB phone. Expect: wireless child gone, wired child
   alive with `CARPLAY_DIO_OWNER_MODE=wired`, `netstat -an | grep 19820` shows one listener, `cat /tmp/mibr-carplay111.state` from the wired child.
   Reverse: unplug USB, reconnect wireless. If the state files stay stale, the minimal fix is the library clearing them on exit.

## Package
`beta3d` = beta3c2 + stage 2b adapter (`si/libsi_adapter.so`) + this runtime (`mibr-wireless.ksh` with `altscreen` and `zoom`) + payload
manifest. `si_startup` and `si_startup_norearm` are byte-identical to beta3c2.
