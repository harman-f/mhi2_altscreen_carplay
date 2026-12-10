/* SPDX-License-Identifier: GPL-3.0-or-later
 * Host test: driver-log VehicleStatus/Power parser and the snapshot lines. Synthetic fixture with
 * the line shapes the driver prints; no captured bytes. */
#include <stdio.h>
#include <string.h>

#include "mibr_rgi_guidance.h"
#include "mibr_vs_log.h"

static int failed;

#define CHECK(c) do { if (!(c)) { printf("FAIL line %d: %s\n", __LINE__, #c); failed++; } } while (0)

static const char START[] =
    "TID07 RECV(     0): PKT(n=28   HDR[FF 5A 00 1C 40 87 C2 01 01] CTRL\n"
    "    (n=  18)[A100] StartVehicleStatusUpdates:\n"
    "        (n=   4)[    3] Range\n"
    "        (n=   4)[    4] OutsideTemperature\n"
    "        (n=   4)[    6] RangeWarn\n"
    ")\n";
static const char LEVEL[] =
    "TID05 RECV(     0): PKT(n=22   HDR[FF 5A 00 16 40 8D C8 01 FB] CTRL\n"
    "    (n=  12)[AE01] PowerUpdate:\n"
    "        (n=   6)[    6] BatteryChargeLevel: 00 0F\n"
    ")\n";
static const char CHARGING[] =
    "TID05 RECV(     0): PKT(n=24   HDR[FF 5A 00 18 40 8D C8 01 FB] CTRL\n"
    "    (n=  11)[AE01] PowerUpdate:\n"
    "        (n=   5)[    5] BatteryChargingState: 01\n"
    ")\n";
static const char SEND_A101[] =
    "TID07 SEND(     0): PKT(n=30   HDR[FF 5A 00 1E 40 87 C2 01 02] CTRL\n"
    "    (n=  23)[A101] VehicleStatusUpdate:\n"
    "        (n=   4)[    3] Range\n"
    "        (n=   4)[    4] OutsideTemperature\n"
    ")\n";
static const char STOP[] =
    "TID07 RECV(     0): PKT(n=15   HDR[FF 5A 00 0F 40 87 C2 01 03] CTRL\n"
    "    (n=   6)[A102] StopVehicleStatusUpdates:\n"
    ")\n";
static const char SEND_BATT[] =
    "TID05 SEND(     0): PKT(n=22   HDR[FF 5A 00 16 40 8D C8 01 FC] CTRL\n"
    "    (n=  12)[AE01] PowerUpdate:\n"
    "        (n=   6)[    6] BatteryChargeLevel: 12 34\n"
    ")\n";
static const char UNKNOWN_PARAM[] =
    "TID07 RECV(     0): PKT(n=28   HDR[FF 5A 00 1C 40 87 C2 01 04] CTRL\n"
    "    (n=  18)[A100] StartVehicleStatusUpdates:\n"
    "        (n=   4)[    4] OutsideTemperature\n"
    "        (n=   4)[   99] Whatever\n"
    ")\n";

static void feed_chunks(struct mibr_vs_log *s, const char *d, size_t n, size_t step)
{
    size_t i;

    for (i = 0; i < n; i += step) {
        mibr_vs_log_feed(s, d + i, n - i < step ? n - i : step);
    }
}

static void feed_str(struct mibr_vs_log *s, const char *d, size_t step)
{
    feed_chunks(s, d, strlen(d), step);
}

static int has_line(const char *text, const char *line)
{
    size_t k = strlen(line);
    const char *p = text;

    while ((p = strstr(p, line)) != NULL) {
        if ((p == text || p[-1] == '\n') && p[k] == '\n') return 1;
        p++;
    }
    return 0;
}

int main(void)
{
    static struct mibr_vs_log s;
    static struct mibr_rgi_guidance g;
    static char text[4096];
    size_t step, n;

    /* every chunking, including one byte at a time */
    for (step = 1; step <= 97; step += (step < 8 ? 1 : 13)) {
        mibr_vs_log_reset(&s);
        CHECK(s.want == 0 && s.batt_level == -1 && s.batt_chg == -1);
        feed_str(&s, "garbage without newline", step);
        feed_str(&s, "\n\n   )\n[A100] not indented\n        (n=   4)[    3] Range\n", step);
        CHECK(s.want == 0);
        feed_str(&s, SEND_A101, step);
        CHECK(s.want == 0);
        feed_str(&s, START, step);
        CHECK(s.want == 0x07);
        feed_str(&s, SEND_A101, step);
        feed_str(&s, SEND_BATT, step);
        CHECK(s.want == 0x07 && s.batt_level == -1);
        feed_str(&s, LEVEL, step);
        CHECK(s.batt_level == 15 && s.batt_chg == -1);
        feed_str(&s, CHARGING, step);
        CHECK(s.batt_level == 15 && s.batt_chg == 1);
        feed_str(&s, STOP, step);
        CHECK(s.want == 0 && s.batt_level == 15 && s.batt_chg == 1);
        feed_str(&s, UNKNOWN_PARAM, step);
        CHECK(s.want == 0x02);
        feed_str(&s, STOP, step);
        CHECK(s.want == 0);
    }

    /* the block is committed at its closing line, not before */
    mibr_vs_log_reset(&s);
    feed_str(&s, "TID07 RECV(     0): PKT(n=28 HDR[..] CTRL\n    (n=  18)[A100] StartVehicleStatusUpdates:\n"
                 "        (n=   4)[    3] Range\n", 5);
    CHECK(s.want == 0);
    feed_str(&s, ")\n", 5);
    CHECK(s.want == 0x01);

    /* log restart: partial line dropped, values kept */
    feed_str(&s, "TID05 RECV(     0): PKT(n=22 HDR[..] CTRL\n    (n=  12)[AE01] PowerUpdate:\n        (n=   6)[    6] Batt", 7);
    mibr_vs_log_restart(&s);
    feed_str(&s, "eryChargeLevel: 00 63\n)\n", 7);
    CHECK(s.want == 0x01 && s.batt_level == -1);
    feed_str(&s, LEVEL, 7);
    CHECK(s.batt_level == 15);

    /* CRLF, a full-range level and a one-byte level */
    mibr_vs_log_reset(&s);
    feed_str(&s, "TID05 RECV(     0): PKT(n=22 HDR[..] CTRL\r\n    (n=  12)[AE01] PowerUpdate:\r\n"
                 "        (n=   6)[    6] BatteryChargeLevel: 01 00\r\n)\r\n", 3);
    CHECK(s.batt_level == 256);
    feed_str(&s, "TID05 RECV(     0): PKT(n=22 HDR[..] CTRL\n    (n=  12)[AE01] PowerUpdate:\n"
                 "        (n=   6)[    6] BatteryChargeLevel: 0F\n)\n", 3);
    CHECK(s.batt_level == 15);
    feed_str(&s, "TID05 RECV(     0): PKT(n=22 HDR[..] CTRL\n    (n=  12)[AE01] PowerUpdate:\n"
                 "        (n=   6)[    6] BatteryChargeLevel: zz\n)\n", 3);
    CHECK(s.batt_level == 15);

    /* over-long line is ignored and does not break the next one */
    mibr_vs_log_reset(&s);
    {
        static char big[2000];

        memset(big, 'x', sizeof(big) - 2);
        big[sizeof(big) - 2] = '\n';
        big[sizeof(big) - 1] = 0;
        feed_str(&s, big, 100);
    }
    feed_str(&s, START, 64);
    CHECK(s.want == 0x07);

    /* snapshot */
    mibr_rgi_guidance_reset(&g);
    mibr_rgi_guidance_vehicle(&g, 0, -1, -1);
    n = mibr_rgi_guidance_text(&g, 1, 5, text, sizeof(text));
    CHECK(n > 0 && strncmp(text, "MIBR_RGI/1\n", 11) == 0);
    CHECK(has_line(text, "vs_want=0"));
    CHECK(!strstr(text, "batt_level") && !strstr(text, "batt_chg"));
    CHECK(strcmp(text + n - 6, "end=1\n") == 0);
    mibr_rgi_guidance_vehicle(&g, 0x05, 15, 1);
    n = mibr_rgi_guidance_text(&g, 1, 5, text, sizeof(text));
    CHECK(has_line(text, "vs_want=5") && has_line(text, "batt_level=15") && has_line(text, "batt_chg=1"));
    CHECK(strncmp(text, "MIBR_RGI/1\n", 11) == 0 && strcmp(text + n - 6, "end=1\n") == 0);
    {
        unsigned seq = g.seq;

        mibr_rgi_guidance_vehicle(&g, 0x05, 15, 1);
        CHECK(g.seq == seq);
        mibr_rgi_guidance_vehicle(&g, 0x05, 14, 1);
        CHECK(g.seq == seq + 1);
    }
    mibr_rgi_guidance_vehicle(&g, 0x05, 0, 0); /* zero is a known value */
    mibr_rgi_guidance_text(&g, 1, 5, text, sizeof(text));
    CHECK(has_line(text, "batt_level=0") && has_line(text, "batt_chg=0"));
    mibr_rgi_guidance_reset(&g);
    mibr_rgi_guidance_text(&g, 0, 5, text, sizeof(text));
    CHECK(has_line(text, "vs_want=0") && !strstr(text, "batt_level"));

    printf(failed ? "FAILED (%d)\n" : "mibr_vs_log_test OK\n", failed);
    return failed != 0;
}
