# Wireless CarPlay: parity audit against the wired CarPlay feature set (MU1440)

Status: static audit of the sources, branch `work/mu1440-wireless-beta4` (base beta3f). **Nothing here is vehicle-tested.**
Evidence labels: **SOURCE** (read in code), **HOST-TEST** (runs in `tests/`), **UNIT-CHECK** (hypothesis, command given in the last section).

Paths starting with `si/`, `hook/`, `private-build/`, `bridge/` or `scripts/` are in the private payload build tree, not in this repository.

Scope: every function and switch of `settings/registry.json`, `modules/carplay`, `modules/menu`,
`tools/menu-editor/function-catalog.json` and `standard-menu.txt`, judged for the **wireless `dio_manager` child**
(started by the unit's `smartphone_integrator` with `LD_PRELOAD=libcarplay_hook.so[:libmibr_carplay111.so]`).

## 1. How the wireless child differs from the wired one

| # | Fact | Evidence |
| --- | --- | --- |
| F1 | The alt library is chained behind the wireless hook only for wireless children, only with policy `wireless_altscreen=1`, as `LD_PRELOAD=<hook>:<alt>` plus seven `ALTSCREEN111_*` values (port 6031, tee 19820, 1010x376, **FPS=30 compiled in**). | `si/src/si_adapter.c:255-261`, `si/src/si_childenv_alt.c`, `si/build_in_container.sh:13-15` |
| F2 | `/info` goes through `AirPlayCopyServerInfo`: hook export, then `RTLD_NEXT` (= alt library export), then stock; the hook's `on_server_info_final` (wireless advertisement) runs **after** the alt library has changed the dictionary. | `hook/framework/airplay_seams.c:101-143`, `libaltscreen111_gen2.c:3816`, `hook/wireless/wireless_hook.c:466` |
| F3 | Zoom factor, display scaling, view areas and safe areas are part of the **`/info` displays dictionary** built by the alt library, not of the session SETUP plist. | `libaltscreen111_gen2.c:2908-2933` (zoomFactor), `:3480-3661` (`gen2_serverinfo_scoped`) |
| F4 | All settings/state files are fixed paths (`config/carplay/*`, `/tmp/mibr-*`, `/tmp/altscreen111.log`), read through one layered reader. No process name or PID is involved, so the same files are used by whichever process loads the library. | `libaltscreen111_gen2.c:354-360`, `:392-448`, `:950-973` |
| F5 | **The MU1440 hook build has no hook-owned alt path**: `-DHOOK_ALTSCREEN=0` and no `-DCARPLAY_WIRELESS_ALT`. In `media.c` a SETUP stream of type 111 maps to slot -1 and the whole SETUP is answered `kUnsupportedErr`. The wireless hook also receives the media streams itself (110 stats, AEAD), so the libairplay path the alt library taps is not the receiver. | `private-build/build_hook_mu1440.sh:37`, `hook/wireless/media.c:252-256`, `:354`, `scripts/build_hook_common.sh:83` (the generic build does define it) |

F5 is the one real blocker for everything that rides on the alt library (rows marked **B** below). It is a source finding; see
UNIT-CHECK U1. Until it is cleared, `altscreen on` stays an experiment (default off, so nothing regresses).

## 2. Parity table

Verdict: **OK** = same lib/files/paths, no wireless-specific action; **B** = blocked by F5; **FIX** = gap found and closed in this branch;
**U** = needs a unit check (hypothesis); **n/a** = not a CarPlay-session function (menu/HMI only).

| Function / switch | Where | Verdict | Wireless child: what holds, what is missing, what to do |
| --- | --- | --- | --- |
| `carplay.enabled` (`mibr-carplay111-enabled`) | registry `settings`, `libaltscreen111_gen2.c:330` | OK (with B) | Read by the library in any process; `0` disables the alt library in the wireless child too. |
| `maxFPS` (`mibr-carplay111-fps`, 20..60) | registry, `libaltscreen111_gen2.c:1105-1112`, `:3661`; `direct_fps.sh` | **FIX** | The library advertises it for the **alt display only**; the main display keeps the stock `dio_manager.json` value. `ALTSCREEN111_FPS` (compiled 30 in F1) is only the fallback when the layered read fails, i.e. effectively ignored. The wired setting therefore leaked into wireless (40 for the default presets). New wireless option `fps` (section 4) overrides **every** display in the wireless `/info`. `direct_fps.sh` (20/25/30, wired direct output) is wired-only. |
| `sourceVersion` (`mibr-carplay111-sourceversion`) | `libaltscreen111_gen2.c:1190`, `:2712-2718` | **U** | The library overwrites the `/info` `sourceVersion` with its persona; the wireless advertisement code states it keeps the stock value/Bonjour TXT consistent (`advertisement.c:1-4`). The persona is applied before the hook's final pass; a mismatch with the Bonjour `srcvers` is possible. UNIT-CHECK U3. Default persona for the wireless child: leave the setting at its default. |
| `preset.id`, `keyframe.*`, `ownership.backend`, `legacy.autodirect` | registry | OK (with B) | Library-internal, same files. `ownership.backend=writev_gate` and the isoTX2 gate live in `displaymanager`, independent of `dio_manager`. |
| `viewarea.*`, `viewareas.*`, `viewarea.selected`, `display.*` | registry, `/info` build `libaltscreen111_gen2.c:3480-3661` | OK (with B) | Part of the `/info` alt display (F3), so they reach the phone without any plist work. They apply on the next `/info`, i.e. next connection. |
| Zoom factor / display scaling (`scaling.*`) | `libaltscreen111_gen2.c:2908-2933`, `mibr_display_scaling.c` | OK (with B) | Same `/info` path (F3); status file `/tmp/mibr-display-scaling.status` is process-independent. |
| Safe areas `safe_voll/wide/center` | broker switches (`view-profiles.conf`), read at `/info` | OK (with B) | Shared config, no per-process state. |
| Rotary zoom (`zoom`) | marker `/tmp/mibr-alt111-zoom-v1.enabled` (`libaltscreen111_gen2.c:392`), `mibr-wireless.ksh` `zoom_arm` (l.535) | OK (with B) | Marker is global; the runtime arms it only with `altscreen on` and only removes what it created. Wired sessions see it too while it exists (documented). Menu row now exists (`cp.zoom`). |
| View step / pause / resync (KEY40/44, `view.*`) | `mibr_key40d.c:36-38`, `libaltscreen111_gen2.c:445-447` | OK (with B) | The key daemon is a separate process using `/tmp/mibr-parity-*` files; the library reads `/tmp/mibr-alt111-viewarea-request`. No `dio_manager` lookup. |
| Direct-TS supervisor / parity session (cockpit output) | `direct_ts_auto_supervisor.sh:13-14`, `common.sh:100-122` | OK / **U** | `carplay_stack_health` and `verify_carplay111_boot.sh:26-27` take the **first** `dio_manager` by name (one process at a time; the wireless child is a child of the same SI). A running wired child wins by design (stage 5 of `WIRELESS_ALTSCREEN_STAGES.md`). The supervisor reads the unqualified `/tmp/mibr-carplay111.state|heartbeat`; both are written by whichever library instance runs. |
| RGI arrows (`carplay_nav`, `nav_*`) | `mibr-wireless.ksh` `rgi_sink_start`, `mibr-rgi --sink` | OK | Handled by the runtime sink helper for wireless-only sessions (no `mm-ipod`); reads `/dev/shmem/mibr-rgi.wireless`. Unchanged. |
| `navigation.*`, `presentation.suggested_urls` | registry, `/info` | OK (with B) | `/info` alt display content, same as wired. |
| Calls in the cockpit (`carplay_calls_cockpit`) | `MibrCockpitCalls.java`, `MibrCallRam.java:4` | **FIX** (menu) / **U** | Java adapter reads `/dev/shmem/mibr-call.state`; the writer is the iAP2 side (the wireless daemon). Not tied to the alt library: independent of F5. Switch + row added. UNIT-CHECK U4. |
| Title/artist/cover in the cockpit (`carplay_cover_cockpit`) | `MibrCockpitNowPlaying.java`, `MibrNowPlayingRam.java:4` | **FIX** (menu) / **U** | Same: RAM file `/dev/shmem/mibr-np.state`, writer on the iAP2 side. Switch + row added. UNIT-CHECK U4. |
| Wireless master switch, `usb/auto/keys/padmode/speed/internet/debug` | registry, `MibrWirelessMenu.java` | OK | Wireless-only; unchanged. |
| Wireless `follow` | `mibr-wireless.ksh` (`opt_def`) | **FIX** | Existed in the shell and policy but had **no menu row and no broker switch**. Added (`wireless_follow`). |
| Wireless `altscreen`, `zoom` | `mibr-wireless.ksh` | **FIX** | Same gap (SSH only); broker switches and rows added. |
| Wireless `forget` | `mibr-wireless.ksh` `do_forget` (l.991, untouched here) | OK | Mirror row `cp.forget` uses the existing action and its tap-twice confirmation. |
| `carplay_nav`, `nav_*`, `view.*`, `calib.image`, `nav_demo`, `engine.type`, `expert.mode`, `menu.language`, `sd_log`, `menu.load`, `version`, `diagnostics` | menu catalog | n/a | HMI/broker only, no `dio_manager` dependency. |

## 3. Process-name / PID / path traps checked

- `pidin ar | ... dio_manager` (first match): `common.sh:100-122`, `verify_carplay111_boot.sh:26-27`, `session.sh:200-221`. Works with one `dio_manager` at a time; both children are never expected simultaneously.
- Per-instance, unqualified state: `/tmp/mibr-carplay111.state|heartbeat`, `/tmp/mibr-alt111-*`, `/tmp/altscreen111.log`, tee 19820/19821, listener 6031 (`libaltscreen111_gen2.c:354-448`). A wired and a wireless library instance would collide; "wired wins" stays the rule (stage 5).
- `/tmp` is `/dev/shmem` on the MU1440 (flat, no subdirectories): the new hook file `/tmp/mibr-wireless.env` is a flat file, registered in `settings/registry.json` (`volatile_paths`).
- Configuration read **only at start of the stock process**: `smartphone_integrator.json` (wired hook `LD_PRELOAD`, `patch_carplay.sh`) is not read for the wireless child; the wireless child's environment is built per spawn by the SI adapter from `policy.conf` (so policy changes need `ksh $W start`, then the next phone connection). The hook's own `getenv` re-reads `/tmp/mibr-wireless.env` every 2 s (`private-build/src/mibr_env.c`), so the frame rate follows a change without a restart.
- Menu changes (broker switch files) are only rendered into `policy.conf` / the hook file by `start`/`boot`. The catalog texts say "next module start / unit restart".

## 4. Frame rate (option `fps`)

How the rate is decided today:

1. **Main display**: stock `dio_manager.json` (`maxFPS=30`, `docs/architecture/SYSTEM_OVERVIEW.md:271`); nothing in MIBR sets it.
2. **Alt display**: the alt library sets `maxFPS` in its `/info` descriptor from the layered setting `maxFPS` (`libaltscreen111_gen2.c:1105-1112`, `:3661`); `ALTSCREEN111_FPS` is only a fallback.
3. The generic LuKa hook has `ALTSCREEN_WIRELESS_MAX_FPS` (default 24 wireless / 30 wired, `hook/altscreen/altscreen_hook.c:486-502`) but that module is compiled out of the MU1440 build (`HOOK_ALTSCREEN=0`).
4. `maxFPS` is a **ceiling advertised to the phone**, not a pacer: the iPhone encoder decides (`docs/findings/MU1440_ZOOM_CADENCE_OBSERVATION_2026-10-11.md`, `MU1440_FINAL_DRIVE_LIVE_STATUS_2026-10-11.md:29`).

Implemented:

- `mibr-wireless.ksh set fps 30|60` (default 30), switch file `wireless-fps.conf` (`MIBR_WIRELESS_FPS/1`), shown by `status` as `option.fps=`.
- While the runtime runs it writes `CP_WIRELESS_FPS=<n>` into `/tmp/mibr-wireless.env` (RAM, 0600, only if that file did not exist; removed again on stop). `set fps` while running rewrites it at once.
- Hook patch (`bridge/luka-src/hook/wireless/advertisement.c`, original kept as `advertisement.c.orig-20261207`): `apply_display_fps()` sets `maxFPS` on every dictionary of `displays` in the wireless `/info`, last step of `cp_advertisement_info`. `private-build/src/mibr_env.c` (original `.orig-20261207`) gets `CP_WIRELESS_FPS` in the whitelist. **Not compiled here** (no QNX toolchain on this host); needs a hook rebuild, then a new payload.
- Not in `policy.conf` (that function belongs to another change set); the hook has no policy reader, the env file is the channel it already has.

Risks (hypotheses): 60 fps may exceed the Tegra decoder (the hook's `decoder_optimize` module is tuned for 30) and the 2.4 GHz hotspot budget (comment in `altscreen_hook.c:495-497`: 20-32 Mbit/s usable). Therefore the menu labels 60 as experimental and the default is 30.

## 5. Implemented in this branch

1. `fps` option (shell, tests, hook patch, broker switch, menu row).
2. Broker switches `wireless_follow`, `wireless_fps`, `wireless_altscreen`, `wireless_zoom`, `carplay_calls_cockpit`, `carplay_cover_cockpit` (registry, `mibr_durable_switch.c`, Java `MibrDurableSwitch`).
3. Menu page **CarPlay** (`carplay_cp`, catalog 4) and the same rows in the HTML configurator (catalog embedded in both editor files regenerated): `cp.wireless` (mirror of the master switch), `cp.follow`, `cp.fps`, `cp.altscreen`, `cp.zoom`, `cp.calls`, `cp.cover`, `cp.forget` (mirror, tap twice), plus the existing safe-area pages and the scaling page **moved** here (one copy each, not duplicated). Users with a stored menu file keep their old layout; the page then appears under Advanced.
4. Cockpit adapters cherry-picked from `claude/project-thread-qcvi1u@a8dc799` as separate commits.

## 6. Open / hypotheses

- **U1 (blocker for all alt-library rows, F5)**: wireless SETUP with a type-111 stream is refused by the MU1440 hook build. Needed: a hook build that either owns the 111 stream (`-DCARPLAY_WIRELESS_ALT=1`, which drags in the receiver bridge) or passes type 111 through to the chained alt library. That change is in the receiver-bridge/daemon area and was not touched.
- U2: whether the alt library's prologue patches (`libaltscreen111_gen2.c:5626-5727`) find libairplay in the wireless child at all.
- U3: `sourceVersion` persona versus Bonjour `srcvers`.
- U4: writers of `/dev/shmem/mibr-call.state` / `mibr-np.state` in the wireless daemon.
- Java: not compiled here (no JDK, stock `lsd.jar` and prepared CIO sources absent): `check_java12_syntax.py` passes (84 files). The J9 build (`modules/menu/source/toolchain/build_carplay_settings_home.sh`, needs `J9_HOME`, `LSD_JAR`, `generated-src`) must be run in the private build. Compile errors to look for first: the four cherry-picked classes (`MibrCallRam`, `MibrCockpitCalls`, `MibrNowPlayingRam`, `MibrCockpitNowPlaying`, already in the build script) and the new code in `MibrWirelessMenu` (`cpAvailable`, `canon`), `MibrDraftChoiceModel` (`WL_FPS`).

## 7. Unit checks (read-only; `W=/mnt/app/root/mibr/addons/wireless/bin/mibr-wireless.ksh`)

U1 / F5 (with `ksh $W set altscreen on; ksh $W start` and a new phone connection):

```
grep -i "unsupported\|SETUP" /tmp/mibr-wireless-dio.log /tmp/mibr-wireless.log | tail -20
grep "altscreen chain" /tmp/si-startup.log | tail -3
P=$(pidin ar | grep dio_manager | awk '{print $1}'); pidin -p $P environment | grep -E "LD_PRELOAD|ALTSCREEN111|CARPLAY_DIO_OWNER_MODE"
tail -30 /tmp/altscreen111.log; cat /tmp/mibr-carplay111.state /tmp/mibr-alt111-gen2.status
netstat -an | grep -E "19820|6031"
```

Expected if F5 is real: phone session fails or loops, hook log shows the type-111 stream refused, `altscreen111.log` has no `GEN2 /info ready` followed by a stream. If the alt display works, F5 is wrong and the library keeps its rows.

Frame rate (after a hook rebuild with the patch):

```
ksh $W set fps 60; ksh $W start; cat /tmp/mibr-wireless.env
grep -a "maxFPS" /tmp/altscreen111.log | tail -3
grep -l "110 stats" /tmp/* 2>/dev/null          # then: grep "110 stats" <that file> | tail -5
ksh $W set fps 30; cat /tmp/mibr-wireless.env; ksh $W stop; ls /tmp/mibr-wireless.env   # file gone after stop
```

U3: `grep -a "sourceVersion" /tmp/altscreen111.log | tail -3` against the Bonjour record (`dns-sd`-less: compare with the daemon log line for `srcvers`).

U4: `ls -l /dev/shmem/mibr-call.state /dev/shmem/mibr-np.state` during a call / playback, `tail -5 /tmp/mibr-calls-hmi.log /tmp/mibr-nowplaying-hmi.log`.

Menu rows (after the package with this menu is installed): open CarPlay, switch `Stream-FPS`, then `cat /mnt/app/root/mibr/config/features/wireless-fps.conf` (`MIBR_WIRELESS_FPS/1`, `value=60`); `ksh $W status | grep option.fps`.
