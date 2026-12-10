/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "mibr_vs_log.h"

#include <string.h>

void mibr_vs_log_restart(struct mibr_vs_log *s)
{
    s->len = 0;
    s->overflow = 0;
    s->recv = 0;
    s->msg = 0;
    s->pending_want = 0;
}

void mibr_vs_log_reset(struct mibr_vs_log *s)
{
    mibr_vs_log_restart(s);
    s->want = 0;
    s->batt_level = -1;
    s->batt_chg = -1;
}

static int hexval(char c)
{
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

static int has_prefix(const char *l, const char *p)
{
    return strncmp(l, p, strlen(p)) == 0;
}

/* "(n=  18)[A100] ..." -> the text between '[' and ']' starts at *p; 0 if the line has no such tag. */
static const char *tag(const char *l)
{
    const char *b = strchr(l, '[');
    const char *e = b ? strchr(b, ']') : NULL;

    return b && e && strchr(l, ')') && strchr(l, ')') < b ? b + 1 : NULL;
}

/* Number in the tag: decimal ("[    6]") or hex ("[A100]"). -1 if it is not one. */
static long tag_number(const char *t, int base)
{
    long v = 0;
    int digits = 0;

    while (*t == ' ') t++;
    for (; *t && *t != ']'; t++, digits++) {
        int d = hexval(*t);

        if (d < 0 || d >= base || digits >= 4) return -1;
        v = v * base + d;
    }
    return digits ? v : -1;
}

/* Hex bytes after the ':' behind the tag. Returns the count (at most max), 0 if none. */
static unsigned tag_bytes(const char *t, unsigned char *out, unsigned max)
{
    const char *c = strchr(t, ':');
    unsigned n = 0;

    if (!c) return 0;
    for (c++; *c && n < max;) {
        int hi, lo;

        if (*c == ' ') {
            c++;
            continue;
        }
        hi = hexval(c[0]);
        lo = hi < 0 ? -1 : hexval(c[1]);
        if (lo < 0) break;
        out[n++] = (unsigned char)(hi << 4 | lo);
        c += 2;
    }
    return n;
}

static void commit(struct mibr_vs_log *s)
{
    if (s->msg == 1) {
        s->want = s->pending_want;
    }
    s->msg = 0;
}

static void on_line(struct mibr_vs_log *s, const char *l)
{
    int param = has_prefix(l, "        (n=");
    const char *t;

    if (s->msg && !param) {
        commit(s);
    }
    if (strstr(l, "PKT(")) {
        s->recv = strstr(l, " RECV(") != NULL;
        return;
    }
    if (!s->recv || !(t = tag(l))) {
        return;
    }
    if (has_prefix(l, "    (n=")) {
        long id = tag_number(t, 16);

        if (id == 0xA100) {
            s->msg = 1;
            s->pending_want = 0;
        } else if (id == 0xA102) {
            s->want = 0;
        } else if (id == 0xAE01) {
            s->msg = 2;
        }
    } else if (param && s->msg == 1) {
        long id = tag_number(t, 10);

        if (id == 3) s->pending_want |= MIBR_VS_WANT_RANGE;
        else if (id == 4) s->pending_want |= MIBR_VS_WANT_OUTSIDE_TEMP;
        else if (id == 6) s->pending_want |= MIBR_VS_WANT_RANGE_WARN;
    } else if (param && s->msg == 2) {
        long id = tag_number(t, 10);
        unsigned char b[2];
        unsigned n = tag_bytes(t, b, 2);

        if (id == 6 && n >= 1) s->batt_level = n == 2 ? b[0] << 8 | b[1] : b[0];
        else if (id == 5 && n >= 1) s->batt_chg = b[0];
    }
}

void mibr_vs_log_feed(struct mibr_vs_log *s, const char *data, size_t n)
{
    size_t i;

    for (i = 0; i < n; i++) {
        char c = data[i];

        if (c == '\n') {
            if (!s->overflow) {
                if (s->len && s->line[s->len - 1] == '\r') s->len--;
                s->line[s->len] = 0;
                if (s->len == 1 && s->line[0] == ')') commit(s);
                else on_line(s, s->line);
            }
            s->len = 0;
            s->overflow = 0;
        } else if (s->len + 1 < MIBR_VS_LINE_MAX) {
            s->line[s->len++] = c;
        } else {
            s->overflow = 1;
        }
    }
}
