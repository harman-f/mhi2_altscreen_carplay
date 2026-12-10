# MIBR/3 reference runtime scripts

These source files are retained for review and host-side development. They are
not a supported installation package.

- `mibr-engine.ksh` reads or changes the `engine=` field inside `[vehicle]` in
  `iap2.cfg`. It preserves line count, remounts the system filesystem
  read-write before creating its same-directory staging file, and requests a
  read-only remount after failed or successful write paths. The running
  announcement is captured separately, so a changed value can be reported as
  pending until the consumer restarts. This public helper includes a narrow
  write-order fix and intentionally differs from the installed R46 script;
  see the controller build and evidence document for both hashes.
- `mibr-v3-boot.ksh` is the historical service startup helper. It can start the
  broker and optional key-event daemon from the existing source. Its presence does not establish
  that a service process is authorized, a secret is correctly provisioned, or
  the persistent settings path is qualified on another unit.
- `boot.ksh` is the single boot entry called once from the `lsd.sh` kit block right before the HMI starts: optional
  Auto-Direct start, CPVC profile replay (`modules/carplay/runtime/cpvc/cpvc_config.sh _boot-replay`) followed by the
  parity supervisor, then `mibr-v3-boot.ksh`. Every step is optional; it never blocks the HMI boot and exits early when
  `/mnt/app/root/mibr/state/boot/disabled` exists.
- `boot-guard.ksh check|clear` counts boots without a confirmed HMI start. After 6 in a row (`MIBR_GUARD_LIMIT`) it
  writes the `disabled` kill switch (`auto: ...`) so a faulty menu JAR cannot lock the unit out; `mibr-watch.ksh` calls
  `clear` about 20 s after the HMI reported up (`/tmp/mibr-hmi-up`), also during its initial wait, so short ignition
  cycles after a real HMI start do not count. An automatic switch heals itself: every 3rd boot (`MIBR_GUARD_PROBE_EVERY`)
  loads MIBR once more (`PROBE`); if the HMI comes up, `clear` moves `disabled` to `state/boot/last-trip`. A manual
  switch (any other text) is never probed. The SD file `/fs/sda0/mibr-notschalter-reset` removes either kind at the
  next boot (renamed to `.done`). Any failure of the guard itself means "load MIBR".
- Software CarPlay reconnect: **removed in r15i** (script `mibr-carplay-reconnect.ksh`, broker verb `CARPLAY_RECONNECT`, expert flag `config/features/carplay-reconnect.expert`). Car test r14b 2026-11-17: `start_stack::none` on `/ramdisk/pps/device/usb_ctrl1` dropped the USB media hub and the usblauncher stayed dead until a unit reboot. Zoom/safe-area changes apply at the next CarPlay connect (unplug/replug). The verb now answers `INVALID_REQUEST`.
- `mibr-telemetry.ksh start|stop|status|apply` (r17) runs the optional in-car telemetry service `mibmqtt` from the SD card
  (`/fs/sda0/mib-telemetry/{bin/mibmqtt,telemetry.json,logs/run.log}`; nothing large on the unit flash) when the durable
  switch `config/features/telemetry.conf` (menu row "Telemetrie (MQTT)", broker `TELEMETRY_GET/SET`, default off) is on.
  `mibr-watch.ksh` calls `start` once in the background after `/tmp/mibr-hmi-up`; the broker verb `TELEMETRY_APPLY` runs
  `apply` after the menu toggled the switch. The detached worker supervises `mibmqtt` (restart after 10/30/60/120 s,
  `MIBR_TELEMETRY=FAILED` after 10 crashes in 30 min, `/tmp/mibr-telemetry.stop` ends it). The SD card stays writable while
  the service runs (tailnet state); other SD users (cockpit supervisor `mount -ur`) can flip it read-only, see the r17 report.
  The menu page "Netzwerk" also holds the durable switches `config/features/telemetry-ssh.conf` ("SSH über Tailnet",
  `TELEMETRY_SSH_GET/SET`, default off) and `config/features/telemetry-uplink.conf` ("Telemetrie-Verbindung",
  `TELEMETRY_UPLINK_GET/SET`: `lte_first` (default), `wlan_first`, `lte_only`, `wlan_only`, `system`). `mibmqtt` reads both
  read-only and follows changes while it runs; they affect only the telemetry service's own connection.
  The third switch `config/features/auxheater-plan.conf` ("Standheizung aus HA planen", `AUXHEATER_PLAN_GET/SET`, default off)
  lets the menu Java write the Home Assistant departure time into timer 1 of the factory aux heater (only while telemetry runs).
- `mibr-view.ksh` maintains the cockpit-view position and configured resync
  target, and optionally applies the existing `viewarea.selected` TEMP setting
  for the three map views. KEY40 long press records the view after the selected
  resync target because the OEM view advances once on that press. Its persistent
  state defaults to `/mnt/app/root/mibr/state/cockpit`; fixed-view mode defaults OFF,
  Sporttacho-present defaults ON, and the resync target defaults to Voll.

The scripts do not make external `printf`, `sed`, or `tr` dependencies. Their
remaining QNX command and mount behavior has not been requalified by this
source publication. Host engine tests use temporary files plus a mocked mount
command to verify ordering and cleanup; they are not QNX compatibility or
vehicle tests. Do not copy these scripts to a unit as a standalone runtime
change.

The physical input port, dispatch path, and independent route visibility/ACTIVE
result remain unqualified. The R57 source mapping itself uses KEY40 short for
view step, KEY40 long for resync, and KEY44 long for the route toggle; it does
not establish that the target input path is qualified. The controller's boot
lifecycle and persistent-storage gate must be reviewed as one exact-target
integration before either script is used operationally.
Current source status and evidence boundaries are documented in
[`docs/architecture/mibr-control/BUILD_AND_EVIDENCE.md`](../../../../docs/architecture/mibr-control/BUILD_AND_EVIDENCE.md).
