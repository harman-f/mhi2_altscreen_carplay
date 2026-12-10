/* SPDX-License-Identifier: GPL-3.0-only */
#ifndef MIBR_WCP_PAIRING_TLV_H
#define MIBR_WCP_PAIRING_TLV_H
#include "evo/pair_tlv8.h"

/* Pairing message syntax only; success does NOT establish peer trust.
 * Input must not overlap the map. Every failure clears a non-null map.
 * A state field of one byte, M1..M6, is mandatory. The caller must enforce
 * the state machine, per-message fields and cryptographic verification. */
int wcp_pairing_decode(struct pair_tlv8_map *map, const void *data, size_t length);
void wcp_pairing_clear(struct pair_tlv8_map *map);
#endif
