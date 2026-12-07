/* SPDX-License-Identifier: GPL-3.0-or-later
 * Reader for the wireless route guidance sink written by the wireless CarPlay daemon.
 * Pure functions, no libc beyond string.h: host-testable.
 *
 * The sink is an append-only RAM file of frames, all integers big-endian:
 *   0  4  magic "RGD1"
 *   4  2  msgid 0x5200 (guidance session start sent) | 0x5201 | 0x5202 | 0x5203 (stop / session closed) | 0x5204
 *   6  4  len   payload length, 6..MIBR_RGI_SINK_MAX_PAYLOAD
 *  10  len payload: the complete iAP2 control message (0x40 0x40, u16 length, u16 msgid, parameters),
 *      the same buffer layout the 0x52xx parser and the log scanner already deliver
 * The file is bounded and restarted by its writer; the reader resyncs on the magic.
 */
#ifndef MIBR_RGI_SINK_H
#define MIBR_RGI_SINK_H

#include <stddef.h>
#include <stdint.h>

#define MIBR_RGI_SINK_MAGIC       "RGD1"
#define MIBR_RGI_SINK_HEADER      10u
#define MIBR_RGI_SINK_MAX_PAYLOAD 4096u

typedef void (*mibr_rgi_sink_cb)(void *ctx, unsigned msgid, const uint8_t *msg, size_t len);

struct mibr_rgi_sink_reader {
    size_t len;
    uint8_t buf[MIBR_RGI_SINK_HEADER + MIBR_RGI_SINK_MAX_PAYLOAD];
};

void mibr_rgi_sink_reset(struct mibr_rgi_sink_reader *r);
/* Feed raw file bytes; every complete, valid frame is passed to the callback. */
void mibr_rgi_sink_feed(struct mibr_rgi_sink_reader *r, const uint8_t *data, size_t n, mibr_rgi_sink_cb cb,
                        void *ctx);

#endif
