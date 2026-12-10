/* Host harness for the UpMix performance patches (OFF bypass, NEON-path-only math).  Linked against the pinned LuKa
 * stereo_upmix.c / scene_*.c, either unpatched (reference) or patched (modules/audio/source/upmix/upmix_perf_patch.py),
 * with -Wl,--wrap=scene_engine_push so the number of engine calls is observable.
 *   harness dump  LEVEL SECONDS OUT.raw      deterministic music-like input, OUT = int16 x 6 per frame
 *   harness switch OUT.raw                    normal -> off -> normal with the engine call counter and a jump report
 *   harness bench LEVEL SECONDS               ns/frame
 */
#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include "stereo_upmix.h"

static unsigned long g_pushes;
size_t __real_scene_engine_push(struct scene_state *s, const float *in, size_t frames, float *out, size_t cap);
size_t __wrap_scene_engine_push(struct scene_state *s, const float *in, size_t frames, float *out, size_t cap)
{
    g_pushes++;
    return __real_scene_engine_push(s, in, frames, out, cap);
}

static struct spa_stereo_upmix st;

static void make_input(int16_t *in, size_t total)
{
    unsigned s = 12345;
    size_t i;
    for (i = 0; i < total; i++) {
        double t = i / 48000.0, pan = 0.5 + 0.4 * sin(0.3 * t);
        double v = 0.25 * sin(2 * M_PI * 110 * t) + 0.15 * sin(2 * M_PI * 440 * t) + 0.1 * sin(2 * M_PI * 1760 * t * (1 + 0.01 * sin(t)));
        double n, n2;
        s = s * 1664525u + 1013904223u; n = ((s >> 8) / (double)(1 << 24) - 0.5) * 0.2 * (0.5 + 0.5 * sin(2.0 * t));
        s = s * 1664525u + 1013904223u; n2 = ((s >> 8) / (double)(1 << 24) - 0.5) * 0.1;
        in[2 * i] = (int16_t)(8000 * (v * (1 - pan) * 1.6 + n));
        in[2 * i + 1] = (int16_t)(8000 * (v * pan * 1.6 + n2));
    }
}

static int start(int level)
{
    struct spa_stereo_upmix_config c;
    spa_stereo_upmix_default_config(&c);
    c.backend = SPA_STEREO_UPMIX_SCENE; c.level = level; c.sample_rate_hz = 48000;
    return spa_stereo_upmix_init(&st, &c);
}

static const size_t kChunk[] = { 1024, 480, 1024, 333, 1024, 960 };

static int run(const int16_t *in, size_t total, int16_t *out, size_t (*sched)(size_t pos, int *level))
{
    size_t done = 0, k = 0;
    while (done < total) {
        size_t n = kChunk[k++ % 6];
        int lv = -1;
        if (n > total - done) n = total - done;
        if (sched) { sched(done, &lv); if (lv >= 0) spa_stereo_upmix_set_level(&st, lv); }
        if (spa_stereo_upmix_process_s16(&st, in + 2 * done, n, out + 6 * done, n)) return 1;
        done += n;
    }
    return 0;
}

static size_t sw_sched(size_t pos, int *level)
{
    /* 0..3 s normal, 3 s off (fade-out 0.3 s, bypass from ~3.3 s), 7 s back to normal, run to 10 s */
    *level = pos >= 7 * 48000 ? SPA_UPMIX_LEVEL_NORMAL : pos >= 3 * 48000 ? SPA_UPMIX_LEVEL_OFF : -1;
    return 0;
}

static double now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec * 1e-9; }

int main(int argc, char **argv)
{
    const char *mode = argc > 1 ? argv[1] : "";
    if (!strcmp(mode, "dump") || !strcmp(mode, "bench")) {
        int level = argc > 2 ? atoi(argv[2]) : 1;
        double secs = argc > 3 ? atof(argv[3]) : 10;
        size_t total = (size_t)(secs * 48000);
        int16_t *in = malloc(total * 4), *out = malloc(total * 12);
        double t0, dt;
        make_input(in, total);
        if (start(level)) return 2;
        t0 = now();
        if (run(in, total, out, NULL)) return 3;
        dt = now() - t0;
        if (!strcmp(mode, "bench")) {
            printf("level %d: %.1f ns/frame pushes=%lu\n", level, dt / total * 1e9, g_pushes);
        } else {
            FILE *f = fopen(argv[4], "wb");
            fwrite(out, 12, total, f); fclose(f);
            printf("pushes=%lu\n", g_pushes);
        }
        return 0;
    }
    if (!strcmp(mode, "switch")) {
        size_t total = 10 * 48000, i, off_first = 0;
        int16_t *in = malloc(total * 4), *out = malloc(total * 12);
        unsigned long p_before_off, p_in_bypass_start, p_end_bypass, p_end;
        int ch, maxjump = 0, exact = 1;
        size_t jump_at = 0;
        make_input(in, total);
        if (start(SPA_UPMIX_LEVEL_NORMAL)) return 2;
        /* phase runs: so that the counter can be read between phases */
        {
            size_t seg[] = { 3 * 48000, (size_t)(3.5 * 48000), 7 * 48000, total }, done = 0;
            unsigned long cnt[4];
            int s;
            for (s = 0; s < 4; s++) {
                int lv = s == 1 ? SPA_UPMIX_LEVEL_OFF : s == 3 ? SPA_UPMIX_LEVEL_NORMAL : -1;
                if (lv >= 0) spa_stereo_upmix_set_level(&st, lv);
                while (done < seg[s]) {
                    size_t n = kChunk[(done / 7 + s) % 6];
                    if (n > seg[s] - done) n = seg[s] - done;
                    if (spa_stereo_upmix_process_s16(&st, in + 2 * done, n, out + 6 * done, n)) return 3;
                    done += n;
                }
                cnt[s] = g_pushes;
            }
            p_before_off = cnt[0]; p_in_bypass_start = cnt[1]; p_end_bypass = cnt[2]; p_end = cnt[3];
        }
        /* bypass window 3.5 s .. 7 s: output == input delayed by 1024 frames, L/R only */
        for (i = 3.5 * 48000; i < 7 * 48000; i++) {
            size_t k = i - 1024;
            if (out[6 * i] != in[2 * k] || out[6 * i + 1] != in[2 * k + 1]) exact = 0;
            for (ch = 2; ch < 6; ch++) if (out[6 * i + ch]) exact = 0;
        }
        for (i = 1; i < total; i++)
            for (ch = 0; ch < 6; ch++) {
                int d = abs((int)out[6 * i + ch] - (int)out[6 * (i - 1) + ch]);
                if (d > maxjump) { maxjump = d; jump_at = i; }
            }
        /* the same jump statistic of the input signal: the output must not exceed it by a click */
        {
            int inj = 0;
            for (i = 1; i < total; i++)
                for (ch = 0; ch < 2; ch++) { int d = abs((int)in[2 * i + ch] - (int)in[2 * (i - 1) + ch]); if (d > inj) inj = d; }
            size_t nan = 0;
            for (i = 0; i < sizeof(st._runtime._scene_fifo) / sizeof(float); i++) if (!isfinite(st._runtime._scene_fifo[i])) nan++;
            printf("nonfinite_fifo=%zu ", nan);
            printf("pushes_normal=%lu pushes_off_window=%lu pushes_wake=%lu bypass_exact=%d maxjump=%d at=%zu input_maxjump=%d\n",
                   p_before_off, p_in_bypass_start - p_before_off, p_end - p_end_bypass, exact, maxjump, jump_at, inj);
            printf("pushes_during_bypass=%lu\n", p_end_bypass - p_in_bypass_start);
        }
        (void)off_first; (void)sw_sched;
        return 0;
    }
    return 64;
}
