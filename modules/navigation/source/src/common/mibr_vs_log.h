/* SPDX-License-Identifier: GPL-3.0-or-later
 * Line parser for the VehicleStatus / Power messages the HARMAN iAP2 driver prints into its -l log
 * (CTRL packets). Only RECV blocks (phone -> head unit) count:
 *   [A100] StartVehicleStatusUpdates: params "[    N]" 3 range, 4 outside temperature, 6 range warning
 *   [A102] StopVehicleStatusUpdates:  no params, the subscription ends
 *   [AE01] PowerUpdate: param 6 BatteryChargeLevel (big-endian u16), param 5 BatteryChargingState
 * Feed raw log bytes in any chunking. Pure functions, no libc beyond string.h: host-testable.
 */
#ifndef MIBR_VS_LOG_H
#define MIBR_VS_LOG_H

#include <stddef.h>

#define MIBR_VS_WANT_RANGE         0x01
#define MIBR_VS_WANT_OUTSIDE_TEMP  0x02
#define MIBR_VS_WANT_RANGE_WARN    0x04

#define MIBR_VS_LINE_MAX 256u

struct mibr_vs_log {
    char line[MIBR_VS_LINE_MAX];
    size_t len;
    int overflow;        /* the current line is longer than line[]: ignored */
    int recv;            /* the last packet header was a RECV */
    int msg;             /* 0 none, 1 inside an A100 block */
    int pending_want;    /* A100 params collected so far, committed at the end of the block */
    int want;            /* VehicleStatus subscription mask, 0 = none */
    int batt_level;      /* -1 unknown */
    int batt_chg;        /* -1 unknown */
};

/* Forgets the subscription and the battery values (helper start, new iAP2 session). */
void mibr_vs_log_reset(struct mibr_vs_log *s);
/* Forgets a partly read line and block only, keeps the values (the log file restarted). */
void mibr_vs_log_restart(struct mibr_vs_log *s);
void mibr_vs_log_feed(struct mibr_vs_log *s, const char *data, size_t n);

#endif
