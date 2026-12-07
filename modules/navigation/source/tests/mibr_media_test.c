/* SPDX-License-Identifier: GPL-3.0-or-later
 * Host tests for the wired call / now-playing / cover code of the mibr-rgi helper.
 *   cc -std=gnu99 -Wall -Wextra -Werror -I../src/common -I../third_party \
 *      mibr_media_test.c ../src/common/mibr_media.c ../src/common/mibr_cover.c \
 *      ../src/common/mibr_rgi_wire.c ../src/common/mibr_stb_impl.c -o /tmp/mibr_media_test
 * (the stb translation unit needs -w: third-party code). tests/run_mibr_media_test.sh does this.
 */
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "mibr_cover.h"
#include "mibr_media.h"
#include "mibr_rgi_wire.h"
#define STBI_ONLY_PNG
#define STBI_ONLY_JPEG
#define STBI_NO_STDIO
#include "stb/stb_image.h"
#define STBI_WRITE_NO_STDIO
#include "stb/stb_image_write.h"

static int checks;
#define CHECK(c) do { checks++; if (!(c)) { fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #c); exit(1); } } while (0)

/* --- message builders ----------------------------------------------------------------------- */
struct buf { uint8_t d[1024]; size_t n; };

static void tlv(struct buf *b, unsigned id, const void *data, size_t n)
{
    b->d[b->n++] = (uint8_t)((n + 4) >> 8);
    b->d[b->n++] = (uint8_t)(n + 4);
    b->d[b->n++] = (uint8_t)(id >> 8);
    b->d[b->n++] = (uint8_t)id;
    memcpy(b->d + b->n, data, n);
    b->n += n;
}
static void tlv_str(struct buf *b, unsigned id, const char *s) { tlv(b, id, s, strlen(s) + 1); }
static void tlv_u8(struct buf *b, unsigned id, unsigned v) { uint8_t x = (uint8_t)v; tlv(b, id, &x, 1); }
static void tlv_u32(struct buf *b, unsigned id, unsigned v)
{
    uint8_t x[4] = {(uint8_t)(v >> 24), (uint8_t)(v >> 16), (uint8_t)(v >> 8), (uint8_t)v};
    tlv(b, id, x, 4);
}
static void tlv_u64(struct buf *b, unsigned id, uint64_t v)
{
    uint8_t x[8];
    int i;
    for (i = 0; i < 8; i++) x[i] = (uint8_t)(v >> (56 - 8 * i));
    tlv(b, id, x, 8);
}
static void msg(struct buf *m, unsigned id, const struct buf *body)
{
    m->n = 0;
    m->d[m->n++] = 0x40; m->d[m->n++] = 0x40;
    m->d[m->n++] = (uint8_t)((body->n + 6) >> 8);
    m->d[m->n++] = (uint8_t)(body->n + 6);
    m->d[m->n++] = (uint8_t)(id >> 8);
    m->d[m->n++] = (uint8_t)id;
    memcpy(m->d + m->n, body->d, body->n);
    m->n += body->n;
}

static void call_msg(struct buf *m, const char *uuid, int status, int dir, const char *num, const char *name)
{
    struct buf b = {{0}, 0};
    if (num) tlv_str(&b, MIBR_CALL_P_REMOTE_ID, num);
    if (name) tlv_str(&b, MIBR_CALL_P_DISPLAY_NAME, name);
    if (status >= 0) tlv_u8(&b, MIBR_CALL_P_STATUS, (unsigned)status);
    if (dir >= 0) tlv_u8(&b, MIBR_CALL_P_DIRECTION, (unsigned)dir);
    tlv_u8(&b, 99, 7); /* unknown parameter: skipped */
    tlv_str(&b, MIBR_CALL_P_UUID, uuid);
    msg(m, MIBR_MSG_CALL_STATE, &b);
}

static int has_line(const char *text, const char *line)
{
    size_t n = strlen(line);
    const char *p = text;
    while (p && *p) {
        if (strncmp(p, line, n) == 0 && p[n] == '\n') return 1;
        p = strchr(p, '\n');
        if (p) p++;
    }
    return 0;
}

static void test_calls(void)
{
    static struct mibr_calls s;
    struct buf m, b = {{0}, 0};
    char text[MIBR_STATE_CAP];
    size_t n;

    mibr_calls_reset(&s);
    s.gen = 5; s.seq = 1;
    /* two calls: one active incoming, one ringing outgoing */
    call_msg(&m, "AAAA-1", 4, 1, "+4911", "Anna");
    CHECK(mibr_calls_feed(&s, m.d, m.n));
    call_msg(&m, "BBBB-2", 2, 2, "+4922", "Bernd");
    CHECK(mibr_calls_feed(&s, m.d, m.n));
    call_msg(&m, "BBBB-2", 2, 2, "+4922", "Bernd");
    CHECK(!mibr_calls_feed(&s, m.d, m.n)); /* identical update: no change */
    n = mibr_calls_text(&s, text, sizeof(text));
    CHECK(n > 0 && n == strlen(text));
    CHECK(has_line(text, "calls=2"));
    CHECK(has_line(text, "c.0.id=AAAA-1") && has_line(text, "c.0.status=1") && has_line(text, "c.0.dir=0"));
    CHECK(has_line(text, "c.1.id=BBBB-2") && has_line(text, "c.1.status=3") && has_line(text, "c.1.dir=1"));
    CHECK(has_line(text, "c.0.number=+4911") && has_line(text, "c.1.name=Bernd"));
    CHECK(strcmp(text + n - 6, "end=1\n") == 0);
    /* hold, then end the second call: shown once with status 0, dropped by the next write */
    call_msg(&m, "AAAA-1", 5, -1, NULL, NULL);
    CHECK(mibr_calls_feed(&s, m.d, m.n));
    n = mibr_calls_text(&s, text, sizeof(text));
    CHECK(n && has_line(text, "c.0.status=2") && has_line(text, "c.0.name=Anna"));
    call_msg(&m, "BBBB-2", 0, -1, NULL, NULL);
    CHECK(mibr_calls_feed(&s, m.d, m.n));
    CHECK(mibr_calls_has_gone(&s));
    n = mibr_calls_text(&s, text, sizeof(text));
    CHECK(has_line(text, "calls=2") && has_line(text, "c.1.status=0"));
    mibr_calls_commit(&s);
    n = mibr_calls_text(&s, text, sizeof(text));
    CHECK(n && has_line(text, "calls=1") && !strstr(text, "BBBB-2") && !mibr_calls_has_gone(&s));
    /* disconnecting maps to 0 as well; unknown call reported disconnected is not created */
    call_msg(&m, "CCCC-3", 0, -1, NULL, NULL);
    CHECK(!mibr_calls_feed(&s, m.d, m.n));
    call_msg(&m, "AAAA-1", 6, -1, NULL, NULL);
    CHECK(mibr_calls_feed(&s, m.d, m.n) && mibr_calls_has_gone(&s));
    /* garbage: truncated TLV and a missing UUID are tolerated */
    b.n = 0; tlv_u8(&b, MIBR_CALL_P_STATUS, 4); b.d[0] = 0xFF; /* length beyond the body */
    msg(&m, MIBR_MSG_CALL_STATE, &b);
    CHECK(!mibr_calls_feed(&s, m.d, m.n));
    b.n = 0; tlv_u8(&b, MIBR_CALL_P_STATUS, 4);
    msg(&m, MIBR_MSG_CALL_STATE, &b);
    CHECK(!mibr_calls_feed(&s, m.d, m.n));
    /* session end clears everything, ack too */
    s.ack = 12;
    mibr_calls_reset(&s);
    n = mibr_calls_text(&s, text, sizeof(text));
    CHECK(has_line(text, "calls=0") && has_line(text, "signal=") && has_line(text, "operator=") &&
          !strstr(text, "ack="));
    s.ack = 42;
    n = mibr_calls_text(&s, text, sizeof(text));
    CHECK(has_line(text, "ack=42") && strcmp(text + n - 6, "end=1\n") == 0);
    CHECK(has_line(text, "v=1") && has_line(text, "src=wired") && has_line(text, "gen=5"));
}

static void test_comms(void)
{
    static struct mibr_calls s;
    struct buf m, b = {{0}, 0};
    char text[MIBR_STATE_CAP];

    mibr_calls_reset(&s);
    tlv_u8(&b, MIBR_COMM_P_SIGNAL, 4);
    tlv_u8(&b, MIBR_COMM_P_REGISTRATION, 5);
    tlv_u8(&b, MIBR_COMM_P_AIRPLANE, 1);
    tlv_str(&b, MIBR_COMM_P_CARRIER, "Tele\xC3\xA4kom\nX\r");
    tlv_str(&b, 40, "ignored");
    msg(&m, MIBR_MSG_COMMS_UPDATE, &b);
    CHECK(mibr_calls_feed(&s, m.d, m.n));
    CHECK(mibr_calls_text(&s, text, sizeof(text)));
    CHECK(has_line(text, "signal=4") && has_line(text, "reg=5") && has_line(text, "airplane=1"));
    CHECK(has_line(text, "operator=Tele\xC3\xA4kom X "));
    CHECK(!strchr(text, '\r') && has_line(text, "calls=0"));
    /* delta update: only the signal changes, the rest stays; same id decoded under the other message id */
    b.n = 0; tlv_u8(&b, MIBR_COMM_P_SIGNAL, 9);
    msg(&m, MIBR_MSG_COMMS_UPDATE_ALT, &b);
    CHECK(mibr_calls_feed(&s, m.d, m.n));
    mibr_calls_text(&s, text, sizeof(text));
    CHECK(has_line(text, "signal=5") && has_line(text, "reg=5") && has_line(text, "operator=Tele\xC3\xA4kom X "));
    /* wrong-sized values are skipped */
    b.n = 0; tlv(&b, MIBR_COMM_P_REGISTRATION, "\x00\x01", 2);
    msg(&m, MIBR_MSG_COMMS_UPDATE, &b);
    CHECK(!mibr_calls_feed(&s, m.d, m.n));
}

static void test_np(void)
{
    static struct mibr_np s;
    struct buf m, item = {{0}, 0}, pb = {{0}, 0}, b = {{0}, 0};
    char text[MIBR_STATE_CAP];

    mibr_np_reset(&s);
    s.gen = 3; s.seq = 1;
    tlv_u64(&item, MIBR_NP_M_PERSISTENT_ID, 0x1122334455667788ull);
    tlv_str(&item, MIBR_NP_M_TITLE, "Song\nA");
    tlv_u32(&item, MIBR_NP_M_DURATION_MS, 215000);
    tlv_str(&item, MIBR_NP_M_ALBUM_TITLE, "Album");
    tlv_str(&item, MIBR_NP_M_ARTIST, "Artist");
    tlv_u8(&item, MIBR_NP_M_ART_XFER_ID, 7);
    tlv_u8(&item, 77, 1); /* unknown attribute */
    tlv_u8(&pb, MIBR_NP_P_STATUS, 1);
    tlv_u32(&pb, MIBR_NP_P_ELAPSED_MS, 1200);
    tlv_str(&pb, MIBR_NP_P_APP_NAME, "Musik");
    tlv_str(&pb, MIBR_NP_P_APP_BUNDLE, "com.apple.Music");
    tlv(&b, MIBR_NP_P_MEDIA_ITEM, item.d, item.n);
    tlv(&b, 50, "x", 1); /* unknown group */
    tlv(&b, MIBR_NP_P_PLAYBACK, pb.d, pb.n);
    msg(&m, MIBR_MSG_NOW_PLAYING, &b);
    CHECK(mibr_np_feed(&s, m.d, m.n));
    CHECK(s.art_dirty && s.art_xfer_id == 7 && s.status == 1 && s.pos_ms == 1200 && s.dur_ms == 215000);
    CHECK(mibr_np_text(&s, text, sizeof(text)));
    CHECK(has_line(text, "state=playing") && has_line(text, "title=Song A") && has_line(text, "artist=Artist"));
    CHECK(has_line(text, "album=Album") && has_line(text, "app=Musik") && has_line(text, "bundle=com.apple.Music"));
    CHECK(has_line(text, "dur_ms=215000") && has_line(text, "pos_ms=1200") && has_line(text, "art="));
    /* elapsed-only update keeps everything and does not ask for a new cover */
    s.art_dirty = 0;
    pb.n = 0; b.n = 0;
    tlv_u32(&pb, MIBR_NP_P_ELAPSED_MS, 5000);
    tlv(&b, MIBR_NP_P_PLAYBACK, pb.d, pb.n);
    msg(&m, MIBR_MSG_NOW_PLAYING, &b);
    CHECK(mibr_np_feed(&s, m.d, m.n) && !s.art_dirty && s.pos_ms == 5000 && !strcmp(s.title, "Song A"));
    /* damaged nested group: ignored without touching the state */
    b.n = 0; tlv(&b, MIBR_NP_P_MEDIA_ITEM, "\x00\x40\x00\x01", 4);
    msg(&m, MIBR_MSG_NOW_PLAYING, &b);
    CHECK(!mibr_np_feed(&s, m.d, m.n));
    /* paused, new title: cover is dirty again */
    item.n = pb.n = b.n = 0;
    tlv_str(&item, MIBR_NP_M_TITLE, "Song B");
    tlv_u8(&pb, MIBR_NP_P_STATUS, 2);
    tlv(&b, MIBR_NP_P_MEDIA_ITEM, item.d, item.n);
    tlv(&b, MIBR_NP_P_PLAYBACK, pb.d, pb.n);
    msg(&m, MIBR_MSG_NOW_PLAYING, &b);
    CHECK(mibr_np_feed(&s, m.d, m.n) && s.art_dirty);
    mibr_np_text(&s, text, sizeof(text));
    CHECK(has_line(text, "state=paused") && has_line(text, "title=Song B") && has_line(text, "gen=3"));
    /* cover fields */
    strcpy(s.art, "mibr-np-cover-0badf00d.png"); strcpy(s.art_crc, "0badf00d"); s.art_w = 256; s.art_h = 250;
    strcpy(s.art_title, "Song B");
    mibr_np_text(&s, text, sizeof(text));
    CHECK(has_line(text, "art=mibr-np-cover-0badf00d.png") && has_line(text, "art_crc=0badf00d") &&
          has_line(text, "art_w=256") && has_line(text, "art_h=250") && has_line(text, "art_title=Song B"));
    /* end of session */
    mibr_np_reset(&s);
    {
        size_t n = mibr_np_text(&s, text, sizeof(text));
        CHECK(has_line(text, "state=none") && has_line(text, "title=") && has_line(text, "dur_ms=") &&
              has_line(text, "art=") && has_line(text, "art_title="));
        CHECK(strcmp(text + n - 6, "end=1\n") == 0 && !mibr_np_has_state(&s));
    }
    CHECK(s.gen == 3);
}

static void test_render_escaping(void)
{
    static struct mibr_np s;
    char text[MIBR_STATE_CAP], small[64];
    size_t i, n;

    mibr_np_reset(&s);
    memset(s.title, 'x', sizeof(s.title) - 1);
    s.title[10] = '\n'; s.title[11] = '\r'; s.title[12] = '\t';
    s.status = 1;
    n = mibr_np_text(&s, text, sizeof(text));
    CHECK(n > 0);
    /* every line is key=value, there are exactly the expected 18 lines, end=1 is last */
    {
        size_t lines = 0;
        for (i = 0; i < n; i++) if (text[i] == '\n') lines++;
        CHECK(lines == 18);
    }
    CHECK(strchr(text, '\r') == NULL && strchr(text, '\t') == NULL);
    CHECK(strcmp(text + n - 6, "end=1\n") == 0);
    CHECK(mibr_np_text(&s, small, sizeof(small)) == 0); /* does not fit: nothing half written */
    /* multi-byte character is not cut by the copy limit */
    {
        char dst[5];
        const uint8_t src[] = {'a', 'b', 0xC3, 0xA4, 'c'};
        mibr_copy_text(dst, sizeof(dst), src, sizeof(src));
        CHECK(strcmp(dst, "ab\xC3\xA4") == 0);
        mibr_copy_text(dst, 4, src, sizeof(src));
        CHECK(strcmp(dst, "ab") == 0);
    }
}

static void test_commands(void)
{
    struct mibr_cmd_line c;
    uint8_t out[128];
    size_t n;
    const char *a = "seq=1700000123 cmd=accept id=1B2C-3D\n";

    CHECK(mibr_cmd_parse(a, strlen(a), &c) && c.seq == 1700000123ul && c.cmd == MIBR_CMD_ACCEPT && !strcmp(c.id, "1B2C-3D"));
    CHECK(mibr_cmd_parse("seq=5 cmd=end id=X", 18, &c) && c.cmd == MIBR_CMD_END);
    CHECK(mibr_cmd_parse("seq=6 cmd=swap id=\n", 19, &c) && c.cmd == MIBR_CMD_SWAP && c.id[0] == 0);
    CHECK(mibr_cmd_parse("seq=7 cmd=swap\n", 15, &c) && c.cmd == MIBR_CMD_SWAP);
    CHECK(!mibr_cmd_parse("seq=x cmd=end id=A\n", 19, &c));
    CHECK(!mibr_cmd_parse("seq=8 cmd=dial id=A\n", 20, &c));
    CHECK(!mibr_cmd_parse("cmd=end id=A\n", 13, &c));
    CHECK(!mibr_cmd_parse("seq=8 id=A\n", 11, &c));
    /* end without a call id parses but cannot be sent */
    CHECK(mibr_cmd_parse("seq=8 cmd=end id=A", 14, &c) && mibr_cmd_message(&c, out, sizeof(out)) == 0);
    /* messages */
    mibr_cmd_parse(a, strlen(a), &c);
    n = mibr_cmd_message(&c, out, sizeof(out));
    CHECK(n == 6 + 5 + 4 + 8 && out[0] == 0x40 && out[1] == 0x40 && out[2] == 0 && out[3] == n);
    CHECK(out[4] == 0x41 && out[5] == 0x5B);
    CHECK(out[6] == 0 && out[7] == 5 && out[8] == 0 && out[9] == 0 && out[10] == 0); /* action 0 */
    CHECK(out[11] == 0 && out[12] == 12 && out[13] == 0 && out[14] == 1 && !strcmp((char *)out + 15, "1B2C-3D"));
    c.cmd = MIBR_CMD_END;
    CHECK(mibr_cmd_message(&c, out, sizeof(out)) == n && out[5] == 0x5C);
    c.cmd = MIBR_CMD_SWAP;
    CHECK(mibr_cmd_message(&c, out, sizeof(out)) == 6 && out[5] == 0x5D && out[3] == 6);
    c.cmd = MIBR_CMD_ACCEPT; c.id[0] = 0;
    CHECK(mibr_cmd_message(&c, out, sizeof(out)) == 0); /* accept needs the call id */
}

/* --- scanner: the log lines of 0x41xx / 0x50xx are found, other groups are not ----------------- */
struct got { unsigned ids[8]; unsigned n; };
static void on_msg(void *ctx, const uint8_t *m, size_t len)
{
    struct got *g = ctx;
    (void)len;
    if (g->n < 8) g->ids[g->n++] = (unsigned)(m[4] << 8 | m[5]);
}

static void test_scanner(void)
{
    static struct mibr_rgi_scan sc;
    struct got g = {{0}, 0};
    const char *log =
        "--?-- [msgid=6001] CTRL[40 40 00 06 60 01]\n"
        "--?-- [msgid=4155] CTRL[40 40 00 0b 41 55 00 05 00 02 04]\n"
        "--?-- [msgid=5001] CTRL[40 40 00 06\n 50 01]\n"
        "--?-- [msgid=5201] CTRL[40 40 00 06 52 01]\n";

    mibr_rgi_scan_reset(&sc);
    sc.groups = MIBR_SCAN_CALL | MIBR_SCAN_NP | MIBR_SCAN_RGI;
    mibr_rgi_scan_feed(&sc, log, strlen(log), on_msg, &g);
    CHECK(g.n == 3 && g.ids[0] == 0x4155 && g.ids[1] == 0x5001 && g.ids[2] == 0x5201);
    /* default (groups = 0) behaves as before: route guidance only */
    memset(&sc, 0, sizeof(sc));
    mibr_rgi_scan_reset(&sc);
    g.n = 0;
    mibr_rgi_scan_feed(&sc, log, strlen(log), on_msg, &g);
    CHECK(g.n == 1 && g.ids[0] == 0x5201);
}

/* --- cover ---------------------------------------------------------------------------------- */
struct vec { uint8_t *d; size_t n; };
static void vec_sink(void *ctx, void *data, int n)
{
    struct vec *v = ctx;
    v->d = realloc(v->d, v->n + (size_t)n);
    memcpy(v->d + v->n, data, (size_t)n);
    v->n += (size_t)n;
}

static void be32(uint8_t *p, uint32_t v) { p[0] = (uint8_t)(v >> 24); p[1] = (uint8_t)(v >> 16); p[2] = (uint8_t)(v >> 8); p[3] = (uint8_t)v; }

/* PNG signature, IHDR and an empty IDAT chunk header (CRCs wrong, no pixel data): enough for the
 * header scan (stb walks the chunks up to the first IDAT), not for a decode. */
static size_t fake_png_header(uint8_t *out, uint32_t w, uint32_t h)
{
    static const uint8_t sig[8] = {0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    memcpy(out, sig, 8);
    be32(out + 8, 13);
    memcpy(out + 12, "IHDR", 4);
    be32(out + 16, w);
    be32(out + 20, h);
    out[24] = 8; out[25] = 2; out[26] = 0; out[27] = 0; out[28] = 0;
    be32(out + 29, 0);
    be32(out + 33, 0);
    memcpy(out + 37, "IDAT", 4);
    be32(out + 41, 0);
    return 45;
}

static void test_cover(void)
{
    uint8_t hdr[64];
    uint8_t *png = NULL, *rgb, *px;
    size_t n, png_len = 0, i;
    unsigned w = 0, h = 0;
    int x, y, ww, hh, comp;
    struct vec v = {NULL, 0};

    CHECK(mibr_crc32("123456789", 9) == 0xCBF43926u);
    CHECK(mibr_crc32("", 0) == 0);

    /* size gate: oversize headers are rejected by the gate (the data after IHDR is missing, so a
     * decode attempt would fail with MIBR_COVER_E_DECODE instead) */
    n = fake_png_header(hdr, 4097, 100);
    CHECK(mibr_cover_gate(hdr, n, &ww, &hh) == MIBR_COVER_E_DIMS);
    CHECK(mibr_cover_convert(hdr, n, &png, &png_len, &w, &h) == MIBR_COVER_E_DIMS && png == NULL);
    n = fake_png_header(hdr, 100, 5000);
    CHECK(mibr_cover_convert(hdr, n, &png, &png_len, &w, &h) == MIBR_COVER_E_DIMS);
    n = fake_png_header(hdr, 4096, 2049);                   /* 8,392,704 px */
    CHECK(mibr_cover_convert(hdr, n, &png, &png_len, &w, &h) == MIBR_COVER_E_PIXELS);
    n = fake_png_header(hdr, 4096, 1953);                   /* 7,999,488 px: passes the gate ... */
    CHECK(mibr_cover_gate(hdr, n, &ww, &hh) == 0 && ww == 4096 && hh == 1953);
    CHECK(mibr_cover_convert(hdr, n, &png, &png_len, &w, &h) == MIBR_COVER_E_DECODE); /* ... then fails to decode */
    n = fake_png_header(hdr, 0, 10);
    CHECK(mibr_cover_gate(hdr, n, &ww, &hh) != 0);
    CHECK(mibr_cover_gate(hdr, 0, &ww, &hh) == MIBR_COVER_E_SIZE);
    CHECK(mibr_cover_gate((const uint8_t *)"GIF89a\x01\x00\x01\x00", 10, &ww, &hh) == MIBR_COVER_E_FORMAT);
    {
        uint8_t *big = calloc(MIBR_COVER_MAX_BYTES + 1, 1);
        n = fake_png_header(big, 10, 10);
        CHECK(mibr_cover_gate(big, MIBR_COVER_MAX_BYTES + 1, &ww, &hh) == MIBR_COVER_E_SIZE);
        CHECK(mibr_cover_gate(big, n, &ww, &hh) == 0);
        free(big);
    }

    /* JPEG fixture 600x300 (horizontal red ramp, solid blue channel) -> 256x128 PNG */
    rgb = malloc(600 * 300 * 3);
    for (y = 0; y < 300; y++)
        for (x = 0; x < 600; x++) {
            rgb[(y * 600 + x) * 3 + 0] = (uint8_t)(x * 255 / 599);
            rgb[(y * 600 + x) * 3 + 1] = 0;
            rgb[(y * 600 + x) * 3 + 2] = 200;
        }
    CHECK(stbi_write_jpg_to_func(vec_sink, &v, 600, 300, 3, rgb, 95));
    CHECK(v.n > 100 && v.d[0] == 0xFF && v.d[1] == 0xD8);
    CHECK(mibr_cover_gate(v.d, v.n, &ww, &hh) == 0 && ww == 600 && hh == 300);
    CHECK(mibr_cover_convert(v.d, v.n, &png, &png_len, &w, &h) == 0);
    CHECK(w == 256 && h == 128 && png && png_len > 8 && memcmp(png, "\x89PNG", 4) == 0);
    px = stbi_load_from_memory(png, (int)png_len, &ww, &hh, &comp, 3); /* round trip */
    CHECK(px && ww == 256 && hh == 128);
    CHECK(px[(64 * 256 + 0) * 3] < 20 && px[(64 * 256 + 255) * 3] > 235); /* ramp survived */
    CHECK(px[(64 * 256 + 128) * 3 + 2] > 190 && px[(64 * 256 + 128) * 3 + 2] < 210);
    stbi_image_free(px);
    free(png);
    free(v.d);
    free(rgb);

    /* PNG fixture 8x6 RGBA stays 8x6 (never enlarged), alpha kept, pixels exact */
    {
        uint8_t src[8 * 6 * 4], *enc, *dec;
        struct vec pv = {NULL, 0};
        int len;
        for (i = 0; i < sizeof(src); i += 4) { src[i] = (uint8_t)i; src[i + 1] = 9; src[i + 2] = 99; src[i + 3] = (uint8_t)(i % 251 + 1); }
        CHECK(stbi_write_png_to_func(vec_sink, &pv, 8, 6, 4, src, 8 * 4));
        enc = pv.d; len = (int)pv.n;
        CHECK(enc && len > 0);
        CHECK(mibr_cover_convert(enc, (size_t)len, &png, &png_len, &w, &h) == 0 && w == 8 && h == 6);
        dec = stbi_load_from_memory(png, (int)png_len, &ww, &hh, &comp, 4);
        CHECK(dec && ww == 8 && hh == 6 && memcmp(dec, src, sizeof(src)) == 0);
        stbi_image_free(dec);
        free(png);
        free(enc);
    }
    /* tall image: 100x1000 -> 25x256 */
    {
        uint8_t *src = calloc(100 * 1000 * 3, 1), *enc;
        struct vec pv = {NULL, 0};
        int len;
        CHECK(stbi_write_png_to_func(vec_sink, &pv, 100, 1000, 3, src, 300));
        enc = pv.d; len = (int)pv.n;
        CHECK(mibr_cover_convert(enc, (size_t)len, &png, &png_len, &w, &h) == 0 && w == 25 && h == 256);
        free(png); free(enc); free(src);
    }
    /* damaged data behind a valid header */
    {
        uint8_t junk[200];
        n = fake_png_header(junk, 10, 10);
        memset(junk + n, 0x55, sizeof(junk) - n);
        CHECK(mibr_cover_convert(junk, sizeof(junk), &png, &png_len, &w, &h) == MIBR_COVER_E_DECODE);
    }
}

int main(void)
{
    test_calls();
    test_comms();
    test_np();
    test_render_escaping();
    test_commands();
    test_scanner();
    test_cover();
    printf("mibr_media_test: %d checks passed\n", checks);
    return 0;
}
