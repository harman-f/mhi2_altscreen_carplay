"""Performance patches over the fetched LuKa pin (applied by prepare_upmix.py to upstream/hook/audio/*).

1. stereo_upmix.c: true OFF bypass.  Once the level fade has reached the plain stereo (wet == 0 and the target is 0)
   the STFT engine and the mask path are not run at all; only the dry alignment ring advances and the block is
   emitted in the layout the sink already gets from the fade (L R 0 0 0 0, the same latency, gain and cabin guard),
   so the output is bit-identical to what the running engine produced at wet == 0.  Waking from the bypass re-arms
   the engine and keeps the dry ring; the level fade-in is the pin's own.
   Backported from luka-dev/mib2q-carplay-rgi main (9fbe0f1; introduced in a4df696, "Full OFF bypass after fade-out:
   skip STFT and mask worker", "Waking from full OFF bypass"), GPL-3.0-or-later, Copyright (c) 2026 LuKa (@LuKa_dev),
   re-implemented against the pinned a63d547 sources.
2. scene_simd.h (ARMv7 NEON only; the scalar/host path and AArch64 are untouched): v4_div / v4_sqrt use the NEON
   reciprocal / reciprocal-square-root estimates with two Newton-Raphson steps instead of 4 scalar vdiv / vsqrt
   (non-pipelined, ~15-17 cycles each on a Cortex-A9).  Relative error ~1e-7.  Define SCENE_SIMD_EXACT_DIV to keep
   the IEEE VFP instructions.
3. stereo_upmix.c: flush-to-zero (FPSCR bit 24) for the duration of the SCENE processing call on ARM (guarded),
   restored afterwards, so the thread's FP mode outside the call is unchanged.
"""
from pathlib import Path


def _r(s, old, new):
    if s.count(old) != 1:
        raise ValueError("upmix perf patch anchor %r count %d" % (old[:70], s.count(old)))
    return s.replace(old, new)


BYPASS = r'''    /* Backported from luka-dev/mib2q-carplay-rgi 9fbe0f1 (a4df696), GPL-3.0-or-later, LuKa: full OFF bypass after the fade-out.
     * No STFT, no mask work; the dry ring keeps the alignment so that a later wake-up has no time jump. */
    if (state->_wet == 0.0f && target == 0.0f) {
        for (frame = 0; frame < frames; frame++) {
            int16_t *output = pcm6 + frame * channels;
            int16_t *dry = rt->_dry_ring + rt->_dry_pos * SPA_STEREO_UPMIX_INPUT_CHANNELS;

            output[SPA_STEREO_UPMIX_CHANNEL_L] = dry[0];
            output[SPA_STEREO_UPMIX_CHANNEL_R] = dry[1];
            output[SPA_STEREO_UPMIX_CHANNEL_C] = 0;
            output[SPA_STEREO_UPMIX_CHANNEL_LFE] = 0;
            output[SPA_STEREO_UPMIX_CHANNEL_LS] = 0;
            output[SPA_STEREO_UPMIX_CHANNEL_RS] = 0;
            dry[0] = state->_input_scratch[frame * SPA_STEREO_UPMIX_INPUT_CHANNELS];
            dry[1] = state->_input_scratch[frame * SPA_STEREO_UPMIX_INPUT_CHANNELS + 1];
            if (++rt->_dry_pos == SPA_SCENE_LATENCY_FRAMES) rt->_dry_pos = 0;
            if (gain && gain[frame] != 1.0f)
                for (i = 0; i < channels; i++)
                    output[i] = spa_upmix_float_to_s16(gain[frame] * (float)output[i]);
            spa_upmix_cabin_guard_s16(output, state->config.lfe_enabled);
        }
        return;
    }
'''

WAKE = r'''    woke_from_off = (prev == SPA_UPMIX_LEVEL_OFF && state->_wet == 0.0f);
    state->_level_applied = level;
    if (level == SPA_UPMIX_LEVEL_OFF) return;
    if (woke_from_off) {
        /* Backported from luka-dev/mib2q-carplay-rgi 9fbe0f1, GPL-3.0-or-later, LuKa: waking from the full OFF bypass re-arms
         * the engine and the FIFO (the engine did not run) but keeps the dry alignment ring. */
        int16_t keep[SPA_SCENE_LATENCY_FRAMES * SPA_STEREO_UPMIX_INPUT_CHANNELS];
        const uint32_t keep_pos = state->_runtime._dry_pos;

        memcpy(keep, state->_runtime._dry_ring, sizeof(keep));
        memset(&state->_runtime, 0, offsetof(struct spa_stereo_upmix_runtime, _scene));
        (void)spa_scene_arm(state, 0);
        memcpy(state->_runtime._dry_ring, keep, sizeof(keep));
        state->_runtime._dry_pos = keep_pos;
        state->_runtime._lfe_polarity = 1.0f;
        state->_runtime._lfe_target_polarity = 1.0f;
        state->_runtime._lfe_dynamic_gain = 0.96f;
    }
'''

FZ_BEGIN = r'''#if defined(__arm__) && (defined(__ARM_NEON__) || defined(__ARM_NEON))
/* Flush-to-zero for the SCENE call (FPSCR bit 24): the scalar VFP paths (EMAs, clusters, cabin guard, biquads) otherwise
 * take the slow denormal path on a Cortex-A9 in silence and fades.  Saved and restored around the call. */
static inline unsigned spa_upmix_fz_enter(void)
{
    unsigned old;
    __asm__ volatile("vmrs %0, fpscr" : "=r"(old));
    if (!(old & (1u << 24))) __asm__ volatile("vmsr fpscr, %0" : : "r"(old | (1u << 24)) : "cc");
    return old;
}
static inline void spa_upmix_fz_leave(unsigned old)
{
    if (!(old & (1u << 24))) __asm__ volatile("vmsr fpscr, %0" : : "r"(old) : "cc");
}
#define SPA_UPMIX_FZ_ENTER() unsigned spa_fz_old = spa_upmix_fz_enter()
#define SPA_UPMIX_FZ_LEAVE() spa_upmix_fz_leave(spa_fz_old)
#else
#define SPA_UPMIX_FZ_ENTER() ((void)0)
#define SPA_UPMIX_FZ_LEAVE() ((void)0)
#endif

'''

NEON_DIV = r'''#if defined(SCENE_SIMD_EXACT_DIV)
'''

NEON_FAST = r'''#else
/* Tegra (Cortex-A9) speed path: reciprocal / reciprocal-square-root estimate + two Newton-Raphson steps (~1e-7 relative,
 * not correctly rounded; the scalar fallback and AArch64 stay exact).  Lanes the estimate cannot handle keep the IEEE
 * result: x/0 = +-inf, 0/0 = NaN, sqrt(+-0) = +-0, sqrt(inf) = inf (a padded lane may hold anything and is never stored).
 * Backport-independent local change of the CarPlay UpMix build. */
SCENE_SIMD_INLINE scene_v4 v4_div(scene_v4 a, scene_v4 b)
{
    scene_v4 x = vrecpeq_f32(b);
    x = vmulq_f32(x, vrecpsq_f32(b, x));
    x = vmulq_f32(x, vrecpsq_f32(b, x));
    return vmulq_f32(a, x);
}
SCENE_SIMD_INLINE scene_v4 v4_sqrt(scene_v4 a)
{
    scene_v4 e = vrsqrteq_f32(a);
    scene_v4 r;
    scene_m4 special;
    e = vmulq_f32(e, vrsqrtsq_f32(vmulq_f32(a, e), e));
    e = vmulq_f32(e, vrsqrtsq_f32(vmulq_f32(a, e), e));
    r = vmulq_f32(a, e);
    special = vorrq_u32(vceqq_f32(a, vdupq_n_f32(0.0f)), vceqq_f32(a, vdupq_n_f32(__builtin_inff())));
    return vbslq_f32(special, a, r);
}
#endif
'''


def patch_simd(s):
    start = s.index("#else\n/* ARMv7: the VFP scalar divide / square root")
    end = s.index("#endif\n/* interleaved (re, im) pairs", start)
    body = s[start + len("#else\n"):end]
    return s[:start] + "#else\n" + NEON_DIV + body + NEON_FAST + s[end:]


def patch_stereo(s):
    # FZ helpers go in front of spa_upmix_process
    s = _r(s, 'static int spa_upmix_process(struct spa_stereo_upmix *state,\n', FZ_BEGIN + 'static int spa_upmix_process(struct spa_stereo_upmix *state,\n')
    s = _r(s, '        spa_scene_process(state, frames, (int16_t *)pcm6, gain);\n        return SPA_STEREO_UPMIX_OK;\n',
           '        {\n            SPA_UPMIX_FZ_ENTER();\n            spa_scene_process(state, frames, (int16_t *)pcm6, gain);\n'
           '            SPA_UPMIX_FZ_LEAVE();\n        }\n        return SPA_STEREO_UPMIX_OK;\n')
    # bypass
    s = _r(s, '    const float step = 1000.0f / ((float)SPA_UPMIX_LEVEL_FADE_MS * (float)SCENE_SR);\n\n',
           '    const float step = 1000.0f / ((float)SPA_UPMIX_LEVEL_FADE_MS * (float)SCENE_SR);\n\n' + BYPASS + '\n')
    # wake
    s = _r(s, '    const int level = state->_level_req;\n    const struct scene_config *c = &state->config.scene;\n    int k;\n\n'
              '    if (level == state->_level_applied) return;\n    state->_level_applied = level;\n    if (level == SPA_UPMIX_LEVEL_OFF) return;\n',
           '    const int level = state->_level_req;\n    const int prev = state->_level_applied;\n    const struct scene_config *c = &state->config.scene;\n'
           '    int woke_from_off;\n    int k;\n\n    if (level == prev) return;\n' + WAKE)
    s = _r(s, '        for (k = 0; k < 4; k++) state->_tune_target[k] = kUpmixLevels[level][k];\n    }\n}\n',
           '        for (k = 0; k < 4; k++) state->_tune_target[k] = kUpmixLevels[level][k];\n    }\n'
           '    if (woke_from_off) spa_upmix_glide_tuning(state, 0, 1);\n}\n')
    return s


def apply(root):
    """root = OUT_DIR/upstream"""
    a = Path(root) / "hook/audio"
    p = a / "scene_simd.h"
    p.write_bytes(patch_simd(p.read_bytes().decode()).encode())
    p = a / "stereo_upmix.c"
    p.write_bytes(patch_stereo(p.read_bytes().decode()).encode())
