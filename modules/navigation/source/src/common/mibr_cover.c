/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "mibr_cover.h"

#include <stdlib.h>
#include <string.h>

#define STBI_ONLY_PNG
#define STBI_ONLY_JPEG
#define STBI_NO_STDIO
#define STBI_NO_LINEAR
#define STBI_NO_HDR
#define STBI_NO_THREAD_LOCALS
#include "stb/stb_image.h"
#define STBI_WRITE_NO_STDIO
#include "stb/stb_image_write.h"

uint32_t mibr_crc32(const void *data, size_t n)
{
    const uint8_t *p = data;
    uint32_t crc = 0xFFFFFFFFu;
    size_t i;
    int k;

    for (i = 0; i < n; i++) {
        crc ^= p[i];
        for (k = 0; k < 8; k++) {
            crc = (crc >> 1) ^ (0xEDB88320u & (uint32_t)-(int32_t)(crc & 1u));
        }
    }
    return ~crc;
}

struct sink {
    uint8_t *d;
    size_t n;
    int failed;
};

static void sink_write(void *ctx, void *data, int n)
{
    struct sink *k = ctx;
    uint8_t *p;

    if (k->failed || n <= 0) {
        return;
    }
    p = realloc(k->d, k->n + (size_t)n);
    if (!p) {
        k->failed = 1;
        return;
    }
    k->d = p;
    memcpy(k->d + k->n, data, (size_t)n);
    k->n += (size_t)n;
}

static int gate_info(const uint8_t *data, size_t n, int *w, int *h, int *comp)
{
    int x = 0, y = 0, c = 0;

    if (!data || n == 0 || n > MIBR_COVER_MAX_BYTES) {
        return MIBR_COVER_E_SIZE;
    }
    if (!stbi_info_from_memory(data, (int)n, &x, &y, &c)) {
        return MIBR_COVER_E_FORMAT;
    }
    if (x <= 0 || y <= 0 || x > MIBR_COVER_MAX_SIDE || y > MIBR_COVER_MAX_SIDE) {
        return MIBR_COVER_E_DIMS;
    }
    if ((long)x * (long)y > MIBR_COVER_MAX_PIXELS) {
        return MIBR_COVER_E_PIXELS;
    }
    *w = x;
    *h = y;
    if (comp) {
        *comp = c;
    }
    return 0;
}

int mibr_cover_gate(const uint8_t *data, size_t n, int *w, int *h)
{
    int x = 0, y = 0, rc = gate_info(data, n, &x, &y, NULL);

    if (rc == 0) {
        *w = x;
        *h = y;
    }
    return rc;
}

/* Area average, integer only (no float support is linked into the helper). */
static void shrink(const uint8_t *src, int sw, int sh, uint8_t *dst, int dw, int dh, int ch)
{
    int ox, oy, c;

    for (oy = 0; oy < dh; oy++) {
        int y0 = (int)((long)oy * sh / dh), y1 = (int)((long)(oy + 1) * sh / dh);

        if (y1 <= y0) {
            y1 = y0 + 1;
        }
        for (ox = 0; ox < dw; ox++) {
            int x0 = (int)((long)ox * sw / dw), x1 = (int)((long)(ox + 1) * sw / dw);
            unsigned long cnt;

            if (x1 <= x0) {
                x1 = x0 + 1;
            }
            cnt = (unsigned long)(x1 - x0) * (unsigned long)(y1 - y0);
            for (c = 0; c < ch; c++) {
                unsigned long sum = 0;
                int x, y;

                for (y = y0; y < y1; y++) {
                    for (x = x0; x < x1; x++) {
                        sum += src[((size_t)y * (size_t)sw + (size_t)x) * (size_t)ch + (size_t)c];
                    }
                }
                dst[((size_t)oy * (size_t)dw + (size_t)ox) * (size_t)ch + (size_t)c] =
                    (uint8_t)((sum + cnt / 2) / cnt);
            }
        }
    }
}

int mibr_cover_convert(const uint8_t *data, size_t n, uint8_t **png, size_t *png_len, unsigned *w,
                       unsigned *h)
{
    int sw = 0, sh = 0, comp = 0, rc, ch, dw, dh, ok;
    uint8_t *pix, *small = NULL;
    struct sink enc = {NULL, 0, 0};

    *png = NULL;
    rc = gate_info(data, n, &sw, &sh, &comp);
    if (rc) {
        return rc; /* oversize headers end here: nothing is decoded */
    }
    ch = (comp == 2 || comp == 4) ? 4 : 3;
    pix = stbi_load_from_memory(data, (int)n, &sw, &sh, &comp, ch);
    if (!pix) {
        return MIBR_COVER_E_DECODE;
    }
    dw = sw;
    dh = sh;
    if (sw > MIBR_COVER_BOX || sh > MIBR_COVER_BOX) {
        if (sw >= sh) {
            dw = MIBR_COVER_BOX;
            dh = (int)((long)sh * MIBR_COVER_BOX / sw);
        } else {
            dh = MIBR_COVER_BOX;
            dw = (int)((long)sw * MIBR_COVER_BOX / sh);
        }
        if (dw < 1) {
            dw = 1;
        }
        if (dh < 1) {
            dh = 1;
        }
        small = malloc((size_t)dw * (size_t)dh * (size_t)ch);
        if (!small) {
            stbi_image_free(pix);
            return MIBR_COVER_E_MEMORY;
        }
        shrink(pix, sw, sh, small, dw, dh, ch);
    }
    ok = stbi_write_png_to_func(sink_write, &enc, dw, dh, ch, small ? small : pix, dw * ch);
    free(small);
    stbi_image_free(pix);
    if (!ok || enc.failed || !enc.d || enc.n == 0) {
        free(enc.d);
        return MIBR_COVER_E_ENCODE;
    }
    *png = enc.d;
    *png_len = enc.n;
    *w = (unsigned)dw;
    *h = (unsigned)dh;
    return 0;
}
