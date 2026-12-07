/* SPDX-License-Identifier: GPL-3.0-or-later
 * Host tests for the wired call / now-playing (PPS objects) / cover code of the mibr-rgi helper.
 *   cc -std=gnu99 -Wall -Wextra -Werror -I../src/common -I../third_party \
 *      mibr_media_test.c ../src/common/mibr_media.c ../src/common/mibr_cover.c \
 *      ../src/common/mibr_stb_impl.c -o /tmp/mibr_media_test
 * (the stb translation unit needs -w: third-party code). tests/run_mibr_media_test.sh does this.
 */
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "mibr_cover.h"
#include "mibr_media.h"
#define STBI_ONLY_PNG
#define STBI_ONLY_JPEG
#define STBI_NO_STDIO
#include "stb/stb_image.h"
#define STBI_WRITE_NO_STDIO
#include "stb/stb_image_write.h"

static int checks;
#define CHECK(c) do { checks++; if (!(c)) { fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #c); exit(1); } } while (0)

/* --- PPS objects ---------------------------------------------------------------------------- */
static const char NP_OBJ[] =
    "[n]@nowplaying\n"
    "MediaItemAlbumTitle::Toll of Honor\n"
    "MediaItemArtist::David Weber\n"
    "MediaItemArtworkFileTransferIdentifier::130\n"
    "MediaItemArtworkSize::168518\n"
    "MediaItemComposer::Someone\n"
    "MediaItemPlaybackDurationInMilliseconds::3153000\n"
    "MediaItemTitle::Chapter 37\n"
    "PlaybackAppBundleID::com.audible.iphone\n"
    "PlaybackAppName::Audible\n"
    "PlaybackElapsedTimeInMilliseconds::216000\n"
    "PlaybackQueueIndex::4\n"
    "PlaybackStatus::Paused\n";

static const char TEL_RING[] =
    "[n]@telephony\n"
    "CallStateCallerName::Anna\n"
    "CallStateDirection::Incoming\n"
    "CallStatePhoneNumber::+4911\n"
    "CallStateStatus::Connecting\n"
    "MobileOperator::Telekom.de\n"
    "TelephonyAirplaneModeStatus::0\n"
    "TelephonyRegistrationStatus::Registered Home\n"
    "TelephonySignalStrength::3 bars\n"
    "TelephonyTTYStatus::0\n"
    "UniqueCallID::49C1CD1C-0001\n";

struct kv { char k[8][64], v[8][64]; int n; };
static void kv_cb(void *ctx, const char *k, const char *v)
{
    struct kv *x = ctx;
    if (x->n < 8) { strcpy(x->k[x->n], k); strcpy(x->v[x->n], v); x->n++; }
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

static void test_pps_parser(void)
{
    struct kv x = {{{0}}, {{0}}, 0};
    const char *crlf = "[1]@x\r\nA::b\r\n\r\nno colons\r\nOne:colon\r\nC::d::e\r\n:: \r\n::novalue\r\nE::\r\n";
    struct mibr_tel t;
    static struct mibr_np s;

    mibr_pps_parse(crlf, strlen(crlf), kv_cb, &x);
    CHECK(x.n == 3);
    CHECK(!strcmp(x.k[0], "A") && !strcmp(x.v[0], "b"));
    CHECK(!strcmp(x.k[1], "C") && !strcmp(x.v[1], "d::e")); /* value keeps further colons */
    CHECK(!strcmp(x.k[2], "E") && !strcmp(x.v[2], ""));
    /* last line without newline, empty text, missing file = empty text */
    x.n = 0;
    mibr_pps_parse("K::v", 4, kv_cb, &x);
    CHECK(x.n == 1 && !strcmp(x.v[0], "v"));
    mibr_pps_parse("", 0, kv_cb, &x);
    CHECK(x.n == 1);
    /* telephony: sample object incl. unknown keys */
    mibr_tel_parse(TEL_RING, sizeof(TEL_RING) - 1, &t);
    CHECK(!strcmp(t.id, "49C1CD1C-0001") && !strcmp(t.status, "Connecting") && !strcmp(t.dir, "Incoming"));
    CHECK(!strcmp(t.number, "+4911") && !strcmp(t.name, "Anna") && !strcmp(t.op, "Telekom.de"));
    CHECK(!strcmp(t.signal, "3 bars") && !strcmp(t.reg, "Registered Home") && !strcmp(t.airplane, "0"));
    /* case-insensitive keys, CRLF, control characters in values */
    {
        const char *o = "[n]@t\r\nuniquecallid::ID1\r\ncallstatecallername::A\tB\r\nCallStateStatus::active\r\n";
        mibr_tel_parse(o, strlen(o), &t);
        CHECK(!strcmp(t.id, "ID1") && !strcmp(t.name, "A B") && !strcmp(t.status, "active"));
    }
    {   /* a name longer than the field is cut inside the field, not in a UTF-8 character */
        char o[400] = "CallStateCallerName::";
        size_t i;
        for (i = strlen(o); i < 300; i += 2) { o[i] = (char)0xC3; o[i + 1] = (char)0xA4; }
        o[i] = 0;
        mibr_tel_parse(o, strlen(o), &t);
        CHECK(strlen(t.name) < MIBR_TEXT_MAX && strlen(t.name) % 2 == 0 && (unsigned char)t.name[0] == 0xC3);
    }
    /* now playing: parse + merge */
    mibr_np_reset(&s);
    CHECK(mibr_np_update(&s, NP_OBJ, sizeof(NP_OBJ) - 1));
    CHECK(!strcmp(s.title, "Chapter 37") && !strcmp(s.artist, "David Weber") && !strcmp(s.album, "Toll of Honor"));
    CHECK(!strcmp(s.app, "Audible") && !strcmp(s.bundle, "com.audible.iphone"));
    CHECK(s.status == 2 && s.dur_ms == 3153000 && s.pos_ms == 216000 && s.art_xfer_id == 130 && s.art_size == 168518);
    CHECK(s.art_dirty);
}

static void test_mappings(void)
{
    CHECK(mibr_map_call_status("Disconnected") == 0 && mibr_map_call_status("disconnecting") == 0);
    CHECK(mibr_map_call_status("Sending") == 3 && mibr_map_call_status("RINGING") == 3 &&
          mibr_map_call_status("Connecting") == 3);
    CHECK(mibr_map_call_status("Active") == 1 && mibr_map_call_status("Held") == 2);
    CHECK(mibr_map_call_status("") == -1 && mibr_map_call_status("Whatever") == -1);
    CHECK(mibr_map_call_dir("Incoming") == 0 && mibr_map_call_dir("outgoing") == 1 &&
          mibr_map_call_dir("") == 2 && mibr_map_call_dir("Unknown") == 2);
    CHECK(mibr_map_signal("3 bars") == 3 && mibr_map_signal("1 bar") == 1 && mibr_map_signal("0 bars") == 0 &&
          mibr_map_signal("5 BARS") == 5);
    CHECK(mibr_map_signal("6 bars") == -1 && mibr_map_signal("") == -1 && mibr_map_signal("3") == -1 &&
          mibr_map_signal("x bars") == -1 && mibr_map_signal("3 stars") == -1);
    CHECK(mibr_map_registration("Registered Home") == 4 && mibr_map_registration("registered roaming") == 5);
    CHECK(mibr_map_registration("Searching") == 2 && mibr_map_registration("Denied") == 3 &&
          mibr_map_registration("Emergency Only") == 6);
    CHECK(mibr_map_registration("Not Registered") == 1 && mibr_map_registration("NotRegistered") == 1);
    CHECK(mibr_map_registration("") == 0 && mibr_map_registration("Unknown") == 0);
    CHECK(mibr_map_airplane("1") == 1 && mibr_map_airplane("TRUE") == 1 && mibr_map_airplane("0") == 0 &&
          mibr_map_airplane("") == 0);
}

static void tel_of(struct mibr_tel *t, const char *id, const char *status, const char *dir)
{
    memset(t, 0, sizeof(*t));
    strcpy(t->id, id); strcpy(t->status, status); strcpy(t->dir, dir);
    strcpy(t->number, "+4911"); strcpy(t->name, "Anna");
    strcpy(t->signal, "4 bars"); strcpy(t->reg, "Registered Home"); strcpy(t->op, "Telekom.de");
}

static void test_calls(void)
{
    static struct mibr_calls s;
    struct mibr_tel t;
    char text[MIBR_STATE_CAP];
    size_t n;

    mibr_calls_reset(&s);
    s.gen = 5; s.seq = 1;
    /* object from the unit: ringing incoming call */
    mibr_tel_parse(TEL_RING, sizeof(TEL_RING) - 1, &t);
    CHECK(mibr_calls_update(&s, &t));
    CHECK(!mibr_calls_update(&s, &t)); /* identical object: no change */
    n = mibr_calls_text(&s, text, sizeof(text));
    CHECK(n > 0 && n == strlen(text) && strcmp(text + n - 6, "end=1\n") == 0);
    CHECK(has_line(text, "v=1") && has_line(text, "src=wired") && has_line(text, "gen=5") && has_line(text, "calls=1"));
    CHECK(has_line(text, "c.0.id=49C1CD1C-0001") && has_line(text, "c.0.status=3") && has_line(text, "c.0.dir=0"));
    CHECK(has_line(text, "c.0.number=+4911") && has_line(text, "c.0.name=Anna"));
    CHECK(has_line(text, "operator=Telekom.de") && has_line(text, "signal=3") && has_line(text, "reg=4") &&
          has_line(text, "airplane=0"));
    /* active, then held */
    strcpy(t.status, "Active");
    CHECK(mibr_calls_update(&s, &t));
    mibr_calls_text(&s, text, sizeof(text));
    CHECK(has_line(text, "calls=1") && has_line(text, "c.0.status=1"));
    strcpy(t.status, "Held");
    CHECK(mibr_calls_update(&s, &t));
    mibr_calls_text(&s, text, sizeof(text));
    CHECK(has_line(text, "c.0.status=2"));
    /* Disconnected: emitted once with status 0, then dropped */
    strcpy(t.status, "Disconnected");
    CHECK(mibr_calls_update(&s, &t) && mibr_calls_has_gone(&s));
    mibr_calls_text(&s, text, sizeof(text));
    CHECK(has_line(text, "calls=1") && has_line(text, "c.0.status=0") && has_line(text, "c.0.name=Anna"));
    CHECK(!mibr_calls_update(&s, &t)); /* still Disconnected: not a new emission */
    mibr_calls_commit(&s);
    mibr_calls_text(&s, text, sizeof(text));
    CHECK(has_line(text, "calls=0") && !mibr_calls_has_gone(&s));
    CHECK(!mibr_calls_update(&s, &t)); /* Disconnected call that was never shown or was dropped: not created */
    /* a call whose id vanishes (empty status, empty id, missing object) is emitted once with 0 */
    tel_of(&t, "ID-A", "Active", "Outgoing");
    CHECK(mibr_calls_update(&s, &t));
    mibr_calls_text(&s, text, sizeof(text));
    CHECK(has_line(text, "c.0.dir=1"));
    strcpy(t.status, "");
    CHECK(mibr_calls_update(&s, &t) && mibr_calls_has_gone(&s));
    mibr_calls_text(&s, text, sizeof(text));
    CHECK(has_line(text, "c.0.status=0"));
    mibr_calls_commit(&s);
    tel_of(&t, "ID-B", "Ringing", "");
    CHECK(mibr_calls_update(&s, &t));
    mibr_calls_text(&s, text, sizeof(text));
    CHECK(has_line(text, "c.0.dir=2") && has_line(text, "c.0.status=3"));
    t.id[0] = 0; /* no UniqueCallID: no call */
    CHECK(mibr_calls_update(&s, &t) && mibr_calls_has_gone(&s));
    mibr_calls_commit(&s);
    mibr_calls_text(&s, text, sizeof(text));
    CHECK(has_line(text, "calls=0") && has_line(text, "operator=Telekom.de"));
    /* new call id replaces the old one: old one once with 0, new one visible */
    tel_of(&t, "ID-C", "Active", "Incoming");
    mibr_calls_update(&s, &t);
    tel_of(&t, "ID-D", "Active", "Incoming");
    CHECK(mibr_calls_update(&s, &t));
    mibr_calls_text(&s, text, sizeof(text));
    CHECK(has_line(text, "calls=2") && has_line(text, "c.0.id=ID-C") && has_line(text, "c.0.status=0") &&
          has_line(text, "c.1.id=ID-D") && has_line(text, "c.1.status=1"));
    mibr_calls_commit(&s);
    /* object missing: no session, call emitted once with 0, network cleared */
    CHECK(mibr_calls_update(&s, NULL) && mibr_calls_has_gone(&s));
    mibr_calls_text(&s, text, sizeof(text));
    CHECK(has_line(text, "calls=1") && has_line(text, "c.0.status=0") && has_line(text, "operator=") &&
          has_line(text, "signal=") && has_line(text, "reg=0"));
    mibr_calls_commit(&s);
    CHECK(!mibr_calls_update(&s, NULL));
    /* signal without "bars": empty */
    tel_of(&t, "ID-E", "Active", "Incoming");
    strcpy(t.signal, "good");
    mibr_calls_update(&s, &t);
    mibr_calls_text(&s, text, sizeof(text));
    CHECK(has_line(text, "signal="));
    /* ack */
    s.ack = 42;
    n = mibr_calls_text(&s, text, sizeof(text));
    CHECK(has_line(text, "ack=42") && strcmp(text + n - 6, "end=1\n") == 0);
    mibr_calls_reset(&s);
    mibr_calls_text(&s, text, sizeof(text));
    CHECK(has_line(text, "calls=0") && !strstr(text, "ack="));
    CHECK(!strchr(text, '\r'));
}

static void test_np(void)
{
    static struct mibr_np s;
    char text[MIBR_STATE_CAP], o[1024];

    mibr_np_reset(&s);
    s.gen = 3; s.seq = 1;
    CHECK(mibr_np_update(&s, NP_OBJ, sizeof(NP_OBJ) - 1));
    CHECK(mibr_np_text(&s, text, sizeof(text)));
    CHECK(has_line(text, "state=paused") && has_line(text, "title=Chapter 37") && has_line(text, "artist=David Weber"));
    CHECK(has_line(text, "album=Toll of Honor") && has_line(text, "app=Audible") &&
          has_line(text, "bundle=com.audible.iphone") && has_line(text, "dur_ms=3153000") &&
          has_line(text, "pos_ms=216000") && has_line(text, "src=wired") && has_line(text, "gen=3"));
    /* playback status values */
#define ST(v, want) do { snprintf(o, sizeof(o), "PlaybackStatus::%s\n", v); mibr_np_update(&s, o, strlen(o)); CHECK(s.status == (want)); } while (0)
    ST("Playing", 1); ST("Paused", 2); ST("Stopped", 0); ST("SeekForward", 1); ST("SeekBackward", 1);
    ST("Other", 1); ST("", 0);
#undef ST
    /* an object with CRLF and no artwork keys: dur/pos unknown, no cover request */
    mibr_np_reset(&s);
    {
        const char *x = "[1]@np\r\nMediaItemTitle::T\r\nPlaybackStatus::Playing\r\n";
        CHECK(mibr_np_update(&s, x, strlen(x)) && s.status == 1 && s.dur_ms == -1 && s.pos_ms == -1 &&
              s.art_xfer_id == -1 && !s.art_dirty);
        mibr_np_text(&s, text, sizeof(text));
        CHECK(has_line(text, "dur_ms=") && has_line(text, "pos_ms=") && has_line(text, "state=playing"));
    }
    /* end of session */
    mibr_np_reset(&s);
    {
        size_t n = mibr_np_text(&s, text, sizeof(text));
        CHECK(has_line(text, "state=none") && has_line(text, "title=") && has_line(text, "art_title="));
        CHECK(strcmp(text + n - 6, "end=1\n") == 0 && !mibr_np_has_state(&s) && s.gen == 3);
    }
    /* cover fields */
    mibr_np_update(&s, NP_OBJ, sizeof(NP_OBJ) - 1);
    strcpy(s.art, "mibr-np-cover-0badf00d.png"); strcpy(s.art_crc, "0badf00d"); s.art_w = 256; s.art_h = 250;
    strcpy(s.art_title, "Chapter 37");
    mibr_np_text(&s, text, sizeof(text));
    CHECK(has_line(text, "art=mibr-np-cover-0badf00d.png") && has_line(text, "art_crc=0badf00d") &&
          has_line(text, "art_w=256") && has_line(text, "art_h=250") && has_line(text, "art_title=Chapter 37"));
}

/* Cover refetch trigger: identifier non-empty and (identifier, title or album changed). */
static void test_cover_trigger(void)
{
    static struct mibr_np s;
    char o[512];
    const char *fmt = "MediaItemTitle::%s\nMediaItemAlbumTitle::%s\nMediaItemArtworkFileTransferIdentifier::%s\n"
                      "MediaItemArtworkSize::1000\nPlaybackElapsedTimeInMilliseconds::%s\nPlaybackStatus::Playing\n";
#define FEED(t, a, id, pos) do { snprintf(o, sizeof(o), fmt, t, a, id, pos); mibr_np_update(&s, o, strlen(o)); } while (0)

    mibr_np_reset(&s);
    FEED("T1", "A1", "130", "0");
    CHECK(s.art_dirty && s.art_xfer_id == 130);
    s.art_dirty = 0;
    FEED("T1", "A1", "130", "5000"); /* only the position moved */
    CHECK(!s.art_dirty);
    FEED("T2", "A1", "130", "0");    /* same transfer id reused for the next track */
    CHECK(s.art_dirty);
    s.art_dirty = 0;
    FEED("T2", "A2", "130", "0");    /* album changed */
    CHECK(s.art_dirty);
    s.art_dirty = 0;
    FEED("T2", "A2", "131", "0");    /* identifier changed */
    CHECK(s.art_dirty && s.art_xfer_id == 131);
    s.art_dirty = 0;
    FEED("T3", "A2", "", "0");       /* title changed but no artwork: nothing to fetch */
    CHECK(!s.art_dirty && s.art_xfer_id == -1);
    FEED("T3", "A2", "131", "0");    /* identifier appears */
    CHECK(s.art_dirty);
    s.art_dirty = 0;
    FEED("T3", "A2", "12x", "0");    /* not a number: no artwork */
    CHECK(!s.art_dirty && s.art_xfer_id == -1);
    snprintf(o, sizeof(o), "MediaItemArtworkFileTransferIdentifier::7\nMediaItemArtworkSize::900000\n");
    mibr_np_update(&s, o, strlen(o));
    CHECK(s.art_size == 900000 && s.art_dirty); /* the helper rejects sizes above the limit before fetching */
#undef FEED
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
    test_pps_parser();
    test_mappings();
    test_calls();
    test_np();
    test_cover_trigger();
    test_render_escaping();
    test_commands();
    test_cover();
    printf("mibr_media_test: %d checks passed\n", checks);
    return 0;
}
