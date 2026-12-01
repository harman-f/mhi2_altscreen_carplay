/* SPDX-License-Identifier: GPL-3.0-or-later */
/*
 * mibr_wcp_alt_bridge - relay a raw Annex-B H.264 stream (alt-screen / stream
 * 111 of a wireless CarPlay receiver) to the existing direct-ts-remux input.
 *
 *   receiver --connect--> [127.0.0.1:in_port ]  bridge  [127.0.0.1:out_port] <--connect-- direct-ts-remux
 *
 * Single poll() loop, C99/POSIX, no epoll, no GNU extensions. QNX 6.5 safe.
 *
 * Input : exactly one client; raw Annex-B; one access unit (AU) begins with an
 *         access unit delimiter (00 00 00 01 09). SPS/PPS are cached, an IDR is
 *         an AU containing NAL type 5. The input is always drained.
 * Output: exactly one client. Nothing is sent before a fresh SPS+PPS+IDR is
 *         available; on attach an IDR is requested ('K' to the input client and
 *         the force-idr file). A bounded AU queue drops everything until the
 *         next IDR on overflow and requests a new IDR (rate limited).
 * State : <prefix>.state (stopped|waiting|streaming), <prefix>.heartbeat
 *         (monotonic ms, <= 4 Hz), <prefix>.port (output port), <prefix>.pid.
 */
#if !defined(__QNXNTO__) && !defined(__QNX__)
#define _POSIX_C_SOURCE 200809L
#endif

#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <time.h>
#include <unistd.h>

#ifndef MSG_NOSIGNAL
#define MSG_NOSIGNAL 0
#endif

#define AU_MAX         0x3fffcU
#define ACC_CAP        (2U * AU_MAX + 64U)
#define PRE_MAX        65536U
#define QSLOTS         32
#define PARAM_MAX      4096U
#define HB_MIN_MS      250U
#define K_MIN_MS       500U
#define K_RETRY_MS     1000U
#define DEFAULT_QBYTES (1024U * 1024U)

typedef struct {
    unsigned char *p;
    size_t len;
    size_t off;
} qitem;

typedef struct {
    int sps, pps, idr;
} au_info;

enum { ST_PRE = 0, ST_AU = 1 };

static volatile sig_atomic_t g_stop = 0;

/* configuration */
static int cfg_in_port = 9997;
static int cfg_out_port = 19822;
static const char *cfg_prefix = "/tmp/mibr-wcp-alt111";
static const char *cfg_force_file = "/dev/shmem/alt_force_idr";
static const char *cfg_log = NULL;
static size_t cfg_qbytes = DEFAULT_QBYTES;
static unsigned cfg_idle_ms = 40;

/* runtime */
static FILE *g_log = NULL;
static int in_lsn = -1, out_lsn = -1, in_fd = -1, out_fd = -1;
static char p_state[256], p_hb[256], p_port[256], p_pid[256];
static const char *cur_state = "";

static unsigned char acc[ACC_CAP];
static size_t acc_len = 0, acc_scan = 0;
static int pstate = ST_PRE;
static uint64_t last_rx_ms = 0;

static unsigned char sps_c[PARAM_MAX], pps_c[PARAM_MAX];
static size_t sps_len = 0, pps_len = 0;

static qitem q[QSLOTS];
static int q_head = 0, q_count = 0;
static size_t q_bytes = 0;
static int wait_idr = 1;
static int hb_force = 1;
static int streaming = 0;
static uint64_t last_hb = 0, last_k = 0;
static unsigned long n_au_in = 0, n_au_out = 0, n_au_drop = 0, n_overflow = 0;

static uint64_t now_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000ULL + (uint64_t)(ts.tv_nsec / 1000000L);
}

static void blog(const char *fmt, ...)
{
    char buf[400];
    va_list ap;
    if (!g_log)
        return;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof buf, fmt, ap);
    va_end(ap);
    fprintf(g_log, "[%llu] %s\n", (unsigned long long)now_ms(), buf);
    fflush(g_log);
}

/* ---- small files ------------------------------------------------------- */

static void write_atomic(const char *path, const char *text)
{
    char tmp[300];
    int fd;
    size_t n = strlen(text);
    if (snprintf(tmp, sizeof tmp, "%s.tmp", path) >= (int)sizeof tmp)
        return;
    fd = open(tmp, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (fd < 0)
        return;
    if (write(fd, text, n) != (ssize_t)n) {
        close(fd);
        unlink(tmp);
        return;
    }
    close(fd);
    if (rename(tmp, path) != 0)
        unlink(tmp);
}

static void set_state(const char *s)
{
    char b[32];
    if (strcmp(cur_state, s) == 0)
        return;
    cur_state = s;
    snprintf(b, sizeof b, "%s\n", s);
    write_atomic(p_state, b);
    blog("state=%s", s);
}

static void hb_write(int force)
{
    uint64_t t = now_ms();
    char b[32];
    if (!force && t - last_hb < HB_MIN_MS)
        return;
    if (t <= last_hb)
        t = last_hb + 1; /* strictly increasing: consumers compare for change */
    last_hb = t;
    snprintf(b, sizeof b, "%llu\n", (unsigned long long)t);
    write_atomic(p_hb, b);
}

static void touch_force_idr(void)
{
    int fd;
    if (!cfg_force_file || !*cfg_force_file)
        return;
    fd = open(cfg_force_file, O_WRONLY | O_CREAT, 0644);
    if (fd >= 0)
        close(fd);
}

/* ---- sockets ----------------------------------------------------------- */

static int set_nonblock(int fd)
{
    int fl = fcntl(fd, F_GETFL, 0);
    if (fl < 0)
        return -1;
    return fcntl(fd, F_SETFL, fl | O_NONBLOCK);
}

static int listen_local(int port)
{
    struct sockaddr_in a;
    int one = 1;
    int fd = socket(AF_INET, SOCK_STREAM, 0);
    if (fd < 0)
        return -1;
    setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one);
    memset(&a, 0, sizeof a);
    a.sin_family = AF_INET;
    a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    a.sin_port = htons((unsigned short)port);
    if (bind(fd, (struct sockaddr *)&a, sizeof a) != 0 || listen(fd, 1) != 0 ||
        set_nonblock(fd) != 0) {
        close(fd);
        return -1;
    }
    return fd;
}

static int accept_client(int lsn)
{
    int fd = accept(lsn, NULL, NULL);
    int one = 1;
    if (fd < 0)
        return -1;
    if (set_nonblock(fd) != 0) {
        close(fd);
        return -1;
    }
    setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);
    return fd;
}

/* ---- AU queue ---------------------------------------------------------- */

/* Drop queued AUs. A partially written head AU is kept so the byte stream stays valid. */
static void q_free_all(int keep_started_head)
{
    int start = 0;
    if (keep_started_head && q_count > 0 && q[q_head].off > 0)
        start = 1;
    while (q_count > start) {
        int idx = (q_head + q_count - 1) % QSLOTS;
        q_bytes -= q[idx].len;
        free(q[idx].p);
        q[idx].p = NULL;
        q_count--;
    }
    if (q_count == 0)
        q_head = 0;
}

/* Queue one AU; 'pre' (cached SPS/PPS) is inserted at offset 'split' of the AU (behind its AUD). */
static int q_push(const unsigned char *pre, size_t prelen, size_t split,
                  const unsigned char *b, size_t n)
{
    int idx;
    unsigned char *m;
    if (q_count >= QSLOTS)
        return -1;
    m = (unsigned char *)malloc(prelen + n);
    if (!m)
        return -1;
    memcpy(m, b, split);
    if (prelen)
        memcpy(m + split, pre, prelen);
    memcpy(m + split + prelen, b + split, n - split);
    idx = (q_head + q_count) % QSLOTS;
    q[idx].p = m;
    q[idx].len = prelen + n;
    q[idx].off = 0;
    q_count++;
    q_bytes += prelen + n;
    return 0;
}

static void close_out(void)
{
    if (out_fd >= 0)
        close(out_fd);
    out_fd = -1;
    q_free_all(0);
}

static void pump_out(void)
{
    while (out_fd >= 0 && q_count > 0) {
        qitem *it = &q[q_head];
        ssize_t r = send(out_fd, it->p + it->off, it->len - it->off, MSG_NOSIGNAL);
        if (r < 0) {
            if (errno == EINTR)
                continue;
            if (errno == EAGAIN || errno == EWOULDBLOCK)
                return;
            blog("out send error errno=%d", errno);
            close_out();
            return;
        }
        it->off += (size_t)r;
        if (it->off >= it->len) {
            q_bytes -= it->len;
            free(it->p);
            it->p = NULL;
            q_head = (q_head + 1) % QSLOTS;
            q_count--;
            n_au_out++;
        }
    }
}

/* ---- IDR requests ------------------------------------------------------ */

static void request_idr(int force, const char *why)
{
    uint64_t t = now_ms();
    if (!force && last_k != 0 && t - last_k < K_MIN_MS)
        return;
    last_k = t;
    if (in_fd >= 0) {
        ssize_t r = send(in_fd, "K", 1, MSG_NOSIGNAL);
        (void)r;
    }
    touch_force_idr();
    blog("idr request (%s)", why);
}

/* ---- H.264 scanning ---------------------------------------------------- */

static void nal_done(const unsigned char *b, size_t n, au_info *f)
{
    unsigned type;
    while (n > 0 && b[n - 1] == 0)
        n--; /* trailing_zero_8bits / first byte of a following 4-byte start code */
    if (n == 0)
        return;
    type = b[0] & 0x1fU;
    if (type == 7 && n + 4 <= PARAM_MAX) {
        sps_c[0] = 0; sps_c[1] = 0; sps_c[2] = 0; sps_c[3] = 1;
        memcpy(sps_c + 4, b, n);
        sps_len = n + 4;
        if (f)
            f->sps = 1;
    } else if (type == 8 && n + 4 <= PARAM_MAX) {
        pps_c[0] = 0; pps_c[1] = 0; pps_c[2] = 0; pps_c[3] = 1;
        memcpy(pps_c + 4, b, n);
        pps_len = n + 4;
        if (f)
            f->pps = 1;
    } else if (type == 5 && f) {
        f->idr = 1;
    }
}

static void scan_nals(const unsigned char *b, size_t n, au_info *f)
{
    size_t i = 0, start = 0;
    int have = 0;
    while (i + 2 < n) {
        if (b[i + 2] > 1) {
            i += 3;
            continue;
        }
        if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1) {
            if (have)
                nal_done(b + start, i - start, f);
            start = i + 3;
            have = 1;
            i += 3;
        } else {
            i++;
        }
    }
    if (have && start <= n)
        nal_done(b + start, n - start, f);
}

/* offset of "00 00 00 01 09" at or after 'from', or -1 */
static long find_aud(const unsigned char *b, size_t from, size_t n)
{
    size_t i = from + 4;
    while (i < n) {
        const unsigned char *p = (const unsigned char *)memchr(b + i, 9, n - i);
        size_t j;
        if (!p)
            return -1;
        j = (size_t)(p - b);
        if (b[j - 1] == 1 && b[j - 2] == 0 && b[j - 3] == 0 && b[j - 4] == 0)
            return (long)(j - 4);
        i = j + 1;
    }
    return -1;
}

/* ---- AU dispatch ------------------------------------------------------- */

static void dispatch_au(const unsigned char *b, size_t n, int idr_ok, int inband_params)
{
    unsigned char tmp[2 * PARAM_MAX];
    const unsigned char *pre = NULL;
    size_t prelen = 0, split = 0;

    if (out_fd < 0) {
        n_au_drop++;
        return;
    }
    if (wait_idr) {
        if (!idr_ok) {
            n_au_drop++;
            return;
        }
        q_free_all(1);
    } else if (q_count >= QSLOTS || (q_count > 0 && q_bytes + n > cfg_qbytes)) {
        n_overflow++;
        q_free_all(1);
        wait_idr = 1;
        blog("queue overflow: dropping until next IDR (overflow=%lu)", n_overflow);
        request_idr(0, "overflow");
        if (!idr_ok) {
            n_au_drop++;
            return;
        }
        /* the current AU is itself an IDR: resume right here */
    }
    if (idr_ok && !inband_params) {
        memcpy(tmp, sps_c, sps_len);
        memcpy(tmp + sps_len, pps_c, pps_len);
        pre = tmp;
        prelen = sps_len + pps_len;
        if (n >= 6 && b[0] == 0 && b[1] == 0 && b[2] == 0 && b[3] == 1 && (b[4] & 0x1f) == 9)
            split = 6; /* keep the AUD first, as the sender does */
    }
    if (q_push(pre, prelen, split, b, n) != 0) {
        n_au_drop++;
        wait_idr = 1;
        request_idr(0, "queue push");
        return;
    }
    if (idr_ok)
        wait_idr = 0;
    if (hb_force) {
        hb_write(1);
        hb_force = 0;
    } else {
        hb_write(0);
    }
}

static void process_au(const unsigned char *b, size_t n)
{
    au_info f;
    int idr_ok;
    memset(&f, 0, sizeof f);
    scan_nals(b, n, &f);
    n_au_in++;
    idr_ok = f.idr && sps_len > 0 && pps_len > 0;
    if (idr_ok && !streaming && in_fd >= 0) {
        streaming = 1;
        hb_write(1); /* first heartbeat on the first IDR */
        set_state("streaming");
    }
    dispatch_au(b, n, idr_ok, f.sps && f.pps);
}

static void parser_reset(void)
{
    acc_len = 0;
    acc_scan = 0;
    pstate = ST_PRE;
}

static void parser_run(void)
{
    for (;;) {
        long p;
        if (pstate == ST_PRE) {
            p = find_aud(acc, acc_scan, acc_len);
            if (p < 0) {
                if (acc_len > PRE_MAX) {
                    scan_nals(acc, acc_len - 4, NULL);
                    memmove(acc, acc + acc_len - 4, 4);
                    acc_len = 4;
                    acc_scan = 0;
                } else {
                    acc_scan = acc_len > 4 ? acc_len - 4 : 0;
                }
                return;
            }
            scan_nals(acc, (size_t)p, NULL); /* connect replay: config only */
            memmove(acc, acc + p, acc_len - (size_t)p);
            acc_len -= (size_t)p;
            acc_scan = 6;
            pstate = ST_AU;
            continue;
        }
        p = find_aud(acc, acc_scan > 6 ? acc_scan : 6, acc_len);
        if (p < 0) {
            if (acc_len > AU_MAX) {
                blog("AU too large or lost sync: resync");
                parser_reset();
                wait_idr = 1;
                request_idr(0, "parser resync");
                return;
            }
            acc_scan = acc_len > 4 ? acc_len - 4 : 0;
            return;
        }
        process_au(acc, (size_t)p);
        memmove(acc, acc + p, acc_len - (size_t)p);
        acc_len -= (size_t)p;
        acc_scan = 6;
    }
}

/* ---- main loop pieces -------------------------------------------------- */

static void in_disconnect(const char *why)
{
    blog("input disconnected (%s)", why);
    if (in_fd >= 0)
        close(in_fd);
    in_fd = -1;
    parser_reset();
    streaming = 0;
    unlink(p_hb);
    set_state("waiting");
    if (out_fd >= 0) {
        q_free_all(1);
        wait_idr = 1;
    }
}

static void in_readable(void)
{
    ssize_t r = recv(in_fd, acc + acc_len, ACC_CAP - acc_len, 0);
    if (r < 0) {
        if (errno == EAGAIN || errno == EWOULDBLOCK || errno == EINTR)
            return;
        in_disconnect("recv error");
        return;
    }
    if (r == 0) {
        in_disconnect("eof");
        return;
    }
    acc_len += (size_t)r;
    last_rx_ms = now_ms();
    parser_run();
}

static void out_readable(void)
{
    char tmp[64];
    ssize_t r = recv(out_fd, tmp, sizeof tmp, 0);
    if (r == 0 || (r < 0 && errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR)) {
        blog("output client disconnected");
        close_out();
    }
}

static void on_signal(int s)
{
    (void)s;
    g_stop = 1;
}

static int parse_num(const char *s, long lo, long hi, long *out)
{
    char *e;
    long v;
    if (!s || !*s)
        return -1;
    v = strtol(s, &e, 10);
    if (*e || v < lo || v > hi)
        return -1;
    *out = v;
    return 0;
}

static void usage(void)
{
    fprintf(stderr,
            "usage: mibr-wcp-alt-bridge [--in-port N] [--out-port N] [--state-prefix P]\n"
            "         [--max-queue-bytes N] [--force-idr-file PATH] [--idle-flush-ms N] [--log FILE]\n");
}

static void cleanup_files(void)
{
    unlink(p_hb);
    unlink(p_port);
    unlink(p_pid);
    set_state("stopped");
}

int main(int argc, char **argv)
{
    int i;
    long v;
    struct sigaction sa;
    char b[32];

    for (i = 1; i < argc; i++) {
        const char *a = argv[i];
        const char *val = (i + 1 < argc) ? argv[i + 1] : NULL;
        if (!strcmp(a, "--in-port") && parse_num(val, 1, 65535, &v) == 0) { cfg_in_port = (int)v; i++; }
        else if (!strcmp(a, "--out-port") && parse_num(val, 1, 65535, &v) == 0) { cfg_out_port = (int)v; i++; }
        else if (!strcmp(a, "--max-queue-bytes") && parse_num(val, 65536, 64L * 1024 * 1024, &v) == 0) { cfg_qbytes = (size_t)v; i++; }
        else if (!strcmp(a, "--idle-flush-ms") && parse_num(val, 0, 5000, &v) == 0) { cfg_idle_ms = (unsigned)v; i++; }
        else if (!strcmp(a, "--state-prefix") && val && *val) { cfg_prefix = val; i++; }
        else if (!strcmp(a, "--force-idr-file") && val) { cfg_force_file = val; i++; }
        else if (!strcmp(a, "--log") && val && *val) { cfg_log = val; i++; }
        else { usage(); return 2; }
    }
    if (cfg_in_port == cfg_out_port) {
        fprintf(stderr, "in-port and out-port must differ\n");
        return 2;
    }
    if (snprintf(p_state, sizeof p_state, "%s.state", cfg_prefix) >= (int)sizeof p_state ||
        snprintf(p_hb, sizeof p_hb, "%s.heartbeat", cfg_prefix) >= (int)sizeof p_hb ||
        snprintf(p_port, sizeof p_port, "%s.port", cfg_prefix) >= (int)sizeof p_port ||
        snprintf(p_pid, sizeof p_pid, "%s.pid", cfg_prefix) >= (int)sizeof p_pid) {
        fprintf(stderr, "state prefix too long\n");
        return 2;
    }

    g_log = stderr;
    if (cfg_log) {
        g_log = fopen(cfg_log, "a");
        if (!g_log)
            g_log = stderr;
    }

    signal(SIGPIPE, SIG_IGN);
    memset(&sa, 0, sizeof sa);
    sa.sa_handler = on_signal;
    sigemptyset(&sa.sa_mask);
    sigaction(SIGTERM, &sa, NULL);
    sigaction(SIGINT, &sa, NULL);

    unlink(p_hb);
    set_state("stopped");
    in_lsn = listen_local(cfg_in_port);
    out_lsn = listen_local(cfg_out_port);
    if (in_lsn < 0 || out_lsn < 0) {
        blog("listen failed in=%d out=%d errno=%d", cfg_in_port, cfg_out_port, errno);
        cleanup_files();
        return 3;
    }
    snprintf(b, sizeof b, "%d\n", cfg_out_port);
    write_atomic(p_port, b);
    snprintf(b, sizeof b, "%ld\n", (long)getpid());
    write_atomic(p_pid, b);
    set_state("waiting");
    blog("started in=%d out=%d qbytes=%lu", cfg_in_port, cfg_out_port, (unsigned long)cfg_qbytes);

    while (!g_stop) {
        struct pollfd pf[4];
        int n = 0, ii_lsn, ii_out_lsn, ii_in = -1, ii_out = -1, pr, timeout = 100;
        uint64_t t;

        pf[n].fd = in_lsn;  pf[n].events = POLLIN; pf[n].revents = 0; ii_lsn = n++;
        pf[n].fd = out_lsn; pf[n].events = POLLIN; pf[n].revents = 0; ii_out_lsn = n++;
        if (in_fd >= 0) { pf[n].fd = in_fd; pf[n].events = POLLIN; pf[n].revents = 0; ii_in = n++; }
        if (out_fd >= 0) {
            pf[n].fd = out_fd;
            pf[n].events = (short)(POLLIN | (q_count > 0 ? POLLOUT : 0));
            pf[n].revents = 0;
            ii_out = n++;
        }
        if (in_fd >= 0 && pstate == ST_AU && cfg_idle_ms > 0 && acc_len > 6)
            timeout = (int)(cfg_idle_ms < 20 ? cfg_idle_ms : 20);
        pr = poll(pf, (nfds_t)n, timeout);
        if (pr < 0 && errno != EINTR)
            break;
        if (pr > 0) {
            if (pf[ii_lsn].revents & POLLIN) {
                int fd = accept_client(in_lsn);
                if (fd >= 0) {
                    if (in_fd >= 0) {
                        blog("input client replaced");
                        close(in_fd);
                        streaming = 0;
                        unlink(p_hb);
                        set_state("waiting");
                    }
                    in_fd = fd;
                    parser_reset();
                    hb_force = 1;
                    blog("input client connected");
                    if (out_fd >= 0) {
                        wait_idr = 1;
                        q_free_all(1);
                        request_idr(1, "input connect");
                    }
                    continue;
                }
            }
            if (pf[ii_out_lsn].revents & POLLIN) {
                int fd = accept_client(out_lsn);
                if (fd >= 0) {
                    if (out_fd >= 0) {
                        blog("output client replaced");
                        close_out();
                    }
                    out_fd = fd;
                    wait_idr = 1;
                    hb_force = 1;
                    blog("output client attached");
                    request_idr(1, "output attach");
                    continue;
                }
            }
            if (ii_in >= 0 && (pf[ii_in].revents & (POLLIN | POLLHUP | POLLERR)))
                in_readable();
            if (ii_out >= 0 && out_fd >= 0 && (pf[ii_out].revents & (POLLIN | POLLHUP | POLLERR)))
                out_readable();
            if (ii_out >= 0 && out_fd >= 0 && (pf[ii_out].revents & POLLOUT))
                pump_out();
        }
        t = now_ms();
        /* A static sender may leave the last AU without a following AUD: flush on idle. */
        if (in_fd >= 0 && pstate == ST_AU && cfg_idle_ms > 0 && acc_len > 6 &&
            t - last_rx_ms >= cfg_idle_ms) {
            process_au(acc, acc_len);
            acc_len = 0;
            acc_scan = 0;
            pstate = ST_PRE;
        }
        if (out_fd >= 0 && q_count > 0)
            pump_out();
        if (out_fd >= 0 && in_fd >= 0 && wait_idr && t - last_k >= K_RETRY_MS)
            request_idr(0, "retry");
    }

    blog("stopping (au_in=%lu au_out=%lu dropped=%lu overflows=%lu)", n_au_in, n_au_out,
         n_au_drop, n_overflow);
    if (in_fd >= 0)
        close(in_fd);
    if (out_fd >= 0)
        close(out_fd);
    close(in_lsn);
    close(out_lsn);
    q_free_all(0);
    cleanup_files();
    return 0;
}
