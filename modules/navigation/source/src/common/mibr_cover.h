/* SPDX-License-Identifier: GPL-3.0-or-later
 * Now-playing cover: size gate, decode (JPEG/PNG), downscale to fit 256x256, PNG encode.
 * Pure memory-to-memory functions, no file or device I/O: host-testable.
 */
#ifndef MIBR_COVER_H
#define MIBR_COVER_H

#include <stddef.h>
#include <stdint.h>

#define MIBR_COVER_MAX_BYTES  800000u
#define MIBR_COVER_MAX_SIDE   4096
#define MIBR_COVER_MAX_PIXELS 8000000L
#define MIBR_COVER_BOX        256

#define MIBR_COVER_E_SIZE   (-1) /* empty or larger than MIBR_COVER_MAX_BYTES */
#define MIBR_COVER_E_FORMAT (-2) /* neither PNG nor JPEG, or the header is damaged */
#define MIBR_COVER_E_DIMS   (-3) /* header says a side above MIBR_COVER_MAX_SIDE or no pixels */
#define MIBR_COVER_E_PIXELS (-4) /* header says more than MIBR_COVER_MAX_PIXELS */
#define MIBR_COVER_E_DECODE (-5)
#define MIBR_COVER_E_MEMORY (-6)
#define MIBR_COVER_E_ENCODE (-7)

uint32_t mibr_crc32(const void *data, size_t n);

/* Header-only check, nothing is decoded. 0 and the dimensions, or one of the errors above. */
int mibr_cover_gate(const uint8_t *data, size_t n, int *w, int *h);

/* Gate, decode, shrink so that the image fits 256x256 (aspect kept, never enlarged), encode PNG.
 * On success *png is a malloc()ed buffer the caller free()s. */
int mibr_cover_convert(const uint8_t *data, size_t n, uint8_t **png, size_t *png_len, unsigned *w,
                       unsigned *h);

#endif
