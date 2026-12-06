/* SPDX-License-Identifier: GPL-3.0-only */
#include "wcp_pairing_tlv.h"
#include <stdint.h>

void wcp_pairing_clear(struct pair_tlv8_map *map) {
    size_t n = sizeof(*map);
    volatile unsigned char *p = (volatile unsigned char *)map;
    if (map) while (n--) *p++ = 0;
}

static int overlap(const void *a, size_t an, const void *b, size_t bn) {
    uintptr_t x = (uintptr_t)a, y = (uintptr_t)b;
    return an && bn && (x <= y ? y - x < an : x - y < bn);
}

int wcp_pairing_decode(struct pair_tlv8_map *map, const void *data, size_t length) {
    const unsigned char *state;
    size_t n;
    if (!map) return 0;
    if (!data || !length || length > PAIR_TLV8_MAX ||
        overlap(map, sizeof(*map), data, length)) goto reject;
    if (!pair_tlv8_parse(map, data, length)) goto reject;
    state = pair_tlv8_get(map, PAIR_TLV8_STATE, &n);
    if (!state || n != 1 || state[0] < PAIR_TLV8_M1 ||
        state[0] > PAIR_TLV8_M6) goto reject;
    return 1;
reject:
    wcp_pairing_clear(map);
    return 0;
}
