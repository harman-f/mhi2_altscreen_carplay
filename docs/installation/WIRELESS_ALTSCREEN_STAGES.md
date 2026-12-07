# Wireless CarPlay: staged enablement of the USB comfort functions (MU1440)

Status: preparation. Everything below the first stage is OFF by default; stage 1 (basic wireless function) is unaffected by
this document and by the `altscreen` option.

## Switch frame (stage 0, built, host-tested)

- Option `altscreen on|off` (default `off`): `mibr-wireless.ksh set altscreen on|off`, switch file
  `config/features/wireless-altscreen.conf` (`MIBR_WIRELESS_ALTSCREEN/1`), policy key `wireless_altscreen=0|1` in
  `/mnt/persist/mibr/wireless/policy.conf`, shown in `status` as `option.altscreen=`. SSH only, no menu row yet.
- The shell only renders the request. Whoever builds the wireless child environment (SI adapter / hook) reads the policy key;
  with `0` (or an older payload that does not know the key) nothing changes.

## Stages

| Stage | Content | Built | Unit check (read-only unless stated) | Way back |
| --- | --- | --- | --- | --- |
| 1 | Basic wireless CarPlay (session, audio, touch, route guidance sink) | yes (beta) | `mibr-wireless.ksh status`; `pidin ar \| grep -E "smartphone_integrator\|dio_manager"` (two dio_manager while wireless + no USB: stock one idle); `cat /tmp/mibr-wireless-si.mode` = `armed ...`; `tail /tmp/mibr-wireless-dio.log` | `mibr-wireless.ksh off` |
| 2a | Alt-screen: environment evidence only (no behaviour change) | policy key | `mibr-wireless.ksh set altscreen on`, `start`: `grep wireless_altscreen /mnt/persist/mibr/wireless/policy.conf`; with a wireless session note `/tmp/mibr-wireless-si.log` spawn lines; `netstat -an \| grep -E "19820\|19821\|6031"` (ports free while only wireless runs) | `set altscreen off` |
| 2b | Alt-screen via chained MIBR lib in the wireless child (needs payload with `si_childenv_alt`, longer env list) | host test only | during a wireless session: `/tmp/altscreen111.log`, `/tmp/mibr-carplay111.state`, `netstat -an \| grep 19820`, `cat /tmp/mibr-parity-session.state`; cockpit shows the card | `set altscreen off` + restart of the SI (`mibr-wireless.ksh stop; start`); payload rollback = previous si/ files |
| 3 | Convenience on the wireless session: keys (KEY40/44 view step), SEAT wheel zoom, view areas, display scaling (all ride on the alt lib of stage 2b) | no | key presses with `tail -f /tmp/altscreen111.log`; `/tmp/mibr-alt111-*` markers | per-feature switches off |
| 4 | Vehicle data / iAP2 (`$PASCD`, vehicle status) for the wireless child | no | needs an equivalent of `mibr_vdata_hook` in the wireless hook | option off |
| 5 | Parity/session policy: wired and wireless handover | no | wired plug-in during wireless session; `/tmp/mibr-parity-session.*` | wired keeps priority (existing rule) |

Stage 2b prerequisites that the unit must prove first (do not skip): the MIBR alt lib patches `libairplay.so` function
prologues at load time while the wireless hook interposes the same AirPlay entry points; the order `hook:mibr` must keep
both working, the wireless SETUP path must reach the (patched) stock function, and the master key capture must see the
wireless pairing key. If any of these fails the fallback is the hook-side alt stream (see the analysis in the session report).
