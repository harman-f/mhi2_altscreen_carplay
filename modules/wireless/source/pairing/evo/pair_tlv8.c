#include "pair_tlv8.h"
#include <string.h>
int pair_tlv8_parse(struct pair_tlv8_map *m, const unsigned char *in, size_t n) {
    size_t at = 0, used = 0, last_len = 0;
    unsigned last = 256;
    memset(m, 0, sizeof(*m));
    if (n > PAIR_TLV8_MAX)
        return 0;
    while (at < n) {
        unsigned tag;
        size_t len;
        struct pair_tlv8_field *f;
        if (n - at < 2)
            return 0;
        tag = in[at++];
        len = in[at++];
        if (tag >= PAIR_TLV8_TAGS || len > n - at || len > PAIR_TLV8_MAX - used)
            return 0;
        f = &m->field[tag];
        if (f->present && (last != tag || last_len != 255))
            return 0;
        if (!f->present) {
            f->present = 1;
            f->offset = used;
        }
        memcpy(m->bytes + used, in + at, len);
        f->size += len;
        used += len;
        at += len;
        last = tag;
        last_len = len;
    }
    return 1;
}
const unsigned char *pair_tlv8_get(const struct pair_tlv8_map *m, unsigned tag, size_t *n) {
    *n = 0;
    if (tag >= PAIR_TLV8_TAGS || !m->field[tag].present)
        return NULL;
    *n = m->field[tag].size;
    return m->bytes + m->field[tag].offset;
}
int pair_tlv8_put(unsigned char *out, size_t cap, size_t *used, unsigned tag, const void *data,
                  size_t n) {
    const unsigned char *p = data;
    size_t chunk;
    if ((n && !data) || tag > 255 || n > PAIR_TLV8_MAX || *used > cap ||
        n + 2 * ((n + 254) / 255 + (n == 0)) > cap - *used)
        return 0;
    do {
        chunk = n > 255 ? 255 : n;
        out[(*used)++] = (unsigned char)tag;
        out[(*used)++] = (unsigned char)chunk;
        if (chunk)
            memcpy(out + *used, p, chunk);
        *used += chunk;
        if (chunk)
            p += chunk;
        n -= chunk;
    } while (n);
    return 1;
}
