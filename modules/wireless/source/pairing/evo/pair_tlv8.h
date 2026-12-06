#ifndef PAIR_TLV8_H
#define PAIR_TLV8_H
#include <stddef.h>
enum pair_tlv8_tag {
    PAIR_TLV8_METHOD = 0,
    PAIR_TLV8_IDENTIFIER = 1,
    PAIR_TLV8_SALT = 2,
    PAIR_TLV8_PUBLIC_KEY = 3,
    PAIR_TLV8_PROOF = 4,
    PAIR_TLV8_ENCRYPTED_DATA = 5,
    PAIR_TLV8_STATE = 6,
    PAIR_TLV8_SIGNATURE = 10
};
enum pair_tlv8_state {
    PAIR_TLV8_SESSION_INITIAL = 0,
    PAIR_TLV8_M1 = 1,
    PAIR_TLV8_M2 = 2,
    PAIR_TLV8_M3 = 3,
    PAIR_TLV8_M4 = 4,
    PAIR_TLV8_M5 = 5,
    PAIR_TLV8_M6 = 6,
    PAIR_TLV8_SESSION_CLEARED = 255
};
#define PAIR_TLV8_MAX 4096u
#define PAIR_TLV8_TAGS 16u
struct pair_tlv8_field {
    size_t offset, size;
    unsigned present;
};
struct pair_tlv8_map {
    unsigned char bytes[PAIR_TLV8_MAX];
    struct pair_tlv8_field field[PAIR_TLV8_TAGS];
};
int pair_tlv8_parse(struct pair_tlv8_map *, const unsigned char *, size_t);
const unsigned char *pair_tlv8_get(const struct pair_tlv8_map *, unsigned, size_t *);
int pair_tlv8_put(unsigned char *, size_t, size_t *, unsigned, const void *, size_t);
#endif
