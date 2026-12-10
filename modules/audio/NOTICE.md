# Notice: CarPlay UpMix module

This module is distributed under GPL-3.0-or-later (see the repository `LICENSE`).

| Part | Origin | License |
| --- | --- | --- |
| Hook engine, SCENE upmix, hook framework (fetched at build time from the pin in `source/upmix/UPSTREAM.lock`; not stored in this repository) | [luka-dev/mib2q-carplay-rgi](https://github.com/luka-dev/mib2q-carplay-rgi) at `a63d54741839c7d30d32dd4e149f693856bcb0db`, Copyright (c) 2026 LuKa (@LuKa_dev) | GPL-3.0-or-later |
| `source/upmix/nvidia_pcm_sink.*`, `nvidia_qsa_shim.h`, `resample_44k_to_48k.h`, `nvaudio_stock_bridge.h`, `hook_main_audio_only.c`, `codec_stub.c`, `test_upmix_levels.c`: adapted with changes (MU1440 profile, gating, exports, tests) | [yety-ua/mhi2-k3346-carplay-audio-upmix](https://github.com/yety-ua/mhi2-k3346-carplay-audio-upmix) at `feb077310a10ce9aef357ebb6467c549eca972ee` (`audio_k3346/prototype`, GPL-3.0-or-later; its own notice states that code adapted from LuKa keeps the original copyright lines) | GPL-3.0-or-later |
| `source/upmix/upmix_perf_patch.py` (patch hunks applied to the fetched pin): the full OFF bypass (no STFT while the level is off, engine re-armed on wake) is re-implemented from LuKa's `main` (`9fbe0f1`; bypass introduced in `a4df696`, "Full OFF bypass after fade-out"), Copyright (c) 2026 LuKa (@LuKa_dev); the NEON division / square-root estimates and the flush-to-zero guard are own changes | GPL-3.0-or-later (backport part: LuKa) |
| `source/upmix/upmix_patch.py`, `prepare_upmix.py`, `fixhints.sed`, `exports.version`, `runtime/`, tests and tools of this module | this repository | GPL-3.0-or-later |

No vendor firmware, binary or extracted OEM code is included. The stock `libairplay.so` is identified only by its
SHA-256 and by short code-anchor byte sequences (fingerprints). No AAC or Atmos decoder is built or included:
`source/upmix/codec_stub.c` stubs the codec lookups, and the patch removes every use of them from the type-100 path.
Nothing from projects whose terms do not permit redistribution is used.
No warranty. An audio hook can mute or distort the head unit.
