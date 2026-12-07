/* SPDX-License-Identifier: GPL-3.0-or-later
 * Wired CarPlay calls and now-playing: iAP2 decoding, merged state and the RAM state files for the
 * HMI (file format v1, key=value lines, last line "end=1"). Pure functions, no I/O: host-testable.
 *
 * All message and parameter IDs below are protocol facts taken from knowledge of the iAP2 message
 * set, NOT yet checked against a capture of this unit: every ID is marked "verify against capture".
 * The parsers are tolerant: unknown parameters are skipped, every TLV is length checked (2 bytes
 * length including the 4-byte header, 2 bytes id), a damaged TLV ends parsing of that level.
 */
#ifndef MIBR_MEDIA_H
#define MIBR_MEDIA_H

#include <stddef.h>
#include <stdint.h>

/* Control messages (protocol fact, verify against capture). */
#define MIBR_MSG_CALL_STATE      0x4155u /* CallStateUpdate */
#define MIBR_MSG_COMMS_UPDATE    0x4158u /* CommunicationsUpdate (0x4157 is StartCommunicationsUpdates in
                                          * the message set as known; both ids are decoded, see below) */
#define MIBR_MSG_COMMS_UPDATE_ALT 0x4157u
#define MIBR_MSG_ACCEPT_CALL     0x415Bu
#define MIBR_MSG_END_CALL        0x415Cu
#define MIBR_MSG_SWAP_CALLS      0x415Du
#define MIBR_MSG_NOW_PLAYING     0x5001u /* NowPlayingUpdate */

/* CallStateUpdate parameters (protocol fact, verify against capture). */
#define MIBR_CALL_P_REMOTE_ID    0u  /* utf8 number / handle */
#define MIBR_CALL_P_DISPLAY_NAME 1u  /* utf8 */
#define MIBR_CALL_P_STATUS       2u  /* u8: 0 disconnected 1 sending 2 ringing 3 connecting 4 active 5 held 6 disconnecting */
#define MIBR_CALL_P_DIRECTION    3u  /* u8: 0 unknown 1 incoming 2 outgoing */
#define MIBR_CALL_P_UUID         4u  /* utf8 CallUUID */
/* CommunicationsUpdate parameters (protocol fact, verify against capture). */
#define MIBR_COMM_P_SIGNAL       0u  /* u8 */
#define MIBR_COMM_P_REGISTRATION 1u  /* u8: 0 unknown 1 not registered 2 searching 3 denied 4 home 5 roaming 6 emergency only */
#define MIBR_COMM_P_AIRPLANE     2u  /* u8 bool */
#define MIBR_COMM_P_CARRIER      3u  /* utf8 */
/* NowPlayingUpdate groups and attributes (protocol fact, verify against capture). */
#define MIBR_NP_P_MEDIA_ITEM     0u  /* group MediaItemAttributes */
#define MIBR_NP_P_PLAYBACK       1u  /* group PlaybackAttributes */
#define MIBR_NP_M_PERSISTENT_ID  0u  /* u64 */
#define MIBR_NP_M_TITLE          1u  /* utf8 */
#define MIBR_NP_M_DURATION_MS    2u  /* u32 */
#define MIBR_NP_M_ALBUM_TITLE    4u  /* utf8 */
#define MIBR_NP_M_ARTIST         10u /* utf8 */
#define MIBR_NP_M_ART_XFER_ID    26u /* u8 ArtworkFileTransferIdentifier */
#define MIBR_NP_P_STATUS         0u  /* u8: 0 stopped 1 playing 2 paused 3 seek forward 4 seek backward */
#define MIBR_NP_P_ELAPSED_MS     1u  /* u32 */
#define MIBR_NP_P_APP_NAME       7u  /* utf8 */
#define MIBR_NP_P_APP_BUNDLE     16u /* utf8 */

#define MIBR_CALLS_MAX 7u
#define MIBR_ID_MAX    64u
#define MIBR_TEXT_MAX  96u
#define MIBR_TITLE_MAX 128u
#define MIBR_STATE_CAP 4096u

/* --- TLV walking --------------------------------------------------------------------------- */
/* Next TLV of body[0..len) at *off. 1 = parameter returned, 0 = end, -1 = damaged (stop). */
int mibr_tlv_next(const uint8_t *body, size_t len, size_t *off, unsigned *id, const uint8_t **data,
                  size_t *dlen);
/* Control message 0x4040,len,id: body pointer and length, 0 if the header is not valid. */
int mibr_msg_body(const uint8_t *msg, size_t len, unsigned *id, const uint8_t **body, size_t *blen);

/* Copy UTF-8 into dst (NUL terminated): control characters (newline, CR, tab ...) become a space,
 * the cut never splits a multi-byte character. Returns the copied length. */
size_t mibr_copy_text(char *dst, size_t cap, const uint8_t *src, size_t len);

/* --- calls ---------------------------------------------------------------------------------- */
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
/* Merge one 0x4155 / 0x4158 / 0x4157 control message. Returns 1 if the visible state changed. */
int mibr_calls_feed(struct mibr_calls *s, const uint8_t *msg, size_t len);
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
    uint64_t persistent_id;
    int have_persistent;
    int art_xfer_id;          /* -1 none */
    int art_dirty;            /* the cover must be (re)fetched */
    char art[48];             /* file name only, empty none */
    char art_crc[12];
    unsigned art_w, art_h;
    char art_title[MIBR_TITLE_MAX];
};

void mibr_np_reset(struct mibr_np *s); /* session end: state none, no fields; keeps gen/seq */
/* Merge one 0x5001 message. Returns 1 if the visible state changed. */
int mibr_np_feed(struct mibr_np *s, const uint8_t *msg, size_t len);
int mibr_np_has_state(const struct mibr_np *s);
size_t mibr_np_text(const struct mibr_np *s, char *out, size_t cap);

#endif
