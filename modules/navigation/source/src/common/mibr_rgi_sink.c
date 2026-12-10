/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "mibr_rgi_sink.h"

#include <string.h>

void mibr_rgi_sink_reset(struct mibr_rgi_sink_reader *r)
{
    r->len = 0;
}

static void drop(struct mibr_rgi_sink_reader *r, size_t n)
{
    memmove(r->buf, r->buf + n, r->len - n);
    r->len -= n;
}

static void process(struct mibr_rgi_sink_reader *r, mibr_rgi_sink_cb cb, void *ctx)
{
    for (;;) {
        unsigned id;
        size_t plen;
        const uint8_t *p;

        if (r->len == 0) {
            return;
        }
        /* Resync: anything not starting with the magic is skipped byte by byte. */
        if (memcmp(r->buf, MIBR_RGI_SINK_MAGIC, r->len < 4 ? r->len : 4) != 0) {
            drop(r, 1);
            continue;
        }
        if (r->len < MIBR_RGI_SINK_HEADER) {
            return;
        }
        id = (unsigned)(r->buf[4] << 8 | r->buf[5]);
        plen = ((size_t)r->buf[6] << 24) | ((size_t)r->buf[7] << 16) | ((size_t)r->buf[8] << 8) | r->buf[9];
        if (id < 0x5200u || id > 0x5204u || plen < 6 || plen > MIBR_RGI_SINK_MAX_PAYLOAD) {
            drop(r, 1);
            continue;
        }
        if (r->len < MIBR_RGI_SINK_HEADER + plen) {
            return;
        }
        p = r->buf + MIBR_RGI_SINK_HEADER;
        if (p[0] != 0x40 || p[1] != 0x40 || (size_t)(p[2] << 8 | p[3]) != plen ||
            (unsigned)(p[4] << 8 | p[5]) != id) {
            drop(r, 1);
            continue;
        }
        cb(ctx, id, p, plen);
        drop(r, MIBR_RGI_SINK_HEADER + plen);
    }
}

void mibr_rgi_sink_feed(struct mibr_rgi_sink_reader *r, const uint8_t *data, size_t n, mibr_rgi_sink_cb cb,
                        void *ctx)
{
    while (n > 0) {
        size_t room = sizeof(r->buf) - r->len;
        size_t take = n < room ? n : room;

        memcpy(r->buf + r->len, data, take);
        r->len += take;
        data += take;
        n -= take;
        process(r, cb, ctx);
    }
}
