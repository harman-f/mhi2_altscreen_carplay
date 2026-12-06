/* SPDX-License-Identifier: GPL-3.0-only */
#include "wcp_pairing_tlv.h"
#include <assert.h>
#include <stdio.h>
#include <string.h>

static void cleared(const struct pair_tlv8_map *m) {
    const unsigned char *p = (const unsigned char *)m;
    size_t i;
    for (i = 0; i < sizeof(*m); ++i) assert(!p[i]);
}

static void reject(struct pair_tlv8_map *m, const void *p, size_t n) {
    memset(m, 0xa5, sizeof(*m));
    assert(!wcp_pairing_decode(m, p, n));
    cleared(m);
}

int main(void) {
    struct pair_tlv8_map m;
    unsigned char msg[512], key[384], state = PAIR_TLV8_M3;
    const unsigned char *v;
    size_t used = 0, n, i;
    const unsigned char duplicate[] = {6,1,1,6,1,2};
    const unsigned char split[] = {6,1,1,3,1,2,6,1,1};
    const unsigned char unknown[] = {6,1,1,255,0};
    const unsigned char truncated[] = {6,1,1,3,2,1};
    const unsigned char missing[] = {3,1,1};
    const unsigned char zero[] = {6,0};
    const unsigned char invalid[] = {6,1,7};
    const unsigned char wide[] = {6,2,1,2};
    for (i = 0; i < sizeof(key); ++i) key[i] = (unsigned char)i;
    assert(pair_tlv8_put(msg, sizeof(msg), &used, PAIR_TLV8_STATE, &state, 1));
    assert(pair_tlv8_put(msg, sizeof(msg), &used, PAIR_TLV8_PUBLIC_KEY, key, sizeof(key)));
    assert(wcp_pairing_decode(&m, msg, used));
    v = pair_tlv8_get(&m, PAIR_TLV8_PUBLIC_KEY, &n);
    assert(v && n == sizeof(key) && !memcmp(v, key, n));
    wcp_pairing_clear(&m); cleared(&m);
    reject(&m, duplicate, sizeof(duplicate));
    reject(&m, split, sizeof(split));
    reject(&m, unknown, sizeof(unknown));
    reject(&m, truncated, sizeof(truncated));
    reject(&m, missing, sizeof(missing));
    reject(&m, zero, sizeof(zero));
    reject(&m, invalid, sizeof(invalid));
    reject(&m, wide, sizeof(wide));
    reject(&m, NULL, 1);
    reject(&m, msg, 0);
    reject(&m, msg, PAIR_TLV8_MAX + 1);
    reject(&m, m.bytes, 3);
    assert(!wcp_pairing_decode(NULL, msg, used));
    wcp_pairing_clear(NULL);
    for (i = 1; i <= 6; ++i) {
        unsigned char valid[] = {6,1,0};
        valid[2] = (unsigned char)i;
        assert(wcp_pairing_decode(&m, valid, sizeof(valid)));
        v = pair_tlv8_get(&m, PAIR_TLV8_STATE, &n);
        assert(v && n == 1 && v[0] == i);
    }
    /* A valid state with extra bytes must be rejected if trailing framing fails. */
    for (i = 0; i < 256; ++i) {
        unsigned char trailing[] = {6,1,1,0,0};
        trailing[4] = (unsigned char)i;
        if (i) reject(&m, trailing, sizeof(trailing));
        else assert(wcp_pairing_decode(&m, trailing, sizeof(trailing)));
    }
    wcp_pairing_clear(&m); cleared(&m);
    puts("pairing TLV host fixtures PASS (syntax only)");
    return 0;
}
