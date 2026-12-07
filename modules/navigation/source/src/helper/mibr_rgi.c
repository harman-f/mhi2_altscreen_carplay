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
 *    changes for the wired path;
 *  - "--sink" (started by the wireless CarPlay runtime, not by mm-ipod): wireless input only, no wired iAP2 start, not bound
 *    to a parent process; it ends on SIGTERM or when the enable file is gone. Exactly one helper writes the snapshot: the
 *    pid in OWNER_FILE. A wired helper (mm-ipod child) always takes the file over at its start and removes it at its end;
 *    a sink helper stays idle while another live process owns it and claims it again (from the current end of the sink)
 *    when that process is gone.
 */
#include <errno.h>
#include <signal.h>
#include <fcntl.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#include "mibr_rgi_guidance.h"
#include "mibr_rgi_sink.h"
#include "mibr_rgi_wire.h"
#include "../../../../carplay/source/alt111-settings/include/mibr_paths.h"
#include "routeguidance/rgd_tlv.h"

#define ENABLE_FILE MIBR_CONFIG_DIR "/features/rgi.on"
#define READY_FILE  "/dev/shmem/mibr-rgi-ready"
#define WANT_FILE   "/dev/shmem/mibr-rgi.want"
#define GUIDANCE    "/dev/shmem/mibr-rgi.guidance"
#define SINK_FILE   "/dev/shmem/mibr-rgi.wireless"
#define OWNER_FILE  "/dev/shmem/mibr-rgi.owner"
#define IAP2_LOG    "/dev/shmem/iap2.log"
#define IAP2_DEVICE "/dev/ipod0"
#define OUT_LOG     "/tmp/mibr-rgi.log"
#define OUT_STATE   "/tmp/mibr-rgi.state"
#define OUT_LOG_MAX (512 * 1024)

void *iap2_connect(const char *path, int flags);
int iap2_disconnect(void *dev);
int iap2_raw_msg_send(void *dev, const void *buf, size_t len);

struct helper {
    struct mibr_rgi_scan scan;
    unsigned updates, maneuvers, lanes, garbled;
    int wanted;
    int wl_received; /* wireless frames of the current session seen */
    struct mibr_rgi_guidance g;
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

static void on_message(void *ctx, const uint8_t *msg, size_t len)
{
    struct helper *h = ctx;
    unsigned id = (unsigned)(msg[4] << 8 | msg[5]);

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

static volatile sig_atomic_t g_term;

static void on_term(int sig)
{
    (void)sig;
    g_term = 1;
}

static long owner_pid(void)
{
    char buf[32];
    ssize_t n;
    int fd = open(OWNER_FILE, O_RDONLY);

    if (fd < 0) {
        return 0;
    }
    n = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (n <= 0) {
        return 0;
    }
    buf[n] = 0;
    return atol(buf);
}

static int pid_live(long pid)
{
    return pid > 1 && (kill((pid_t)pid, 0) == 0 || errno == EPERM);
}

static void owner_claim(void)
{
    char buf[32];
    int fd = open(OWNER_FILE, O_WRONLY | O_CREAT | O_TRUNC, 0644);

    if (fd >= 0) {
        int n = snprintf(buf, sizeof(buf), "%ld\n", (long)getpid());

        if (write(fd, buf, (size_t)n) < 0) {
            out("owner file write failed");
        }
        close(fd);
    }
}

static void owner_release(void)
{
    if (owner_pid() == (long)getpid()) {
        unlink(OWNER_FILE);
    }
}

int main(int argc, char **argv)
{
    static struct helper h;
    static char chunk[4096];
    pid_t parent = getppid();
    off_t offset = 0;
    unsigned attempts = 0, written_seq = ~0u;
    unsigned long last_send = 0, last_state = 0;
    int received = 0, fd;
    static struct mibr_rgi_sink_reader sink;
    off_t sink_offset = 0;
    time_t ident_time = 0;
    struct stat st;
    int sink_only = argc > 1 && strcmp(argv[1], "--sink") == 0;
    int active = !sink_only; /* sink helper: owns the snapshot */

    if (access(ENABLE_FILE, F_OK) != 0) {
        return 0;
    }
    if (sink_only) {
        struct sigaction sa;

        memset(&sa, 0, sizeof(sa));
        sa.sa_handler = on_term;
        sigaction(SIGTERM, &sa, NULL);
        sigaction(SIGINT, &sa, NULL);
    } else {
        owner_claim();
    }
    mibr_rgi_scan_reset(&h.scan);
    mibr_rgi_guidance_reset(&h.g);
    /* Start reading at the current end: older 0x52xx belong to an earlier connection. */
    if (stat(IAP2_LOG, &st) == 0) {
        offset = st.st_size;
    }
    mibr_rgi_sink_reset(&sink);
    if (stat(SINK_FILE, &st) == 0) {
        sink_offset = st.st_size;
    }
    out("helper started (%s, parent %d)", sink_only ? "wireless sink" : "wired", (int)parent);
    while ((sink_only ? !g_term : getppid() == parent) && access(ENABLE_FILE, F_OK) == 0) {
        unsigned long now = now_ms();
        int want;

        if (sink_only) {
            long o = owner_pid();

            if (o > 0 && o != (long)getpid() && pid_live(o)) {
                if (active) {
                    out("wired helper %ld owns the snapshot; sink helper idle", o);
                    active = 0;
                }
                usleep(200000);
                continue;
            }
            if (!active || o != (long)getpid()) {
                owner_claim();
                active = 1;
                sink_offset = stat(SINK_FILE, &st) == 0 ? st.st_size : 0;
                mibr_rgi_sink_reset(&sink);
                h.wl_received = 0;
                mibr_rgi_guidance_reset(&h.g);
                out("sink helper owns the snapshot");
            }
        }
        want = wanted();

        /* Every Identification rewrites READY_FILE: a new connection needs a new start. */
        if (stat(READY_FILE, &st) == 0 && st.st_mtime != ident_time) {
            if (ident_time) {
                out("new identification: route guidance restarts");
            }
            ident_time = st.st_mtime;
            attempts = 0;
            last_send = 0;
            received = 0;
            mibr_rgi_guidance_reset(&h.g);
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
        fd = sink_only ? -1 : open(IAP2_LOG, O_RDONLY);
        if (fd >= 0) {
            off_t end = lseek(fd, 0, SEEK_END);
            ssize_t n;

            if (end < offset) {
                offset = 0; /* log restarted */
                mibr_rgi_scan_reset(&h.scan);
            }
            lseek(fd, offset, SEEK_SET);
            while ((n = read(fd, chunk, sizeof(chunk))) > 0) {
                unsigned before = h.updates + h.maneuvers + h.lanes;

                if (h.wanted) {
                    mibr_rgi_scan_feed(&h.scan, chunk, (size_t)n, on_message, &h);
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
        if (!sink_only && h.wanted && !received && !h.wl_received && access(READY_FILE, F_OK) == 0 &&
            (!last_send || now - last_send >= (attempts < 10 ? 2000ul : 30000ul))) {
            int rc = send_control(1);

            last_send = now;
            attempts++;
            if (attempts <= 3 || attempts == 10 || rc == 0) {
                out("0x5200 attempt %u: %s (%d)", attempts, rc == 0 ? "sent" : "failed", rc);
            }
        }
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
    if (active) {
        write_guidance(&h, 0, now_ms() / 1000ul);
        write_state(&h);
    }
    owner_release();
    out("helper stopped");
    return 0;
}
