/* SPDX-License-Identifier: GPL-3.0-or-later
 * mibr-rgi: route guidance helper for MU1440.
 *
 * Started next to mm-ipod by the mm-ipod-rgi wrapper (its parent is mm-ipod after the exec) and
 * ends when mm-ipod ends. It owns nothing of the iAP2 link:
 *  - the HMI says with WANT_FILE ("1") whether the user's "CarPlay-Navigation" is on and the
 *    cockpit shows CarPlay. While it is wanted and the mm-ipod library offered group 30
 *    (READY_FILE), the helper opens a short-lived client on /dev/ipod0 and sends
 *    StartRouteGuidanceUpdates (0x5200) with iap2_raw_msg_send, retrying every 2 s (10x), then
 *    every 30 s, until the first 0x52xx arrives. When it is no longer wanted it sends
 *    StopRouteGuidanceUpdates (0x5203) once and clears the guidance;
 *  - it follows the driver log /dev/shmem/iap2.log, decodes 0x5201/0x5202/0x5204 with the
 *    vendored luka-dev parser, merges them and writes the snapshot GUIDANCE for the HMI (one
 *    buffer in one write: renaming fails on /dev/shmem, and the reader checks the first and last
 *    line; heartbeat every second), plus one log line per message to OUT_LOG;
 *  - second input (wireless CarPlay): the wireless daemon mirrors 0x5201/0x5202/0x5204 of its Wi-Fi iAP2
 *    session as binary frames into SINK_FILE (format: mibr_rgi_sink.h) and sends 0x5200/0x5203 itself,
 *    driven by the same WANT_FILE. The frames feed the same parser and state. Without that file nothing
 *    changes for the wired path.
 * Wired CarPlay calls and now playing do not come from that log. The stock iAP2 driver publishes
 * QNX PPS objects below /ramdisk/pps/iap2/ (telephony, nowplaying; the directory exists only while a
 * phone is connected, a missing object means "no session"). The helper polls them every ~300 ms
 * (stat mtime/size, whole object read, "Key::value" lines) and writes two more snapshots for the
 * HMI (names, numbers, titles and image bytes are never logged):
 *  - CALL_STATE: the single current call (UniqueCallID, status, direction, number, name) plus
 *    operator, signal, registration and airplane mode, in the call table; a call that vanishes is
 *    written once with status 0. The command file CALL_CMD (accept / end / swap, each new seq
 *    executed once, acknowledged in the next CALL_STATE) is still sent as raw iAP2 messages.
 *    Switch: features/carplay-calls-cockpit.conf (default on, value=off disables);
 *  - NP_STATE: the now-playing attributes, plus a cover: the unit holds no cover file, only the
 *    artwork transfer identifier and size in the PPS object, so when the identifier or the
 *    title / album changes the bytes are fetched from the driver with libiap2client, shrunk to
 *    256x256 and written as one PNG named after the CRC-32 of the original bytes, then the state is
 *    rewritten; at most two cover files are kept. Switch: features/carplay-cover-cockpit.conf.
 * Both files are written in one write() with "end=1" as the last line. A new Identification or a
 * restarted log ends the session: calls and now-playing are cleared, covers deleted, gen increments.
 *  - wired log: it also reads the phone's VehicleStatus subscription (0xA100/0xA102) and PowerUpdate (0xAE01)
 *    from the same log (mibr_vs_log.c) and adds vs_want, batt_level and batt_chg to the snapshot.
 */
#include <errno.h>
#include <fcntl.h>
#include <stdarg.h>
#include <dirent.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#include "mibr_cover.h"
#include "mibr_media.h"
#include "mibr_rgi_guidance.h"
#include "mibr_rgi_sink.h"
#include "mibr_rgi_wire.h"
#include "mibr_vs_log.h"
#include "../../../../carplay/source/alt111-settings/include/mibr_paths.h"
#include "routeguidance/rgd_tlv.h"

#define ENABLE_FILE MIBR_CONFIG_DIR "/features/rgi.on"
#define READY_FILE  "/dev/shmem/mibr-rgi-ready"
#define WANT_FILE   "/dev/shmem/mibr-rgi.want"
#define GUIDANCE    "/dev/shmem/mibr-rgi.guidance"
#define SINK_FILE   "/dev/shmem/mibr-rgi.wireless"
#define CALL_STATE  "/dev/shmem/mibr-call.state"
#define CALL_CMD    "/dev/shmem/mibr-call.cmd"
#define NP_STATE    "/dev/shmem/mibr-np.state"
#define COVER_DIR   "/dev/shmem"
#define COVER_PREFIX "mibr-np-cover-"
#define CALLS_SWITCH MIBR_CONFIG_DIR "/features/carplay-calls-cockpit.conf"
#define COVER_SWITCH MIBR_CONFIG_DIR "/features/carplay-cover-cockpit.conf"
#define IAP2_LOG    "/dev/shmem/iap2.log"
#define PPS_TEL     "/ramdisk/pps/iap2/telephony"
#define PPS_NP      "/ramdisk/pps/iap2/nowplaying"
#define PPS_POLL_MS 300ul
#define PPS_REREAD_MS 1000ul /* stat times may be coarse: read at least this often */
#define IAP2_DEVICE "/dev/ipod0"
#define OUT_LOG     "/tmp/mibr-rgi.log"
#define OUT_STATE   "/tmp/mibr-rgi.state"
#define OUT_LOG_MAX (512 * 1024)

void *iap2_connect(const char *path, int flags);
int iap2_disconnect(void *dev);
int iap2_raw_msg_send(void *dev, const void *buf, size_t len);
/* Signatures from static analysis of libiap2client.so.1; return semantics unverified (byte count or
 * -1 assumed), so the return codes are logged. */
int iap2_nowplay_getartwork(void *dev, void *buf, size_t len);
int iap2_filexfer_read(void *dev, int id, void *buf, size_t len);

struct pps {
    time_t mtime;
    off_t size;
    unsigned long last_read;
    int known;
};

struct sw {
    time_t mtime;
    int known, off;
};

struct helper {
    struct mibr_rgi_scan scan;
    struct pps tel_pps, np_pps;
    struct mibr_vs_log vs;
    unsigned updates, maneuvers, lanes, garbled;
    int wanted;
    int wl_received; /* wireless frames of the current session seen */
    struct mibr_rgi_guidance g;
    struct mibr_calls calls;
    struct mibr_np np;
    struct sw calls_sw, cover_sw;
    int calls_on, cover_on, calls_dirty, np_dirty;
    unsigned long gone_due, art_due;
    unsigned art_tries;
    int cmd_baselined;
    unsigned long cmd_last;
    char prev_art[48];
};

static void out(const char *fmt, ...)
{
    struct stat st;
    va_list ap;
    FILE *f;

    if (stat(OUT_LOG, &st) == 0 && st.st_size > OUT_LOG_MAX) {
        (void)unlink(OUT_LOG);
    }
    f = fopen(OUT_LOG, "a");
    if (!f) {
        return;
    }
    fprintf(f, "%ld ", (long)time(NULL));
    va_start(ap, fmt);
    vfprintf(f, fmt, ap);
    va_end(ap);
    fputc('\n', f);
    fclose(f);
}

static void write_state(const struct helper *h)
{
    FILE *f = fopen(OUT_STATE, "w");

    if (!f) {
        return;
    }
    fprintf(f, "updates=%u\nmaneuvers=%u\nlanes=%u\ngarbled=%u\n", h->updates, h->maneuvers, h->lanes,
            h->garbled);
    fprintf(f, "wanted=%d\nroute_state=%u\nmaneuver_state=%u\nroad=%s\ndestination=%s\n"
               "distance_remaining=%u\ndistance_to_maneuver=%u\n",
            h->wanted, h->g.route_state, h->g.maneuver_state, h->g.road, h->g.destination,
            (unsigned)h->g.distance_remaining, (unsigned)h->g.dist_to_maneuver);
    fclose(f);
}

static unsigned long now_ms(void);
static void prune_covers(const char *keep1, const char *keep2);

/* --- calls and now playing -------------------------------------------------------------------- */
/* Read one PPS object. 1: new content in buf, 0: unchanged, -1: object (or directory) missing. */
static int pps_poll(struct pps *p, const char *path, unsigned long now, char *buf, size_t cap, size_t *len)
{
    struct stat st;
    size_t n = 0;
    ssize_t r;
    int fd;

    if (stat(path, &st) != 0) {
        p->known = 0;
        return -1;
    }
    if (p->known && st.st_mtime == p->mtime && st.st_size == p->size && now - p->last_read < PPS_REREAD_MS) {
        return 0;
    }
    fd = open(path, O_RDONLY);
    if (fd < 0) {
        p->known = 0;
        return -1;
    }
    while (n < cap && (r = read(fd, buf + n, cap - n)) > 0) {
        n += (size_t)r;
    }
    close(fd);
    p->known = 1;
    p->mtime = st.st_mtime;
    p->size = st.st_size;
    p->last_read = now;
    *len = n;
    return 1;
}

static void poll_telephony(struct helper *h, unsigned long now)
{
    static char text[32768];
    static struct mibr_tel tel;
    size_t n = 0;
    int rc = pps_poll(&h->tel_pps, PPS_TEL, now, text, sizeof(text), &n);

    if (rc == 0) {
        return;
    }
    if (rc > 0) {
        mibr_tel_parse(text, n, &tel);
    }
    if (mibr_calls_update(&h->calls, rc > 0 ? &tel : NULL)) {
        h->calls.seq++;
        h->calls_dirty = 1;
    }
}

static void poll_nowplaying(struct helper *h, unsigned long now)
{
    static char text[32768];
    size_t n = 0;
    int rc = pps_poll(&h->np_pps, PPS_NP, now, text, sizeof(text), &n);

    if (rc == 0) {
        return;
    }
    if (rc < 0) {
        if (mibr_np_has_state(&h->np)) { /* phone gone: now playing none, covers deleted */
            mibr_np_reset(&h->np);
            h->np.gen++;
            h->np.seq++;
            h->np_dirty = 1;
            h->art_due = 0;
            h->prev_art[0] = 0;
            prune_covers(NULL, NULL);
        }
        return;
    }
    if (mibr_np_update(&h->np, text, n)) {
        h->np.seq++;
        h->np_dirty = 1;
    }
    if (h->np.art_dirty) {
        h->np.art_dirty = 0;
        h->art_due = now_ms() + 700ul; /* let the phone finish the track change first */
        h->art_tries = 0;
        if (!h->art_due) {
            h->art_due = 1;
        }
    }
}

/* One write of the whole buffer: renaming fails on /dev/shmem. */
static int write_file(const char *path, const void *buf, size_t n)
{
    int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    ssize_t w;

    if (fd < 0) {
        return -1;
    }
    w = write(fd, buf, n);
    close(fd);
    return w == (ssize_t)n ? 0 : -1;
}

/* A state file that another writer (wireless) owns must not be cleared by this helper. */
static int foreign_state(const char *path)
{
    char buf[1024];
    ssize_t n;
    int fd = open(path, O_RDONLY);
    const char *p;

    if (fd < 0) {
        return 0;
    }
    n = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (n <= 0) {
        return 0;
    }
    buf[n] = 0;
    p = buf;
    while (p && *p) {
        if (strncmp(p, "src=", 4) == 0) {
            const char *v = p + 4;
            size_t l = strcspn(v, "\r\n");

            return l > 0 && !(l == 5 && strncmp(v, "wired", 5) == 0);
        }
        p = strchr(p, '\n');
        if (p) {
            p++;
        }
    }
    return 0;
}

/* Precedence between the two writers of the call / now-playing state files (the wireless daemon writes src=wireless, this
 * helper src=wired): a file that names another source is never overwritten by a switch toggle or an idle write. Wired data
 * that is actually flowing (force) may take the file over, but not while the wireless writer touched it within the last
 * FOREIGN_FRESH_S seconds, so a live wireless session is never stomped by a stray wired update. */
#define FOREIGN_FRESH_S 20
static int foreign_fresh(const char *path)
{
    struct stat st;
    time_t now = time(NULL);

    if (stat(path, &st) != 0) {
        return 0;
    }
    return now >= st.st_mtime && now - st.st_mtime < FOREIGN_FRESH_S;
}

static int foreign_blocks(const char *path, int force)
{
    return foreign_state(path) && (!force || foreign_fresh(path));
}

static void write_calls(struct helper *h, int force_even_if_foreign)
{
    static char text[MIBR_STATE_CAP];
    size_t n;

    if (foreign_blocks(CALL_STATE, force_even_if_foreign)) {
        return;
    }
    n = mibr_calls_text(&h->calls, text, sizeof(text));
    if (n && write_file(CALL_STATE, text, n) == 0 && mibr_calls_has_gone(&h->calls) && !h->gone_due) {
        h->gone_due = now_ms() + 1000ul;
        if (!h->gone_due) {
            h->gone_due = 1;
        }
    }
    h->calls_dirty = 0;
}

static void write_np(struct helper *h, int force_even_if_foreign)
{
    static char text[MIBR_STATE_CAP];
    size_t n;

    if (foreign_blocks(NP_STATE, force_even_if_foreign)) {
        return;
    }
    n = mibr_np_text(&h->np, text, sizeof(text));
    if (n) {
        (void)write_file(NP_STATE, text, n);
    }
    h->np_dirty = 0;
}

/* Delete cover files except up to two names. */
static void prune_covers(const char *keep1, const char *keep2)
{
    DIR *d = opendir(COVER_DIR);
    struct dirent *e;
    char path[sizeof(COVER_DIR) + 64];

    if (!d) {
        return;
    }
    while ((e = readdir(d)) != NULL) {
        size_t n = strlen(e->d_name);

        if (strncmp(e->d_name, COVER_PREFIX, sizeof(COVER_PREFIX) - 1) != 0 || n < 5 ||
            strcmp(e->d_name + n - 4, ".png") != 0 || n + sizeof(COVER_DIR) + 2 > sizeof(path)) {
            continue;
        }
        if ((keep1 && strcmp(e->d_name, keep1) == 0) || (keep2 && strcmp(e->d_name, keep2) == 0)) {
            continue;
        }
        {
            int plen = snprintf(path, sizeof(path), "%s/%s", COVER_DIR, e->d_name);
            if (plen < 0 || (size_t)plen >= sizeof(path)) {
                continue;
            }
        }
        (void)unlink(path);
    }
    closedir(d);
}

/* Session end or first start: calls=0 and no network, now playing none, no covers; gen increments. */
static void session_reset(struct helper *h, int started)
{
    h->calls.gen++;
    h->np.gen++;
    mibr_calls_reset(&h->calls);
    mibr_np_reset(&h->np);
    h->calls.seq++;
    h->np.seq++;
    h->gone_due = h->art_due = 0;
    h->art_tries = 0;
    h->cmd_baselined = 0;
    h->prev_art[0] = 0;
    h->tel_pps.known = h->np_pps.known = 0; /* read both objects again */
    prune_covers(NULL, NULL);
    if (h->calls_on) {
        write_calls(h, 0);
    }
    if (h->cover_on) {
        write_np(h, 0);
    }
    out("%s: calls and now playing cleared, gen %lu", started ? "start" : "session end", h->calls.gen);
}

/* "value=off" in the durable switch file, default on; re-read only when the mtime changes. */
static int switch_on(struct sw *w, const char *path)
{
    struct stat st;
    char buf[128];
    ssize_t n;
    int fd;

    if (stat(path, &st) != 0) {
        w->known = 1;
        w->mtime = 0;
        w->off = 0;
        return 1;
    }
    if (!w->known || st.st_mtime != w->mtime) {
        w->known = 1;
        w->mtime = st.st_mtime;
        w->off = 0;
        fd = open(path, O_RDONLY);
        if (fd >= 0) {
            n = read(fd, buf, sizeof(buf) - 2);
            close(fd);
            if (n > 0) {
                buf[n++] = '\n';
                buf[n] = 0;
                w->off = strstr(buf, "\nvalue=off\n") != NULL;
            }
        }
    }
    return !w->off;
}

static int send_raw(const uint8_t *msg, size_t n)
{
    void *dev = iap2_connect(IAP2_DEVICE, 0);
    int rc, err;

    if (!dev) {
        return -errno;
    }
    rc = iap2_raw_msg_send(dev, msg, n);
    err = errno;
    iap2_disconnect(dev);
    return rc < 0 ? -err : 0;
}

static void poll_command(struct helper *h)
{
    char text[256];
    struct mibr_cmd_line c;
    uint8_t msg[128];
    ssize_t n;
    size_t m;
    int fd = open(CALL_CMD, O_RDONLY), rc;

    if (fd < 0) {
        return;
    }
    n = read(fd, text, sizeof(text));
    close(fd);
    if (n <= 0 || !mibr_cmd_parse(text, (size_t)n, &c)) {
        return;
    }
    if (!h->cmd_baselined) {
        h->cmd_baselined = 1; /* a command left from before this start is not executed */
        h->cmd_last = c.seq;
        return;
    }
    if (c.seq == h->cmd_last) {
        return;
    }
    h->cmd_last = c.seq;
    m = mibr_cmd_message(&c, msg, sizeof(msg));
    if (!m) {
        out("call command seq=%lu: not sendable", c.seq);
    } else {
        rc = send_raw(msg, m);
        out("call command seq=%lu %s: %s (%d)", c.seq,
            c.cmd == MIBR_CMD_ACCEPT ? "accept" : c.cmd == MIBR_CMD_END ? "end" : "swap",
            rc == 0 ? "sent" : "failed", rc);
    }
    h->calls.ack = (long)c.seq; /* executed once, sent or not */
    h->calls.seq++;
    h->calls_dirty = 1;
}

static void hex8(char *dst, uint32_t v)
{
    static const char digits[] = "0123456789abcdef";
    int i;

    for (i = 7; i >= 0; i--) {
        dst[i] = digits[v & 15u];
        v >>= 4;
    }
    dst[8] = 0;
}

/* Fetch the artwork from the driver (file transfer by identifier and size first, getartwork as
 * fallback), shrink it, write the PNG, then update the state. Returns 0 when done (also "no
 * artwork"), -1 to retry. */
static int fetch_cover(struct helper *h)
{
    static uint8_t buf[MIBR_COVER_MAX_BYTES + 1u];
    uint8_t *png = NULL;
    size_t png_len = 0;
    unsigned w = 0, hh = 0;
    void *dev;
    int n = -1, rc;
    char crc[12], name[48], path[sizeof(COVER_DIR) + 48];
    uint32_t c;

    if (h->np.art_xfer_id < 0) {
        return 0;
    }
    if (h->np.art_size > (long)MIBR_COVER_MAX_BYTES) {
        out("cover: announced size %ld rejected", h->np.art_size);
        return 0;
    }
    dev = iap2_connect(IAP2_DEVICE, 0);
    if (!dev) {
        out("cover: connect failed (%d)", errno);
        return -1;
    }
    n = iap2_filexfer_read(dev, h->np.art_xfer_id, buf,
                           h->np.art_size > 0 ? (size_t)h->np.art_size : (size_t)MIBR_COVER_MAX_BYTES);
    out("cover: filexfer_read id=%d size=%ld rc=%d", h->np.art_xfer_id, h->np.art_size, n);
    if (n <= 0 || (size_t)n > MIBR_COVER_MAX_BYTES) {
        n = iap2_nowplay_getartwork(dev, buf, sizeof(buf));
        out("cover: getartwork rc=%d", n);
    }
    iap2_disconnect(dev);
    if (n <= 0 || (size_t)n > MIBR_COVER_MAX_BYTES) {
        return -1;
    }
    c = mibr_crc32(buf, (size_t)n);
    hex8(crc, c);
    snprintf(name, sizeof(name), COVER_PREFIX "%s.png", crc);
    snprintf(path, sizeof(path), COVER_DIR "/%s", name);
    if (strcmp(h->np.art, name) == 0 && access(path, F_OK) == 0) {
        /* same picture as before (new track of the same album): only the title it belongs to moves */
        memcpy(h->np.art_title, h->np.title, sizeof(h->np.art_title));
        h->np.seq++;
        write_np(h, 0);
        out("cover: unchanged crc=%s", crc);
        return 0;
    }
    rc = mibr_cover_convert(buf, (size_t)n, &png, &png_len, &w, &hh);
    if (rc != 0) {
        out("cover: rejected (%d) bytes=%d", rc, n);
        return 0; /* the same bytes would be rejected again */
    }
    if (write_file(path, png, png_len) != 0) {
        (void)unlink(path);
        free(png);
        out("cover: write failed (%d)", errno);
        return -1;
    }
    free(png);
    if (h->np.art[0] && strcmp(h->np.art, name) != 0) {
        memcpy(h->prev_art, h->np.art, sizeof(h->prev_art));
    }
    memcpy(h->np.art, name, sizeof(h->np.art));
    memcpy(h->np.art_crc, crc, sizeof(h->np.art_crc));
    h->np.art_w = w;
    h->np.art_h = hh;
    memcpy(h->np.art_title, h->np.title, sizeof(h->np.art_title));
    h->np.seq++;
    write_np(h, 0); /* the PNG is complete before the state names it */
    prune_covers(h->np.art, h->prev_art[0] ? h->prev_art : NULL);
    out("cover: written %ux%u png=%u bytes crc=%s", w, hh, (unsigned)png_len, crc);
    return 0;
}

static void on_message(void *ctx, const uint8_t *msg, size_t len)
{
    struct helper *h = ctx;
    unsigned id = (unsigned)(msg[4] << 8 | msg[5]);

    if (!h->wanted) {
        return;
    }
    if (id == MIBR_RGI_MSG_UPDATE) {
        rgd_update_t u;

        if (!rgd_parse_update(msg, len, &u) || !u.present) {
            h->garbled++;
            return;
        }
        h->updates++;
        out("5201 state=%u man_state=%u road=\"%s\" dest=\"%s\" dist_rem=%u dist_man=%u list=%u",
            (unsigned)u.route_state, (unsigned)u.maneuver_state, u.current_road, u.destination,
            (unsigned)u.distance_remaining, (unsigned)u.dist_to_maneuver, (unsigned)u.maneuver_list_count);
        mibr_rgi_guidance_update(&h->g, &u);
    } else if (id == MIBR_RGI_MSG_MANEUVER) {
        rgd_maneuver_t m;

        if (!rgd_parse_maneuver(msg, len, &m) || !m.present) {
            h->garbled++;
            return;
        }
        h->maneuvers++;
        out("5202 index=%u type=%u after=\"%s\" dist=%u side=%u junction=%u exit_angle=%d",
            (unsigned)m.index, (unsigned)m.maneuver_type, m.after_road_name, (unsigned)m.distance_between,
            (unsigned)m.driving_side, (unsigned)m.junction_type, (int)m.exit_angle);
        mibr_rgi_guidance_maneuver(&h->g, &m);
    } else if (id == MIBR_RGI_MSG_LANES) {
        rgd_lane_guidance_t l;

        if (!rgd_parse_lane_guidance(msg, len, &l) || !l.present) {
            h->garbled++;
            return;
        }
        h->lanes++;
        out("5204 index=%u lanes=%u complete=%u", (unsigned)l.lane_guidance_index, (unsigned)l.lane_count,
            (unsigned)l.lane_complete);
        mibr_rgi_guidance_lanes(&h->g, &l);
    } else {
        out("%04x len=%u (not decoded)", id, (unsigned)len);
    }
}

/* Frames of the wireless sink. 0x5200/0x5203 are session markers written by the daemon: a new or closed
 * guidance session starts from an empty state, like a new identification on the wired path. */
static void on_sink_frame(void *ctx, unsigned id, const uint8_t *msg, size_t len)
{
    struct helper *h = ctx;

    if (id == MIBR_RGI_MSG_START || id == MIBR_RGI_MSG_STOP) {
        out("wireless session %s", id == MIBR_RGI_MSG_START ? "start" : "end");
        h->wl_received = 0;
        mibr_rgi_guidance_reset(&h->g);
        return;
    }
    if (!h->wl_received) {
        h->wl_received = 1;
        out("first wireless route guidance message received");
    }
    on_message(h, msg, len);
}

static int send_control(int start)
{
    uint8_t msg[32];
    size_t n = start ? mibr_rgi_start_message(msg, sizeof(msg)) : mibr_rgi_stop_message(msg, sizeof(msg));
    /* Flags 0 as iap2cli and dio_manager: /dev/ipod0 is a read-only directory, O_RDWR fails with EINVAL. */
    void *dev = iap2_connect(IAP2_DEVICE, 0);
    int rc, err;

    if (!dev) {
        return -errno;
    }
    rc = iap2_raw_msg_send(dev, msg, n);
    err = errno;
    iap2_disconnect(dev);
    return rc < 0 ? -err : 0;
}

static unsigned long now_ms(void)
{
    struct timespec t;

    clock_gettime(CLOCK_MONOTONIC, &t);
    return (unsigned long)t.tv_sec * 1000ul + (unsigned long)(t.tv_nsec / 1000000l);
}

static int wanted(void)
{
    char c = '0';
    int fd = open(WANT_FILE, O_RDONLY);

    if (fd < 0) {
        return 0;
    }
    if (read(fd, &c, 1) != 1) {
        c = '0';
    }
    close(fd);
    return c == '1';
}

static void write_guidance(const struct helper *h, int receiving, unsigned long heartbeat)
{
    static char text[4096];
    size_t n = mibr_rgi_guidance_text(&h->g, receiving, heartbeat, text, sizeof(text));
    int fd;

    if (!n) {
        return;
    }
    fd = open(GUIDANCE, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (fd < 0) {
        return;
    }
    (void)write(fd, text, n);
    close(fd);
}

int main(void)
{
    static struct helper h;
    static char chunk[4096];
    pid_t parent = getppid();
    off_t offset = 0;
    unsigned attempts = 0, written_seq = ~0u;
    unsigned long last_send = 0, last_state = 0, last_pps = 0;
    int received = 0, fd;
    static struct mibr_rgi_sink_reader sink;
    off_t sink_offset = 0;
    time_t ident_time = 0;
    struct stat st;

    if (access(ENABLE_FILE, F_OK) != 0) {
        return 0;
    }
    mibr_rgi_scan_reset(&h.scan);
    mibr_rgi_guidance_reset(&h.g);
    h.calls.gen = h.np.gen = (unsigned long)time(NULL); /* new per helper start, then +1 per session */
    mibr_calls_reset(&h.calls);
    mibr_np_reset(&h.np);
    h.calls_on = switch_on(&h.calls_sw, CALLS_SWITCH);
    h.cover_on = switch_on(&h.cover_sw, COVER_SWITCH);
    session_reset(&h, 1);
    mibr_vs_log_reset(&h.vs);
    /* Start reading at the current end: older 0x52xx belong to an earlier connection. */
    if (stat(IAP2_LOG, &st) == 0) {
        offset = st.st_size;
    }
    mibr_rgi_sink_reset(&sink);
    if (stat(SINK_FILE, &st) == 0) {
        sink_offset = st.st_size;
    }
    out("helper started (parent %d)", (int)parent);
    while (getppid() == parent && access(ENABLE_FILE, F_OK) == 0) {
        unsigned long now = now_ms();
        int want = wanted();

        /* Every Identification rewrites READY_FILE: a new connection needs a new start. */
        if (stat(READY_FILE, &st) == 0 && st.st_mtime != ident_time) {
            int ident_time_was = ident_time != 0;

            if (ident_time) {
                out("new identification: route guidance restarts");
            }
            ident_time = st.st_mtime;
            attempts = 0;
            last_send = 0;
            received = 0;
            mibr_rgi_guidance_reset(&h.g);
            if (ident_time_was) {
                session_reset(&h, 0); /* a new Identification is a new iAP2 session */
            }
            mibr_vs_log_reset(&h.vs); /* new connection: the phone subscribes again */
        }
        if (want != h.wanted) {
            out("CarPlay-Navigation %s by the HMI", want ? "wanted" : "not wanted");
            if (!want && (received || attempts)) {
                int rc = send_control(0);

                out("0x5203 stop: %s (%d)", rc == 0 ? "sent" : "failed", rc);
            }
            h.wanted = want;
            attempts = 0;
            last_send = 0;
            received = 0;
            h.wl_received = 0;
            mibr_rgi_guidance_reset(&h.g);
        }
        fd = open(IAP2_LOG, O_RDONLY);
        if (fd >= 0) {
            off_t end = lseek(fd, 0, SEEK_END);
            ssize_t n;

            if (end < offset) {
                offset = 0; /* log restarted: mm-ipod restarted, the old session is over */
                mibr_rgi_scan_reset(&h.scan);
                session_reset(&h, 0);
                mibr_vs_log_restart(&h.vs);
            }
            lseek(fd, offset, SEEK_SET);
            while ((n = read(fd, chunk, sizeof(chunk))) > 0) {
                unsigned before = h.updates + h.maneuvers + h.lanes;

                int vs_want = h.vs.want, vs_level = h.vs.batt_level, vs_chg = h.vs.batt_chg;

                if (h.wanted) {
                    mibr_rgi_scan_feed(&h.scan, chunk, (size_t)n, on_message, &h);
                }
                mibr_vs_log_feed(&h.vs, chunk, (size_t)n);
                if (h.vs.want != vs_want) {
                    out("vehicle status want=0x%x", (unsigned)h.vs.want);
                }
                if (h.vs.batt_level != vs_level || h.vs.batt_chg != vs_chg) {
                    out("battery level=%d charging=%d", h.vs.batt_level, h.vs.batt_chg);
                }
                if (!received && h.updates + h.maneuvers + h.lanes != before) {
                    received = 1;
                    out("first route guidance message received after %u start attempt(s)", attempts);
                }
                offset += n;
            }
            close(fd);
        }
        /* Frames wait in the file while guidance is not wanted: the daemon brackets every session with 0x5200 and
         * 0x5203 markers, so replaying older frames after the want signal rises only resets the state. */
        fd = h.wanted ? open(SINK_FILE, O_RDONLY) : -1;
        if (fd >= 0) {
            static uint8_t sink_chunk[2048];
            off_t end = lseek(fd, 0, SEEK_END);
            ssize_t n;

            if (end < sink_offset) {
                sink_offset = 0; /* the writer restarted its bounded file */
                mibr_rgi_sink_reset(&sink);
            }
            lseek(fd, sink_offset, SEEK_SET);
            while ((n = read(fd, sink_chunk, sizeof(sink_chunk))) > 0) {
                mibr_rgi_sink_feed(&sink, sink_chunk, (size_t)n, on_sink_frame, &h);
                sink_offset += n;
            }
            close(fd);
        }
        if (h.wanted && !received && !h.wl_received && access(READY_FILE, F_OK) == 0 &&
            (!last_send || now - last_send >= (attempts < 10 ? 2000ul : 30000ul))) {
            int rc = send_control(1);

            last_send = now;
            attempts++;
            if (attempts <= 3 || attempts == 10 || rc == 0) {
                out("0x5200 attempt %u: %s (%d)", attempts, rc == 0 ? "sent" : "failed", rc);
            }
        }
        {
            int calls_now = switch_on(&h.calls_sw, CALLS_SWITCH);
            int cover_now = switch_on(&h.cover_sw, COVER_SWITCH);

            if (calls_now != h.calls_on) {
                h.calls_on = calls_now;
                out("calls switch %s", calls_now ? "on" : "off");
                h.cmd_baselined = 0;
                mibr_calls_reset(&h.calls);
                h.calls.seq++;
                write_calls(&h, 0); /* off: the HMI ignores the file; on: no stale calls */
            }
            if (cover_now != h.cover_on) {
                h.cover_on = cover_now;
                out("cover switch %s", cover_now ? "on" : "off");
                mibr_np_reset(&h.np);
                h.np.seq++;
                h.art_due = 0;
                h.prev_art[0] = 0;
                prune_covers(NULL, NULL);
                write_np(&h, 0);
            }
        }
        if (now - last_pps >= PPS_POLL_MS) {
            last_pps = now;
            if (h.calls_on) {
                poll_telephony(&h, now);
            }
            if (h.cover_on) {
                poll_nowplaying(&h, now);
            }
        }
        if (h.calls_on) {
            poll_command(&h);
            if (h.gone_due && now >= h.gone_due) {
                h.gone_due = 0;
                mibr_calls_commit(&h.calls); /* a disconnected call was shown once */
                h.calls.seq++;
                h.calls_dirty = 1;
            }
            if (h.calls_dirty) {
                write_calls(&h, 1);
            }
        }
        if (h.cover_on) {
            if (h.art_due && now >= h.art_due && h.np.status >= 0) {
                if (fetch_cover(&h) == 0) {
                    h.art_due = 0;
                } else if (++h.art_tries < 3) {
                    h.art_due = now_ms() + 2000ul;
                } else {
                    h.art_due = 0;
                    out("cover: no artwork after %u tries", h.art_tries);
                    if (h.np.art[0]) {
                        h.np.art[0] = h.np.art_crc[0] = h.np.art_title[0] = 0;
                        h.np.art_w = h.np.art_h = 0;
                        h.np.seq++;
                        h.np_dirty = 1;
                    }
                }
            }
            if (h.np_dirty) {
                write_np(&h, 1);
            }
        }
        mibr_rgi_guidance_vehicle(&h.g, h.vs.want, h.vs.batt_level, h.vs.batt_chg);
        if (h.g.seq != written_seq || now - last_state >= 1000ul) {
            write_guidance(&h, received || h.wl_received, now / 1000ul);
            written_seq = h.g.seq;
        }
        if (now - last_state >= 1000ul) {
            write_state(&h);
            last_state = now;
        }
        usleep(200000);
    }
    if (h.wanted && (received || attempts)) {
        (void)send_control(0);
    }
    mibr_rgi_guidance_reset(&h.g);
    session_reset(&h, 0);
    mibr_vs_log_reset(&h.vs);
    write_guidance(&h, 0, now_ms() / 1000ul);
    write_state(&h);
    out("helper stopped");
    return 0;
}
