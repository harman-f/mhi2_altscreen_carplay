/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "mibr_media.h"

#include <stdarg.h>
#include <stdio.h>
#include <string.h>

/* Plain loop: the compiler turns memcmp equality tests into bcmp, which the target libc need not offer. */
static int bytes_differ(const void *a, const void *b, size_t n)
{
    const uint8_t *x = a, *y = b;
    size_t i;

    for (i = 0; i < n; i++) {
        if (x[i] != y[i]) {
            return 1;
        }
    }
    return 0;
}

/* --- TLV walking --------------------------------------------------------------------------- */
int mibr_tlv_next(const uint8_t *body, size_t len, size_t *off, unsigned *id, const uint8_t **data,
                  size_t *dlen)
{
    size_t o = *off, plen;

    if (o >= len) {
        return 0;
    }
    if (len - o < 4) {
        return -1;
    }
    plen = (size_t)(body[o] << 8 | body[o + 1]);
    if (plen < 4 || plen > len - o) {
        return -1;
    }
    *id = (unsigned)(body[o + 2] << 8 | body[o + 3]);
    *data = body + o + 4;
    *dlen = plen - 4;
    *off = o + plen;
    return 1;
}

int mibr_msg_body(const uint8_t *msg, size_t len, unsigned *id, const uint8_t **body, size_t *blen)
{
    size_t total;

    if (len < 6 || msg[0] != 0x40 || msg[1] != 0x40) {
        return 0;
    }
    total = (size_t)(msg[2] << 8 | msg[3]);
    if (total < 6 || total > len) {
        return 0;
    }
    *id = (unsigned)(msg[4] << 8 | msg[5]);
    *body = msg + 6;
    *blen = total - 6;
    return 1;
}

size_t mibr_copy_text(char *dst, size_t cap, const uint8_t *src, size_t len)
{
    size_t n, i;

    if (!cap) {
        return 0;
    }
    n = len;
    while (n > 0 && src[n - 1] == 0) {
        n--; /* iAP2 strings carry a terminating NUL */
    }
    for (i = 0; i < n; i++) {
        if (src[i] == 0) {
            n = i;
            break;
        }
    }
    if (n > cap - 1) {
        n = cap - 1;
        while (n > 0 && (src[n] & 0xC0) == 0x80) {
            n--; /* do not cut a multi-byte character */
        }
    }
    for (i = 0; i < n; i++) {
        uint8_t c = src[i];

        dst[i] = (char)((c < 0x20 || c == 0x7f) ? ' ' : c);
    }
    memset(dst + n, 0, cap - n);
    return n;
}

/* Unsigned big-endian value of 1..8 bytes; 0 if the length is not usable. */
static int be_value(const uint8_t *d, size_t n, uint64_t *v)
{
    size_t i;

    if (n < 1 || n > 8) {
        return 0;
    }
    *v = 0;
    for (i = 0; i < n; i++) {
        *v = *v << 8 | d[i];
    }
    return 1;
}

/* --- calls ---------------------------------------------------------------------------------- */
void mibr_calls_reset(struct mibr_calls *s)
{
    memset(s->c, 0, sizeof(s->c));
    memset(s->op, 0, sizeof(s->op));
    s->signal = -1;
    s->reg = 0;
    s->airplane = 0;
    s->ack = -1;
}

static struct mibr_call *call_find(struct mibr_calls *s, const char *id, int create)
{
    unsigned i;
    struct mibr_call *free_slot = NULL, *gone_slot = NULL;

    for (i = 0; i < MIBR_CALLS_MAX; i++) {
        if (s->c[i].used && strcmp(s->c[i].id, id) == 0) {
            return &s->c[i];
        }
        if (!s->c[i].used && !free_slot) {
            free_slot = &s->c[i];
        }
        if (s->c[i].used && s->c[i].gone && !gone_slot) {
            gone_slot = &s->c[i];
        }
    }
    if (!create) {
        return NULL;
    }
    if (!free_slot) {
        free_slot = gone_slot;
    }
    if (free_slot) {
        memset(free_slot, 0, sizeof(*free_slot));
        free_slot->used = 1;
        free_slot->dir = 2;
        memcpy(free_slot->id, id, strlen(id) + 1);
    }
    return free_slot;
}

static int map_call_status(unsigned st)
{
    switch (st) {
    case 1: case 2: case 3: return 3; /* sending, ringing, connecting */
    case 4: return 1;                 /* active */
    case 5: return 2;                 /* held */
    default: return 0;                /* disconnected, disconnecting, unknown value */
    }
}

static void feed_call_state(struct mibr_calls *s, const uint8_t *body, size_t blen)
{
    size_t off = 0;
    unsigned id;
    const uint8_t *d;
    size_t dl;
    int rc;
    char uuid[MIBR_ID_MAX] = "", number[MIBR_TEXT_MAX], name[MIBR_TEXT_MAX];
    int have_uuid = 0, have_number = 0, have_name = 0, status = -1, dir = -1;
    uint64_t v;
    struct mibr_call *c;

    while ((rc = mibr_tlv_next(body, blen, &off, &id, &d, &dl)) > 0) {
        switch (id) {
        case MIBR_CALL_P_UUID:
            if (dl >= 2 && dl < MIBR_ID_MAX + 1) {
                mibr_copy_text(uuid, sizeof(uuid), d, dl);
                have_uuid = uuid[0] != 0;
            }
            break;
        case MIBR_CALL_P_REMOTE_ID:
            mibr_copy_text(number, sizeof(number), d, dl);
            have_number = 1;
            break;
        case MIBR_CALL_P_DISPLAY_NAME:
            mibr_copy_text(name, sizeof(name), d, dl);
            have_name = 1;
            break;
        case MIBR_CALL_P_STATUS:
            if (dl == 1 && be_value(d, dl, &v)) {
                status = map_call_status((unsigned)v);
            }
            break;
        case MIBR_CALL_P_DIRECTION:
            if (dl == 1 && be_value(d, dl, &v)) {
                dir = v == 1 ? 0 : v == 2 ? 1 : 2;
            }
            break;
        default:
            break; /* unknown parameter: skipped */
        }
    }
    if (!have_uuid) {
        return;
    }
    c = call_find(s, uuid, status != 0);
    if (!c) {
        return;
    }
    if (have_number) {
        memcpy(c->number, number, sizeof(c->number));
    }
    if (have_name) {
        memcpy(c->name, name, sizeof(c->name));
    }
    if (dir >= 0) {
        c->dir = dir;
    }
    if (status >= 0) {
        c->status = status;
        c->gone = status == 0;
    }
}

static void feed_comms(struct mibr_calls *s, const uint8_t *body, size_t blen)
{
    size_t off = 0;
    unsigned id;
    const uint8_t *d;
    size_t dl;
    uint64_t v;

    while (mibr_tlv_next(body, blen, &off, &id, &d, &dl) > 0) {
        switch (id) {
        case MIBR_COMM_P_SIGNAL:
            if (dl == 1 && be_value(d, dl, &v)) {
                s->signal = v > 5 ? 5 : (int)v;
            }
            break;
        case MIBR_COMM_P_REGISTRATION:
            if (dl == 1 && be_value(d, dl, &v)) {
                s->reg = v > 6 ? 0 : (int)v;
            }
            break;
        case MIBR_COMM_P_AIRPLANE:
            if (dl == 1 && be_value(d, dl, &v)) {
                s->airplane = v != 0;
            }
            break;
        case MIBR_COMM_P_CARRIER:
            mibr_copy_text(s->op, sizeof(s->op), d, dl);
            break;
        default:
            break;
        }
    }
}

int mibr_calls_feed(struct mibr_calls *s, const uint8_t *msg, size_t len)
{
    struct mibr_calls before;
    const uint8_t *body;
    size_t blen;
    unsigned id;

    if (!mibr_msg_body(msg, len, &id, &body, &blen)) {
        return 0;
    }
    memcpy(&before, s, sizeof(before));
    if (id == MIBR_MSG_CALL_STATE) {
        feed_call_state(s, body, blen);
    } else if (id == MIBR_MSG_COMMS_UPDATE || id == MIBR_MSG_COMMS_UPDATE_ALT) {
        feed_comms(s, body, blen);
    }
    return bytes_differ(&before, s, sizeof(before));
}

int mibr_calls_has_gone(const struct mibr_calls *s)
{
    unsigned i;

    for (i = 0; i < MIBR_CALLS_MAX; i++) {
        if (s->c[i].used && s->c[i].gone) {
            return 1;
        }
    }
    return 0;
}

void mibr_calls_commit(struct mibr_calls *s)
{
    unsigned i;

    for (i = 0; i < MIBR_CALLS_MAX; i++) {
        if (s->c[i].used && s->c[i].gone) {
            memset(&s->c[i], 0, sizeof(s->c[i]));
        }
    }
}

struct sink {
    char *p;
    size_t cap, n;
    int overflow;
};

static void put(struct sink *k, const char *fmt, ...) __attribute__((format(printf, 2, 3)));
static void put(struct sink *k, const char *fmt, ...)
{
    va_list ap;
    int w;

    if (k->overflow) {
        return;
    }
    va_start(ap, fmt);
    w = vsnprintf(k->p + k->n, k->cap - k->n, fmt, ap);
    va_end(ap);
    if (w < 0 || (size_t)w >= k->cap - k->n) {
        k->overflow = 1;
        return;
    }
    k->n += (size_t)w;
}

/* Values are sanitized once more at render time: the buffer holds whole lines only. */
static void put_kv(struct sink *k, const char *key, const char *prefix, const char *val)
{
    char tmp[MIBR_TITLE_MAX + 1];
    size_t n = strlen(val), i;

    if (n > MIBR_TITLE_MAX) {
        n = MIBR_TITLE_MAX;
    }
    for (i = 0; i < n; i++) {
        unsigned char c = (unsigned char)val[i];

        tmp[i] = (char)((c < 0x20 || c == 0x7f) ? ' ' : c);
    }
    tmp[n] = 0;
    put(k, "%s%s=%s\n", prefix, key, tmp);
}

size_t mibr_calls_text(const struct mibr_calls *s, char *out, size_t cap)
{
    struct sink k = {out, cap, 0, 0};
    unsigned i, n = 0, idx = 0;

    for (i = 0; i < MIBR_CALLS_MAX; i++) {
        n += s->c[i].used ? 1u : 0u;
    }
    put(&k, "v=1\nsrc=wired\ngen=%lu\nseq=%lu\n", s->gen, s->seq);
    put_kv(&k, "operator", "", s->op);
    if (s->signal >= 0) {
        put(&k, "signal=%d\n", s->signal);
    } else {
        put(&k, "signal=\n");
    }
    put(&k, "reg=%d\nairplane=%d\ncalls=%u\n", s->reg, s->airplane ? 1 : 0, n);
    for (i = 0; i < MIBR_CALLS_MAX; i++) {
        char p[16];

        if (!s->c[i].used) {
            continue;
        }
        snprintf(p, sizeof(p), "c.%u.", idx++);
        put_kv(&k, "id", p, s->c[i].id);
        put(&k, "%sstatus=%d\n%sdir=%d\n", p, s->c[i].status, p, s->c[i].dir);
        put_kv(&k, "number", p, s->c[i].number);
        put_kv(&k, "name", p, s->c[i].name);
    }
    if (s->ack >= 0) {
        put(&k, "ack=%ld\n", s->ack);
    }
    put(&k, "end=1\n");
    return k.overflow ? 0 : k.n;
}

/* --- commands ------------------------------------------------------------------------------- */
int mibr_cmd_parse(const char *text, size_t len, struct mibr_cmd_line *out)
{
    size_t i = 0;
    int have_seq = 0, have_cmd = 0;

    memset(out, 0, sizeof(*out));
    while (i < len) {
        size_t s, e, vlen;
        const char *tok, *eq;

        while (i < len && (text[i] == ' ' || text[i] == '\n' || text[i] == '\r' || text[i] == '\t')) {
            i++;
        }
        s = i;
        while (i < len && !(text[i] == ' ' || text[i] == '\n' || text[i] == '\r' || text[i] == '\t')) {
            i++;
        }
        e = i;
        if (e == s) {
            break;
        }
        tok = text + s;
        eq = memchr(tok, '=', e - s);
        if (!eq) {
            continue;
        }
        vlen = (size_t)(text + e - (eq + 1));
        if ((size_t)(eq - tok) == 3 && memcmp(tok, "seq", 3) == 0) {
            unsigned long v = 0;
            size_t j;

            if (!vlen || vlen > 18) {
                return 0;
            }
            for (j = 0; j < vlen; j++) {
                if (eq[1 + j] < '0' || eq[1 + j] > '9') {
                    return 0;
                }
                v = v * 10 + (unsigned long)(eq[1 + j] - '0');
            }
            out->seq = v;
            have_seq = 1;
        } else if ((size_t)(eq - tok) == 3 && memcmp(tok, "cmd", 3) == 0) {
            if (vlen == 6 && memcmp(eq + 1, "accept", 6) == 0) {
                out->cmd = MIBR_CMD_ACCEPT;
            } else if (vlen == 3 && memcmp(eq + 1, "end", 3) == 0) {
                out->cmd = MIBR_CMD_END;
            } else if (vlen == 4 && memcmp(eq + 1, "swap", 4) == 0) {
                out->cmd = MIBR_CMD_SWAP;
            } else {
                return 0;
            }
            have_cmd = 1;
        } else if ((size_t)(eq - tok) == 2 && memcmp(tok, "id", 2) == 0) {
            size_t j;

            if (vlen >= MIBR_ID_MAX) {
                return 0;
            }
            for (j = 0; j < vlen; j++) {
                if ((unsigned char)eq[1 + j] < 0x21 || (unsigned char)eq[1 + j] == 0x7f) {
                    return 0;
                }
            }
            memcpy(out->id, eq + 1, vlen);
            out->id[vlen] = 0;
        }
    }
    return have_seq && have_cmd;
}

size_t mibr_cmd_message(const struct mibr_cmd_line *c, uint8_t *out, size_t cap)
{
    unsigned id;
    size_t n = 6, idlen = strlen(c->id) + 1;

    if (c->cmd == MIBR_CMD_SWAP) {
        id = MIBR_MSG_SWAP_CALLS;
    } else if (c->cmd == MIBR_CMD_ACCEPT || c->cmd == MIBR_CMD_END) {
        id = c->cmd == MIBR_CMD_ACCEPT ? MIBR_MSG_ACCEPT_CALL : MIBR_MSG_END_CALL;
        if (idlen < 2 || cap < 6 + 5 + 4 + idlen) {
            return 0;
        }
        /* param 0: action u8 = 0 (accept / end the one call), param 1: CallUUID (protocol fact, verify) */
        out[n++] = 0; out[n++] = 5; out[n++] = 0; out[n++] = 0; out[n++] = 0;
        out[n++] = (uint8_t)((4 + idlen) >> 8);
        out[n++] = (uint8_t)(4 + idlen);
        out[n++] = 0; out[n++] = 1;
        memcpy(out + n, c->id, idlen);
        n += idlen;
    } else {
        return 0;
    }
    if (cap < 6) {
        return 0;
    }
    out[0] = out[1] = 0x40;
    out[2] = (uint8_t)(n >> 8);
    out[3] = (uint8_t)n;
    out[4] = (uint8_t)(id >> 8);
    out[5] = (uint8_t)id;
    return n;
}

/* --- now playing ---------------------------------------------------------------------------- */
void mibr_np_reset(struct mibr_np *s)
{
    unsigned long gen = s->gen, seq = s->seq;

    memset(s, 0, sizeof(*s));
    s->gen = gen;
    s->seq = seq;
    s->status = -1;
    s->dur_ms = s->pos_ms = -1;
    s->art_xfer_id = -1;
}

static void np_text(char *dst, size_t cap, const uint8_t *d, size_t dl, int *changed)
{
    char tmp[MIBR_TITLE_MAX];
    size_t c = cap < sizeof(tmp) ? cap : sizeof(tmp);

    mibr_copy_text(tmp, c, d, dl);
    if (strcmp(dst, tmp) != 0) {
        memset(dst, 0, cap);
        memcpy(dst, tmp, strlen(tmp));
        *changed = 1;
    }
}

static void np_media_item(struct mibr_np *s, const uint8_t *body, size_t blen, int *art_changed)
{
    size_t off = 0;
    unsigned id;
    const uint8_t *d;
    size_t dl;
    uint64_t v;

    while (mibr_tlv_next(body, blen, &off, &id, &d, &dl) > 0) {
        switch (id) {
        case MIBR_NP_M_PERSISTENT_ID:
            if (dl == 8 && be_value(d, dl, &v) && (!s->have_persistent || s->persistent_id != v)) {
                s->persistent_id = v;
                s->have_persistent = 1;
                *art_changed = 1;
            }
            break;
        case MIBR_NP_M_TITLE:
            np_text(s->title, sizeof(s->title), d, dl, art_changed);
            break;
        case MIBR_NP_M_ALBUM_TITLE:
            np_text(s->album, sizeof(s->album), d, dl, art_changed);
            break;
        case MIBR_NP_M_ARTIST: {
            int unused = 0;

            np_text(s->artist, sizeof(s->artist), d, dl, &unused);
            break;
        }
        case MIBR_NP_M_DURATION_MS:
            if (be_value(d, dl, &v) && dl <= 4) {
                s->dur_ms = (long)v;
            }
            break;
        case MIBR_NP_M_ART_XFER_ID:
            if (dl >= 1 && dl <= 2 && be_value(d, dl, &v) && s->art_xfer_id != (int)v) {
                s->art_xfer_id = (int)v;
                *art_changed = 1;
            }
            break;
        default:
            break;
        }
    }
}

static void np_playback(struct mibr_np *s, const uint8_t *body, size_t blen)
{
    size_t off = 0;
    unsigned id;
    const uint8_t *d;
    size_t dl;
    uint64_t v;
    int unused = 0;

    while (mibr_tlv_next(body, blen, &off, &id, &d, &dl) > 0) {
        switch (id) {
        case MIBR_NP_P_STATUS:
            if (dl == 1 && be_value(d, dl, &v)) {
                s->status = v == 0 ? 0 : v == 2 ? 2 : (v == 1 || v == 3 || v == 4) ? 1 : s->status;
            }
            break;
        case MIBR_NP_P_ELAPSED_MS:
            if (dl <= 4 && be_value(d, dl, &v)) {
                s->pos_ms = (long)v;
            }
            break;
        case MIBR_NP_P_APP_NAME:
            np_text(s->app, sizeof(s->app), d, dl, &unused);
            break;
        case MIBR_NP_P_APP_BUNDLE:
            np_text(s->bundle, sizeof(s->bundle), d, dl, &unused);
            break;
        default:
            break;
        }
    }
}

int mibr_np_feed(struct mibr_np *s, const uint8_t *msg, size_t len)
{
    struct mibr_np before;
    const uint8_t *body, *d;
    size_t blen, off = 0, dl;
    unsigned id;
    int art_changed = 0;

    if (!mibr_msg_body(msg, len, &id, &body, &blen) || id != MIBR_MSG_NOW_PLAYING) {
        return 0;
    }
    memcpy(&before, s, sizeof(before));
    while (mibr_tlv_next(body, blen, &off, &id, &d, &dl) > 0) {
        if (id == MIBR_NP_P_MEDIA_ITEM) {
            np_media_item(s, d, dl, &art_changed);
        } else if (id == MIBR_NP_P_PLAYBACK) {
            np_playback(s, d, dl);
        }
    }
    if (art_changed) {
        s->art_dirty = 1;
    }
    return bytes_differ(&before, s, sizeof(before));
}

int mibr_np_has_state(const struct mibr_np *s)
{
    return s->status >= 0 || s->title[0] || s->artist[0] || s->album[0] || s->app[0];
}

size_t mibr_np_text(const struct mibr_np *s, char *out, size_t cap)
{
    static const char *const names[] = {"stopped", "playing", "paused"};
    struct sink k = {out, cap, 0, 0};

    put(&k, "v=1\nsrc=wired\ngen=%lu\nseq=%lu\nstate=%s\n", s->gen, s->seq,
        s->status >= 0 && s->status <= 2 ? names[s->status] : "none");
    put_kv(&k, "title", "", s->title);
    put_kv(&k, "artist", "", s->artist);
    put_kv(&k, "album", "", s->album);
    put_kv(&k, "app", "", s->app);
    put_kv(&k, "bundle", "", s->bundle);
    if (s->dur_ms >= 0) {
        put(&k, "dur_ms=%ld\n", s->dur_ms);
    } else {
        put(&k, "dur_ms=\n");
    }
    if (s->pos_ms >= 0) {
        put(&k, "pos_ms=%ld\n", s->pos_ms);
    } else {
        put(&k, "pos_ms=\n");
    }
    put_kv(&k, "art", "", s->art);
    put_kv(&k, "art_crc", "", s->art_crc);
    if (s->art[0]) {
        put(&k, "art_w=%u\nart_h=%u\n", s->art_w, s->art_h);
    } else {
        put(&k, "art_w=\nart_h=\n");
    }
    put_kv(&k, "art_title", "", s->art_title);
    put(&k, "end=1\n");
    return k.overflow ? 0 : k.n;
}
