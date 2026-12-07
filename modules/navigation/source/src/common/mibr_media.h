/* SPDX-License-Identifier: GPL-3.0-or-later
 * Wired CarPlay calls and now-playing: parsing of the stock driver's PPS objects, merged state and the
 * RAM state files for the HMI (file format v1, key=value lines, last line "end=1"). Pure functions,
 * no I/O: host-testable.
 *
 * Source: the stock iAP2 driver publishes QNX PPS objects below /ramdisk/pps/iap2/ (telephony,
 * nowplaying; they exist only while a phone is connected). Each object is text: a first line
 * "[n]@<name>", then one "Key::value" line per attribute (empty attribute type). The parser is
 * tolerant: unknown keys are skipped, CRLF line ends are accepted, keys are matched without regard
 * to case, over-long values are cut (never in the middle of a UTF-8 character).
 */
#ifndef MIBR_MEDIA_H
#define MIBR_MEDIA_H

#include <stddef.h>
#include <stdint.h>

/* Control messages of the call commands (accept / end / swap). */
#define MIBR_MSG_ACCEPT_CALL     0x415Bu
#define MIBR_MSG_END_CALL        0x415Cu
#define MIBR_MSG_SWAP_CALLS      0x415Du

#define MIBR_CALLS_MAX 7u
#define MIBR_ID_MAX    64u
#define MIBR_TEXT_MAX  96u
#define MIBR_TITLE_MAX 128u
#define MIBR_STATE_CAP 4096u

/* --- PPS object text ------------------------------------------------------------------------ */
/* Calls cb(ctx, key, value) for every "Key::value" line of the object text (key and value are
 * NUL terminated, CR stripped). The header line "[n]@name" and lines without the two colons are
 * skipped. */
typedef void (*mibr_pps_cb)(void *ctx, const char *key, const char *value);
void mibr_pps_parse(const char *text, size_t len, mibr_pps_cb cb, void *ctx);

/* Copy UTF-8 into dst (NUL terminated): control characters (newline, CR, tab ...) become a space,
 * the cut never splits a multi-byte character. Returns the copied length. */
size_t mibr_copy_text(char *dst, size_t cap, const uint8_t *src, size_t len);

/* --- calls ---------------------------------------------------------------------------------- */
/* Raw values of the telephony object. */
struct mibr_tel {
    char id[MIBR_ID_MAX];                 /* UniqueCallID */
    char status[32], dir[32];             /* CallStateStatus, CallStateDirection */
    char number[MIBR_TEXT_MAX], name[MIBR_TEXT_MAX];
    char op[MIBR_TEXT_MAX];               /* MobileOperator */
    char signal[32], reg[48], airplane[16];
};
void mibr_tel_parse(const char *text, size_t len, struct mibr_tel *t);

/* Mappings (case-insensitive, tolerant). Call status: file status 0..3, -1 = no call. */
int mibr_map_call_status(const char *s);
int mibr_map_call_dir(const char *s);       /* 0 incoming 1 outgoing 2 unknown */
int mibr_map_signal(const char *s);         /* "N bars" -> N (0..5), else -1 */
int mibr_map_registration(const char *s);   /* 0..6 as in the file format */
int mibr_map_airplane(const char *s);

struct mibr_call {
    int used, gone; /* gone: reported disconnected, written once more, then dropped */
    char id[MIBR_ID_MAX];
    int status;     /* file status 0..3 */
    int dir;        /* file dir 0 incoming 1 outgoing 2 unknown */
    char number[MIBR_TEXT_MAX], name[MIBR_TEXT_MAX];
};

struct mibr_calls {
    unsigned long gen, seq;
    long ack;                 /* seq of the last executed command, -1 none */
    char op[MIBR_TEXT_MAX];
    int signal;               /* 0..5, -1 unknown */
    int reg;                  /* 0..6 */
    int airplane;
    struct mibr_call c[MIBR_CALLS_MAX];
};

void mibr_calls_reset(struct mibr_calls *s); /* new session: no calls, no network; keeps gen/seq, ack = none */
/* Merge the current telephony object (t == NULL: object missing, no session). A call is present
 * only with a UniqueCallID and a status other than disconnected; a call that disappears (other
 * id, empty or unknown status, Disconnected, missing object) is kept once with status 0 until
 * mibr_calls_commit. Returns 1 if the visible state changed. */
int mibr_calls_update(struct mibr_calls *s, const struct mibr_tel *t);
int mibr_calls_has_gone(const struct mibr_calls *s);
void mibr_calls_commit(struct mibr_calls *s); /* after a write: drop the disconnected calls */
/* Whole file text in one buffer, ends with "end=1\n". Returns the length, 0 if it did not fit. */
size_t mibr_calls_text(const struct mibr_calls *s, char *out, size_t cap);

/* --- commands ------------------------------------------------------------------------------- */
enum mibr_cmd { MIBR_CMD_NONE = 0, MIBR_CMD_ACCEPT, MIBR_CMD_END, MIBR_CMD_SWAP };
struct mibr_cmd_line {
    unsigned long seq;
    enum mibr_cmd cmd;
    char id[MIBR_ID_MAX];
};
/* "seq=<n> cmd=accept|end|swap id=<uuid>" (id may be empty or missing for swap). 1 on success. */
int mibr_cmd_parse(const char *text, size_t len, struct mibr_cmd_line *out);
/* Complete iAP2 control message for the command (0x4040 ...), 0 if it does not fit or the id is
 * missing for accept/end. Actions: AcceptCall action 0, EndCall action 0 (protocol fact, verify
 * against capture). */
size_t mibr_cmd_message(const struct mibr_cmd_line *c, uint8_t *out, size_t cap);

/* --- now playing ---------------------------------------------------------------------------- */
struct mibr_np {
    unsigned long gen, seq;
    int status;               /* -1 none yet, 0 stopped, 1 playing, 2 paused */
    char title[MIBR_TITLE_MAX], artist[MIBR_TITLE_MAX], album[MIBR_TITLE_MAX];
    char app[MIBR_TEXT_MAX], bundle[MIBR_TEXT_MAX];
    long dur_ms, pos_ms;      /* -1 unknown */
    int art_xfer_id;          /* MediaItemArtworkFileTransferIdentifier, -1 none */
    long art_size;            /* MediaItemArtworkSize in bytes, -1 unknown */
    int art_dirty;            /* the cover must be (re)fetched */
    char art[48];             /* file name only, empty none */
    char art_crc[12];
    unsigned art_w, art_h;
    char art_title[MIBR_TITLE_MAX];
};

void mibr_np_reset(struct mibr_np *s); /* session end: state none, no fields; keeps gen/seq */
/* Merge the current nowplaying object. Returns 1 if the visible state changed. art_dirty is set
 * when the artwork identifier is non-empty and it, the title or the album changed (the identifier is
 * a transfer id and can be reused for the next track). */
int mibr_np_update(struct mibr_np *s, const char *text, size_t len);
int mibr_np_has_state(const struct mibr_np *s);
size_t mibr_np_text(const struct mibr_np *s, char *out, size_t cap);

#endif
