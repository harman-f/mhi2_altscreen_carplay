# Audio module: CarPlay UpMix (MU1440)

An opt-in preload hook for `dio_manager` that upmixes CarPlay stereo (AirPlay stream type 100) to six channels
on the stock media device `MPL5` and lets the head unit's amplifier spread it over the surround speakers.
The level is a MIBR menu choice: **CarPlay UpMix: Aus / Normal / Intensiv** (en: Off / Normal / Intense), default **Off**.

Status: **host-tested source**. The hook was installed and run on one MU1440 reference unit during development;
see [Evidence and limits](#evidence-and-limits) for what that does and does not cover.

## What it does, and what it does not

- Claims only the stock `MPL5` PCM device, only in `dio_manager`, only for 48 kHz / S16 / stereo type-100 streams,
  and only while the level is Normal or Intense. With the level Off, missing or invalid, every call passes through
  to the stock library untouched (stock 2-channel path, SAD mask `0xC0`).
- With a level set the hook opens the device as six channels (SAD mask `0xFC`) and feeds it a SCENE-based upmix.
- No Atmos/APAC/type-103 path, no AAC decoding, no 5.1 advertisement to the phone (`MHI2_UPMIX_STEREO_UPMIX_ONLY`).
- Target: exactly the MU1440 `libairplay.so` with SHA-256
  `193a4fd9101ec2aa05e7159cfa307b96500810d379ca74a194f172adc13a46b5` (AirPlay build 210.81). The installer refuses
  any other hash; the hook also checks three code anchors of that image before it patches anything.

## Level source and the menu bridge

The hook polls (about once per second, and at each stream start) these sources, first valid wins:

1. `/tmp/mhi2_audio_level` containing `off`, `normal` or `intense`: a session override written by `audio.ksh level ...`;
   `audio.ksh level clear` removes it.
2. `/mnt/app/root/mibr/config/features/audio-upmix.conf`: the durable file of the menu choice. It has the same
   broker-owned format as the other MIBR switches (`MIBR_AUDIO_UPMIX/1`, `revision=`, `value=off|normal|intense`).
   The broker (`AUDIO_UPMIX_GET/SET`, `modules/broker/source/mibr-control/mibr_durable_switch.c`) is the only writer;
   the hook only reads it. Because it reads the durable file directly there is no boot step and nothing to keep in sync.
3. Otherwise **off**.

Switching the menu entry needs no reboot. Off to Normal/Intense takes effect at the next stream start
(pause and play); Normal/Intense to Off fades the surround channels out but keeps the six-channel device until the
stream ends. The menu file and the generated menu catalog (`audio.upmix`, catalog 4), the registry entry
(`audio_upmix`), and the HTML configurator (catalog and the System card `options.audioUpmix`, written to
`options.conf` as `audio_upmix=`) carry the same choice.

## Cable and wireless

- **Cable CarPlay:** the installer appends the hook to `LD_PRELOAD` of `children.carplay.envs` in
  `smartphone_integrator.json` (colon-merged behind the existing hooks). Cable CarPlay hooks therefore load as
  `libmibr_carplay111.so:libmhi2_audio_hook.so`.
- **Wireless CarPlay:** the wireless start path loads the hook by itself when the file exists (`[ -r ]` check); this
  module does not touch the wireless start path. The same two level sources apply.
- Reinstalling MIBR while the hook entry is in the JSON is refused; run `audio.ksh uninstall` first.

## Exports (allowlist of 8 symbols)

`AudioStreamPrepare`, `AudioStreamStop`, `nvaudio_pcm_open`, `nvaudio_set_pcm_info`, `nvaudio_create_metadata`,
`nvaudio_pcm_write`, `nvaudio_pcm_info`, `nvaudio_pcm_close` (version script `source/upmix/exports.version`).

Why so few: `libmibr_carplay111.so` resolves its patch targets through `RTLD_NEXT` and patches them inline after a
prologue check. A second preload that exports the same AirPlay symbols would sit between and make carplay111 refuse
(fail closed). The AirPlay seam exports of the upstream hook are therefore not exported; the hook arms itself lazily
from the exported `AudioStreamPrepare`. Process guard: nothing is armed unless `__progname` is `dio_manager`, and the
library has no constructor (`INIT_ARRAY` holds only the toolchain's `frame_dummy`), so `LD_PRELOAD=... uname -a` is a no-op.

## Layout

| Path | Content |
| --- | --- |
| `source/upmix/` | Own and adapted sources (NVIDIA PCM sink, stock bridge, hook entry, stubs), the patch set (`upmix_patch.py`, `upmix_perf_patch.py`, `prepare_upmix.py`), `UPSTREAM.lock`, host test |
| `runtime/upmix/audio.ksh` | SD-card installer/runtime: `check`, `install`, `uninstall`, `status`, `level` |
| `runtime/upmix/awk/` | JSON patch (`patch_si.awk`) and validation (`compare.awk`) helpers |
| `tests/audio-upmix/test_patch_si.py` | Host test of the awk helpers on synthetic JSON |
| `tests/audio-upmix/test_upmix_perf.py`, `upmix_perf_harness.c` | Host test of the performance patches against the unpatched pin (OFF bypass, switch, unchanged normal/intense) |
| `tools/build_audio_upmix.sh` | `host` (unit test) and `qnx` (cross build in the pinned toolchain image) |
| `tools/fetch_audio_upmix_upstream.sh` | Fetches the pinned upstream hook tree (not stored in this repository) |
| `tools/stage_audio_upmix_kit.sh` | Assembles the SD kit folder `mibr-audio-upmix/` from the build |

## Build and test

```sh
tools/build_audio_upmix.sh host     # gcc, python3, git, network; runs the hook unit test (dio + foreign-process modes)
tools/build_audio_upmix.sh qnx      # docker; pinned QNX 6.5 image (GCC 4.9.4); output build/audio-upmix/qnx/
tools/stage_audio_upmix_kit.sh      # kit folder for the SD card root
python3 tests/audio-upmix/test_patch_si.py
python3 tools/check_mu1440_target_shell.py --self-test --check modules/audio/runtime/upmix/audio.ksh
```

The binary is not committed (release binaries are built by the private release infrastructure). Reference build of
this tree: `libmhi2_audio_hook.so`, 953131 bytes, SHA-256 `28f5823d64d39acb13bbfd2bb8f9b02401c2bb137e6fbe8243920a1789d046d1`
(toolchain image `ghcr.io/harman-f/mhi2-qnx65-armv7@sha256:20d7d2bb16d6718d204afc7714b0e73227651935a9981a8bd2e2087cef48dd0d`,
device `MPL5`, qualified flag on). The checked properties of that build: exports are exactly the 8 symbols above;
one `INIT_ARRAY` entry, `frame_dummy`; `NEEDED` is `libm.so.2` only. The build is not bit-for-bit comparable with the
earlier development build of the same hook (`cf664056...`): this tree adds the menu-file level source, which changes the
code, and compiles from different source paths. Rebuilding the earlier level logic from this tree did not reproduce the
earlier hash either, so a byte-identical rebuild is not claimed.

## Upstream basis

Base: yety-ua's K3346 audio work, pinned at `feb077310a10ce9aef357ebb6467c549eca972ee` (NVIDIA PCM sink, QSA shim,
stock-bridge approach; these sources are included here with changes), on top of LuKa's hook tree pinned at
`a63d54741839c7d30d32dd4e149f693856bcb0db` (fetched at build time, never stored here). This build stays on those pins; of LuKa's current
`main` (`9fbe0f1`, compared) only the full OFF bypass is backported, as patch hunks (`upmix_perf_patch.py`).
See [NOTICE.md](NOTICE.md), [ACKNOWLEDGEMENTS.md](../../ACKNOWLEDGEMENTS.md) and
[THIRD_PARTY_NOTICES.md](../../THIRD_PARTY_NOTICES.md).

## CPU on the Tegra (performance patches)

Applied to the fetched pin by `prepare_upmix.py` (`source/upmix/upmix_perf_patch.py`):

- **Full OFF bypass** (backport from LuKa `main`): once the 300 ms level fade has reached plain stereo, the STFT engine is not
  run; output stays `L R 0 0 0 0` with the same 1024-frame delay, gain and cabin guard (bit-identical to what the running
  engine produced at that point), and a wake-up re-arms the engine while keeping the delay ring. Host: 302 -> 16 ns/frame.
- **NEON division / square root** (ARMv7 NEON path only): reciprocal and reciprocal-square-root estimates plus two
  Newton-Raphson steps (relative error ~1e-7) instead of scalar `vdiv`/`vsqrt` (clang armv7a, scene_engine: 109 -> 9 `vdiv.f32`,
  56 -> 0 `vsqrt.f32`). The scalar/host path and `-DSCENE_SIMD_EXACT_DIV` keep the IEEE operations.
- **Flush-to-zero** (FPSCR bit 24) around the SCENE processing call on ARM, restored afterwards; `-fno-math-errno` in the ARM
  flags. `-ffp-contract=off` is kept (no fused multiply-add on this core; it keeps the host and device sequences comparable).

Unmeasured on a unit: the ARM numbers are instruction counts from a syntax/assembly build only (no QNX toolchain or emulator
here); the NEON estimate path is verified by arithmetic simulation, not by running it. Normal/Intense host output is unchanged.

## Evidence and limits

- **HOST-ONLY TEST / MOCK:** hook unit test (level Off/missing/invalid passthrough, claim with mask `0xFC`, surround energy,
  mid-stream behavior, the two level sources and their precedence, foreign-process guard) and the awk patch helpers.
  The installer shell passes the repository's QNX shell static gate, which is necessary but not sufficient.
- **NOT TESTED in this repository's gates:** the Java menu row (the Java sources cannot be compiled here without the
  external HMI inputs), the end-to-end menu to hook path on a unit, wireless CarPlay, other firmware or `libairplay` builds.
- Audible difference between Normal and Intense is unproven; the synthetic test shows similar surround energy for both.
- The hook writes WARN/ERROR lines to `/fs/sda0/mhi2_audio/hook.log` on the SD card only (never to unit flash) and only
  if that folder exists.
- Installing changes two things on the unit flash: the hook file `/mnt/app/eso/hooks/libmhi2_audio_hook.so` and one line
  of `/mnt/system/etc/eso/production/smartphone_integrator.json`. The installer keeps its backups and logs on the SD card,
  verifies the `.so` hash and a load test before the JSON is touched, and restores the JSON byte for byte on uninstall
  when it is unchanged since the install (otherwise it removes only its own entry).
