#!/usr/bin/env python3
"""Generate the MU1440 UpMix hook source from the pinned LuKa hook tree plus this directory's patches.

usage: prepare_upmix.py UPSTREAM_DIR OUT_DIR
  UPSTREAM_DIR  checkout containing hook/ and tests/mocks/ at the commit pinned in UPSTREAM.lock
  OUT_DIR       receives upstream/ (patched copy of hook + mocks) and audio_hook_mu1440_nv.c

No firmware file is read: the stock libairplay is identified by its SHA-256 and by the code-anchor bytes below,
which the runtime installer re-verifies on the unit before it installs anything.
"""
import re
import shutil
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from upmix_patch import upmix_patch  # noqa: E402
import upmix_perf_patch  # noqa: E402

PROFILE = dict(
    name="MHI2 SKG13 MU1440 AirPlay 210.81 NVIDIA",
    image_sha256="193a4fd9101ec2aa05e7159cfa307b96500810d379ca74a194f172adc13a46b5",
    ensure_va=0x2B74C, plist_va=0x2BDE0, http_va=0x2D080, server_global_va=0xAC29C,
    ensure_prologue="f0452de9dc419fe5dc619fe5",   # 12 bytes at ensure_va  (stock fingerprint, not a binary)
    plist_prologue="f0412de9c85090e50370a0e1",    # 12 bytes at plist_va
)


def nvidia_variant(source):
    """NVIDIA-sink variant: QSA calls resolve to nvidia_qsa_shim.h; every anchor must match exactly."""
    anchor = '#define SPA_PCM_SINK_NAME "mpl5_dio_ent"'
    if source.count(anchor) != 1:
        raise ValueError("sink anchor")
    source = source.replace(anchor, '#include "nvidia_qsa_shim.h"\n' + anchor, 1)
    source, n = re.subn(r'dlsym\(RTLD_NEXT,\s*"(snd_pcm_[a-z_]+)"\)', r'spa_nv_shim_resolve("\1")', source)
    if n < 19 or re.search(r'RTLD_NEXT,\s*"snd_pcm', source):
        raise ValueError("QSA lookups not fully replaced (%d)" % n)
    source, n = re.subn(r'HOOK_EXPORT (int|ssize_t) (snd_pcm_[a-z_]+)\(', r'static __attribute__((unused)) \1 \2(', source)
    if n != 8:
        raise ValueError("expected 8 snd_pcm exports, found %d" % n)
    old = 'if ((written == -EIO || written == -ETIMEDOUT) &&\n            spa_pcm_recover_underrun(handle, 1)) {'
    if source.count(old) != 1:
        raise ValueError("detached recovery anchor")
    # No inline retry: a native failure is ambiguous, so the same period must never be replayed.
    source = source.replace(old, 'if (0 && spa_pcm_recover_underrun(handle, 1)) {', 1)
    old2 = '(void)spa_buffered_pcm_commit(acceptedFrames, channels);\n        writeNs = spa_monotonic_ns();'
    if source.count(old2) != 1:
        raise ValueError("detached commit anchor")
    # One commit: a second call after a partial commit would find the reservation already released.
    new2 = ('{ size_t dropFrames = spa_nv_shim_take_uncertain_frames();\n'
            '          if (acceptedFrames + dropFrames > got) dropFrames = got - acceptedFrames;\n'
            '          (void)spa_buffered_pcm_commit(acceptedFrames + dropFrames, channels);\n'
            '          if (dropFrames) {\n'
            '            pthread_mutex_lock(&spa_pcm_sink.lock);\n'
            '            spa_pcm_sink.detachedNeedsPrepare = 1;\n'
            '            pthread_mutex_unlock(&spa_pcm_sink.lock);\n'
            '          } }\n        writeNs = spa_monotonic_ns();')
    source = source.replace(old2, new2, 1)
    # Live level: no framework bus is present, so the detached writer polls the level source (rate limited).
    a = 'volatile int spa_upmix_level = SPA_UPMIX_LEVEL_OFF;'
    if source.count(a) != 1:
        raise ValueError("level anchor")
    poll = ('#undef SPA_UPMIX_LEVEL_FILE\n#define SPA_UPMIX_LEVEL_FILE "/tmp/mhi2_audio_level"\n'
            '#ifndef SPA_UPMIX_LEVEL_POLL_NS\n#define SPA_UPMIX_LEVEL_POLL_NS UINT64_C(200000000)\n#endif\n')
    source = source.replace(a, poll + a, 1)
    b = 'int spa_upmix_level_reload(void)\n{'
    if source.count(b) != 1:
        raise ValueError("level reload anchor")
    source = source.replace(b, ('int spa_upmix_level_reload(void);\nstatic int spa_upmix_level_poll(void)\n{\n'
                                '    static uint64_t nextNs;\n    struct timespec ts;\n    uint64_t now;\n'
                                '    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0;\n'
                                '    now = (uint64_t)ts.tv_sec * UINT64_C(1000000000) + (uint64_t)ts.tv_nsec;\n'
                                '    if (now < nextNs) return 0;\n    nextNs = now + SPA_UPMIX_LEVEL_POLL_NS;\n'
                                '    return spa_upmix_level_reload();\n}\n\n') + b, 1)
    c = ('        spa_pcm_io_lock();\n        pthread_mutex_lock(&spa_pcm_sink.lock);\n'
         '        if (!spa_pcm_sink.detached || !spa_pcm_sink.handle ||')
    if source.count(c) != 1:
        raise ValueError("detached entry anchor")
    source = source.replace(c, '        (void)spa_upmix_level_poll();\n' + c, 1)
    # Fail closed: without the qualified-build flag the hook neither advertises 5.1 nor enables spatial/realtime PCM.
    a = '#include "audio_hook.h"\n'
    if source.count(a) != 1:
        raise ValueError("header anchor")
    source = source.replace(a, '#ifndef MHI2_NV_SIX_CHANNEL_QUALIFIED\n#define MHI2_NV_SIX_CHANNEL_QUALIFIED 0\n#endif\n' + a, 1)
    for old, new in (
        ('spa_audio_config_value.atmos = atmos;', 'spa_audio_config_value.atmos = MHI2_NV_SIX_CHANNEL_QUALIFIED ? atmos : 0;'),
        ('spa_audio_config_value.buffered = spatial || atmos;', 'spa_audio_config_value.buffered = MHI2_NV_SIX_CHANNEL_QUALIFIED ? (spatial || atmos) : 0;'),
        ('spa_audio_config_value.realtimePCM = spatial || atmos;', 'spa_audio_config_value.realtimePCM = MHI2_NV_SIX_CHANNEL_QUALIFIED ? (spatial || atmos) : 0;'),
    ):
        if source.count(old) != 1:
            raise ValueError("config anchor " + old)
        source = source.replace(old, new, 1)
    source = upmix_patch(source)
    return source + '\n#include "nvaudio_stock_bridge.h"\n'


def bytes_c(hexdata):
    return ", ".join("0x" + hexdata[i:i + 2] for i in range(0, len(hexdata), 2))


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    up, out = Path(sys.argv[1]), Path(sys.argv[2])
    src = (up / "hook/audio/audio_hook.c").read_text()
    start = src.index("static const spa103_private_profile_t spa103_private_profiles[] = {")
    end = src.index("\n};", start) + 3
    p = PROFILE
    record = ("static const spa103_private_profile_t spa103_private_profiles[] = {\n    {\n"
              '        "%s",\n        0x%08xu, 0x%08xu, 0x%08xu, 0x%08xu,\n'
              "        0x64u, 5064u, 81u, 108u, 112u,\n        0x201cu, 0x2020u, 0x209cu, 0x20a8u,\n"
              "        { %s },\n        { %s }\n    }\n};") % (
        p["name"], p["ensure_va"], p["plist_va"], p["http_va"], p["server_global_va"],
        bytes_c(p["ensure_prologue"]), bytes_c(p["plist_prologue"]))
    src = src[:start] + record + src[end:]
    a = "volatile int spa_upmix_level = SPA_UPMIX_LEVEL_NORMAL;"
    if src.count(a) != 1:
        raise ValueError("default-level anchor")
    src = src.replace(a, "volatile int spa_upmix_level = SPA_UPMIX_LEVEL_OFF;")
    if out.exists():
        shutil.rmtree(out)
    (out / "upstream").mkdir(parents=True)
    shutil.copytree(up / "hook", out / "upstream/hook")
    shutil.copytree(up / "tests/mocks", out / "upstream/tests/mocks")
    upmix_perf_patch.apply(out / "upstream")   # OFF bypass backport, NEON div/sqrt estimates, flush-to-zero
    # Logging default path of the tested build (SD card, never the unit flash); WARN/ERROR only.
    lg = out / "upstream/hook/framework/logging.h"
    t = lg.read_bytes().decode()
    t2 = re.sub(r'#define LOG_DEFAULT_PATH "/tmp/carplay_hook\.log"', '#define LOG_DEFAULT_PATH "/fs/sda0/mhi2_audio/hook.log"', t)
    if t2 == t:
        raise ValueError("logging path anchor")
    lg.write_bytes(t2.encode())
    with open(str(out / "audio_hook_mu1440_nv.c"), "w", newline="\n") as fh:
        fh.write(nvidia_variant(src))
    print("UPMIX PREPARE PASS out=%s" % out)


if __name__ == "__main__":
    main()
