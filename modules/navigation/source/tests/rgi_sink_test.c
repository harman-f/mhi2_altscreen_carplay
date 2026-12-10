/* SPDX-License-Identifier: GPL-3.0-or-later
 * Host test for the wireless route guidance sink reader and its path into the guidance snapshot.
 *   cc -std=gnu99 -Wall -Wextra -Werror -Wno-unused-function -DENABLE_LOGGING=0 -I../src/common -I../third_party/luka-rgd \
 *      -I../third_party/luka-rgd/framework rgi_sink_test.c ../src/common/mibr_rgi_sink.c \
 *      ../src/common/mibr_rgi_guidance.c ../third_party/luka-rgd/routeguidance/rgd_tlv.c -o rgi_sink_test
 */
#include <stdio.h>
#include <string.h>

#include "mibr_rgi_guidance.h"
#include "mibr_rgi_sink.h"
#include "routeguidance/rgd_tlv.h"

static int failures;
#define CHECK(c) do { if (!(c)) { printf("FAIL line %d: %s\n", __LINE__, #c); failures++; } } while (0)

static size_t tlv(uint8_t *p, unsigned id, const void *v, size_t n)
{
    p[0] = (uint8_t)((n + 4) >> 8);
    p[1] = (uint8_t)(n + 4);
    p[2] = (uint8_t)(id >> 8);
    p[3] = (uint8_t)id;
    memcpy(p + 4, v, n);
    return n + 4;
}

static size_t tlv_u8(uint8_t *p, unsigned id, unsigned v)
{
    uint8_t b = (uint8_t)v;
    return tlv(p, id, &b, 1);
}

static size_t tlv_u32(uint8_t *p, unsigned id, uint32_t v)
{
    uint8_t b[4] = {(uint8_t)(v >> 24), (uint8_t)(v >> 16), (uint8_t)(v >> 8), (uint8_t)v};
    return tlv(p, id, b, 4);
}

static size_t finish(uint8_t *m, unsigned id, size_t n)
{
    m[0] = m[1] = 0x40;
    m[2] = (uint8_t)(n >> 8);
    m[3] = (uint8_t)n;
    m[4] = (uint8_t)(id >> 8);
    m[5] = (uint8_t)id;
    return n;
}

/* 0x5201: state 2 (active), maneuver state 1, road, destination, distances. */
static size_t build_update(uint8_t *m, const char *road)
{
    size_t n = 6;

    n += tlv_u8(m + n, 1, 2);
    n += tlv_u8(m + n, 2, 1);
    n += tlv(m + n, 3, road, strlen(road) + 1);
    n += tlv(m + n, 4, "Home", 5);
    n += tlv_u32(m + n, 7, 12345);
    n += tlv_u32(m + n, 10, 250);
    return finish(m, 0x5201, n);
}

static size_t build_ctrl(uint8_t *m, unsigned id)
{
    size_t n = 6;

    n += tlv(m + n, 0, "\x00\x10", 2);
    return finish(m, id, n);
}

static size_t build_frame(uint8_t *f, const uint8_t *msg, size_t len)
{
    unsigned id = (unsigned)(msg[4] << 8 | msg[5]);

    memcpy(f, "RGD1", 4);
    f[4] = (uint8_t)(id >> 8);
    f[5] = (uint8_t)id;
    f[6] = f[7] = 0;
    f[8] = (uint8_t)(len >> 8);
    f[9] = (uint8_t)len;
    memcpy(f + 10, msg, len);
    return 10 + len;
}

struct seen {
    unsigned n, ids[16];
    uint8_t last[512];
    size_t last_len;
    struct mibr_rgi_guidance g;
};

static void on_frame(void *ctx, unsigned id, const uint8_t *msg, size_t len)
{
    struct seen *s = ctx;

    if (s->n < 16) {
        s->ids[s->n] = id;
    }
    s->n++;
    s->last_len = len < sizeof(s->last) ? len : sizeof(s->last);
    memcpy(s->last, msg, s->last_len);
    if (id == 0x5200 || id == 0x5203) {
        mibr_rgi_guidance_reset(&s->g);
    } else if (id == 0x5201) {
        rgd_update_t u;

        if (rgd_parse_update(msg, len, &u)) {
            mibr_rgi_guidance_update(&s->g, &u);
        }
    }
}

static struct mibr_rgi_sink_reader rd;

static void test_frames_any_chunking(void)
{
    uint8_t m1[256], m2[64], m3[64], stream[1024];
    size_t n1 = build_update(m1, "A1"), n2 = build_ctrl(m2, 0x5200), n3 = build_ctrl(m3, 0x5203), t = 0, chunk;

    t += build_frame(stream + t, m2, n2);
    t += build_frame(stream + t, m1, n1);
    t += build_frame(stream + t, m3, n3);
    for (chunk = 1; chunk <= t; chunk += (chunk < 12 ? 1 : 37)) {
        struct seen s;
        size_t i;

        memset(&s, 0, sizeof(s));
        mibr_rgi_sink_reset(&rd);
        for (i = 0; i < t; i += chunk) {
            mibr_rgi_sink_feed(&rd, stream + i, t - i < chunk ? t - i : chunk, on_frame, &s);
        }
        CHECK(s.n == 3);
        CHECK(s.ids[0] == 0x5200 && s.ids[1] == 0x5201 && s.ids[2] == 0x5203);
        CHECK(s.last_len == n3 && memcmp(s.last, m3, n3) == 0);
    }
}

static void test_resync_and_invalid(void)
{
    uint8_t m1[256], bad[256], stream[2048];
    size_t n1 = build_update(m1, "Road"), t = 0;
    struct seen s;

    memset(&s, 0, sizeof(s));
    mibr_rgi_sink_reset(&rd);
    /* garbage, then the tail of a restarted file (half a frame), then a valid frame */
    memcpy(stream + t, "\x01\x02RG", 4);
    t += 4;
    t += build_frame(stream + t, m1, n1) - 20; /* cut frame: header + part of payload */
    t += build_frame(stream + t, m1, n1);
    /* frame whose inner length disagrees: skipped */
    memcpy(bad, m1, n1);
    bad[3] ^= 1;
    t += build_frame(stream + t, bad, n1);
    /* unknown msgid */
    memcpy(bad, m1, n1);
    bad[4] = 0x50;
    t += build_frame(stream + t, bad, n1);
    t += build_frame(stream + t, m1, n1);
    mibr_rgi_sink_feed(&rd, stream, t, on_frame, &s);
    CHECK(s.n >= 2); /* the good frames after the damage are found, the damaged ones never reach the callback */
    CHECK(s.last_len == n1 && memcmp(s.last, m1, n1) == 0);
    {
        unsigned i;
        for (i = 0; i < s.n && i < 16; i++) {
            CHECK(s.ids[i] == 0x5201);
        }
    }
}

static void test_to_snapshot(void)
{
    uint8_t m0[64], m1[256], stream[1024];
    size_t n0 = build_ctrl(m0, 0x5200), n1 = build_update(m1, "Hauptstrasse"), t = 0;
    static char text[4096];
    struct seen s;

    memset(&s, 0, sizeof(s));
    mibr_rgi_sink_reset(&rd);
    t += build_frame(stream + t, m0, n0);
    t += build_frame(stream + t, m1, n1);
    mibr_rgi_sink_feed(&rd, stream, t, on_frame, &s);
    CHECK(mibr_rgi_guidance_text(&s.g, 1, 7, text, sizeof(text)) > 0);
    CHECK(strncmp(text, "MIBR_RGI/1\n", 11) == 0);
    CHECK(strstr(text, "receiving=1\n") != NULL);
    CHECK(strstr(text, "road=Hauptstrasse\n") != NULL);
    CHECK(strstr(text, "dest=Home\n") != NULL);
    CHECK(strstr(text, "dist_rem=12345\n") != NULL);
    printf("%s", text);
    /* the stop marker clears the state */
    {
        uint8_t m3[64], f[80];
        size_t n3 = build_ctrl(m3, 0x5203), fn = build_frame(f, m3, n3);

        mibr_rgi_sink_feed(&rd, f, fn, on_frame, &s);
        CHECK(mibr_rgi_guidance_text(&s.g, 0, 8, text, sizeof(text)) > 0);
        CHECK(strstr(text, "road=Hauptstrasse") == NULL);
    }
}

int main(void)
{
    test_frames_any_chunking();
    test_resync_and_invalid();
    test_to_snapshot();
    printf(failures ? "FAILED %d\n" : "rgi_sink_test OK\n", failures);
    return failures != 0;
}
