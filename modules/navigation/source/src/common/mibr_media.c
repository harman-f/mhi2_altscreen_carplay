/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "mibr_media.h"

#include <stdarg.h>
#include <ctype.h>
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

static int ieq(const char *a, const char *b)
{
    for (; *a && *b; a++, b++) {
        if (tolower((unsigned char)*a) != tolower((unsigned char)*b)) {
            return 0;
        }
    }
    return *a == *b;
}

static int icontains(const char *hay, const char *needle)
{
    size_t n = strlen(needle), i;

    for (i = 0; hay[i]; i++) {
        size_t j;

        for (j = 0; j < n && hay[i + j] && tolower((unsigned char)hay[i + j]) == tolower((unsigned char)needle[j]); j++) {
        }
        if (j == n) {
            return 1;
        }
    }
    return 0;
}

static const char *skip_blank(const char *s)
{
    while (*s == ' ' || *s == '\t') {
        s++;
    }
    return s;
}

/* Value of whole decimal digits (optionally followed by blanks), -1 otherwise; at most 9 digits. */
static long parse_num(const char *s, const char **rest)
{
    long v = 0;
    unsigned n = 0;

    s = skip_blank(s);
    while (*s >= '0' && *s <= '9' && n < 9) {
        v = v * 10 + (*s - '0');
        s++;
        n++;
    }
    if (!n || (*s >= '0' && *s <= '9')) {
        return -1;
    }
    s = skip_blank(s);
    if (rest) {
        *rest = s;
    } else if (*s) {
        return -1; /* trailing garbage */
    }
    return v;
}

static void pps_copy(char *dst, size_t cap, const char *v)
{
    mibr_copy_text(dst, cap, (const uint8_t *)v, strlen(v));
}

/* --- PPS object text ------------------------------------------------------------------------ */
void mibr_pps_parse(const char *text, size_t len, mibr_pps_cb cb, void *ctx)
{
    size_t i = 0;

    while (i < len) {
        size_t s = i, e, k, vlen;
        char key[64], val[512];
        const char *c1, *c2;

        while (i < len && text[i] != '\n') {
            i++;
        }
        e = i;
        if (i < len) {
            i++;
        }
        if (e > s && text[e - 1] == '\r') {
            e--;
        }
        if (e == s || text[s] == '[') {
            continue; /* empty line or the "[n]@name" header */
        }
        c1 = memchr(text + s, ':', e - s);
        if (!c1) {
            continue;
        }
        c2 = memchr(c1 + 1, ':', (size_t)(text + e - (c1 + 1)));
        if (!c2) {
            continue;
        }
        k = (size_t)(c1 - (text + s));
        if (!k || k >= sizeof(key)) {
            continue;
        }
        memcpy(key, text + s, k);
        key[k] = 0;
        vlen = (size_t)(text + e - (c2 + 1));
        if (vlen > sizeof(val) - 1) {
            vlen = sizeof(val) - 1;
        }
        memcpy(val, c2 + 1, vlen);
        val[vlen] = 0;
        cb(ctx, key, val);
    }
}

static void tel_key(void *ctx, const char *k, const char *v)
{
    struct mibr_tel *t = ctx;

    if (ieq(k, "UniqueCallID")) {
        pps_copy(t->id, sizeof(t->id), v);
    } else if (ieq(k, "CallStateStatus")) {
        pps_copy(t->status, sizeof(t->status), v);
    } else if (ieq(k, "CallStateDirection")) {
        pps_copy(t->dir, sizeof(t->dir), v);
    } else if (ieq(k, "CallStatePhoneNumber")) {
        pps_copy(t->number, sizeof(t->number), v);
    } else if (ieq(k, "CallStateCallerName")) {
        pps_copy(t->name, sizeof(t->name), v);
    } else if (ieq(k, "MobileOperator")) {
        pps_copy(t->op, sizeof(t->op), v);
    } else if (ieq(k, "TelephonySignalStrength")) {
        pps_copy(t->signal, sizeof(t->signal), v);
    } else if (ieq(k, "TelephonyRegistrationStatus")) {
        pps_copy(t->reg, sizeof(t->reg), v);
    } else if (ieq(k, "TelephonyAirplaneModeStatus")) {
        pps_copy(t->airplane, sizeof(t->airplane), v);
    }
}

void mibr_tel_parse(const char *text, size_t len, struct mibr_tel *t)
{
    memset(t, 0, sizeof(*t));
    mibr_pps_parse(text, len, tel_key, t);
}

int mibr_map_call_status(const char *s)
{
    s = skip_blank(s);
    if (ieq(s, "Active")) {
        return 1;
    }
    if (ieq(s, "Held")) {
        return 2;
    }
    if (ieq(s, "Sending") || ieq(s, "Ringing") || ieq(s, "Connecting")) {
        return 3;
    }
    if (ieq(s, "Disconnected") || ieq(s, "Disconnecting")) {
        return 0;
    }
    return -1; /* empty or unknown: no call */
}

int mibr_map_call_dir(const char *s)
{
    s = skip_blank(s);
    return ieq(s, "Incoming") ? 0 : ieq(s, "Outgoing") ? 1 : 2;
}

int mibr_map_signal(const char *s)
{
    const char *rest;
    long v = parse_num(s, &rest);

    if (v < 0 || v > 5 || !(ieq(rest, "bars") || ieq(rest, "bar"))) {
        return -1;
    }
    return (int)v;
}

int mibr_map_registration(const char *s)
{
    if (icontains(s, "Home")) {
        return 4;
    }
    if (icontains(s, "Roaming")) {
        return 5;
    }
    if (icontains(s, "Search")) {
        return 2;
    }
    if (icontains(s, "Denied")) {
        return 3;
    }
    if (icontains(s, "Emergency")) {
        return 6;
    }
    if (icontains(s, "Not Registered") || icontains(s, "NotRegistered")) {
        return 1;
    }
    return 0;
}

int mibr_map_airplane(const char *s)
{
    s = skip_blank(s);
    return ieq(s, "1") || ieq(s, "true");
}

static void call_gone(struct mibr_call *c)
{
    if (!c->gone) {
        c->status = 0;
        c->gone = 1;
    }
}

int mibr_calls_update(struct mibr_calls *s, const struct mibr_tel *t)
{
    struct mibr_calls before;
    unsigned i;
    int st = -1;

    memcpy(&before, s, sizeof(before));
    if (!t) {
        memset(s->op, 0, sizeof(s->op));
        s->signal = -1;
        s->reg = 0;
        s->airplane = 0;
    } else {
        memcpy(s->op, t->op, sizeof(s->op));
        s->signal = mibr_map_signal(t->signal);
        s->reg = mibr_map_registration(t->reg);
        s->airplane = mibr_map_airplane(t->airplane);
        if (t->id[0]) {
            st = mibr_map_call_status(t->status);
        }
    }
    for (i = 0; i < MIBR_CALLS_MAX; i++) {
        if (s->c[i].used && (st <= 0 || strcmp(s->c[i].id, t->id) != 0)) {
            call_gone(&s->c[i]); /* vanished: reported once with status 0 */
        }
    }
    if (st > 0) {
        struct mibr_call *c = call_find(s, t->id, 1);

        if (c) {
            c->status = st;
            c->gone = 0;
            c->dir = mibr_map_call_dir(t->dir);
            memcpy(c->number, t->number, sizeof(c->number));
            memcpy(c->name, t->name, sizeof(c->name));
        }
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
    s->art_size = -1;
}

struct np_in {
    char title[MIBR_TITLE_MAX], artist[MIBR_TITLE_MAX], album[MIBR_TITLE_MAX];
    char app[MIBR_TEXT_MAX], bundle[MIBR_TEXT_MAX];
    char status[32], dur[24], pos[24], art_id[24], art_size[24];
};

static void np_key(void *ctx, const char *k, const char *v)
{
    struct np_in *n = ctx;

    if (ieq(k, "MediaItemTitle")) {
        pps_copy(n->title, sizeof(n->title), v);
    } else if (ieq(k, "MediaItemArtist")) {
        pps_copy(n->artist, sizeof(n->artist), v);
    } else if (ieq(k, "MediaItemAlbumTitle")) {
        pps_copy(n->album, sizeof(n->album), v);
    } else if (ieq(k, "PlaybackAppName")) {
        pps_copy(n->app, sizeof(n->app), v);
    } else if (ieq(k, "PlaybackAppBundleID")) {
        pps_copy(n->bundle, sizeof(n->bundle), v);
    } else if (ieq(k, "PlaybackStatus")) {
        pps_copy(n->status, sizeof(n->status), v);
    } else if (ieq(k, "MediaItemPlaybackDurationInMilliseconds")) {
        pps_copy(n->dur, sizeof(n->dur), v);
    } else if (ieq(k, "PlaybackElapsedTimeInMilliseconds")) {
        pps_copy(n->pos, sizeof(n->pos), v);
    } else if (ieq(k, "MediaItemArtworkFileTransferIdentifier")) {
        pps_copy(n->art_id, sizeof(n->art_id), v);
    } else if (ieq(k, "MediaItemArtworkSize")) {
        pps_copy(n->art_size, sizeof(n->art_size), v);
    }
}

/* Playing, SeekForward, SeekBackward and any other non-empty value: playing; empty: stopped. */
static int map_np_status(const char *s)
{
    s = skip_blank(s);
    if (ieq(s, "Paused")) {
        return 2;
    }
    if (ieq(s, "Stopped") || !*s) {
        return 0;
    }
    return 1;
}

int mibr_np_update(struct mibr_np *s, const char *text, size_t len)
{
    struct mibr_np before;
    struct np_in n;
    long id;
    int changed = 0;

    memcpy(&before, s, sizeof(before));
    memset(&n, 0, sizeof(n));
    mibr_pps_parse(text, len, np_key, &n);
    if (strcmp(s->title, n.title) != 0 || strcmp(s->album, n.album) != 0) {
        changed = 1;
    }
    memcpy(s->title, n.title, sizeof(s->title));
    memcpy(s->artist, n.artist, sizeof(s->artist));
    memcpy(s->album, n.album, sizeof(s->album));
    memcpy(s->app, n.app, sizeof(s->app));
    memcpy(s->bundle, n.bundle, sizeof(s->bundle));
    s->status = map_np_status(n.status);
    s->dur_ms = parse_num(n.dur, NULL);
    s->pos_ms = parse_num(n.pos, NULL);
    s->art_size = parse_num(n.art_size, NULL);
    id = parse_num(n.art_id, NULL);
    if (id != s->art_xfer_id) {
        changed = 1;
    }
    s->art_xfer_id = (int)id;
    if (id >= 0 && changed) {
        s->art_dirty = 1;
    } else if (id < 0) {
        s->art_dirty = 0;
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
