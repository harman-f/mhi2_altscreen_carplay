#define _GNU_SOURCE
#include <arpa/inet.h>
#include "mibr_paths.h"
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdarg.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/select.h>
#include <sys/time.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <time.h>
#include <unistd.h>
#include "alt111.h"
#include "alt111_tcp_nodelay.h"
#include "alt111_bridge_status.h"
#include "alt111_zoom.h"
#include "alt111_zoom_adapter.h"
#include "alt111_zoom_debugspi.h"
#include "alt111_viewscale.h"
#include "alt111_settings.h"
#include "mibr_display_scaling.h"
#define ALT111_RECOVERY_POSIX 1
#include "alt111_recovery.h"

#ifndef MAP_ANON
#define MAP_ANON MAP_ANONYMOUS
#endif
#ifndef MSG_NOSIGNAL
#define MSG_NOSIGNAL 0
#endif

/*
 * MU1440 CarPlay AltScreen Gen-2 vehicle candidate.
 *
 * This source deliberately forks the vehicle-proven Run143 handshake/crypto
 * boundary but replaces UI ownership and local-consumer synchronization with
 * the independently tested alt111 C99 core. Run143 remains untouched.
 *
 *
 * Target baseline (hard gate in installer):
 *   MHI2_ER_SKG13_P4526_MU1440
 *   /mnt/app/eso/lib/libairplay.so
 *   SHA256 193A4FD9101EC2AA05E7159CFA307B96500810D379CA74A194F172ADC13A46B5
 *
 * IRC-parity design:
 *  - Keep the exact MU1440 stock AirPlay implementation and its platform media ABI.
 *  - Replay the recovered MHI2Q IRC negotiation semantics around that stock core.
 *  - Advertise root enabledFeatures before stream 111 is selected.
 *  - Clone stock display[0], remove the reference-proven non-portable fields, and
 *    append a minimally modified AltScreen display without forcing display type=111.
 *  - Pass the original SETUP request to stock first; on 111, clone the requested
 *    stream descriptor and append dataPort + streamID=111 to the stock response.
 *  - Keep startup showUI/forceKeyFrame disabled unless parity-specific opt-in is set.
 *  - Prologue-hook stock Setup/Start/TearDown with the vehicle-proven MAP_FIXED
 *    private-page fallback because stock local binding bypasses plain interposition.
 *  - Reuse stock per-screen AES derivation/AES-CTR and receive stream 111 on TCP 6031.
 *  - Convert AVCC H.264 to Annex-B and expose it on 127.0.0.1:19820.
 *  - Main CarPlay stream 110 remains stock-owned.
 */

typedef const void *CFTypeRef;
typedef const void *CFStringRef;
typedef const void *CFDictionaryRef;
typedef void *CFMutableDictionaryRef;
typedef const void *CFArrayRef;
typedef void *CFMutableArrayRef;
typedef const void *CFDataRef;
typedef unsigned long CFTypeID;
typedef long CFIndex;
typedef int32_t OSStatus;
typedef unsigned char Boolean;
typedef void *AirPlayReceiverSessionRef;

#define K_NO_ERR 0
#define K_STREAM_ALT 111
#define K_SCREEN_HDR_SIZE 128
#define K_SCREEN_VIDEO_FRAME 0
#define K_SCREEN_VIDEO_CONFIG 1
#define K_SCREEN_KEEPALIVE 2
#define K_SCREEN_FORCE_KEYFRAME 3
#define K_SCREEN_IGNORE 4
#define K_SCREEN_KEEPALIVE_BODY 5
#define CF_UTF8 0x08000100u
#define MAX_SCREEN_BODY (8u * 1024u * 1024u)
#define ALT_UUID_DEFAULT "b7e6c5a0-2222-4000-8000-000000000002"
#define ALT_URL_DEFAULT  "maps:/car/instrumentcluster"
#define ALT_URL_MAP      "maps:/car/instrumentcluster/map"
#define ALT_URL_INSTRUCTIONCARD "maps:/car/instrumentcluster/instructioncard"
#define MIBR_DISPLAY_WIDTH_DEFAULT 1010
#define MIBR_DISPLAY_HEIGHT_DEFAULT 376
#define MIBR_DISPLAY_WIDTH_MM_DEFAULT 200
#define MIBR_DISPLAY_HEIGHT_MM_DEFAULT 74

/* Opaque storage. Stock AES_CTR_Context is smaller than this on the target. */
typedef union {
    uint64_t align;
    unsigned char bytes[512];
} aes_ctr_storage_t;

typedef struct {
    uint32_t bodySize;
    uint8_t opcode;
    uint8_t smallParam[3];
    uint8_t params[15 * 8];
} AirPlayScreenHeaderCompat;

/*
 * Diagnostic-only ingress timing. The two Stream-111 timestamp words are kept
 * raw on purpose: their unit/epoch is not yet proven for MU1440. Arrival
 * cadence is measured independently with CLOCK_MONOTONIC so 15/20/30/40-fps
 * transitions can be observed without changing the media path.
 */
typedef struct {
    uint64_t frames_total;
    uint64_t bytes_total;
    uint64_t samples;
    uint64_t window_frames;
    uint64_t window_bytes;
    int64_t window_start_us;
    int64_t last_arrival_us;
    int64_t last_interval_us;
    int64_t min_interval_us;
    int64_t max_interval_us;
    uint32_t ts_word1;
    uint32_t ts_word2;
} mibr_source_timing_t;

typedef OSStatus (*fn_setup_t)(AirPlayReceiverSessionRef, CFDictionaryRef, CFDictionaryRef *);
typedef OSStatus (*fn_start_t)(AirPlayReceiverSessionRef, void *);
typedef void (*fn_teardown_t)(AirPlayReceiverSessionRef, CFDictionaryRef, OSStatus, Boolean *);
typedef CFDictionaryRef (*fn_serverinfo_t)(AirPlayReceiverSessionRef, CFArrayRef, uint8_t *, OSStatus *);
typedef void (*fn_command_completion_t)(OSStatus, CFDictionaryRef, void *);
typedef OSStatus (*fn_sendcmd_t)(AirPlayReceiverSessionRef, CFDictionaryRef, fn_command_completion_t, void *);
typedef OSStatus (*fn_platform_control_t)(AirPlayReceiverSessionRef, uint32_t, CFStringRef, CFTypeRef, CFDictionaryRef, CFDictionaryRef *);
typedef OSStatus (*fn_session_control_t)(AirPlayReceiverSessionRef, uint32_t, CFStringRef, CFTypeRef, CFDictionaryRef, CFDictionaryRef *);
typedef struct {
    int32_t screen;
    int32_t main_audio;
    int32_t phone;
    int32_t speech;
    int32_t speech_detail;
    int32_t turns;
} mibr_mode_state_t;
typedef OSStatus (*fn_make_mode_state_t)(AirPlayReceiverSessionRef, CFDictionaryRef, mibr_mode_state_t *);
typedef OSStatus (*fn_aes_cbc_init_t)(void *, const uint8_t[16], const uint8_t[16], Boolean);
typedef OSStatus (*fn_aes_ctr_init_t)(void *, const uint8_t[16], const uint8_t[16]);
typedef OSStatus (*fn_aes_ctr_update_t)(void *, const void *, size_t, void *);
typedef void (*fn_aes_ctr_final_t)(void *);
typedef void (*fn_derive_screen_t)(const void *, size_t, uint64_t, uint8_t[16], uint8_t[16]);

/* CFLite function types. */
typedef CFStringRef (*fn_cfstr_create_t)(void *, const char *, uint32_t);
typedef const char *(*fn_cfstr_cstr_ptr_t)(CFStringRef, uint32_t);
typedef Boolean (*fn_cfstr_cstr_t)(CFStringRef, char *, CFIndex, uint32_t);
typedef CFTypeID (*fn_cfget_typeid_t)(CFTypeRef);
typedef CFTypeID (*fn_cftypeid_t)(void);
typedef int64_t (*fn_cfget_i64_t)(CFTypeRef, OSStatus *);
typedef CFTypeRef (*fn_cfnumber_create_t)(void *, int, const void *);
typedef Boolean (*fn_cfbool_get_t)(CFTypeRef);
typedef CFIndex (*fn_cfdict_count_t)(CFDictionaryRef);
typedef void (*fn_cfdict_keys_t)(CFDictionaryRef, const void **, const void **);
typedef CFTypeRef (*fn_cfdict_get_t)(CFDictionaryRef, CFTypeRef);
typedef void (*fn_cfdict_set_t)(CFMutableDictionaryRef, CFTypeRef, CFTypeRef);
typedef void (*fn_cfdict_remove_t)(CFMutableDictionaryRef, CFTypeRef);
typedef int64_t (*fn_cfdict_get_i64_t)(CFDictionaryRef, CFStringRef, OSStatus *);
typedef void (*fn_cfdict_set_i64_t)(CFMutableDictionaryRef, CFStringRef, int64_t);
typedef CFMutableDictionaryRef (*fn_cfdict_new_t)(void *, CFIndex, const void *, const void *);
typedef CFIndex (*fn_cfarr_count_t)(CFArrayRef);
typedef CFTypeRef (*fn_cfarr_get_t)(CFArrayRef, CFIndex);
typedef void (*fn_cfarr_append_t)(CFMutableArrayRef, CFTypeRef);
typedef CFMutableArrayRef (*fn_cfarr_new_t)(void *, CFIndex, const void *);
typedef CFMutableArrayRef (*fn_cfarr_copy_t)(void *, CFIndex, CFArrayRef);
typedef const uint8_t *(*fn_cfdata_ptr_t)(CFDataRef);
typedef CFIndex (*fn_cfdata_len_t)(CFDataRef);
typedef CFTypeRef (*fn_cfretain_t)(CFTypeRef);
typedef void (*fn_cfrelease_t)(CFTypeRef);

static fn_setup_t g_setup_trampoline;
static fn_start_t g_start_trampoline;
static fn_teardown_t g_teardown_trampoline;
static fn_platform_control_t g_platform_control_trampoline;
static fn_session_control_t g_session_control_trampoline;
/*
 * Preserve exact stock entry points separately from executable trampolines.
 * This guarantees a true fail-closed fallback when an inline hook cannot be
 * installed: externally-preempted calls still delegate to stock instead of
 * dereferencing a NULL trampoline.
 */
static fn_setup_t g_real_setup;
static fn_start_t g_real_start;
static fn_teardown_t g_real_teardown;
static fn_platform_control_t g_real_platform_control;
static fn_session_control_t g_real_session_control;
static fn_make_mode_state_t g_make_mode_state;
static fn_serverinfo_t g_real_serverinfo;
static fn_sendcmd_t g_sendcmd;
static fn_aes_cbc_init_t g_real_aes_cbc_init;
static fn_aes_ctr_init_t g_aes_ctr_init;
static fn_aes_ctr_update_t g_aes_ctr_update;
static fn_aes_ctr_final_t g_aes_ctr_final;
static fn_derive_screen_t g_derive_screen;

static fn_cfstr_create_t p_CFStringCreateWithCString;
static fn_cfstr_cstr_ptr_t p_CFStringGetCStringPtr;
static fn_cfstr_cstr_t p_CFStringGetCString;
static fn_cfget_typeid_t p_CFGetTypeID;
static fn_cftypeid_t p_CFStringGetTypeID;
static fn_cftypeid_t p_CFDictionaryGetTypeID;
static fn_cftypeid_t p_CFArrayGetTypeID;
static fn_cftypeid_t p_CFNumberGetTypeID;
static fn_cftypeid_t p_CFBooleanGetTypeID;
static fn_cftypeid_t p_CFDataGetTypeID;
static fn_cfget_i64_t p_CFGetInt64;
static fn_cfnumber_create_t p_CFNumberCreate;
static fn_cfbool_get_t p_CFBooleanGetValue;
static fn_cfdata_len_t p_CFDataGetLength;
static fn_cfdata_ptr_t p_CFDataGetBytePtr;
static fn_cfdict_count_t p_CFDictionaryGetCount;
static fn_cfdict_keys_t p_CFDictionaryGetKeysAndValues;
static fn_cfdict_get_t p_CFDictionaryGetValue;
static fn_cfdict_set_t p_CFDictionarySetValue;
static fn_cfdict_remove_t p_CFDictionaryRemoveValue;
static fn_cfdict_get_i64_t p_CFDictionaryGetInt64;
static fn_cfdict_set_i64_t p_CFDictionarySetInt64;
static fn_cfdict_new_t p_CFDictionaryCreateMutable;
static fn_cfarr_count_t p_CFArrayGetCount;
static fn_cfarr_get_t p_CFArrayGetValueAtIndex;
static fn_cfarr_append_t p_CFArrayAppendValue;
static fn_cfarr_new_t p_CFArrayCreateMutable;
static fn_cfarr_copy_t p_CFArrayCreateMutableCopy;
static fn_cfretain_t p_CFRetain;
static fn_cfrelease_t p_CFRelease;
static const void *p_dict_key_callbacks;
static const void *p_dict_val_callbacks;
static const void *p_array_callbacks;
static CFTypeRef p_cfl_boolean_false;

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t g_heartbeat_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t g_capture_lock = PTHREAD_MUTEX_INITIALIZER;
static AirPlayReceiverSessionRef g_active_session;
static uint8_t g_master_key[16];
static int g_master_valid;
static uintptr_t g_security_fn;

static int g_alt_listen = -1;
static int g_alt_client = -1;
static int g_alt_listener_ipv6;
static pthread_t g_alt_thread;
static int g_alt_thread_started;
static aes_ctr_storage_t g_alt_aes;
static int g_alt_aes_valid;

/*
 * Wireless CarPlay paired source (variant c, impl/bridge/ALT_WIRELESS_DESIGN.md). The wireless receiver (libcarplay_hook) owns the
 * pairing key and the ChaCha20-Poly1305 primitive; it exports four mibr_wl_alt_* functions and this library only holds an opaque
 * handle. Used ONLY when no legacy master AES key was captured (wireless has none) and every export is present. The wired path
 * never reaches it: without the exports (or with a wired hook, abi == -1) nothing below is taken.
 */
typedef int (*fn_wl_abi_t)(void);
typedef int (*fn_wl_open_t)(void *session, uint64_t connection_id, void **handle);
typedef int (*fn_wl_frame_t)(void *handle, const uint8_t hdr[128], uint8_t *body, uint32_t *len);
typedef void (*fn_wl_close_t)(void *handle);
static fn_wl_abi_t g_wl_abi;
static fn_wl_open_t g_wl_open;
static fn_wl_frame_t g_wl_frame;
static fn_wl_close_t g_wl_close;
static void *g_alt_paired;
typedef char gen2_screen_header_is_128[(sizeof(AirPlayScreenHeaderCompat)==K_SCREEN_HDR_SIZE)?1:-1];

static int g_tee_listen = -1;
static int g_tee_client = -1;
static uint64_t g_tee_consumer_generation;
static pthread_t g_tee_thread;
static int g_tee_started;
/* V3 diagnostic A/B: no marker = legacy Nagle (TCP_NODELAY=0).
 * The control worker polls the volatile marker every 250 ms; reconnects
 * also apply the current value immediately, without rebuilding GEN2.
 */
static const char *g_tee_nodelay_marker = "/tmp/mibr-alt111-tcp-nodelay.enabled";
static int g_tee_nodelay_attempted = -1; /* -1: new/no socket */
static int g_tee_nodelay_applied = -1;   /* -1: no verified result */

/*
 * Optional local AU framing. Raw Annex-B remains the default transport.
 * M1AU v1 is selected only when a new local renderer connects while the
 * volatile marker exists, so a live TCP connection never changes format.
 *
 * Header layout (56 bytes, numeric fields big-endian):
 *   0x00  char[4]  "M1AU"
 *   0x04  u16      version = 1
 *   0x06  u16      header bytes = 56
 *   0x08  u32      flags: bit0 IDR, bit1 priming(config+IDR),
 *                 bit2 source-time presence known, bit3 source-time present
 *   0x0c  u32      complete Annex-B AU payload bytes
 *   0x10  u64      stream generation
 *   0x18  u64      codec generation
 *   0x20  u64      consumer generation
 *   0x28  u64      source complete-AU ordinal (pre-consumer/drop decisions)
 *   0x30  u8[8]    raw Stream-111 timestamp bytes, unchanged
 */
#define M1AU_HEADER_BYTES 56u
#define M1AU_FLAG_IDR 0x00000001u
#define M1AU_FLAG_PRIMING 0x00000002u
#define M1AU_FLAG_TIME_KNOWN 0x00000004u
#define M1AU_FLAG_TIME_PRESENT 0x00000008u
static const char *g_au_framing_marker = "/tmp/mibr-alt111-au-framing.enabled";
static int g_tee_framed;
static uint8_t g_tee_frame_header[M1AU_HEADER_BYTES];
static size_t g_tee_frame_header_off;
static uint64_t g_tee_frame_header_sequence;

static int g_capture_listen = -1;
static int g_capture_client = -1;
static int g_capture_port = 19821;
static pthread_t g_capture_thread;
static int g_capture_started;
static int g_capture_wait_idr = 1;
static uint64_t g_capture_bytes;
static uint64_t g_capture_chunks;
static uint64_t g_capture_drops;

static int g_enabled = 1;
static int g_alt_port = 6031;
static int g_tee_port = 19820;
static int g_width = 1010;
static int g_height = 376;
static int g_width_mm = 200;
static int g_height_mm = 74;
static int g_fps = 30;
static int g_auto_show = 0;
static int g_viewareas = 1;

/* User-facing settings: /tmp wins over the persistent group files in the MIBR root
 * (config/carplay), then code default. */
#define MIBR_CFG_TEMP_ROOT "/tmp"
#define MIBR_CFG_PERSIST_ROOT MIBR_CARPLAY_CONFIG_DIR
static const char *g_enabled_config_name = "mibr-carplay111-enabled";
static const char *g_fps_config_name = "mibr-carplay111-fps";
static const char *g_url_config_name = "mibr-carplay111-url";
static const char *g_ui_urls_config_name = "mibr-carplay111-ui-urls.conf";
static const char *g_nav_config_name = "mibr-carplay111-nav.conf";
static const char *g_display_config_name = "mibr-carplay111-display.conf";
static const char *g_viewareas_config_name = "mibr-carplay111-viewareas.conf";
static const char *g_compat_profile_config_name = "mibr-carplay111-compat-profile";
static pthread_mutex_t g_settings_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t g_settings_io_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_once_t g_settings_scope_once = PTHREAD_ONCE_INIT;
static pthread_key_t g_settings_scope_key;
static unsigned g_settings_scope_ready;
static struct alt111_settings g_settings_desired, g_settings_advertised, g_settings_active;
static unsigned g_settings_have, g_settings_valid, g_settings_have_advertised, g_settings_have_active;
static unsigned g_settings_active_confirmed;
static uint64_t g_settings_active_control_generation;
static AirPlayReceiverSessionRef g_settings_advertised_session;
static AirPlayReceiverSessionRef g_settings_active_session;
static uint64_t g_settings_active_since_ms; /* diagnostic: age of the active descriptor owner */
static char g_settings_error[256];
static char g_settings_advertised_version[192], g_settings_active_version[192];
static char g_alt_uuid[96] = ALT_UUID_DEFAULT;
static char g_alt_url[160] = ALT_URL_DEFAULT;
static const char *g_log_path = "/tmp/altscreen111.log";
static const char *g_state_path = "/tmp/mibr-carplay111.state";
static const char *g_heartbeat_path = "/tmp/mibr-carplay111.heartbeat";
static const char *g_capture_status_path = "/tmp/mibr-alt111-capture.status";
static const char *g_source_timing_status_path = "/tmp/mibr-alt111-source-timing.status";
static const char *g_source_timing_enable_marker = "/tmp/mibr-alt111-source-timing.enabled";
static const char *g_source_timing_interval_path = "/tmp/mibr-alt111-source-timing-interval-ms";
static pthread_mutex_t g_source_timing_lock = PTHREAD_MUTEX_INITIALIZER;
static mibr_source_timing_t g_source_timing;
static int g_streaming;
static int g_video_config_seen;
static uint64_t g_last_heartbeat_ms;

/* Gen-2 core: all access is serialized through g2_core_lock. */
static pthread_mutex_t g2_core_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t g2_status_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g2_core_cv = PTHREAD_COND_INITIALIZER;
static struct alt111_profile g2_profile;
static struct alt111_control g2_control;
/* Integrated control-plane zoom policy; no implicit vehicle input hook. */
static struct alt111_zoom g2_zoom;
static struct alt111_video g2_video;
static struct alt111_resync g2_resync;
static struct alt111_policy g2_policy;
static struct alt111_recovery_request g2_last_recovery;
static mibr_mode_state_t g2_last_mode_state;
static unsigned g2_last_mode_valid;
static uint64_t g2_mode_sequence;
static uint64_t g2_control_session;
static uint64_t g2_video_stream;
static uint64_t g2_last_dispatched_request;
static uint64_t g2_last_completed_request;
static int g2_last_completion_status;
static unsigned g2_command_ready;
static pthread_t g2_control_thread;
static pthread_t g2_output_thread;
/* V1 optional, receive-only DebugSPI observation; manual parked-test arm only. */
static pthread_t g2_zoom_spi_thread;
static const char *g2_zoom_v1_arm = "/tmp/mibr-alt111-zoom-v1.enabled";
static int g2_workers_started;
static const char *g2_status_path = "/tmp/mibr-alt111-gen2.status";
static const char *g2_reacquire_marker = "/tmp/mibr-alt111-gen2-reacquire";
static const char *g2_diag_stop_marker = "/tmp/mibr-alt111-stop-only";
static const char *g2_diag_show_marker = "/tmp/mibr-alt111-show-only";
static const char *g2_diag_keyframe_marker = "/tmp/mibr-alt111-keyframe-only";
/* observability counters and a one-shot display-update probe.
 * The probe runs ONLY when an operator creates g2_probe186_marker (parked test);
 * nothing in the normal runtime writes it, so the default is OFF. */
static const char *g2_probe186_marker = "/tmp/mibr-alt111-probe186";
static pthread_mutex_t g2_obs_lock = PTHREAD_MUTEX_INITIALIZER;
struct gen2_obs {
    unsigned long long setup110, setup111, td110, td111, tdfull;
    unsigned long long info_builds, preflights;
    unsigned long long probe_runs, probe_sent, probe_done, probe_failed;
    long long probe_last_status;
    unsigned long long probe_last_ms;
    char probe_last[48];
};
static struct gen2_obs g2_obs = { 0,0,0,0,0, 0,0, 0,0,0,0, -1, 0, "none" };
/* P8 window: after a probe panel update, a phone-initiated SETUP(111) WITHOUT
 * features may re-advertise from desired settings instead of being withheld. */
#define G2_PROBE186_WINDOW_MS 15000u
static uint64_t g2_probe186_window_until_ms;

/* per-view scaling. Same key names as the HTML configurator
 * view-profile format (MIBR_NAV_VIEW_PROFILES, view.<center|wide|full>.*), so the
 * configurator can later write exactly what GEN2 applies. Interim: GEN2-local
 * reader, NOT yet in the settings registry (menu/broker untouched); unknown keys
 * (safeArea, carplay, native, guidance, crc32, magic line) are ignored here.
 * Temp file wins over flash.
 *   global.transition.enabled=0|1   global.transition.mode=cycle|panels
 *   global.transition.gap_ms=100..3000   global.transition.min_interval_ms=500..60000
 *   view.wide.geometry.zoom / view.full.geometry.zoom / view.center.geometry.zoom
 *     = inherit|70|85|100|125|150   (inherit = cockpit/scaling.conf cluster value)
 *   (unit area index: 0 Wide, 1 Voll/full, 2 Center)
 * enabled=0 (default) keeps r11 behaviour: /info uses scaling.conf, no 111 op. */
#define G2_VS_TEMP "/tmp/mibr-view-profiles.conf"
#define G2_VS_FLASH MIBR_CONFIG_DIR "/cockpit/view-profiles.conf"
#define G2_VS_MAX_BYTES 16384
struct g2_view_scaling_cfg {
    unsigned enabled, cycle, gap_ms, min_interval_ms, confirm_timeout_ms;
    char zoom[3][8];
    const char *source;
};
/* r13: the transition state lives in the pure coordinator (src/alt111_viewscale.c):
 * requested -> applying -> confirmed | restoring -> rolled_back | failed, plus
 * pending_reconnect. Guarded by g2_obs_lock. A request is only queued here by an
 * acknowledged updateViewArea; the control worker turns it into a coordinator request. */
static struct alt111_vs g2_vss;
static unsigned g2_vs_req_pending, g2_vs_req_area;
static int g2_vs_logged_state = -1;
static const char *g2_view_request_path = "/tmp/mibr-alt111-viewarea-request";
static const char *g2_resync_enable_marker = "/tmp/mibr-alt111-resync.enabled";
static const char *g2_resync_arm_marker = "/tmp/mibr-alt111-resync-arm";
static const char *g2_bridge_status_path = "/tmp/mibr-parity-ts.status";
static const char *g2_d2_config_name = "mibr-carplay111-keyframes.conf";
static const char *g_source_version_config_name = "mibr-carplay111-sourceversion";

#define G2_D2_EVENT_DELAY_DEFAULT_MS 250u
#define G2_D2_MIN_GAP_DEFAULT_MS 1000u
#define G2_D2_WATCHDOG_DEFAULT_MS 1000u
#define G2_D2_EVENT_DELAY_MAX_MS 5000u
#define G2_D2_MIN_GAP_MAX_MS 60000u
#define G2_D2_WATCHDOG_MAX_MS 60000u
#define GEN2_SOURCE_VERSION_DEFAULT "1005.8.1"
#define G2_D2_SOURCE_TURNS 0x01u
#define G2_D2_SOURCE_SUGGEST_UI 0x02u

struct gen2_d2_timing {
    unsigned enabled;
    unsigned event_delay_ms;
    unsigned min_gap_ms;
    unsigned watchdog_ms;
    unsigned source_layer;
};

static unsigned g2_d2_was_enabled;
static unsigned g2_d2_pending_sources;
static uint64_t g2_d2_pending_due_ms;
static uint64_t g2_d2_last_request_ms;
static uint64_t g2_d2_last_seen_idrs;
static uint64_t g2_d2_last_idr_ms;
static uint64_t g2_d2_event_triggers;
static uint64_t g2_d2_watchdog_triggers;
static uint64_t g2_d2_coalesced;

static void gen2_publish_status(void);
static int current_advertised_fps(void);
static int gen2_control_projection_on(AirPlayReceiverSessionRef session);
static void gen2_control_release(void);
static void gen2_set_command_ready(unsigned ready);
static void gen2_video_begin_current(void);
static void gen2_video_end_current(void);
static void gen2_close_consumer(void);
static void gen2_keyframe_intent(unsigned reason);
static int g2_calib_active,g2_calib_wait_idr;
static uint8_t g2_calib_ts[8];
static uint8_t g2_phone_params[1024];
static size_t g2_phone_params_n;
static void gen2_calib_note_config(const uint8_t *p,size_t n);
static int gen2_calib_take_frame(const uint8_t *p,size_t n,const uint8_t ts[8]);
static void gen2_resync_poll(void);
static void gen2_resync_snapshot_locked(struct alt111_resync_snapshot *snap);
static const char *config_layer_name(unsigned layer);
static void gen2_d2_timing_load(struct gen2_d2_timing *cfg);
static void source_version_value(char *out, size_t cap,
                                 unsigned *preserve_stock,
                                 unsigned *source_layer);
static void gen2_d2_schedule(unsigned source, const char *label);
static void tee_drop_client_locked(void);
static void capture_drop_client_locked(void);
static void capture_mirror_send(const uint8_t *p, size_t n,
                                const struct alt111_output_ticket *ticket);
static int start_capture_server(void);

static void logf_u2(const char *fmt, ...)
{
    char buf[768];
    int fd;
    int n;
    va_list ap;
    struct timespec ts;
    clock_gettime(CLOCK_REALTIME, &ts);
    n = snprintf(buf, sizeof(buf), "%ld.%03ld [altscreen111] ", (long)ts.tv_sec, ts.tv_nsec / 1000000L);
    if (n < 0) return;
    va_start(ap, fmt);
    n += vsnprintf(buf + n, (n < (int)sizeof(buf)) ? sizeof(buf) - (size_t)n : 0, fmt, ap);
    va_end(ap);
    if (n < 0) return;
    if ((size_t)n >= sizeof(buf) - 2) n = (int)sizeof(buf) - 2;
    buf[n++] = '\n';
    fd = open(g_log_path, O_WRONLY | O_CREAT | O_APPEND, 0644);
    if (fd >= 0) { (void)write(fd, buf, (size_t)n); close(fd); }
}

static uint64_t monotonic_ms(void)
{
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0;
    return (uint64_t)ts.tv_sec * 1000u + (uint64_t)(ts.tv_nsec / 1000000L);
}

static int64_t monotonic_us(void)
{
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0;
    return (int64_t)ts.tv_sec * 1000000LL + (int64_t)(ts.tv_nsec / 1000L);
}

static unsigned source_timing_interval_ms(void)
{
    char b[24];
    int fd, v = 1000;
    ssize_t n;
    fd=open(g_source_timing_interval_path,O_RDONLY);
    if(fd<0)return 1000u;
    n=read(fd,b,sizeof(b)-1u);
    close(fd);
    if(n<=0)return 1000u;
    b[n]='\0';
    v=atoi(b);
    if(v<250||v>5000)return 1000u;
    return (unsigned)v;
}

static void source_timing_reset(void)
{
    pthread_mutex_lock(&g_source_timing_lock);
    memset(&g_source_timing,0,sizeof(g_source_timing));
    pthread_mutex_unlock(&g_source_timing_lock);
    (void)unlink(g_source_timing_status_path);
}

static void source_timing_write_locked(const char *state, int64_t now_us)
{
    char b[1024], tmp[160];
    int fd, n;
    int64_t elapsed_us;
    uint64_t fps_x100 = 0, bps = 0;

    elapsed_us = g_source_timing.window_start_us > 0 ?
        now_us - g_source_timing.window_start_us : 0;
    if(elapsed_us > 0 && g_source_timing.window_frames > 1) {
        /*
         * The elapsed interval runs from the first frame arrival to the latest
         * frame arrival, so N frames contain N-1 frame intervals. Counting N
         * here would bias a one-second 30-fps window upward by roughly 1 fps.
         */
        fps_x100 = ((g_source_timing.window_frames - 1u) * 100000000ULL) /
                   (uint64_t)elapsed_us;
        /*
         * window_bytes intentionally excludes the first frame in the window;
         * it therefore measures bytes that arrived during this exact interval.
         */
        bps = (g_source_timing.window_bytes * 8000000ULL) /
              (uint64_t)elapsed_us;
    }

    n=snprintf(b,sizeof(b),
        "state=%s\n"
        "sample_seq=%llu\n"
        "configured_max_fps=%d\n"
        "frames_total=%llu\n"
        "bytes_total=%llu\n"
        "window_elapsed_us=%lld\n"
        "window_frames=%llu\n"
        "window_bytes=%llu\n"
        "source_arrival_fps_x100=%llu\n"
        "source_input_bps=%llu\n"
        "source_arrival_last_us=%lld\n"
        "source_arrival_min_us=%lld\n"
        "source_arrival_max_us=%lld\n"
        "source_ts_word1=0x%08x\n"
        "source_ts_word2=0x%08x\n",
        state?state:"running",
        (unsigned long long)g_source_timing.samples,
        current_advertised_fps(),
        (unsigned long long)g_source_timing.frames_total,
        (unsigned long long)g_source_timing.bytes_total,
        (long long)elapsed_us,
        (unsigned long long)g_source_timing.window_frames,
        (unsigned long long)g_source_timing.window_bytes,
        (unsigned long long)fps_x100,
        (unsigned long long)bps,
        (long long)g_source_timing.last_interval_us,
        (long long)g_source_timing.min_interval_us,
        (long long)g_source_timing.max_interval_us,
        (unsigned)g_source_timing.ts_word1,
        (unsigned)g_source_timing.ts_word2);
    if(n<=0)return;
    if((size_t)n>=sizeof(b))n=(int)sizeof(b)-1;
    snprintf(tmp,sizeof(tmp),"%s.tmp.%d",g_source_timing_status_path,(int)getpid());
    fd=open(tmp,O_WRONLY|O_CREAT|O_TRUNC,0644);
    if(fd<0)return;
    if(write(fd,b,(size_t)n)==(ssize_t)n){
        close(fd);
        if(rename(tmp,g_source_timing_status_path)==0)return;
    } else {
        close(fd);
    }
    (void)unlink(tmp);
    fd=open(g_source_timing_status_path,O_WRONLY|O_CREAT|O_TRUNC,0644);
    if(fd>=0){(void)write(fd,b,(size_t)n);close(fd);}
}

static void source_timing_note_frame(const AirPlayScreenHeaderCompat *h, size_t bytes)
{
    int64_t now_us, dt;
    uint32_t w1=0, w2=0;
    unsigned interval_ms;

    if(!h)return;
    now_us=monotonic_us();
    memcpy(&w1,h->params,sizeof(w1));
    memcpy(&w2,h->params+4,sizeof(w2));

    pthread_mutex_lock(&g_source_timing_lock);
    if(g_source_timing.window_start_us==0){
        g_source_timing.window_start_us=now_us;
        g_source_timing.window_frames=1u;
        g_source_timing.window_bytes=0u;
    } else {
        ++g_source_timing.window_frames;
        /* Bytes for frame 2..N span the measured first->last arrival interval. */
        g_source_timing.window_bytes+=(uint64_t)bytes;
    }
    if(g_source_timing.last_arrival_us>0){
        dt=now_us-g_source_timing.last_arrival_us;
        g_source_timing.last_interval_us=dt;
        if(g_source_timing.min_interval_us==0||dt<g_source_timing.min_interval_us)
            g_source_timing.min_interval_us=dt;
        if(dt>g_source_timing.max_interval_us)g_source_timing.max_interval_us=dt;
    }
    g_source_timing.last_arrival_us=now_us;
    ++g_source_timing.frames_total;
    g_source_timing.bytes_total+=(uint64_t)bytes;
    g_source_timing.ts_word1=w1;
    g_source_timing.ts_word2=w2;

    interval_ms=source_timing_interval_ms();
    if(access(g_source_timing_enable_marker,F_OK)==0 &&
       now_us-g_source_timing.window_start_us >= (int64_t)interval_ms*1000LL){
        ++g_source_timing.samples;
        source_timing_write_locked("running",now_us);
        g_source_timing.window_frames=0;
        g_source_timing.window_bytes=0;
        /* Next accepted frame becomes the exact start of the next window. */
        g_source_timing.window_start_us=0;
        g_source_timing.min_interval_us=0;
        g_source_timing.max_interval_us=0;
    }
    pthread_mutex_unlock(&g_source_timing_lock);
}

static void source_timing_finish(void)
{
    int64_t now_us=monotonic_us();
    pthread_mutex_lock(&g_source_timing_lock);
    /*
     * Do not overwrite the most recent useful cadence snapshot with an empty
     * zero-rate window when the stream disconnects while static/idle.
     */
    if(access(g_source_timing_enable_marker,F_OK)==0 &&
       g_source_timing.window_frames>1){
        ++g_source_timing.samples;
        source_timing_write_locked("disconnected",now_us);
    }
    pthread_mutex_unlock(&g_source_timing_lock);
}

static unsigned gen2_d2_enabled(void)
{
    struct gen2_d2_timing cfg;
    gen2_d2_timing_load(&cfg);
    return cfg.enabled ? 1u : 0u;
}

static void gen2_d2_schedule(unsigned source, const char *label)
{
    struct gen2_d2_timing timing;
    uint64_t now = monotonic_ms();
    uint64_t due;
    uint64_t last_request = 0;
    unsigned active = 0;
    unsigned pending = 0;
    int enabled = gen2_d2_enabled() ? 1 : 0;

    if(!enabled) return;
    gen2_d2_timing_load(&timing);
    due = now + timing.event_delay_ms;

    pthread_mutex_lock(&g2_core_lock);
    if(g2_d2_last_request_ms && timing.min_gap_ms &&
       due < g2_d2_last_request_ms + timing.min_gap_ms)
        due = g2_d2_last_request_ms + timing.min_gap_ms;

    if(g2_resync.state == ALT111_RESYNC_NEED_IDR) {
        ++g2_d2_coalesced;
        active = 1;
    } else {
        /*
         * Re-arm the debounce window from the newest event.  This intentionally
         * coalesces suggestUI + turns bursts into one IDR request after the
         * scene transition has had time to land on Stream 111.
         */
        g2_d2_pending_sources |= source;
        g2_d2_pending_due_ms = due;
        ++g2_d2_event_triggers;
        pending = g2_d2_pending_sources;
    }
    last_request = g2_d2_last_request_ms;
    pthread_mutex_unlock(&g2_core_lock);

    logf_u2("GEN2 D2 EVENT source=%s action=%s pending=0x%x due_ms=%llu last_request_ms=%llu delay_ms=%u min_gap_ms=%u timing_source=%s",
            label?label:"unknown",active?"coalesced-active":"scheduled",pending,
            (unsigned long long)due,(unsigned long long)last_request,
            timing.event_delay_ms,timing.min_gap_ms,
            config_layer_name(timing.source_layer));
}

static void capture_publish_status(const char *state)
{
    char b[320];
    int fd, n, client, wait_idr;
    uint64_t bytes, chunks, drops;

    pthread_mutex_lock(&g_capture_lock);
    client = g_capture_client >= 0 ? 1 : 0;
    wait_idr = g_capture_wait_idr;
    bytes = g_capture_bytes;
    chunks = g_capture_chunks;
    drops = g_capture_drops;
    pthread_mutex_unlock(&g_capture_lock);

    n = snprintf(b, sizeof(b),
                 "state=%s\nport=%d\nclient=%d\nwait_idr=%d\nbytes=%llu\nchunks=%llu\ndrops=%llu\n",
                 state ? state : "unknown", g_capture_port, client, wait_idr,
                 (unsigned long long)bytes,
                 (unsigned long long)chunks,
                 (unsigned long long)drops);
    if (n <= 0) return;
    if ((size_t)n >= sizeof(b)) n = (int)sizeof(b) - 1;
    fd = open(g_capture_status_path, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (fd >= 0) {
        (void)write(fd, b, (size_t)n);
        close(fd);
    }
}

static void publish_state(const char *state)
{
    int fd;
    size_t n;
    if (!state) return;
    fd = open(g_state_path, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (fd >= 0) {
        n = strlen(state);
        (void)write(fd, state, n);
        (void)write(fd, "\n", 1);
        close(fd);
    }
}

static void publish_video_heartbeat_internal(int force)
{
    char b[48];
    int fd;
    int n;
    uint64_t now = monotonic_ms();

    pthread_mutex_lock(&g_heartbeat_lock);
    if (!force && now && g_last_heartbeat_ms && now - g_last_heartbeat_ms < 250u) {
        pthread_mutex_unlock(&g_heartbeat_lock);
        return;
    }
    if (force && now <= g_last_heartbeat_ms) now = g_last_heartbeat_ms + 1u;
    g_last_heartbeat_ms = now;
    n = snprintf(b, sizeof(b), "%llu\n", (unsigned long long)now);
    if (n > 0) {
        fd = open(g_heartbeat_path, O_WRONLY | O_CREAT | O_TRUNC, 0644);
        if (fd >= 0) {
            (void)write(fd, b, (size_t)n);
            close(fd);
        }
    }
    pthread_mutex_unlock(&g_heartbeat_lock);
}

static void publish_video_heartbeat(void)
{
    publish_video_heartbeat_internal(0);
}

static void publish_video_heartbeat_force(void)
{
    publish_video_heartbeat_internal(1);
}

static void publish_video_heartbeat_source_arm(void)
{
    int need_arm;
    pthread_mutex_lock(&g_heartbeat_lock);
    need_arm = (g_last_heartbeat_ms == 0);
    pthread_mutex_unlock(&g_heartbeat_lock);
    if (need_arm) publish_video_heartbeat_force();
}

static void clear_video_heartbeat(void)
{
    pthread_mutex_lock(&g_heartbeat_lock);
    g_last_heartbeat_ms = 0;
    (void)unlink(g_heartbeat_path);
    pthread_mutex_unlock(&g_heartbeat_lock);
}

static void clear_video_observer(void)
{
    g_streaming = 0;
    g_video_config_seen = 0;
    clear_video_heartbeat();
}

static int env_i(const char *name, int defv)
{
    const char *s = getenv(name);
    return (s && *s) ? atoi(s) : defv;
}

static void env_s(const char *name, char *dst, size_t cap, const char *defv)
{
    const char *s = getenv(name);
    if (!s || !*s) s = defv;
    snprintf(dst, cap, "%s", s);
}

static CFStringRef s_cf(const char *s);

/*
 * Persistent A/B controls are intentionally file-based so the vehicle can
 * switch protocol variants without replacing/recompiling the injected binary.
 */
static const char *config_layer_name(unsigned layer)
{
    if(layer==2u)return "temp";
    if(layer==1u)return "persistent";
    return "default";
}

struct gen2_settings_scope {
    struct alt111_settings settings;
    char actual_source_version[192];
    unsigned descriptor_complete;
    unsigned valid;
    unsigned internal_build;  /* r13: probe/transition descriptor build, not a phone /info */
};

static void settings_scope_init(void)
{
    g_settings_scope_ready=pthread_key_create(&g_settings_scope_key,NULL)==0;
}

static struct gen2_settings_scope *settings_scope(void)
{
    pthread_once(&g_settings_scope_once,settings_scope_init);
    return g_settings_scope_ready ? pthread_getspecific(g_settings_scope_key) : NULL;
}

static int settings_refresh(void)
{
    static const struct alt111_settings_paths paths={MIBR_CFG_TEMP_ROOT,MIBR_CFG_PERSIST_ROOT};
    static unsigned failed_attempts;
    struct alt111_settings *next=malloc(sizeof(*next));
    struct alt111_policy_config policy;
    char error[256]={0};
    unsigned log_failed=0,recovered=0;
    int rc;
    if(!next)return -1;
    pthread_mutex_lock(&g_settings_io_lock);
    rc=alt111_settings_load(&paths,next,error,sizeof(error));
    /* Count under the existing process-local IO mutex; log only after the
     * shared settings lock has been released. No values/credentials logged. */
    if(rc){
        if(failed_attempts<0xffffffffu)++failed_attempts;
        if(failed_attempts==1u || (failed_attempts%16u)==0u)log_failed=failed_attempts;
    }else{recovered=failed_attempts;failed_attempts=0;}
    if(log_failed || recovered){
        struct timespec stamp={0,0};
        unsigned long long ms;
        (void)clock_gettime(CLOCK_MONOTONIC,&stamp);
        ms=(unsigned long long)stamp.tv_sec*1000u+(unsigned long long)stamp.tv_nsec/1000000u;
        if(log_failed)logf_u2("SETTINGS_REFRESH_FAILED mono_ms=%llu pid=%ld failed_attempts=%u error=%s",
                            ms,(long)getpid(),log_failed,error);
        else logf_u2("SETTINGS_REFRESH_RECOVERED mono_ms=%llu pid=%ld failed_attempts=%u",
                     ms,(long)getpid(),recovered);
    }
    /* Publish under the same IO mutex as the load: a slower concurrent refresh must not overwrite a newer snapshot. */
    pthread_mutex_lock(&g_settings_lock);
    g_settings_valid=rc==0;
    if(rc==0){
        g_settings_desired=*next;g_settings_have=1;g_settings_error[0]=0;
        if(g_settings_have_active)alt111_settings_runtime_overlay(&g_settings_active,next,ALT111_OVERLAY_LIVE);
    }
    else snprintf(g_settings_error,sizeof(g_settings_error),"%s",error);
    pthread_mutex_unlock(&g_settings_lock);
    pthread_mutex_unlock(&g_settings_io_lock);
    if(rc==0){
        alt111_settings_policy(next,&policy);
        pthread_mutex_lock(&g2_core_lock);
        (void)alt111_policy_configure(&g2_policy,&policy);
        g2_control.showui_keyframe=policy.showui;
        pthread_mutex_unlock(&g2_core_lock);
    }
    free(next);
    return rc;
}

static int read_layered_value(const char *name, char *out, size_t cap,
                              unsigned *source_layer)
{
    struct gen2_settings_scope *scope=settings_scope();
    const struct alt111_settings *snapshot;
    unsigned i;
    int n=-1;
    if(source_layer)*source_layer=0u;
    if(!name||!out||cap<2u)return -1;
    pthread_mutex_lock(&g_settings_lock);
    snapshot=scope ? &scope->settings : g_settings_have ? &g_settings_desired : NULL;
    if(snapshot){
        for(i=0;i<ALTSET_COUNT;++i){
            const struct alt111_setting_descriptor *d=alt111_setting(i);
            if(strcmp(d->basename,name))continue;
            if(source_layer)*source_layer=snapshot->layer[i];
            if(!d->field[0]){
                n=snprintf(out,cap,"%s",snapshot->value[i]);
                if(n<0||(size_t)n>=cap)n=-1;
            }else n=alt111_settings_render_group(snapshot,d->group,out,cap);
            break;
        }
    }
    pthread_mutex_unlock(&g_settings_lock);
    return n>=0 ? 0 : -1;
}

static unsigned read_layered_bool(const char *name, unsigned defv,
                                  unsigned *source_layer)
{
    char b[24];
    unsigned layer=0u;
    if(read_layered_value(name,b,sizeof(b),&layer)!=0){
        if(source_layer)*source_layer=0u;
        return defv?1u:0u;
    }
    if(strcmp(b,"1")==0||strcmp(b,"on")==0||strcmp(b,"yes")==0||strcmp(b,"true")==0){
        if(source_layer)*source_layer=layer;
        return 1u;
    }
    if(strcmp(b,"0")==0||strcmp(b,"off")==0||strcmp(b,"no")==0||strcmp(b,"false")==0){
        if(source_layer)*source_layer=layer;
        return 0u;
    }
    if(source_layer)*source_layer=0u;
    return defv?1u:0u;
}

static unsigned master_enabled(void)
{
    struct gen2_settings_scope *scope=settings_scope();
    unsigned valid;
    pthread_mutex_lock(&g_settings_lock);valid=scope ? scope->valid : g_settings_valid;pthread_mutex_unlock(&g_settings_lock);
    return valid && read_layered_bool(g_enabled_config_name,0u,NULL);
}


static int compat_profile_classic_single_view(void)
{
    char b[48];
    return read_layered_value(g_compat_profile_config_name,b,sizeof(b),NULL)==0 &&
           (strcmp(b,"classic_single_view")==0 || strcmp(b,"mibr_dual_view")==0);
}

static int compat_profile_exact_reference(void)
{
    char b[48];
    return read_layered_value(g_compat_profile_config_name,b,sizeof(b),NULL)==0 &&
           strcmp(b,"classic_single_view")==0;
}


static int config_line_value(const char *blob, const char *key,
                             char *out, size_t cap)
{
    const char *p,*e;
    size_t klen,n;
    if(!blob||!key||!out||cap<2u)return -1;
    out[0]='\0';
    klen=strlen(key);
    p=blob;
    while(*p){
        while(*p=='\r'||*p=='\n')++p;
        if(strncmp(p,key,klen)==0 && p[klen]=='='){
            p+=klen+1u;
            e=p;
            while(*e && *e!='\r' && *e!='\n')++e;
            n=(size_t)(e-p);
            while(n>0u && (p[n-1]==' '||p[n-1]=='\t'))--n;
            if(n>=cap)n=cap-1u;
            memcpy(out,p,n);
            out[n]='\0';
            return n?0:-1;
        }
        while(*p && *p!='\r' && *p!='\n')++p;
    }
    return -1;
}

static int config_line_int(const char *blob, const char *key, int *out)
{
    char b[32],*end=NULL;
    long v;
    if(!out||config_line_value(blob,key,b,sizeof(b))!=0)return -1;
    errno=0;
    v=strtol(b,&end,10);
    if(errno||!end||*end)return -1;
    if(v<(long)INT32_MIN||v>(long)INT32_MAX)return -1;
    *out=(int)v;
    return 0;
}

struct mibr_nav_config {
    unsigned query;
    char surface[24];
    char eta[16];
    char speed[16];
    char compass[16];
    char maneuver[24];
    unsigned source_layer;
};

struct mibr_display_config {
    int width;
    int height;
    int width_mm;
    int height_mm;
    char uuid[96];
    unsigned source_layer;
};

struct mibr_viewarea_item {
    int x,y,w,h;
    int safe_x,safe_y,safe_w,safe_h;
    int adjacent;
};

struct mibr_viewareas_config {
    unsigned enabled;
    unsigned count;
    unsigned initial;
    unsigned transition_ms;
    struct mibr_viewarea_item view[3];
    unsigned source_layer;
};

static void load_viewareas_config(struct mibr_viewareas_config *cfg);

static void gen2_d2_timing_load(struct gen2_d2_timing *cfg)
{
    if(!cfg)return;
    /* The producer policy replaces the legacy D2 Wallclock timer. */
    memset(cfg,0,sizeof(*cfg));
}

static int current_advertised_fps(void)
{
    char b[16];
    int v;
    if(read_layered_value(g_fps_config_name,b,sizeof(b),NULL)!=0)return g_fps;
    v=atoi(b);
    if(v==20||v==25||v==30||v==40||v==60)return v;
    return g_fps;
}

/* Never mirror the phone's requested "features". Only extend the receiver's
 * own accepted list. Preserve unknown stock features and avoid duplicates. */
static int feature_in_array(CFArrayRef a,const char *name)
{
    CFIndex i,n;
    if(!a)return 0;
    n=p_CFArrayGetCount(a);
    for(i=0;i<n;++i){
        CFTypeRef e=p_CFArrayGetValueAtIndex(a,i);
        char buf[96];
        if(e && p_CFGetTypeID(e)==p_CFStringGetTypeID() &&
           p_CFStringGetCString((CFStringRef)e,buf,sizeof(buf),CF_UTF8) &&
           !strcmp(buf,name))return 1;
    }
    return 0;
}
static int merge_reference_features(CFMutableDictionaryRef response, const char *feature_key)
{
    CFStringRef k=NULL,alt=NULL,va=NULL,iap=NULL;
    CFArrayRef old=NULL;
    CFMutableArrayRef a=NULL;
    int ok=0, classic=compat_profile_classic_single_view();
    struct mibr_viewareas_config cfg;
    if(!response)return 0;
    load_viewareas_config(&cfg);
    k=s_cf(feature_key);
    if(!k)goto done;
    old=(CFArrayRef)p_CFDictionaryGetValue(response,k);
    if(old && p_CFGetTypeID(old)!=p_CFArrayGetTypeID())goto done;
    a=old ? p_CFArrayCreateMutableCopy(NULL,0,old)
          : p_CFArrayCreateMutable(NULL,0,p_array_callbacks);
    if(!a)goto done;
    alt=s_cf("altScreen");
    if(!alt)goto done;
    if(!feature_in_array(a,"altScreen"))p_CFArrayAppendValue(a,alt);
    if(cfg.enabled){
        va=s_cf("viewAreas");
        if(!va)goto done;
        if(!feature_in_array(a,"viewAreas"))p_CFArrayAppendValue(a,va);
    }
    if(classic && !feature_in_array(a,"iAPChannel")){
        iap=s_cf("iAPChannel");
        if(!iap)goto done;
        p_CFArrayAppendValue(a,iap);
    }
    p_CFDictionarySetValue(response,k,a);
    ok=1;
done:
    if(a)p_CFRelease(a);
    if(iap)p_CFRelease(iap);
    if(va)p_CFRelease(va);
    if(alt)p_CFRelease(alt);
    if(k)p_CFRelease(k);
    return ok;
}
static int set_reference_enabled_features(CFMutableDictionaryRef response)
{
    return merge_reference_features(response,"enabledFeatures");
}

static int source_version_is_valid(const char *s)
{
    return s && strcmp(s,"stock") && alt111_setting_validate(ALTSET_SOURCEVERSION,s)==0;
}

static void source_version_value(char *out, size_t cap,
                                 unsigned *preserve_stock,
                                 unsigned *source_layer)
{
    char b[32];
    unsigned layer=0u;
    if(!out || cap<2u) return;
    snprintf(out,cap,"%s",GEN2_SOURCE_VERSION_DEFAULT);
    if(preserve_stock) *preserve_stock=0u;
    if(source_layer) *source_layer=0u;
    if(read_layered_value(g_source_version_config_name,b,sizeof(b),&layer)!=0)return;
    if(strcmp(b,"stock")==0){
        if(preserve_stock)*preserve_stock=1u;
        if(source_layer)*source_layer=layer;
        snprintf(out,cap,"%s","stock");
        return;
    }
    if(!source_version_is_valid(b))return;
    snprintf(out,cap,"%s",b);
    if(source_layer)*source_layer=layer;
}

static int mibr_rect_valid(int x,int y,int w,int h,int full_w,int full_h)
{
    return x>=0 && y>=0 && w>0 && h>0 &&
           x<full_w && y<full_h && x+w<=full_w && y+h<=full_h;
}

static void load_nav_config(struct mibr_nav_config *cfg)
{
    char blob[1024],v[64];
    unsigned layer=0u;
    if(!cfg)return;
    memset(cfg,0,sizeof(*cfg));
    cfg->query=0u;
    snprintf(cfg->surface,sizeof(cfg->surface),"%s","base");
    snprintf(cfg->eta,sizeof(cfg->eta),"%s","yes");
    snprintf(cfg->speed,sizeof(cfg->speed),"%s","user");
    snprintf(cfg->compass,sizeof(cfg->compass),"%s","user");
    snprintf(cfg->maneuver,sizeof(cfg->maneuver),"%s","none");
    if(read_layered_value(g_nav_config_name,blob,sizeof(blob),&layer)!=0)return;
    cfg->source_layer=layer;

    if(config_line_value(blob,"query",v,sizeof(v))==0)
        cfg->query=(strcmp(v,"1")==0||strcmp(v,"on")==0||strcmp(v,"yes")==0)?1u:0u;
    if(config_line_value(blob,"surface",v,sizeof(v))==0 &&
       (strcmp(v,"base")==0||strcmp(v,"map")==0||strcmp(v,"instructioncard")==0))
        snprintf(cfg->surface,sizeof(cfg->surface),"%s",v);
    if(config_line_value(blob,"showETA",v,sizeof(v))==0 &&
       (strcmp(v,"yes")==0||strcmp(v,"no")==0||strcmp(v,"user")==0))
        snprintf(cfg->eta,sizeof(cfg->eta),"%s",v);
    if(config_line_value(blob,"showSpeedLimit",v,sizeof(v))==0 &&
       (strcmp(v,"yes")==0||strcmp(v,"no")==0||strcmp(v,"user")==0))
        snprintf(cfg->speed,sizeof(cfg->speed),"%s",v);
    if(config_line_value(blob,"showCompass",v,sizeof(v))==0 &&
       (strcmp(v,"yes")==0||strcmp(v,"no")==0||strcmp(v,"user")==0))
        snprintf(cfg->compass,sizeof(cfg->compass),"%s",v);
    if(config_line_value(blob,"maneuverLayout",v,sizeof(v))==0 &&
       (strcmp(v,"none")==0||strcmp(v,"left")==0||strcmp(v,"right")==0||
        strcmp(v,"top")==0||strcmp(v,"leftAligned")==0||
        strcmp(v,"rightAligned")==0||strcmp(v,"topAligned")==0))
        snprintf(cfg->maneuver,sizeof(cfg->maneuver),"%s",v);
}

static void load_display_config(struct mibr_display_config *cfg)
{
    char blob[768],v[128];
    unsigned layer=0u;
    int n;
    if(!cfg)return;
    memset(cfg,0,sizeof(*cfg));
    cfg->width=MIBR_DISPLAY_WIDTH_DEFAULT;
    cfg->height=MIBR_DISPLAY_HEIGHT_DEFAULT;
    cfg->width_mm=MIBR_DISPLAY_WIDTH_MM_DEFAULT;
    cfg->height_mm=MIBR_DISPLAY_HEIGHT_MM_DEFAULT;
    snprintf(cfg->uuid,sizeof(cfg->uuid),"%s",ALT_UUID_DEFAULT);
    if(read_layered_value(g_display_config_name,blob,sizeof(blob),&layer)!=0)return;
    cfg->source_layer=layer;

    if(config_line_int(blob,"widthPixels",&n)==0 && n>0 && n<=4096)cfg->width=n;
    if(config_line_int(blob,"heightPixels",&n)==0 && n>0 && n<=2160)cfg->height=n;
    if(config_line_int(blob,"widthPhysical",&n)==0 && n>0 && n<=2000)cfg->width_mm=n;
    if(config_line_int(blob,"heightPhysical",&n)==0 && n>0 && n<=2000)cfg->height_mm=n;
    if(config_line_value(blob,"uuid",v,sizeof(v))==0 && strlen(v)==36u)
        snprintf(cfg->uuid,sizeof(cfg->uuid),"%s",v);
}

static void viewareas_defaults(struct mibr_viewareas_config *cfg)
{
    struct mibr_display_config display;
    load_display_config(&display);
    memset(cfg,0,sizeof(*cfg));
    cfg->enabled=1u;
    cfg->count=2u;
    cfg->initial=0u;
    cfg->transition_ms=0u;

    cfg->view[0].x=0; cfg->view[0].y=0;
    cfg->view[0].w=display.width; cfg->view[0].h=display.height;
    cfg->view[0].safe_x=0; cfg->view[0].safe_y=0;
    cfg->view[0].safe_w=display.width; cfg->view[0].safe_h=display.height;
    cfg->view[0].adjacent=1;

    cfg->view[1].x=0; cfg->view[1].y=0;
    cfg->view[1].w=display.width; cfg->view[1].h=display.height;
    cfg->view[1].safe_x=0; cfg->view[1].safe_y=0;
    cfg->view[1].safe_w=display.width; cfg->view[1].safe_h=display.height;
    if(display.width==1010 && display.height==376){
        cfg->view[1].safe_y=58;
        cfg->view[1].safe_w=1010;
        cfg->view[1].safe_h=248;
    }
    cfg->view[1].adjacent=0;

    /* Third area "Center" (three-view line): same ViewArea, the narrow safe band between the dials. */
    cfg->view[2].x=0; cfg->view[2].y=0;
    cfg->view[2].w=display.width; cfg->view[2].h=display.height;
    cfg->view[2].safe_x=0; cfg->view[2].safe_y=0;
    cfg->view[2].safe_w=display.width; cfg->view[2].safe_h=display.height;
    if(display.width==1010 && display.height==376){
        cfg->view[2].safe_x=370;
        cfg->view[2].safe_y=58;
        cfg->view[2].safe_w=256;
        cfg->view[2].safe_h=248;
    }
    cfg->view[2].adjacent=0;
}

/* Host tests point these at a temporary directory. */
#ifndef MIBR_GEN2_SAFE_PATH_FMT
#define MIBR_GEN2_SAFE_PATH_FMT MIBR_CONFIG_DIR "/cockpit/%s.conf"
#endif
#ifndef MIBR_GEN2_PLATFORM_DEFAULTS
#define MIBR_GEN2_PLATFORM_DEFAULTS MIBR_CONFIG_DIR "/platform/defaults.conf"
#endif

/* 1 when a safe.* key of view i comes from a stored layer (persistent or
 * temp), i.e. a user or migration set it; a platform default must then not
 * shadow it. */
static unsigned viewarea_safe_stored(int i)
{
    static const char *const field[4]={"x","y","w","h"};
    struct gen2_settings_scope *scope=settings_scope();
    const struct alt111_settings *snapshot;
    char key[40];
    unsigned stored=0u;
    int k,id;
    pthread_mutex_lock(&g_settings_lock);
    snapshot=scope ? &scope->settings : g_settings_have ? &g_settings_desired : NULL;
    for(k=0;snapshot&&k<4;++k){
        snprintf(key,sizeof(key),"viewarea.%d.safe.%s",i,field[k]);
        id=alt111_setting_find(key);
        if(id>=0&&snapshot->layer[id]!=ALT111_PROFILE)stored=1u;
    }
    pthread_mutex_unlock(&g_settings_lock);
    return stored;
}

/* Safe area precedence: the menu choice (broker-owned file
 * "...\nrevision=N\nvalue=x,y,w,h\n") > a stored registry value > the
 * platform default > the compiled profile. A present but invalid broker file
 * leaves the configured area untouched. */
/* safe areas live in the shared view profile (MIBR_NAV_VIEW_PROFILES/3, broker is the only
 * writer, same file as the HTML configurator). Returns 1 and the rectangle when the profile holds all four keys of the
 * view, 0 when the profile exists without them (=> platform default / stored registry value), -1 when there is no
 * valid profile (=> legacy safe-<view>.conf, migration source until the broker writes the profile). */
#ifndef MIBR_GEN2_VIEW_PROFILE
#define MIBR_GEN2_VIEW_PROFILE MIBR_CONFIG_DIR "/cockpit/view-profiles.conf"
#endif
static uint32_t g2_profile_crc32(const char *p,size_t n)
{
    uint32_t v=0xFFFFFFFFu;size_t i;int j;
    for(i=0;i<n;i++){v^=(unsigned char)p[i];for(j=0;j<8;j++)v=(v>>1)^((v&1u)?0xEDB88320u:0u);}
    return v^0xFFFFFFFFu;
}
/* Validated profile text (magic + crc32 last) from path into a malloc'd buffer, or NULL. */
static char *g2_profile_text(const char *path,const char **why)
{
    static const char magic[]="MIBR_NAV_VIEW_PROFILES/3\n";
    char *b,*crc,want[24];
    int fd,n=-1;
    *why="missing";
    fd=open(path,O_RDONLY);
    if(fd<0)return NULL;
    b=(char*)malloc(16384);
    if(b)n=(int)read(fd,b,16383);
    close(fd);
    if(!b)return NULL;
    if(n<=0){free(b);*why="empty";return NULL;}
    b[n]='\0';
    crc=strstr(b,"\ncrc32=");
    if(strncmp(b,magic,sizeof(magic)-1)||!crc){free(b);*why="format";return NULL;}
    snprintf(want,sizeof(want),"\ncrc32=%08x\n",(unsigned)g2_profile_crc32(b,(size_t)(crc-b)+1));
    if(strcmp(crc,want)){free(b);*why="crc";return NULL;}
    return b;
}
/* Main profile, else its .lastgood backup (written by the broker before each replace). */
static char *g2_profile_effective(void)
{
    const char *why=NULL,*why2=NULL;
    char *b=g2_profile_text(MIBR_GEN2_VIEW_PROFILE,&why);
    if(b||!strcmp(why,"missing"))return b;
    b=g2_profile_text(MIBR_GEN2_VIEW_PROFILE ".lastgood",&why2);
    logf_u2("GEN2 ViewArea profile invalid (%s); %s",why,b?"using .lastgood":"legacy safe files used");
    return b;
}
static int g2_profile_safe(const char *view,int *x,int *y,int *w,int *h)
{
    char *b,key[48];
    const char *part[4]={"x","y","w","h"};
    int k,vals[4],rc;
    b=g2_profile_effective();
    if(!b)return -1;
    rc=1;
    for(k=0;k<4&&rc==1;k++){
        char *v;int used=-1;
        snprintf(key,sizeof(key),"\nview.%s.safeArea.%s=",view,part[k]);
        v=strstr(b,key);
        if(!v||sscanf(v+strlen(key),"%d%n",&vals[k],&used)!=1||used<1||v[strlen(key)+used]!='\n')rc=0;
    }
    free(b);
    if(rc==1){*x=vals[0];*y=vals[1];*w=vals[2];*h=vals[3];}
    return rc;
}
static void apply_safe_override(struct mibr_viewareas_config *cfg,int i,const char *name)
{
    char path[128],buf[96];
    const char *v;
    int x,y,w,h,n=-1,fd;
    ssize_t got;
    int prof;
    if(i>=(int)cfg->count)return;
    /* name is safe-<view>; profile view ids: voll -> full, wide, center */
    prof=g2_profile_safe(!strcmp(name,"safe-voll")?"full":name+5,&x,&y,&w,&h);
    if(prof==1){
        logf_u2("GEN2 ViewArea safe area=%d from view profile",i);
        got=0;fd=-1;
    }else if(prof==0){
        got=0;fd=-1;   /* profile without this view: same as "no choice yet" */
    }else{
        snprintf(path,sizeof(path),MIBR_GEN2_SAFE_PATH_FMT,name);
        fd=open(path,O_RDONLY);
        got=fd<0?-1:read(fd,buf,sizeof(buf)-1);
        if(fd>=0)close(fd);
    }
    if(prof==1){
        /* taken from the profile */
    }else if(got>0){
        buf[got]=0;
        v=strstr(buf,"\nvalue=");
        if(!v||sscanf(v+7,"%d,%d,%d,%d\n%n",&x,&y,&w,&h,&n)!=4||n<0||v[7+n])return;
    }else{
        /* No choice in the menu yet: a stored registry value stays; otherwise
         * the platform default, if the file has one. */
        static char plat[1024];
        char key[32];
        if(viewarea_safe_stored(i)){
            logf_u2("GEN2 ViewArea safe area=%d stored value kept; platform default not applied",i);
            return;
        }
        fd=open(MIBR_GEN2_PLATFORM_DEFAULTS,O_RDONLY);
        if(fd<0)return;
        got=read(fd,plat,sizeof(plat)-1);
        close(fd);
        if(got<=0)return;
        plat[got]=0;
        /* name is safe-<view> (config/cockpit/safe-<view>.conf), the key safe_<view> */
        snprintf(key,sizeof(key),"safe_%s=",name+5);
        v=strstr(plat,key);
        if(!v||(v!=plat&&v[-1]!='\n'))return;
        v+=strlen(key);
        if(sscanf(v,"%d,%d,%d,%d%n",&x,&y,&w,&h,&n)!=4||n<0||(v[n]&&v[n]!='\n'))return;
    }
    if(w<100||h<60||!mibr_rect_valid(x,y,w,h,cfg->view[i].w,cfg->view[i].h))return;
    cfg->view[i].safe_x=x;cfg->view[i].safe_y=y;cfg->view[i].safe_w=w;cfg->view[i].safe_h=h;
    logf_u2("GEN2 ViewArea safe override area=%d %d,%d %dx%d",i,x,y,w,h);
}

static void load_viewareas_config(struct mibr_viewareas_config *cfg)
{
    struct mibr_display_config display;
    char blob[2048],key[64];
    unsigned layer=0u;
    int n,i;
    if(!cfg)return;
    load_display_config(&display);
    viewareas_defaults(cfg);
    if(read_layered_value(g_viewareas_config_name,blob,sizeof(blob),&layer)!=0)return;
    cfg->source_layer=layer;

    if(config_line_int(blob,"enabled",&n)==0 && (n==0||n==1))cfg->enabled=(unsigned)n;
    if(config_line_int(blob,"count",&n)==0 && (n==1||n==2||n==3))cfg->count=(unsigned)n;
    if(config_line_int(blob,"initial",&n)==0 && n>=0 && n<3)cfg->initial=(unsigned)n;
    if(config_line_int(blob,"transition_ms",&n)==0 && n>=0 && n<=5000)cfg->transition_ms=(unsigned)n;

    for(i=0;i<3;++i){
#define GET_VA_INT(field,target) do { \
        snprintf(key,sizeof(key),"view%d." field,i); \
        if(config_line_int(blob,key,&n)==0)(target)=n; \
    } while(0)
        GET_VA_INT("x",cfg->view[i].x);
        GET_VA_INT("y",cfg->view[i].y);
        GET_VA_INT("w",cfg->view[i].w);
        GET_VA_INT("h",cfg->view[i].h);
        GET_VA_INT("safe.x",cfg->view[i].safe_x);
        GET_VA_INT("safe.y",cfg->view[i].safe_y);
        GET_VA_INT("safe.w",cfg->view[i].safe_w);
        GET_VA_INT("safe.h",cfg->view[i].safe_h);
        GET_VA_INT("adjacent",cfg->view[i].adjacent);
#undef GET_VA_INT
    }

    if(cfg->count<1u||cfg->count>3u)cfg->count=2u;
    if(cfg->initial>=cfg->count)cfg->initial=0u;
    apply_safe_override(cfg,0,"safe-wide");
    apply_safe_override(cfg,1,"safe-voll");
    apply_safe_override(cfg,2,"safe-center");
    for(i=0;i<(int)cfg->count;++i){
        if(!mibr_rect_valid(cfg->view[i].x,cfg->view[i].y,
                            cfg->view[i].w,cfg->view[i].h,display.width,display.height)){
            logf_u2("GEN2 ViewArea config invalid area=%d; falling back to defaults",i);
            viewareas_defaults(cfg);
            cfg->source_layer=0u;
            return;
        }
        if(!mibr_rect_valid(cfg->view[i].safe_x,cfg->view[i].safe_y,
                            cfg->view[i].safe_w,cfg->view[i].safe_h,
                            cfg->view[i].w,cfg->view[i].h)){
            logf_u2("GEN2 ViewArea config invalid safeArea=%d; falling back to defaults",i);
            viewareas_defaults(cfg);
            cfg->source_layer=0u;
            return;
        }
        if(cfg->count==2u && cfg->view[i].adjacent!=(1-i))
            cfg->view[i].adjacent=1-i;
    }
}

static const char *nav_surface_url(const struct mibr_nav_config *cfg)
{
    if(cfg && strcmp(cfg->surface,"map")==0)return ALT_URL_MAP;
    if(cfg && strcmp(cfg->surface,"instructioncard")==0)return ALT_URL_INSTRUCTIONCARD;
    return ALT_URL_DEFAULT;
}

static const char *nav_maneuver_wire(const char *v)
{
    if(!v)return "";
    if(strcmp(v,"left")==0||strcmp(v,"leftAligned")==0)return "leftAligned";
    if(strcmp(v,"right")==0||strcmp(v,"rightAligned")==0)return "rightAligned";
    if(strcmp(v,"top")==0||strcmp(v,"topAligned")==0)return "topAligned";
    return "";
}

static unsigned nav_query_is_enabled(void)
{
    struct mibr_nav_config cfg;
    load_nav_config(&cfg);
    return cfg.query;
}

static void active_alt_url_copy(char *out, size_t cap)
{
    struct mibr_nav_config cfg;
    char raw[384];
    const char *base,*maneuver;
    if(!out||cap==0u)return;
    out[0]='\0';

    if(read_layered_value(g_url_config_name,raw,sizeof(raw),NULL)==0 &&
       strcmp(raw,"auto")!=0 && strchr(raw,':')){
        snprintf(out,cap,"%s",raw);
        return;
    }

    load_nav_config(&cfg);
    base=nav_surface_url(&cfg);
    if(!cfg.query || strcmp(cfg.surface,"instructioncard")==0){
        snprintf(out,cap,"%s",base);
        return;
    }
    maneuver=nav_maneuver_wire(cfg.maneuver);
    snprintf(out,cap,"%s?showSpeedLimit=%s&showCompass=%s&showETA=%s&maneuverLayout=%s",
             base,cfg.speed,cfg.compass,cfg.eta,maneuver);
}

static void *sym_next(const char *name)
{
    void *p = dlsym(RTLD_NEXT, name);
    if (!p) p = dlsym(RTLD_DEFAULT, name);
    return p;
}

static int init_api(void)
{
#define RESOLVE(dst, name) do { dst = (void *)sym_next(name); if (!(dst)) { logf_u2("missing symbol %s", name); return -1; } } while (0)
    RESOLVE(g_real_serverinfo, "AirPlayCopyServerInfo");
    RESOLVE(g_sendcmd, "AirPlayReceiverSessionSendCommand");
    RESOLVE(g_real_aes_cbc_init, "AES_CBCFrame_Init");
    RESOLVE(g_aes_ctr_init, "AES_CTR_Init");
    RESOLVE(g_aes_ctr_update, "AES_CTR_Update");
    RESOLVE(g_aes_ctr_final, "AES_CTR_Final");
    RESOLVE(g_derive_screen, "AirPlay_DeriveAESKeySHA512ForScreen");
    RESOLVE(p_CFStringCreateWithCString, "CFStringCreateWithCString");
    RESOLVE(p_CFStringGetCStringPtr, "CFStringGetCStringPtr");
    RESOLVE(p_CFStringGetCString, "CFStringGetCString");
    RESOLVE(p_CFGetTypeID, "CFGetTypeID");
    RESOLVE(p_CFStringGetTypeID, "CFStringGetTypeID");
    RESOLVE(p_CFDictionaryGetTypeID, "CFDictionaryGetTypeID");
    RESOLVE(p_CFArrayGetTypeID, "CFArrayGetTypeID");
    RESOLVE(p_CFNumberGetTypeID, "CFNumberGetTypeID");
    RESOLVE(p_CFBooleanGetTypeID, "CFBooleanGetTypeID");
    RESOLVE(p_CFDataGetTypeID, "CFDataGetTypeID");
    RESOLVE(p_CFGetInt64, "CFGetInt64");
    p_CFNumberCreate=(fn_cfnumber_create_t)sym_next("CFNumberCreate");
    if(!p_CFNumberCreate)
        logf_u2("optional CFNumberCreate unavailable; adjacentViewAreas arrays omitted");
    RESOLVE(p_CFBooleanGetValue, "CFBooleanGetValue");
    RESOLVE(p_CFDataGetLength, "CFDataGetLength");
    RESOLVE(p_CFDataGetBytePtr, "CFDataGetBytePtr");
    RESOLVE(p_CFDictionaryGetCount, "CFDictionaryGetCount");
    RESOLVE(p_CFDictionaryGetKeysAndValues, "CFDictionaryGetKeysAndValues");
    RESOLVE(p_CFDictionaryGetValue, "CFDictionaryGetValue");
    RESOLVE(p_CFDictionarySetValue, "CFDictionarySetValue");
    RESOLVE(p_CFDictionaryRemoveValue, "CFDictionaryRemoveValue");
    RESOLVE(p_CFDictionaryGetInt64, "CFDictionaryGetInt64");
    RESOLVE(p_CFDictionarySetInt64, "CFDictionarySetInt64");
    RESOLVE(p_CFDictionaryCreateMutable, "CFDictionaryCreateMutable");
    RESOLVE(p_CFArrayGetCount, "CFArrayGetCount");
    RESOLVE(p_CFArrayGetValueAtIndex, "CFArrayGetValueAtIndex");
    RESOLVE(p_CFArrayAppendValue, "CFArrayAppendValue");
    RESOLVE(p_CFArrayCreateMutable, "CFArrayCreateMutable");
    RESOLVE(p_CFArrayCreateMutableCopy, "CFArrayCreateMutableCopy");
    RESOLVE(p_CFRetain, "CFRetain");
    RESOLVE(p_CFRelease, "CFRelease");
    p_dict_key_callbacks = dlsym(RTLD_DEFAULT, "kCFLDictionaryKeyCallBacksCFLTypes");
    p_dict_val_callbacks = dlsym(RTLD_DEFAULT, "kCFLDictionaryValueCallBacksCFLTypes");
    p_array_callbacks = dlsym(RTLD_DEFAULT, "kCFLArrayCallBacksCFLTypes");
    {
        CFTypeRef *false_slot = (CFTypeRef *)dlsym(RTLD_DEFAULT, "kCFLBooleanFalse");
        p_cfl_boolean_false = false_slot ? *false_slot : NULL;
    }
    if (!p_dict_key_callbacks || !p_dict_val_callbacks || !p_array_callbacks ||
        !p_cfl_boolean_false) {
        logf_u2("missing CFLite callback tables/boolean singleton");
        return -1;
    }
    g_security_fn = (uintptr_t)sym_next("AirPlayReceiverSessionSetSecurityInfo");
    if (!g_security_fn) { logf_u2("missing AirPlayReceiverSessionSetSecurityInfo"); return -1; }
#undef RESOLVE
    return 0;
}

static CFStringRef s_cf(const char *s)
{
    return p_CFStringCreateWithCString(NULL, s, CF_UTF8);
}

static CFMutableDictionaryRef dict_new(void)
{
    return p_CFDictionaryCreateMutable(NULL, 0, p_dict_key_callbacks, p_dict_val_callbacks);
}

static CFMutableDictionaryRef dict_clone(CFDictionaryRef src)
{
    CFMutableDictionaryRef dst;
    CFIndex n, i;
    const void **keys, **vals;
    if (!src) return NULL;
    dst = dict_new();
    if (!dst) return NULL;
    n = p_CFDictionaryGetCount(src);
    if (n <= 0) return dst;
    keys = calloc((size_t)n, sizeof(*keys));
    vals = calloc((size_t)n, sizeof(*vals));
    if (!keys || !vals) { free(keys); free(vals); p_CFRelease(dst); return NULL; }
    p_CFDictionaryGetKeysAndValues(src, keys, vals);
    for (i = 0; i < n; ++i) p_CFDictionarySetValue(dst, keys[i], vals[i]);
    free(keys); free(vals);
    return dst;
}

static int stream_type(CFDictionaryRef d)
{
    OSStatus e = 0;
    CFStringRef k = s_cf("type");
    int64_t v = p_CFDictionaryGetInt64(d, k, &e);
    p_CFRelease(k);
    return e ? -1 : (int)v;
}

static uint64_t stream_connection_id(CFDictionaryRef d)
{
    OSStatus e = 0;
    CFStringRef k = s_cf("streamConnectionID");
    int64_t v = p_CFDictionaryGetInt64(d, k, &e);
    p_CFRelease(k);
    return e ? 0 : (uint64_t)v;
}

static CFArrayRef get_streams(CFDictionaryRef d)
{
    CFStringRef k;
    CFArrayRef a;
    if (!d) return NULL;
    k = s_cf("streams");
    a = (CFArrayRef)p_CFDictionaryGetValue(d, k);
    p_CFRelease(k);
    return a;
}

static int contains_stream_type(CFDictionaryRef request, int wanted)
{
    CFArrayRef a = get_streams(request);
    CFIndex i, n;
    if (!a) return 0;
    n = p_CFArrayGetCount(a);
    for (i = 0; i < n; ++i) {
        CFDictionaryRef sd = (CFDictionaryRef)p_CFArrayGetValueAtIndex(a, i);
        if (stream_type(sd) == wanted) return 1;
    }
    return 0;
}

static int contains_stream111(CFDictionaryRef request, CFDictionaryRef *outDesc, int *outOtherCount)
{
    CFArrayRef a = get_streams(request);
    CFIndex i, n;
    int found = 0, other = 0;
    if (outDesc) *outDesc = NULL;
    if (!a) { if (outOtherCount) *outOtherCount = 0; return 0; }
    n = p_CFArrayGetCount(a);
    for (i = 0; i < n; ++i) {
        CFDictionaryRef sd = (CFDictionaryRef)p_CFArrayGetValueAtIndex(a, i);
        if (stream_type(sd) == K_STREAM_ALT) {
            found = 1;
            if (outDesc && !*outDesc) *outDesc = sd;
        } else ++other;
    }
    if (outOtherCount) *outOtherCount = other;
    return found;
}

static CFMutableDictionaryRef clone_without_111(CFDictionaryRef request)
{
    CFMutableDictionaryRef d = dict_clone(request);
    CFArrayRef a = get_streams(request);
    CFMutableArrayRef b;
    CFStringRef k;
    CFIndex i, n;
    if (!d || !a) return d;
    b = p_CFArrayCreateMutable(NULL, 0, p_array_callbacks);
    if (!b) return d;
    n = p_CFArrayGetCount(a);
    for (i = 0; i < n; ++i) {
        CFDictionaryRef sd = (CFDictionaryRef)p_CFArrayGetValueAtIndex(a, i);
        if (stream_type(sd) != K_STREAM_ALT) p_CFArrayAppendValue(b, sd);
    }
    k = s_cf("streams");
    p_CFDictionarySetValue(d, k, b);
    p_CFRelease(k);
    p_CFRelease(b);
    return d;
}

/* Clone the exact requested 111 descriptor and preserve unknown peer fields. */
static int append_alt_setup_response(CFMutableDictionaryRef response,
                                     CFDictionaryRef requested,
                                     int data_port)
{
    CFStringRef kstreams = NULL, kport = NULL, kstreamid = NULL;
    CFArrayRef old = NULL;
    CFMutableArrayRef a = NULL;
    CFMutableDictionaryRef sd = NULL;

    int ok=0; CFIndex before=0;OSStatus pe=0,se=0;
    if(!response || !requested || data_port<=0) return 0;
    kstreams = s_cf("streams");
    if(!kstreams)return 0;
    old = (CFArrayRef)p_CFDictionaryGetValue(response,kstreams);
    if(old && p_CFGetTypeID(old)!=p_CFArrayGetTypeID())goto done;
    before=old?p_CFArrayGetCount(old):0;
    a = old ? p_CFArrayCreateMutableCopy(NULL,0,old)
            : p_CFArrayCreateMutable(NULL,0,p_array_callbacks);
    sd = dict_clone(requested);
    kport = s_cf("dataPort");
    kstreamid = s_cf("streamID");
    if(a && sd && kport && kstreamid) {
        p_CFDictionarySetInt64(sd,kport,data_port);
        p_CFDictionarySetInt64(sd,kstreamid,K_STREAM_ALT);
        if(p_CFDictionaryGetInt64(sd,kport,&pe)!=data_port || pe ||
           p_CFDictionaryGetInt64(sd,kstreamid,&se)!=K_STREAM_ALT || se)goto done;
        p_CFArrayAppendValue(a,sd);
        if(p_CFArrayGetCount(a)!=before+1)goto done;
        p_CFDictionarySetValue(response,kstreams,a);
        ok=p_CFDictionaryGetValue(response,kstreams)==a;
    }
done:

    if(sd) p_CFRelease(sd);
    if(a) p_CFRelease(a);
    if(kstreamid) p_CFRelease(kstreamid);
    if(kport) p_CFRelease(kport);
    if(kstreams) p_CFRelease(kstreams);
    return ok;
}

/*
 * Two deliberately different network boundaries:
 *  - stream 111 is inbound from the iPhone and therefore must be reachable on
 *    the CarPlay link (INADDR_ANY / actual head-unit address);
 *  - the decoded H.264 tee is local-only and must never leave loopback.
 *
 * Only the iPhone-facing listener may fall back to an ephemeral port because
 * its actual dataPort is returned in SETUP. The renderer tee is configured by
 * URL and must fail closed if its fixed port is occupied.
 */
static int bind_listener_ipv4(int preferred, int *out_port, int loopback, int allow_ephemeral)
{
    int fd, one = 1;
    struct sockaddr_in sa;
    socklen_t sl = sizeof(sa);
    fd = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (fd < 0) return -1;
    setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
    memset(&sa, 0, sizeof(sa));
    sa.sin_family = AF_INET;
    sa.sin_addr.s_addr = htonl(loopback ? INADDR_LOOPBACK : INADDR_ANY);
    sa.sin_port = htons((uint16_t)preferred);
    if (bind(fd, (struct sockaddr *)&sa, sizeof(sa)) < 0) {
        if (!allow_ephemeral) { close(fd); return -1; }
        sa.sin_port = 0;
        if (bind(fd, (struct sockaddr *)&sa, sizeof(sa)) < 0) { close(fd); return -1; }
    }
    if (listen(fd, 2) < 0) { close(fd); return -1; }
    if (getsockname(fd, (struct sockaddr *)&sa, &sl) == 0 && out_port) *out_port = ntohs(sa.sin_port);
    return fd;
}

static int bind_listener_stream111(int preferred, int *out_port, int allow_ephemeral)
{
#ifdef AF_INET6
    int fd,one=1,off=0;
    struct sockaddr_in6 sa6;
    socklen_t sl6=sizeof(sa6);
    fd=socket(AF_INET6,SOCK_STREAM,IPPROTO_TCP);
    if(fd>=0){
        setsockopt(fd,SOL_SOCKET,SO_REUSEADDR,&one,sizeof(one));
#ifdef IPV6_V6ONLY
        (void)setsockopt(fd,IPPROTO_IPV6,IPV6_V6ONLY,&off,sizeof(off));
#endif
        memset(&sa6,0,sizeof(sa6));
        sa6.sin6_family=AF_INET6;
        sa6.sin6_port=htons((uint16_t)preferred);
        if(bind(fd,(struct sockaddr *)&sa6,sizeof(sa6))<0){
            if(allow_ephemeral){
                sa6.sin6_port=0;
                if(bind(fd,(struct sockaddr *)&sa6,sizeof(sa6))<0){close(fd);fd=-1;}
            }else{
                close(fd);
                fd=-1;
            }
        }
        if(fd>=0){
            if(listen(fd,1)==0){
                if(getsockname(fd,(struct sockaddr *)&sa6,&sl6)==0 && out_port)*out_port=ntohs(sa6.sin6_port);
                g_alt_listener_ipv6=1;
                return fd;
            }
            close(fd);
        }
    }
#endif
    g_alt_listener_ipv6=0;
    return bind_listener_ipv4(preferred,out_port,0,allow_ephemeral);
}

static CFMutableDictionaryRef command_force_keyframe(void);

static void set_active_session(AirPlayReceiverSessionRef s)
{
    AirPlayReceiverSessionRef old = NULL, keep = NULL;

    if (s) keep = (AirPlayReceiverSessionRef)p_CFRetain(s);
    pthread_mutex_lock(&g_lock);
    if (g_active_session == s) {
        pthread_mutex_unlock(&g_lock);
        if (keep) p_CFRelease(keep);
        return;
    }
    old = g_active_session;
    g_active_session = keep;
    pthread_mutex_unlock(&g_lock);
    if (old) p_CFRelease(old);
}

/* ---------------- Gen-2 video adapter ---------------- */

static void gen2_close_consumer(void)
{
    pthread_mutex_lock(&g_lock);
    tee_drop_client_locked();
    pthread_mutex_unlock(&g_lock);

    pthread_mutex_lock(&g2_core_lock);
    alt111_video_detach(&g2_video);
    alt111_resync_cancel(&g2_resync, ALT111_RESYNC_CANCEL_CONSUMER);
    pthread_cond_broadcast(&g2_core_cv);
    pthread_mutex_unlock(&g2_core_lock);
}

static void gen2_video_begin_current(void)
{
    uint64_t session;
    gen2_close_consumer();
    pthread_mutex_lock(&g2_core_lock);
    alt111_resync_cancel(&g2_resync, ALT111_RESYNC_CANCEL_STREAM);
    session = g2_control_session ? g2_control_session : (g2_control.session + 1u);
    g2_video_stream = alt111_video_begin(&g2_video, session);
    pthread_cond_broadcast(&g2_core_cv);
    pthread_mutex_unlock(&g2_core_lock);
    gen2_publish_status();
}

static void gen2_video_end_current(void)
{
    pthread_mutex_lock(&g2_core_lock);
    alt111_resync_cancel(&g2_resync, ALT111_RESYNC_CANCEL_STREAM);
    if (g2_video_stream) (void)alt111_video_end(&g2_video, g2_video_stream);
    g2_video_stream = 0;
    pthread_cond_broadcast(&g2_core_cv);
    pthread_mutex_unlock(&g2_core_lock);

    pthread_mutex_lock(&g_lock);
    tee_drop_client_locked();
    pthread_mutex_unlock(&g_lock);

    pthread_mutex_lock(&g_capture_lock);
    capture_drop_client_locked();
    pthread_mutex_unlock(&g_capture_lock);
    capture_publish_status("listening");
    gen2_publish_status();
}

static int gen2_video_config(const uint8_t *p, size_t n)
{
    int rc;
    pthread_mutex_lock(&g2_core_lock);
    rc = g2_video_stream ? alt111_video_config(&g2_video, g2_video_stream, p, n) : ALT111_STALE;
    pthread_cond_broadcast(&g2_core_cv);
    pthread_mutex_unlock(&g2_core_lock);
    if (rc == ALT111_RESTART_CONSUMER || rc < 0) {
        logf_u2("gen2 VideoConfig rc=%d -> consumer reset", rc);
        gen2_close_consumer();
    }
    gen2_publish_status();
    return rc;
}

static int gen2_video_submit_au(const uint8_t *p, size_t n,
                                const uint8_t source_ts_raw[8],
                                int *accepted, int *consumer_attached)
{
    int rc;
    uint64_t before, after_count;
    if (accepted) *accepted = 0;
    if (consumer_attached) *consumer_attached = 0;
    pthread_mutex_lock(&g2_core_lock);
    before = g2_video.source_aus;
    rc = g2_video_stream ? alt111_video_submit_timed_at(&g2_video, g2_video_stream,
                                                     p, n, 1, source_ts_raw,
                                                     (uint64_t)monotonic_us())
                         : ALT111_STALE;
    after_count = g2_video.source_aus;
    /* Reference cadence belongs to the source producer, even when there is
     * no consumer or an AU is dropped before the bridge can observe it. */
    if (after_count > before) {
        unsigned reason=alt111_policy_au(&g2_policy,g2_video.stream,
            g2_video.source_ordinal,source_ts_raw,source_ts_raw!=NULL,
            (uint64_t)monotonic_us());
        if(reason && g2_control_session)
            (void)alt111_control_keyframe_reason(&g2_control,g2_control_session,reason);
    }
    if(rc==ALT111_SOFT_RESYNC && g2_control_session){
        struct alt111_resync_snapshot snap;
        gen2_resync_snapshot_locked(&snap);
        alt111_resync_set_enabled(&g2_resync,1u);
        (void)alt111_resync_arm(&g2_resync,monotonic_ms(),
                               ALT111_RESYNC_REASON_OVERFLOW,&snap);
    }
    if (accepted && after_count > before) *accepted = 1;
    if (consumer_attached) *consumer_attached = g2_video.attached ? 1 : 0;
    pthread_cond_broadcast(&g2_core_cv);
    pthread_mutex_unlock(&g2_core_lock);
    if(rc==ALT111_SOFT_RESYNC){
        /* Source AES/111 connection and local consumer remain alive. The
         * control-worker serializes this request with show/stop/view. */
        logf_u2("GEN2 video queue overflow: soft IDR recovery, consumer retained");
        gen2_keyframe_intent(ALT111_KF_LATENCY_RECOVERY);
    }else if (rc == ALT111_RESTART_CONSUMER || rc < 0) {
        logf_u2("gen2 video AU rc=%d body=%zu -> consumer reset", rc, n);
        gen2_close_consumer();
    }
    return rc;
}

static void gen2_keyframe_intent(unsigned reason)
{
    int rc = ALT111_WAIT;
    pthread_mutex_lock(&g2_core_lock);
    if (g2_control_session)
        rc = alt111_control_keyframe_reason(&g2_control, g2_control_session,reason);
    pthread_cond_broadcast(&g2_core_cv);
    pthread_mutex_unlock(&g2_core_lock);
    logf_u2("gen2 consumer keyframe intent rc=%d", rc);
}

static void gen2_consumer_attach(void)
{
    int rc;
    uint64_t generation = 0;
    pthread_mutex_lock(&g2_core_lock);
    if (g2_video.attached) alt111_video_detach(&g2_video);
    rc = alt111_video_attach(&g2_video);
    if (rc == ALT111_OK) generation = g2_video.consumer;
    pthread_cond_broadcast(&g2_core_cv);
    pthread_mutex_unlock(&g2_core_lock);

    if (rc == ALT111_OK) {
        pthread_mutex_lock(&g_lock);
        if (g_tee_client >= 0) g_tee_consumer_generation = generation;
        pthread_mutex_unlock(&g_lock);
    }
    logf_u2("gen2 renderer consumer attach rc=%d generation=%llu",
            rc,(unsigned long long)generation);
    if (rc == ALT111_OK) gen2_keyframe_intent(ALT111_KF_BRIDGE_READY);
    gen2_publish_status();
}

static void m1au_put_be16(uint8_t *p, uint16_t v)
{
    p[0]=(uint8_t)(v>>8); p[1]=(uint8_t)v;
}

static void m1au_put_be32(uint8_t *p, uint32_t v)
{
    p[0]=(uint8_t)(v>>24); p[1]=(uint8_t)(v>>16);
    p[2]=(uint8_t)(v>>8); p[3]=(uint8_t)v;
}

static void m1au_put_be64(uint8_t *p, uint64_t v)
{
    unsigned i;
    for(i=0;i<8u;++i)p[i]=(uint8_t)(v>>(56u-(i*8u)));
}

static void m1au_prepare_header_locked(const struct alt111_output_ticket *ticket,
                                       size_t payload_bytes)
{
    uint32_t flags=M1AU_FLAG_TIME_KNOWN;
    memset(g_tee_frame_header,0,sizeof(g_tee_frame_header));
    memcpy(g_tee_frame_header,"M1AU",4u);
    m1au_put_be16(g_tee_frame_header+4u,1u);
    m1au_put_be16(g_tee_frame_header+6u,(uint16_t)M1AU_HEADER_BYTES);
    if(ticket->idr)flags|=M1AU_FLAG_IDR;
    if(ticket->priming)flags|=M1AU_FLAG_PRIMING;
    if(ticket->source_time_present)flags|=M1AU_FLAG_TIME_PRESENT;
    m1au_put_be32(g_tee_frame_header+8u,flags);
    m1au_put_be32(g_tee_frame_header+12u,(uint32_t)payload_bytes);
    m1au_put_be64(g_tee_frame_header+16u,ticket->stream);
    m1au_put_be64(g_tee_frame_header+24u,ticket->codec);
    m1au_put_be64(g_tee_frame_header+32u,ticket->consumer);
    m1au_put_be64(g_tee_frame_header+40u,ticket->source_ordinal);
    memcpy(g_tee_frame_header+48u,ticket->source_ts_raw,8u);
    g_tee_frame_header_off=0;
    g_tee_frame_header_sequence=ticket->sequence;
}

static void *gen2_output_worker(void *arg)
{
    uint8_t *copy = NULL;
    size_t cap = 0;
    (void)arg;

    for (;;) {
        const uint8_t *p = NULL;
        size_t n = 0, chunk = 0;
        struct alt111_output_ticket ticket;
        int prc, fd, send_failed = 0, would_block = 0, stale_socket = 0;
        int header_pending = 0;
        int arc = ALT111_WAIT, primed_before = 0, primed_after = 0;
        uint64_t delivered_before = 0, delivered_after = 0;
        ssize_t sent = 0;

        /*
         * Keep the core generation stable from the final peek through the
         * nonblocking socket write and advance. This closes the last race where
         * a codec/consumer generation could be invalidated after bytes were
         * copied but before they were sent.
         *
         * g_lock is nested only inside g2_core_lock here. All other adapter
         * paths release g_lock before acquiring g2_core_lock, so there is no
         * reverse nested order.
         */
        pthread_mutex_lock(&g2_core_lock);
        prc = alt111_video_peek(&g2_video, &p, &n, &ticket);
        if (prc != ALT111_OK || !n) {
            pthread_mutex_unlock(&g2_core_lock);
            usleep(5000);
            continue;
        }

        chunk = n > 65536u ? 65536u : n;
        if (cap < chunk) {
            uint8_t *next = (uint8_t *)realloc(copy, chunk);
            if (!next) {
                pthread_mutex_unlock(&g2_core_lock);
                usleep(10000);
                continue;
            }
            copy = next;
            cap = chunk;
        }
        memcpy(copy, p, chunk);

        delivered_before = g2_video.delivered_aus;
        primed_before = g2_video.consumer_primed;

        pthread_mutex_lock(&g_lock);
        fd = g_tee_client;
        if (fd >= 0 && g_tee_consumer_generation != ticket.consumer) {
            stale_socket = 1;
        } else if (fd >= 0) {
            if (g_tee_framed) {
                if (g_tee_frame_header_sequence != ticket.sequence) {
                    if (ticket.offset != 0) {
                        logf_u2("M1AU invariant failure sequence=%llu offset=%zu; dropping renderer",
                                (unsigned long long)ticket.sequence,ticket.offset);
                        tee_drop_client_locked();
                        send_failed = 1;
                    } else {
                        m1au_prepare_header_locked(&ticket,n);
                    }
                }
                if (!send_failed && g_tee_frame_header_off < M1AU_HEADER_BYTES) {
                    size_t remain=M1AU_HEADER_BYTES-g_tee_frame_header_off;
                    do {
                        sent=send(fd,g_tee_frame_header+g_tee_frame_header_off,
                                  remain,MSG_NOSIGNAL);
                    } while(sent<0 && errno==EINTR);
                    if(sent>0) {
                        /* Header is already on the wire; the core must not
                         * discard this AU even while its payload offset is 0. */
                        (void)alt111_video_mark_wire_started(&g2_video,&ticket);
                        g_tee_frame_header_off+=(size_t)sent;
                        sent=0; /* header bytes never advance the AU payload */
                        if(g_tee_frame_header_off<M1AU_HEADER_BYTES)header_pending=1;
                    } else if(sent<0 && (errno==EAGAIN || errno==EWOULDBLOCK)) {
                        would_block=1;
                    } else {
                        tee_drop_client_locked();
                        send_failed=1;
                    }
                }
            }

            if (!send_failed && !would_block && !header_pending &&
                (!g_tee_framed || g_tee_frame_header_off==M1AU_HEADER_BYTES)) {
                do {
                    sent = send(fd, copy, chunk, MSG_NOSIGNAL);
                } while (sent < 0 && errno == EINTR);

                if (sent < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) {
                    would_block = 1;
                } else if (sent <= 0) {
                    tee_drop_client_locked();
                    send_failed = 1;
                }
            }
        } else {
            send_failed = 1;
        }
        pthread_mutex_unlock(&g_lock);

        if (stale_socket) {
            pthread_mutex_unlock(&g2_core_lock);
            usleep(1000);
            continue;
        }

        if (would_block || header_pending) {
            pthread_mutex_unlock(&g2_core_lock);
            usleep(header_pending ? 1000 : 5000);
            continue;
        }

        if (send_failed) {
            alt111_video_detach(&g2_video);
            pthread_cond_broadcast(&g2_core_cv);
            pthread_mutex_unlock(&g2_core_lock);
            gen2_publish_status();
            usleep(10000);
            continue;
        }

        /*
         * Passive capture mirror: copy only bytes that the primary pre-TS
         * consumer actually accepted. The mirror is nonblocking and may be
         * dropped on any backpressure/partial write; it can never delay or
         * detach the production consumer.
         */
        capture_mirror_send(copy, (size_t)sent, &ticket);

        arc = alt111_video_advance(&g2_video, &ticket, (size_t)sent);
        delivered_after = g2_video.delivered_aus;
        primed_after = g2_video.consumer_primed;
        /* An earlier requested IDR may have arrived while a pinned AU was
         * still draining; request a fresh one after that AU completed. */
        {
            unsigned post_drain = g2_video.recovery_request_due;
            g2_video.recovery_request_due=0;
            pthread_mutex_unlock(&g2_core_lock);
            if(post_drain) gen2_keyframe_intent(ALT111_KF_LATENCY_RECOVERY);
        }

        if (arc == ALT111_OK && delivered_after > delivered_before) {
            /*
             * Before a consumer attaches the source heartbeat is enough to let
             * Auto-Direct start the bridge. Once attached, only actual complete
             * AU delivery advances the heartbeat, so DIRECT cannot be declared
             * ready merely on non-IDR source traffic.
             *
             * The first priming AU bypasses the 250 ms throttle: a static map
             * may emit no second frame.
             */
            if (!primed_before && primed_after)
                publish_video_heartbeat_force();
            else
                publish_video_heartbeat();

            if (!primed_before || primed_after != primed_before ||
                (delivered_after & 7u) == 0u)
                gen2_publish_status();
        }
    }
    return NULL;
}

static int read_exact(int fd, void *buf, size_t len)
{
    uint8_t *p = (uint8_t *)buf;
    while (len) {
        ssize_t n = recv(fd, p, len, 0);
        if (n == 0) return 0;
        if (n < 0) { if (errno == EINTR) continue; return -1; }
        p += n; len -= (size_t)n;
    }
    return 1;
}

static void tee_drop_client_locked(void)
{
    if (g_tee_client >= 0) close(g_tee_client);
    g_tee_client = -1;
    g_tee_consumer_generation = 0;
    g_tee_nodelay_attempted = -1;
    g_tee_nodelay_applied = -1;
    g_tee_framed = 0;
    g_tee_frame_header_off = 0;
    g_tee_frame_header_sequence = 0;
    memset(g_tee_frame_header,0,sizeof(g_tee_frame_header));
}

static void capture_drop_client_locked(void)
{
    if (g_capture_client >= 0) close(g_capture_client);
    g_capture_client = -1;
    g_capture_wait_idr = 1;
}

static void capture_mirror_send(const uint8_t *p, size_t n,
                                const struct alt111_output_ticket *ticket)
{
    ssize_t w;
    int drop = 0, publish = 0;

    if (!p || !n || !ticket) return;

    pthread_mutex_lock(&g_capture_lock);
    if (g_capture_client < 0) {
        pthread_mutex_unlock(&g_capture_lock);
        return;
    }

    if (g_capture_wait_idr) {
        if (!ticket->idr || ticket->offset != 0) {
            pthread_mutex_unlock(&g_capture_lock);
            return;
        }
        g_capture_wait_idr = 0;
        publish = 1;
    }

    do {
        w = send(g_capture_client, p, n, MSG_NOSIGNAL);
    } while (w < 0 && errno == EINTR);

    if (w != (ssize_t)n) {
        ++g_capture_drops;
        capture_drop_client_locked();
        drop = 1;
        publish = 1;
    } else {
        g_capture_bytes += (uint64_t)n;
        ++g_capture_chunks;
        if ((g_capture_chunks & 63u) == 0u) publish = 1;
    }
    pthread_mutex_unlock(&g_capture_lock);

    if (drop)
        logf_u2("GEN2 capture mirror dropped: nonblocking write rc=%ld expected=%zu; production unaffected",
                (long)w, n);
    if (publish) capture_publish_status(drop ? "dropped" : "recording");
}

/* Poll outside the media hot path. g_lock serializes close/replacement with
 * setsockopt and GEN2's send. A failed application is logged once per mode
 * and socket, then may be retried by changing the marker or reconnecting.
 */
static void tee_nodelay_poll(void)
{
    const int desired = access(g_tee_nodelay_marker, F_OK) == 0 ? 1 : 0;
    int fd = -1, attempted = 0, saved_errno = 0, applied = -1;

    pthread_mutex_lock(&g_lock);
    if (g_tee_client >= 0 && g_tee_nodelay_attempted != desired) {
        fd = g_tee_client;
        attempted = 1;
        if (alt111_tcp_nodelay_apply(fd, desired) == 0) {
            applied = desired;
        } else {
            saved_errno = errno;
        }
        g_tee_nodelay_attempted = desired;
        g_tee_nodelay_applied = applied;
    }
    pthread_mutex_unlock(&g_lock);
    if (attempted)
        logf_u2("GEN2 V3 TCP_NODELAY A/B fd=%d requested=%s verified=%s errno=%d",
                fd, desired ? "on" : "off",
                applied < 0 ? "failed" : (applied ? "on" : "off"),
                saved_errno);
}

static void *tee_accept_thread(void *arg)
{
    (void)arg;
    for (;;) {
        int marker_dbg_rc=0,marker_dbg_errno=0; long long marker_dbg_mtime=-1LL;
        int c = accept(g_tee_listen, NULL, NULL);
        if (c < 0) { if (errno == EINTR) continue; sleep(1); continue; }
        {
            int flags = fcntl(c, F_GETFL, 0);
            if (flags >= 0) (void)fcntl(c, F_SETFL, flags | O_NONBLOCK);
        }
        pthread_mutex_lock(&g_lock);
        tee_drop_client_locked();
        g_tee_client = c;
        {
            struct stat mst; int mrc,merr,sr;
            errno=0; mrc=access(g_au_framing_marker,F_OK); merr=mrc?errno:0;
            g_tee_framed = mrc==0 ? 1 : 0;
            sr=stat(g_au_framing_marker,&mst);
            marker_dbg_rc=mrc; marker_dbg_errno=merr; marker_dbg_mtime=sr==0?(long long)mst.st_mtime:-1LL;
        }
        g_tee_frame_header_off = 0;
        g_tee_frame_header_sequence = 0;
        pthread_mutex_unlock(&g_lock);
        tee_nodelay_poll(); /* apply A/B immediately to the new local socket */
        logf_u2("gen2 renderer connected nonblocking on 127.0.0.1:%d mode=%s; waiting for config+complete IDR",
                g_tee_port,g_tee_framed?"m1au-v1":"raw-annexb");
        logf_u2("GEN2 TEE_ACCEPT marker_access=%d errno=%d marker_mtime=%lld now=%lld mode=%s consumer_gen_prev=%llu",
                marker_dbg_rc,marker_dbg_errno,marker_dbg_mtime,(long long)time(NULL),
                g_tee_framed?"m1au-v1":"raw-annexb",(unsigned long long)g_tee_consumer_generation);
        gen2_consumer_attach();
    }
    return NULL;
}

static int start_tee_server(void)
{
    int actual = 0;
    if (g_tee_started) return 0;
    g_tee_listen = bind_listener_ipv4(g_tee_port, &actual, 1, 0);
    if (g_tee_listen < 0) { logf_u2("cannot bind renderer tee port %d: %s", g_tee_port, strerror(errno)); return -1; }
    g_tee_port = actual;
    if (pthread_create(&g_tee_thread, NULL, tee_accept_thread, NULL) != 0) { close(g_tee_listen); g_tee_listen=-1; return -1; }
    pthread_detach(g_tee_thread);
    g_tee_started = 1;
    logf_u2("renderer tee listening on 127.0.0.1:%d", g_tee_port);
    return 0;
}

static void *capture_accept_thread(void *arg)
{
    (void)arg;
    for (;;) {
        int c = accept(g_capture_listen, NULL, NULL);
        uint8_t cfg[ALT111_CODEC_CAP];
        size_t cfg_n = 0, off = 0;

        if (c < 0) {
            if (errno == EINTR) continue;
            sleep(1);
            continue;
        }

        pthread_mutex_lock(&g2_core_lock);
        if (g2_video.config_valid && g2_video.config_length <= sizeof(cfg)) {
            cfg_n = g2_video.config_length;
            memcpy(cfg, g2_video.config, cfg_n);
        }
        pthread_mutex_unlock(&g2_core_lock);

        /*
         * Seed the standalone .h264 capture with current SPS/PPS when available.
         * This happens only in the diagnostic accept thread, never on the media
         * worker. A fresh forceKeyFrame is then requested and forwarding waits
         * for that IDR before recording pictures.
         */
        while (off < cfg_n) {
            ssize_t w = send(c, cfg + off, cfg_n - off, MSG_NOSIGNAL);
            if (w > 0) {
                off += (size_t)w;
                continue;
            }
            if (w < 0 && errno == EINTR) continue;
            break;
        }
        if (off != cfg_n) {
            close(c);
            logf_u2("GEN2 capture mirror seed failed bytes=%zu/%zu", off, cfg_n);
            continue;
        }

        {
            int flags = fcntl(c, F_GETFL, 0);
            if (flags >= 0) (void)fcntl(c, F_SETFL, flags | O_NONBLOCK);
        }

        pthread_mutex_lock(&g_capture_lock);
        capture_drop_client_locked();
        g_capture_client = c;
        g_capture_wait_idr = 1;
        g_capture_bytes = (uint64_t)cfg_n;
        g_capture_chunks = cfg_n ? 1u : 0u;
        g_capture_drops = 0;
        pthread_mutex_unlock(&g_capture_lock);

        capture_publish_status("waiting_idr");
        logf_u2("GEN2 capture mirror connected on 127.0.0.1:%d seed=%zu; requesting fresh IDR",
                g_capture_port, cfg_n);
        gen2_keyframe_intent(ALT111_KF_LIFECYCLE_RESET);
    }
    return NULL;
}

static int start_capture_server(void)
{
    int actual = 0;
    if (g_capture_started) return 0;
    g_capture_listen = bind_listener_ipv4(g_capture_port, &actual, 1, 0);
    if (g_capture_listen < 0) {
        logf_u2("cannot bind diagnostic H264 capture port %d: %s",
                g_capture_port, strerror(errno));
        capture_publish_status("unavailable");
        return -1;
    }
    g_capture_port = actual;
    if (pthread_create(&g_capture_thread, NULL, capture_accept_thread, NULL) != 0) {
        close(g_capture_listen);
        g_capture_listen = -1;
        capture_publish_status("unavailable");
        return -1;
    }
    pthread_detach(g_capture_thread);
    g_capture_started = 1;
    capture_publish_status("listening");
    logf_u2("diagnostic H264 capture mirror listening on 127.0.0.1:%d", g_capture_port);
    return 0;
}

/* Resolve the hook exports (RTLD_DEFAULT: the hook precedes this library in LD_PRELOAD, so RTLD_NEXT would not see it).
 * Returns 1 only if all four are present. Pointers pre-set by a host test are kept. */
static int gen2_wl_resolve(void)
{
    if(!g_wl_abi)g_wl_abi=(fn_wl_abi_t)dlsym(RTLD_DEFAULT,"mibr_wl_alt_abi");
    if(!g_wl_open)g_wl_open=(fn_wl_open_t)dlsym(RTLD_DEFAULT,"mibr_wl_alt_stream_open");
    if(!g_wl_frame)g_wl_frame=(fn_wl_frame_t)dlsym(RTLD_DEFAULT,"mibr_wl_alt_frame_open");
    if(!g_wl_close)g_wl_close=(fn_wl_close_t)dlsym(RTLD_DEFAULT,"mibr_wl_alt_stream_close");
    return g_wl_abi && g_wl_open && g_wl_frame && g_wl_close;
}

/* Marker the hook looks up (dlsym) before it accepts a type-111 stream. Present whenever this library is loaded; the value says
 * whether GEN2 is active. */
int mibr_alt111_wireless_ready(void);
int mibr_alt111_wireless_ready(void)
{
    return g_enabled ? 1 : 0;
}

/*
 * L4 advert gate. In wireless owner mode the cluster display / altScreen capability may only be advertised when the hook can
 * actually receive the stream: all exports present and abi()==1 (CP_WIRELESS_ALT=1 and this marker visible). Anything else keeps
 * the stock /info and stock enabledFeatures. Wired: no hook exports or abi()==-1 and no wireless owner mode -> always allowed
 * (unchanged behaviour).
 */
static int gen2_wl_advert_allowed(void)
{
    const char *mode=getenv("CARPLAY_DIO_OWNER_MODE");
    int exports=gen2_wl_resolve();
    int abi=g_wl_abi ? g_wl_abi() : -2;
    int wireless=(mode && !strcmp(mode,"wireless")) || abi==0 || abi==1;
    int allowed=!wireless || (exports && abi==1);
    static int last=-1;
    if(allowed!=last){
        last=allowed;
        if(wireless)logf_u2("WL111 advert gate: %s (owner_wireless=%d exports=%d abi=%d)",
                            allowed?"open":"closed, stock /info and enabledFeatures",
                            (mode && !strcmp(mode,"wireless"))?1:0,exports,abi);
    }
    return allowed;
}

static void gen2_wl_paired_close_locked(void)
{
    void *p=g_alt_paired;
    g_alt_paired=NULL;
    if(p && g_wl_close)g_wl_close(p);
}

/*
 * Stop and join the previous stream-111 worker before its global AES/session
 * state can be reused. The worker owns the accepted client fd; stop only
 * shutdowns that fd to wake read_exact(), then joins the worker. This prevents
 * a late cleanup from an old CarPlay session finalising a newly-created AES
 * context after a fast reconnect.
 */
static void stop_alt_receiver(void)
{
    pthread_t t;
    int do_join = 0;

    pthread_mutex_lock(&g_lock);
    if (g_alt_client >= 0) (void)shutdown(g_alt_client, SHUT_RDWR);
    if (g_alt_listen >= 0) {
        (void)shutdown(g_alt_listen, SHUT_RDWR);
        close(g_alt_listen);
        g_alt_listen = -1;
    }
    if (g_alt_thread_started && !pthread_equal(pthread_self(), g_alt_thread)) {
        t = g_alt_thread;
        g_alt_thread_started = 0;
        do_join = 1;
    }
    pthread_mutex_unlock(&g_lock);

    if (do_join) (void)pthread_join(t, NULL);

    pthread_mutex_lock(&g_lock);
    if (!do_join && g_alt_client >= 0) {
        /* Constructor/failure fallback: no worker owns this descriptor. */
        close(g_alt_client);
        g_alt_client = -1;
    }
    if (g_alt_aes_valid) {
        g_aes_ctr_final(&g_alt_aes);
        g_alt_aes_valid = 0;
    }
    gen2_wl_paired_close_locked();
    pthread_mutex_unlock(&g_lock);
    gen2_video_end_current();
}

/* First bytes of a wireless-111 header as received (the header carries no secrets). */
static void wl_log_header(const char *what, unsigned index, const AirPlayScreenHeaderCompat *h)
{
    const uint8_t *b = (const uint8_t *)h;
    logf_u2("%s #%u op=%u bodySize=%u hdr[0..47]=%02x%02x%02x%02x %02x%02x%02x%02x %02x%02x%02x%02x%02x%02x%02x%02x %02x%02x%02x%02x%02x%02x%02x%02x %02x%02x%02x%02x%02x%02x%02x%02x %02x%02x%02x%02x%02x%02x%02x%02x %02x%02x%02x%02x%02x%02x%02x%02x",
            what, index, (unsigned)h->opcode, (unsigned)h->bodySize,
            b[0], b[1], b[2], b[3], b[4], b[5], b[6], b[7], b[8], b[9], b[10], b[11], b[12], b[13], b[14], b[15],
            b[16], b[17], b[18], b[19], b[20], b[21], b[22], b[23], b[24], b[25], b[26], b[27], b[28], b[29], b[30], b[31],
            b[32], b[33], b[34], b[35], b[36], b[37], b[38], b[39], b[40], b[41], b[42], b[43], b[44], b[45], b[46], b[47]);
}

static void *alt_receiver_thread(void *arg)
{
    int listen_fd = (int)(intptr_t)arg;
    int c;
    void *paired;
    unsigned wl_packets = 0;
    unsigned long long wl_frames_ok = 0, wl_op_count[8];
    memset(wl_op_count, 0, sizeof(wl_op_count));
    pthread_mutex_lock(&g_lock); paired = g_alt_paired; pthread_mutex_unlock(&g_lock);
    logf_u2("waiting for iPhone AltScreen connection on 0.0.0.0:%d", g_alt_port);
    c = accept(listen_fd, NULL, NULL);
    if (c < 0) { logf_u2("AltScreen accept failed: %s", strerror(errno)); return NULL; }
    pthread_mutex_lock(&g_lock); g_alt_client = c; pthread_mutex_unlock(&g_lock);
    logf_u2("AltScreen stream 111 connected");
    publish_state("connected");
    for (;;) {
        AirPlayScreenHeaderCompat h;
        uint8_t *body = NULL;
        int rr = read_exact(c, &h, sizeof(h));
        if (rr <= 0) break;
        if (h.bodySize > MAX_SCREEN_BODY) {
            logf_u2("reject bodySize=%u", h.bodySize);
            if (paired) wl_log_header("WL111 rejected header", wl_packets, &h);
            break;
        }
        if (h.bodySize) {
            body = malloc(h.bodySize);
            if (!body) break;
            rr = read_exact(c, body, h.bodySize);
            if (rr <= 0) { free(body); break; }
        }
        if (paired) {
            /* Diagnostics for the first unit session (RAM log, never key material): header layout / opcode hypotheses. */
            ++wl_packets;
            ++wl_op_count[h.opcode < 7 ? h.opcode : 7];
            if (wl_packets <= 8) wl_log_header("WL111 packet", wl_packets, &h);
        }
        switch (h.opcode) {
            case K_SCREEN_VIDEO_CONFIG:
                if (body && h.bodySize) {
                    float source_w = 0.0f, source_h = 0.0f;
                    memcpy(&source_w, h.params + 8, sizeof(source_w));
                    memcpy(&source_h, h.params + 12, sizeof(source_h));
                    logf_u2("VideoConfig header source=%.1fx%.1f flags=0x%02x body=%u",
                            (double)source_w, (double)source_h,
                            (unsigned)h.smallParam[1], (unsigned)h.bodySize);
                    gen2_calib_note_config(body, h.bodySize);
                    {
                        int vrc = gen2_video_config(body, h.bodySize);
                        if (vrc == ALT111_OK || vrc == ALT111_RESTART_CONSUMER) {
                            if (!g_video_config_seen) {
                                g_video_config_seen = 1;
                                publish_state("video_config");
                                logf_u2("gen2: stream111 valid transactional video config received");
                            }
                        } else if (vrc == ALT111_INVALID) {
                            g_video_config_seen = 0;
                            g_streaming = 0;
                            clear_video_heartbeat();
                            publish_state("video_config_invalid");
                            logf_u2("gen2: invalid VideoConfig revoked Stream111 readiness");
                        }
                    }
                }
                break;
            case K_SCREEN_VIDEO_FRAME:
                if (body && h.bodySize) {
                    if (paired) {
                        /* Hook-owned AEAD: header (128 bytes) is the AAD, tag = last 16 bytes of the body, nonce counter in the
                         * hook. On success the length is the plaintext length; h.bodySize follows it (video core, timing and
                         * calibration paths compute on the plaintext). */
                        uint8_t wl_hdr[K_SCREEN_HDR_SIZE];
                        uint32_t plain = h.bodySize;
                        int drc;
                        memcpy(wl_hdr, &h, sizeof(wl_hdr));
                        drc = g_wl_frame(paired, wl_hdr, body, &plain);
                        if (drc != 0) {
                            logf_u2("WL111 decrypt FAILED rc=%d after %llu ok frames, packet#%u wire_body=%u body[0..7]=%02x%02x%02x%02x%02x%02x%02x%02x",
                                    drc, wl_frames_ok, wl_packets, (unsigned)h.bodySize,
                                    body[0], h.bodySize > 1 ? body[1] : 0, h.bodySize > 2 ? body[2] : 0, h.bodySize > 3 ? body[3] : 0,
                                    h.bodySize > 4 ? body[4] : 0, h.bodySize > 5 ? body[5] : 0, h.bodySize > 6 ? body[6] : 0,
                                    h.bodySize > 7 ? body[7] : 0);
                            free(body); goto done;
                        }
                        h.bodySize = plain;
                        ++wl_frames_ok;
                        if (wl_frames_ok <= 3 || !(wl_frames_ok & 1023u))
                            logf_u2("WL111 frame decrypted #%llu plain=%u", wl_frames_ok, (unsigned)plain);
                    } else if (!g_alt_aes_valid || g_aes_ctr_update(&g_alt_aes, body, h.bodySize, body) != K_NO_ERR) {
                        logf_u2("AES-CTR decrypt failed"); free(body); goto done;
                    }
                    if (!g_video_config_seen) {
                        logf_u2("video frame ignored before valid avcC config body=%u", (unsigned)h.bodySize);
                        break;
                    }
                    if (gen2_calib_take_frame(body, h.bodySize, h.params)) break;
                    {
                        int accepted = 0, consumer_attached = 0;
                        int vrc = gen2_video_submit_au(body, h.bodySize, h.params,
                                                       &accepted, &consumer_attached);
                        if (accepted) {
                            source_timing_note_frame(&h,h.bodySize);
                            if (!g_streaming) {
                                g_streaming = 1;
                                publish_state("streaming");
                                logf_u2("gen2: first complete Screen VIDEO_FRAME accepted as AU");
                            }
                            /* Source activity only creates the initial arm
                             * heartbeat. It never advances that heartbeat while
                             * no local consumer exists; otherwise Auto-Direct
                             * could mistake pre-connect source traffic for
                             * post-connect decoder-ready output. */
                            if (!consumer_attached) publish_video_heartbeat_source_arm();
                        }
                        if (vrc == ALT111_INVALID) {
                            g_streaming = 0;
                            clear_video_heartbeat();
                            publish_state("video_invalid");
                            logf_u2("gen2: rejected VIDEO_FRAME body=%u as invalid complete AU; source readiness revoked",
                                    (unsigned)h.bodySize);
                        }
                    }
                }
                break;
            case K_SCREEN_KEEPALIVE:
            case K_SCREEN_KEEPALIVE_BODY:
            case K_SCREEN_IGNORE:
            case K_SCREEN_FORCE_KEYFRAME:
                break;
            default:
                logf_u2("unknown screen opcode=%u", h.opcode);
                break;
        }
        free(body);
    }
done:
    if (paired)
        logf_u2("WL111 summary packets=%u frames_decrypted=%llu opcodes[0..6,other]=%llu/%llu/%llu/%llu/%llu/%llu/%llu/%llu",
                wl_packets, wl_frames_ok, wl_op_count[0], wl_op_count[1], wl_op_count[2], wl_op_count[3],
                wl_op_count[4], wl_op_count[5], wl_op_count[6], wl_op_count[7]);
    logf_u2("AltScreen stream 111 disconnected");
    source_timing_finish();
    clear_video_observer();
    publish_state("disconnected");
    pthread_mutex_lock(&g_lock);
    if (g_alt_client == c) g_alt_client = -1;
    close(c);
    if (g_alt_listen == listen_fd) {
        close(g_alt_listen);
        g_alt_listen = -1;
    }
    if (g_alt_aes_valid) { g_aes_ctr_final(&g_alt_aes); g_alt_aes_valid=0; }
    gen2_wl_paired_close_locked();
    pthread_mutex_unlock(&g_lock);
    gen2_video_end_current();
    return NULL;
}

static int start_alt_receiver(AirPlayReceiverSessionRef session, uint64_t connection_id)
{
    uint8_t key[16], iv[16];
    int actual = 0;
    int use_paired = 0;
    int allow_ephemeral = env_i("ALTSCREEN111_ALLOW_EPHEMERAL", 0);

    /* Complete previous worker teardown before reusing global session state. */
    stop_alt_receiver();
    clear_video_observer();
    source_timing_reset();

    /* Start the core generation before taking g_lock: gen2_video_begin_current()
     * deliberately closes/reset the local consumer and therefore takes g_lock. */
    gen2_video_begin_current();

    pthread_mutex_lock(&g_lock);
    if (!g_master_valid) {
        /* No legacy master key: the wireless (paired) source. Only when the hook exports are present and enabled (abi == 1). */
        if (gen2_wl_resolve() && g_wl_abi() == 1) {
            void *handle = NULL;
            int wrc = g_wl_open(session, connection_id, &handle);
            if (wrc != 0 || !handle) {
                pthread_mutex_unlock(&g_lock);
                gen2_video_end_current();
                logf_u2("WL111 hook key claim failed rc=%d cid=%llu; cannot start stream111", wrc, (unsigned long long)connection_id);
                return -1;
            }
            g_alt_paired = handle;
            use_paired = 1;
            logf_u2("WL111 paired source: key claimed from hook (handle only), cid=%llu", (unsigned long long)connection_id);
        } else {
            pthread_mutex_unlock(&g_lock);
            gen2_video_end_current();
            logf_u2("no captured session AES key; cannot start stream111");
            return -1;
        }
    }

    if (!use_paired) {
        g_derive_screen(g_master_key, 16, connection_id, key, iv);
        memset(&g_alt_aes, 0, sizeof(g_alt_aes));
        if (g_aes_ctr_init(&g_alt_aes, key, iv) != K_NO_ERR) {
            memset(key,0,sizeof(key)); memset(iv,0,sizeof(iv));
            pthread_mutex_unlock(&g_lock);
            gen2_video_end_current();
            return -1;
        }
        memset(key,0,sizeof(key)); memset(iv,0,sizeof(iv));
        g_alt_aes_valid = 1;
    }

    /* iPhone-facing listener: reachable from CarPlay link, not loopback. */
    g_alt_listen = bind_listener_stream111(g_alt_port, &actual, allow_ephemeral);
    if (g_alt_listen < 0) {
        if (g_alt_aes_valid) g_aes_ctr_final(&g_alt_aes);
        g_alt_aes_valid=0;
        gen2_wl_paired_close_locked();
        pthread_mutex_unlock(&g_lock);
        gen2_video_end_current();
        logf_u2("cannot bind iPhone stream111 listener on port %d: %s", g_alt_port, strerror(errno));
        return -1;
    }
    g_alt_port = actual;
    if (pthread_create(&g_alt_thread, NULL, alt_receiver_thread, (void *)(intptr_t)g_alt_listen) != 0) {
        close(g_alt_listen);
        g_alt_listen=-1;
        if (g_alt_aes_valid) g_aes_ctr_final(&g_alt_aes);
        g_alt_aes_valid=0;
        gen2_wl_paired_close_locked();
        pthread_mutex_unlock(&g_lock);
        gen2_video_end_current();
        return -1;
    }
    g_alt_thread_started = 1;
    pthread_mutex_unlock(&g_lock);
    publish_state("listening");
    logf_u2("stream111 receiver ready: conn=%llu dataPort=%d transport=%s source=%s",
            (unsigned long long)connection_id,g_alt_port,
            g_alt_listener_ipv6?"IPv6-dualstack":"IPv4",use_paired?"wireless-paired":"wired-aes");
    return g_alt_port;
}

static int set_str(CFMutableDictionaryRef d, const char *key, const char *val)
{
    CFStringRef k=key?s_cf(key):NULL,v=val?s_cf(val):NULL;
    int ok=0;
    if(d && k && v){p_CFDictionarySetValue(d,k,v);ok=p_CFDictionaryGetValue(d,k)!=NULL;}
    if(v)p_CFRelease(v);
    if(k)p_CFRelease(k);
    return ok ? 0 : -1;
}

static void apply_source_version_persona(CFMutableDictionaryRef info)
{
    char version[32];
    unsigned preserve_stock=0u,source_layer=0u;
    if(!info)return;
    source_version_value(version,sizeof(version),&preserve_stock,&source_layer);
    struct gen2_settings_scope *scope=settings_scope();
    if(preserve_stock){
        logf_u2("GEN2 sourceVersion persona=stock source=%s",config_layer_name(source_layer));
    }else{
        set_str(info,"sourceVersion",version);
        logf_u2("GEN2 sourceVersion persona=%s source=%s",version,config_layer_name(source_layer));
    }
    if(scope){
        CFStringRef key=s_cf("sourceVersion");
        CFTypeRef value=key ? p_CFDictionaryGetValue(info,key) : NULL;
        snprintf(scope->actual_source_version,sizeof(scope->actual_source_version),"%s","unknown");
        if(value && p_CFGetTypeID(value)==p_CFStringGetTypeID() &&
           !p_CFStringGetCString((CFStringRef)value,scope->actual_source_version,
                                 sizeof(scope->actual_source_version),CF_UTF8))
            snprintf(scope->actual_source_version,sizeof(scope->actual_source_version),"%s","unknown");
        if(key)p_CFRelease(key);
    }
}

static int set_i64(CFMutableDictionaryRef d, const char *key, int64_t val)
{
    CFStringRef k=key?s_cf(key):NULL;
    OSStatus err=-1;int64_t observed=0;
    if(!d || !k){if(k)p_CFRelease(k);return -1;}
    p_CFDictionarySetInt64(d,k,val);
    observed=p_CFDictionaryGetInt64(d,k,&err);
    p_CFRelease(k);
    return !err && observed==val ? 0 : -1;
}

static void set_false(CFMutableDictionaryRef d, const char *key)
{
    CFStringRef k;
    if(!d || !key || !p_cfl_boolean_false) return;
    k=s_cf(key);
    if(k){p_CFDictionarySetValue(d,k,p_cfl_boolean_false);p_CFRelease(k);}
}

static void set_adjacent_view(CFMutableDictionaryRef d, int adjacent)
{
    CFMutableArrayRef a=NULL;
    CFStringRef k=NULL;
    CFTypeRef n=NULL;
    int64_t value=(int64_t)adjacent;
    if(!d||adjacent<0||!p_CFNumberCreate)return;
    a=p_CFArrayCreateMutable(NULL,0,p_array_callbacks);
    k=s_cf("adjacentViewAreas");
    n=p_CFNumberCreate(NULL,4,&value);
    if(a&&k&&n){
        p_CFArrayAppendValue(a,n);
        p_CFDictionarySetValue(d,k,a);
    }
    if(n)p_CFRelease(n);
    if(k)p_CFRelease(k);
    if(a)p_CFRelease(a);
}

/* Three-view line: every area is adjacent to the two others (index list), two areas keep the old single entry. */
static void set_adjacent_views(CFMutableDictionaryRef d, unsigned self, unsigned count, int adjacent)
{
    CFMutableArrayRef a=NULL;
    CFStringRef k=NULL;
    unsigned i;
    if(count<3u){set_adjacent_view(d,adjacent);return;}
    if(!d||!p_CFNumberCreate)return;
    a=p_CFArrayCreateMutable(NULL,0,p_array_callbacks);
    k=s_cf("adjacentViewAreas");
    if(a&&k){
        for(i=0;i<count;++i){
            CFTypeRef n;
            int64_t value=(int64_t)i;
            if(i==self)continue;
            n=p_CFNumberCreate(NULL,4,&value);
            if(n){p_CFArrayAppendValue(a,n);p_CFRelease(n);}
        }
        p_CFDictionarySetValue(d,k,a);
    }
    if(k)p_CFRelease(k);
    if(a)p_CFRelease(a);
}

static void remove_key(CFMutableDictionaryRef d, const char *name)
{
    CFStringRef k;
    if(!d || !name) return;
    k=s_cf(name);
    if(k){p_CFDictionaryRemoveValue(d,k);p_CFRelease(k);}
}

/* Display scaling is a descriptor property, independent of momentary map zoom.
 * One immutable settings snapshot is used for both cloned displays. The broker
 * is the only persistent writer; GEN2 only reads the shared finite format. */
#define MIBR_SCALING_PROFILE MIBR_CONFIG_DIR "/cockpit/scaling.conf"
static void g2_vs_defaults(struct g2_view_scaling_cfg *c)
{
    unsigned i;
    memset(c,0,sizeof(*c));
    c->cycle=1u;c->gap_ms=500u;c->min_interval_ms=3000u;c->confirm_timeout_ms=10000u;c->source="default";
    for(i=0;i<3u;++i)snprintf(c->zoom[i],sizeof(c->zoom[i]),"inherit");
}
/* r13: the flash file is the broker-written shared view profile (MIBR_NAV_VIEW_PROFILES/3,
 * crc32 line mandatory, same check as the safe-area reader). The /tmp file is the operator
 * test override and may be plain key=value. Parsed results are cached by path/inode/mtime/size,
 * so the per-tick and per-status reads do not re-read the file (F9). */
static pthread_mutex_t g2_vs_cfg_lock = PTHREAD_MUTEX_INITIALIZER;
static void g2_vs_parse(struct g2_view_scaling_cfg *c,char *b)
{
    static const char *const view_ids[3]={"wide","full","center"};
    char *line,*save=NULL;
    unsigned i;
    for(line=strtok_r(b,"\r\n",&save);line;line=strtok_r(NULL,"\r\n",&save)){
        char *eq=strchr(line,'='),*v;
        long x;
        if(!eq||line[0]=='#')continue;
        *eq='\0';v=eq+1;
        x=strtol(v,NULL,10);
        if(!strcmp(line,"global.transition.enabled"))c->enabled=(x==1);
        else if(!strcmp(line,"global.transition.mode"))c->cycle=strcmp(v,"panels")!=0;
        else if(!strcmp(line,"global.transition.gap_ms")&&x>=100&&x<=3000)c->gap_ms=(unsigned)x;
        else if(!strcmp(line,"global.transition.min_interval_ms")&&x>=500&&x<=60000)c->min_interval_ms=(unsigned)x;
        else if(!strcmp(line,"global.transition.confirm_timeout_ms")&&x>=2000&&x<=30000)c->confirm_timeout_ms=(unsigned)x;
        else for(i=0;i<3u;++i){
            char key[40];
            snprintf(key,sizeof(key),"view.%s.geometry.zoom",view_ids[i]);
            if(strcmp(line,key))continue;
            if(!strcmp(v,"inherit")||(mibr_display_scaling_value_valid(v)&&strcmp(v,"AUTO")))
                snprintf(c->zoom[i],sizeof(c->zoom[0]),"%s",v);
            break;
        }
    }
}
static void g2_vs_load(struct g2_view_scaling_cfg *c)
{
    static const char magic[]="MIBR_NAV_VIEW_PROFILES/";
    static const char temp_path[]=G2_VS_TEMP,flash_path[]=G2_VS_FLASH;
    static struct g2_view_scaling_cfg cached;
    static unsigned have;
    static const char *cached_path;
    static struct stat cached_st;
    struct g2_view_scaling_cfg fresh;
    struct stat st;
    const char *path=temp_path,*source="temp";
    char *b=NULL;
    int fd,n=-1;
    if(stat(path,&st)!=0){
        path=flash_path;source="flash";
        if(stat(path,&st)!=0){g2_vs_defaults(c);return;}
    }
    pthread_mutex_lock(&g2_vs_cfg_lock);
    if(have && cached_path==path && cached_st.st_ino==st.st_ino &&
       cached_st.st_mtime==st.st_mtime && cached_st.st_size==st.st_size){
        *c=cached;
        pthread_mutex_unlock(&g2_vs_cfg_lock);
        return;
    }
    pthread_mutex_unlock(&g2_vs_cfg_lock);
    g2_vs_defaults(&fresh);
    fd=open(path,O_RDONLY);
    if(fd>=0){
        b=(char*)malloc(G2_VS_MAX_BYTES);
        if(b)n=(int)read(fd,b,G2_VS_MAX_BYTES-1);
        close(fd);
    }
    if(b && n>0){
        int is_profile;
        b[n]='\0';
        is_profile=!strncmp(b,magic,sizeof(magic)-1);
        if(is_profile || path==flash_path){
            char *crc=strstr(b,"\ncrc32=");
            char want[24];
            if(!is_profile || !crc){
                fresh.source="invalid";
            }else{
                snprintf(want,sizeof(want),"\ncrc32=%08x\n",(unsigned)g2_profile_crc32(b,(size_t)(crc-b)+1));
                if(strcmp(crc,want))fresh.source="invalid";
            }
        }
        if(strcmp(fresh.source,"invalid")){fresh.source=source;g2_vs_parse(&fresh,b);}
        else logf_u2("GEN2 VIEWSCALE %s view profile invalid (format/crc); per-view zoom off",source);
    }
    free(b);
    pthread_mutex_lock(&g2_vs_cfg_lock);
    cached=fresh;cached_path=path;cached_st=st;have=1u;
    pthread_mutex_unlock(&g2_vs_cfg_lock);
    *c=fresh;
}
/* Effective 111 zoom for an area: per-view value when enabled, else scaling.conf. */
static void g2_vs_zoom_for_area(const struct g2_view_scaling_cfg *c,unsigned area,
                                const char *scaling_cluster,char *out,size_t cap)
{
    if(c->enabled && area<3u && strcmp(c->zoom[area],"inherit"))
        snprintf(out,cap,"%s",c->zoom[area]);
    else snprintf(out,cap,"%s",scaling_cluster?scaling_cluster:"AUTO");
}
static void scaling_log_display(const char *source, CFDictionaryRef display)
{
    static const char *keys[]={"type","widthPixels","heightPixels",
        "widthPhysical","heightPhysical","maxFPS","features",
        "ZoomFactor","zoomFactor"};
    unsigned i;
    for(i=0;i<sizeof(keys)/sizeof(keys[0]);++i){
        CFStringRef key=s_cf(keys[i]);
        CFTypeRef value=key?p_CFDictionaryGetValue(display,key):NULL;
        OSStatus error=-1;
        int64_t number=value?p_CFDictionaryGetInt64(display,key,&error):0;
        logf_u2("GEN2 scaling %s %s: present=%u CFType=%lu numeric=%u value=%lld",
                source,keys[i],value?1u:0u,
                value?(unsigned long)p_CFGetTypeID(value):0ul,
                value&&!error?1u:0u,(long long)number);
        if(key)p_CFRelease(key);
    }
}
static int scaling_apply_display(CFMutableDictionaryRef display,
                                 const char *value,int secondary)
{
    CFStringRef key;
    const char *wire_key="zoomFactor";
    (void)secondary;
    int absent;
    if(!mibr_display_scaling_value_valid(value))return -1;
    /* Drop both inherited spellings, then emit the selected value under the
     * owner's lowercase zoomFactor key for either display. */
    remove_key(display,"ZoomFactor");
    remove_key(display,"zoomFactor");
    if(strcmp(value,"AUTO"))return set_i64(display,wire_key,strtol(value,NULL,10));
    key=s_cf(wire_key);
    if(!key)return -1;
    absent=p_CFDictionaryGetValue(display,key)==NULL;
    p_CFRelease(key);
    return absent?0:-1;
}
/* Type-110 physical dimensions are relative to the exact OEM descriptor,
 * never the synthetic cluster's 200x74 baseline. BASE is a byte-preserving
 * no-op, including when stock does not expose numeric millimetres. */
static int scaling_apply_main_physical(CFMutableDictionaryRef display,const char *value)
{
    CFStringRef wk=NULL,hk=NULL;
    OSStatus we=-1,he=-1;
    int64_t ow,oh;
    int width,height;
    if(!mibr_display_physical_value_valid(value))return -1;
    if(!strcmp(value,"BASE"))return 0;
    wk=s_cf("widthPhysical");hk=s_cf("heightPhysical");
    if(!wk||!hk){if(wk)p_CFRelease(wk);if(hk)p_CFRelease(hk);return -1;}
    ow=p_CFDictionaryGetInt64(display,wk,&we);
    oh=p_CFDictionaryGetInt64(display,hk,&he);
    p_CFRelease(wk);p_CFRelease(hk);
    if(we||he||ow<=0||oh<=0||ow>INT32_MAX||oh>INT32_MAX||
       mibr_display_main_physical_dimensions(value,(int)ow,(int)oh,&width,&height))return -1;
    if(set_i64(display,"widthPhysical",width)||set_i64(display,"heightPhysical",height))return -1;
    return 0;
}
static void scaling_advertised_receipt(const struct mibr_display_scaling_state *state)
{
    static pthread_mutex_t lock=PTHREAD_MUTEX_INITIALIZER;
    const char *target="/tmp/mibr-display-scaling.status";
    char stage[128],text[256];int fd,count;ssize_t written;
    pthread_mutex_lock(&lock);
    snprintf(stage,sizeof(stage),"%s.%ld",target,(long)getpid());
    count=snprintf(text,sizeof(text),"MIBR_SCALING_ADVERTISED/3\nrevision=%llu\nmain=%s\ncluster=%s\nphysical=%s\nmain_physical=%s\n",
        (unsigned long long)state->revision,state->main,state->cluster,state->physical,state->main_physical);
    fd=open(stage,O_WRONLY|O_CREAT|O_EXCL,0600);
    if(fd>=0){
        written=write(fd,text,(size_t)count);
        if(close(fd)==0 && written==count){
            if(rename(stage,target))unlink(stage);
        }else unlink(stage);
    }
    pthread_mutex_unlock(&lock);
}

/*
 * iOS 27.2 builds navigator cluster UI candidates and intersects them with the
 * receiver-advertised altScreenSuggestUIURLs list.  Stock MU1440 has no such
 * key because it has no auxiliary cluster display.  Our synthetic type-111
 * display must therefore advertise the roles it intentionally supports.
 *
 * This is capability metadata only: it does not issue showUI/stopUI, rebuild
 * Stream111, change codec state, or synthesize a provider suggestion.
 */
static int add_alt_suggest_ui_urls(CFMutableDictionaryRef info)
{
    CFMutableArrayRef urls=NULL;
    CFStringRef key=NULL,item=NULL;
    char blob[2048],url[192];
    unsigned layer=0u;
    int i,count=0,ok=0;
    if(!info)return 0;

    urls=p_CFArrayCreateMutable(NULL,0,p_array_callbacks);
    if(!urls)return 0;

    if(read_layered_value(g_ui_urls_config_name,blob,sizeof(blob),&layer)==0){
        if(config_line_value(blob,"urls",url,sizeof(url))==0){
            char *p=url;
            for(i=0;i<8 && p && *p;++i){
                char *end=strchr(p,'|');if(end)*end=0;
                item=s_cf(p);
                if(!item)goto done;
                p_CFArrayAppendValue(urls,item);p_CFRelease(item);item=NULL;++count;
                if(!p_CFArrayGetCount || p_CFArrayGetCount(urls)!=count)goto done;
                p=end ? end+1 : NULL;
            }
        }
    }

    if(count==0){
        static const char *defaults[]={
            ALT_URL_DEFAULT,ALT_URL_MAP,ALT_URL_INSTRUCTIONCARD
        };
        for(i=0;i<3;++i){
            item=s_cf(defaults[i]);
            if(!item)goto done;
            p_CFArrayAppendValue(urls,item);
            p_CFRelease(item); item=NULL;
            ++count;
            if(!p_CFArrayGetCount || p_CFArrayGetCount(urls)!=count)goto done;
        }
        layer=0u;
    }

    key=s_cf("altScreenSuggestUIURLs");
    if(!key || count<=0)goto done;
    p_CFDictionarySetValue(info,key,urls);
    if(p_CFDictionaryGetValue(info,key)!=urls){
        logf_u2("GEN2 /info root altScreenSuggestUIURLs failed readback");
        goto done;
    }
    ok=1;
    logf_u2("GEN2 /info root altScreenSuggestUIURLs count=%d source=%s",
            count,config_layer_name(layer));

done:
    if(item)p_CFRelease(item);
    if(key)p_CFRelease(key);
    if(urls)p_CFRelease(urls);
    return ok;
}

/*
 * Advertise up to three pre-negotiated ViewAreas (Wide=0, Voll=1, Center=2 in the MIBR menu). Geometry changes require a
 * fresh /info negotiation; switching between already advertised indices stays
 * in-session via updateViewArea.
 */
static int add_reference_viewarea(CFMutableDictionaryRef alt)
{
    struct mibr_viewareas_config cfg;
    CFMutableArrayRef areas=NULL;
    CFStringRef k=NULL;
    unsigned i;
    int complete=0;

    if(!alt)return 0;
    load_viewareas_config(&cfg);
    if(!cfg.enabled)return 1;

    areas=p_CFArrayCreateMutable(NULL,0,p_array_callbacks);
    if(!areas)return 0;

    for(i=0;i<cfg.count;++i){
        CFMutableDictionaryRef view=dict_new(),safe=dict_new();
        if(!view||!safe){
            if(safe)p_CFRelease(safe);
            if(view)p_CFRelease(view);
            goto done;
        }

        set_i64(view,"widthPixels",cfg.view[i].w);
        set_i64(view,"heightPixels",cfg.view[i].h);
        set_i64(view,"originXPixels",cfg.view[i].x);
        set_i64(view,"originYPixels",cfg.view[i].y);

        set_i64(safe,"widthPixels",cfg.view[i].safe_w);
        set_i64(safe,"heightPixels",cfg.view[i].safe_h);
        set_i64(safe,"originXPixels",cfg.view[i].safe_x);
        set_i64(safe,"originYPixels",cfg.view[i].safe_y);

        set_false(view,"drawUIOutsideSafeArea");
        set_false(view,"viewAreaTransitionControl");
        if(cfg.count>1u)set_adjacent_views(view,i,cfg.count,cfg.view[i].adjacent);

        k=s_cf("safeArea");
        if(!k){p_CFRelease(safe);p_CFRelease(view);goto done;}
        p_CFDictionarySetValue(view,k,safe);
        p_CFRelease(k);k=NULL;
        p_CFArrayAppendValue(areas,view);
        p_CFRelease(safe);
        p_CFRelease(view);

        logf_u2("GEN2 ViewArea[%u] area=%dx%d@%d,%d safe=%dx%d@%d,%d adjacent=%d",
                i,cfg.view[i].w,cfg.view[i].h,cfg.view[i].x,cfg.view[i].y,
                cfg.view[i].safe_w,cfg.view[i].safe_h,
                cfg.view[i].safe_x,cfg.view[i].safe_y,cfg.view[i].adjacent);
    }

    k=s_cf("viewAreas");
    if(!k)goto done;
    p_CFDictionarySetValue(alt,k,areas);
    p_CFRelease(k);k=NULL;
    set_i64(alt,"initialViewArea",(int64_t)cfg.initial);
    complete=1;
    logf_u2("GEN2 ViewAreas advertised count=%u initial=%u transitionMs=%u source=%s",
            cfg.count,cfg.initial,cfg.transition_ms,config_layer_name(cfg.source_layer));

done:
    if(k)p_CFRelease(k);
    if(areas)p_CFRelease(areas);
    return complete;
}

/* iOS parses displayPanels.uid and requires a non-empty stream list.
 * Use the true stock main UUID for 110; the private cluster UUID for 111.
 * Never synthesize a main identity or overwrite the stock descriptor.
 */
static int add_initial_video_stream(CFMutableDictionaryRef display,CFStringRef uuid)
{
    CFMutableArrayRef a=NULL;
    CFMutableDictionaryRef stream=NULL;
    CFStringRef key=NULL;
    int ok=0;
    if(!display || !uuid || p_CFGetTypeID(uuid)!=p_CFStringGetTypeID())return 0;
    a=p_CFArrayCreateMutable(NULL,0,p_array_callbacks);
    stream=dict_new();key=s_cf("initialVideoStreams");
    if(!a||!stream||!key)goto done;
    if(set_i64(stream,"originXPixels",0) ||
       set_i64(stream,"originYPixels",0) ||
       set_i64(stream,"zIndex",0))goto done;
    {
        CFStringRef uk=s_cf("uuid");
        if(!uk)goto done;
        p_CFDictionarySetValue(stream,uk,uuid);
        p_CFRelease(uk);
    }
    p_CFArrayAppendValue(a,stream);
    if(p_CFArrayGetCount(a)!=1)goto done;
    p_CFDictionarySetValue(display,key,a);
    ok=p_CFDictionaryGetValue(display,key)==a;
done:
    if(key)p_CFRelease(key);
    if(stream)p_CFRelease(stream);
    if(a)p_CFRelease(a);
    return ok;
}

static void log_stream_types(const char *tag, CFDictionaryRef request)
{
    CFArrayRef a=get_streams(request);
    CFIndex i,n;
    char b[256];
    int used=0;
    if(!a){logf_u2("%s streams=<none>",tag);return;}
    n=p_CFArrayGetCount(a);
    used=snprintf(b,sizeof(b),"%s streams=%ld types=",tag,(long)n);
    for(i=0;i<n && i<16 && used>0 && used<(int)sizeof(b)-16;++i)
        used+=snprintf(b+used,sizeof(b)-(size_t)used,"%s%d",(i?",":""),stream_type((CFDictionaryRef)p_CFArrayGetValueAtIndex(a,i)));
    logf_u2("%s",b);
}

static const char *flight_command_cstr(CFStringRef command, char *buf, size_t cap)
{
    const char *p;
    if(!buf||cap==0)return "<invalid-buffer>";
    buf[0]='\0';
    if(!command)return "<null>";
    p=p_CFStringGetCStringPtr(command,CF_UTF8);
    if(p&&*p)return p;
    if(p_CFStringGetCString(command,buf,(CFIndex)cap,CF_UTF8) && buf[0])return buf;
    snprintf(buf,cap,"<cfstr:%p>",(void *)command);
    return buf;
}

static int flight_dict_i64(CFDictionaryRef d, const char *key, int64_t *out)
{
    CFStringRef k;
    OSStatus e=0;
    int64_t v;
    if(!d||!key||!out)return 0;
    k=s_cf(key);
    if(!k)return 0;
    v=p_CFDictionaryGetInt64(d,k,&e);
    p_CFRelease(k);
    if(e)return 0;
    *out=v;
    return 1;
}

#define FLIGHT_MAX_DEPTH 4
#define FLIGHT_MAX_CONTAINER_ITEMS 48
#define FLIGHT_MAX_STRING 180

static int flight_sensitive_key(const char *key)
{
    char b[96];
    size_t i,n;
    static const char *needles[]={"token","signature","password","credential","secret","nonce","auth"};
    static const char *identifiers[]={
        "deviceid","macaddress","sessionuuid","sessioncorrelationuuid","name"
    };
    if(!key)return 0;
    n=strlen(key);
    if(n>=sizeof(b))n=sizeof(b)-1;
    for(i=0;i<n;++i){
        unsigned char c=(unsigned char)key[i];
        b[i]=(char)((c>='A'&&c<='Z')?(c-'A'+'a'):c);
    }
    b[n]='\0';
    for(i=0;i<sizeof(needles)/sizeof(needles[0]);++i)
        if(strstr(b,needles[i]))return 1;
    /*
     * Flight Recorder logs are routinely copied out of the vehicle and may
     * later be used in public issue/research evidence.  Keep protocol shape
     * but never persist phone/user correlators such as the device name, MAC/
     * device identifier, or per-session UUIDs.
     */
    for(i=0;i<sizeof(identifiers)/sizeof(identifiers[0]);++i)
        if(strcmp(b,identifiers[i])==0)return 1;
    return 0;
}

static const char *flight_cfstring(CFStringRef s, char *buf, size_t cap)
{
    const char *p;
    if(!buf||cap==0)return "<invalid-buffer>";
    buf[0]='\0';
    if(!s)return "<null>";
    p=p_CFStringGetCStringPtr(s,CF_UTF8);
    if(p)return p;
    if(p_CFStringGetCString(s,buf,(CFIndex)cap,CF_UTF8))return buf;
    snprintf(buf,cap,"<cfstr:%p>",(void *)s);
    return buf;
}

static void flight_dump_value(const char *command, const char *path, CFTypeRef obj, int depth);

static void flight_dump_dict(const char *command, const char *path, CFDictionaryRef d, int depth)
{
    CFIndex count,i;
    const void **keys=NULL,**vals=NULL;
    if(!d)return;
    count=p_CFDictionaryGetCount(d);
    logf_u2("GEN2 FLIGHT DUMP command=%s path=%s type=dict count=%ld depth=%d",
            command?command:"<null>",path?path:"params",(long)count,depth);
    if(depth>=FLIGHT_MAX_DEPTH){
        logf_u2("GEN2 FLIGHT DUMP command=%s path=%s stop=max-depth limit=%d",
                command?command:"<null>",path?path:"params",FLIGHT_MAX_DEPTH);
        return;
    }
    if(count<0 || count>FLIGHT_MAX_CONTAINER_ITEMS){
        logf_u2("GEN2 FLIGHT DUMP command=%s path=%s enumeration=skipped count=%ld limit=%d",
                command?command:"<null>",path?path:"params",(long)count,FLIGHT_MAX_CONTAINER_ITEMS);
        return;
    }
    if(count==0)return;
    keys=(const void **)calloc((size_t)count,sizeof(*keys));
    vals=(const void **)calloc((size_t)count,sizeof(*vals));
    if(!keys||!vals){
        logf_u2("GEN2 FLIGHT DUMP command=%s path=%s enumeration=oom count=%ld",
                command?command:"<null>",path?path:"params",(long)count);
        free(keys); free(vals); return;
    }
    p_CFDictionaryGetKeysAndValues(d,keys,vals);
    for(i=0;i<count;++i){
        char kbuf[96],pbuf[256];
        const char *k="<non-string-key>";
        CFTypeRef ko=(CFTypeRef)keys[i];
        if(ko && p_CFGetTypeID(ko)==p_CFStringGetTypeID())
            k=flight_cfstring((CFStringRef)ko,kbuf,sizeof(kbuf));
        snprintf(pbuf,sizeof(pbuf),"%s.%s",path?path:"params",k);
        if(flight_sensitive_key(k)){
            logf_u2("GEN2 FLIGHT DUMP command=%s path=%s type=redacted value=REDACTED",
                    command?command:"<null>",pbuf);
            continue;
        }
        flight_dump_value(command,pbuf,(CFTypeRef)vals[i],depth+1);
    }
    free(keys); free(vals);
}

static void flight_dump_array(const char *command, const char *path, CFArrayRef a, int depth)
{
    CFIndex count,i;
    if(!a)return;
    count=p_CFArrayGetCount(a);
    logf_u2("GEN2 FLIGHT DUMP command=%s path=%s type=array count=%ld depth=%d",
            command?command:"<null>",path?path:"params",(long)count,depth);
    if(depth>=FLIGHT_MAX_DEPTH){
        logf_u2("GEN2 FLIGHT DUMP command=%s path=%s stop=max-depth limit=%d",
                command?command:"<null>",path?path:"params",FLIGHT_MAX_DEPTH);
        return;
    }
    if(count<0 || count>FLIGHT_MAX_CONTAINER_ITEMS){
        logf_u2("GEN2 FLIGHT DUMP command=%s path=%s enumeration=skipped count=%ld limit=%d",
                command?command:"<null>",path?path:"params",(long)count,FLIGHT_MAX_CONTAINER_ITEMS);
        return;
    }
    for(i=0;i<count;++i){
        char pbuf[256];
        snprintf(pbuf,sizeof(pbuf),"%s[%ld]",path?path:"params",(long)i);
        flight_dump_value(command,pbuf,p_CFArrayGetValueAtIndex(a,i),depth+1);
    }
}

static void flight_dump_value(const char *command, const char *path, CFTypeRef obj, int depth)
{
    CFTypeID t;
    if(!obj){
        logf_u2("GEN2 FLIGHT DUMP command=%s path=%s type=null",
                command?command:"<null>",path?path:"params");
        return;
    }
    t=p_CFGetTypeID(obj);
    if(t==p_CFDictionaryGetTypeID()){
        flight_dump_dict(command,path,(CFDictionaryRef)obj,depth);
    }else if(t==p_CFArrayGetTypeID()){
        flight_dump_array(command,path,(CFArrayRef)obj,depth);
    }else if(t==p_CFStringGetTypeID()){
        char b[FLIGHT_MAX_STRING+1];
        const char *v=flight_cfstring((CFStringRef)obj,b,sizeof(b));
        char safe[FLIGHT_MAX_STRING+1];
        size_t i,n=strlen(v);
        if(n>FLIGHT_MAX_STRING)n=FLIGHT_MAX_STRING;
        for(i=0;i<n;++i){
            unsigned char c=(unsigned char)v[i];
            safe[i]=(c>=32 && c<127)?(char)c:'?';
        }
        safe[n]='\0';
        logf_u2("GEN2 FLIGHT DUMP command=%s path=%s type=string value=%s%s",
                command?command:"<null>",path?path:"params",safe,strlen(v)>n?"<truncated>":"");
    }else if(t==p_CFNumberGetTypeID()){
        OSStatus e=0;
        int64_t v=p_CFGetInt64(obj,&e);
        if(!e){
            logf_u2("GEN2 FLIGHT DUMP command=%s path=%s type=int value=%lld%s",
                    command?command:"<null>",path?path:"params",(long long)v,
                    v==111?" MATCH_STREAM111":"");
        }else{
            logf_u2("GEN2 FLIGHT DUMP command=%s path=%s type=number int64_error=%d",
                    command?command:"<null>",path?path:"params",(int)e);
        }
    }else if(t==p_CFBooleanGetTypeID()){
        logf_u2("GEN2 FLIGHT DUMP command=%s path=%s type=bool value=%d",
                command?command:"<null>",path?path:"params",(int)p_CFBooleanGetValue(obj));
    }else if(t==p_CFDataGetTypeID()){
        CFIndex n=p_CFDataGetLength((CFDataRef)obj);
        (void)p_CFDataGetBytePtr((CFDataRef)obj);
        logf_u2("GEN2 FLIGHT DUMP command=%s path=%s type=data len=%ld payload=not-logged",
                command?command:"<null>",path?path:"params",(long)n);
    }else{
        logf_u2("GEN2 FLIGHT DUMP command=%s path=%s type=unknown object=%p typeid=%lu",
                command?command:"<null>",path?path:"params",(void *)obj,(unsigned long)t);
    }
}

static void flight_log_stream_descriptors(const char *command, CFDictionaryRef params)
{
    CFArrayRef a=get_streams(params);
    CFIndex i,n;
    if(!a){
        logf_u2("GEN2 FLIGHT command=%s streams=<none>",command?command:"<null>");
        return;
    }
    n=p_CFArrayGetCount(a);
    logf_u2("GEN2 FLIGHT command=%s streams=%ld",command?command:"<null>",(long)n);
    for(i=0;i<n && i<16;++i){
        CFDictionaryRef sd=(CFDictionaryRef)p_CFArrayGetValueAtIndex(a,i);
        int64_t type=0,cid=0,sid=0,port=0,display=0,screen=0;
        int ht=flight_dict_i64(sd,"type",&type);
        int hc=flight_dict_i64(sd,"streamConnectionID",&cid);
        int hs=flight_dict_i64(sd,"streamID",&sid);
        int hp=flight_dict_i64(sd,"dataPort",&port);
        int hd=flight_dict_i64(sd,"displayID",&display);
        int hscr=flight_dict_i64(sd,"screenID",&screen);
        logf_u2("GEN2 FLIGHT stream[%ld] type=%s%lld streamConnectionID=%s%llu streamID=%s%lld dataPort=%s%lld displayID=%s%lld screenID=%s%lld",
                (long)i,
                ht?"":"<absent>",(long long)(ht?type:0),
                hc?"":"<absent>",(unsigned long long)(hc?(uint64_t)cid:0),
                hs?"":"<absent>",(long long)(hs?sid:0),
                hp?"":"<absent>",(long long)(hp?port:0),
                hd?"":"<absent>",(long long)(hd?display:0),
                hscr?"":"<absent>",(long long)(hscr?screen:0));
    }
}

static void flight_log_selected_scalars(const char *command, CFDictionaryRef params)
{
    static const char *keys[]={
        "type","streamType","streamID","streamConnectionID","dataPort",
        "displayID","screenID","appStateID","state","mode","resourceMode",
        "viewArea","viewAreaIndex","visibility","reason","priority"
    };
    size_t i;
    if(!params)return;
    for(i=0;i<sizeof(keys)/sizeof(keys[0]);++i){
        int64_t v=0;
        if(flight_dict_i64(params,keys[i],&v))
            logf_u2("GEN2 FLIGHT command=%s scalar %s=%lld",
                    command?command:"<null>",keys[i],(long long)v);
    }
}

static void flight_record_platform_control(AirPlayReceiverSessionRef session, uint32_t flags,
                                           CFStringRef command, CFTypeRef qualifier,
                                           CFDictionaryRef params, CFDictionaryRef *outParams)
{
    char cbuf[96];
    const char *c=flight_command_cstr(command,cbuf,sizeof(cbuf));
    logf_u2("GEN2 FLIGHT PlatformControl enter session=%p flags=%u command=%s commandRef=%p qualifier=%p params=%p outParams=%p",
            session,(unsigned)flags,c,(void *)command,qualifier,params,outParams);
    if(qualifier)
        flight_dump_value(c,"qualifier",qualifier,0);
    if(params){
        flight_log_selected_scalars(c,params);
        if(get_streams(params))
            flight_log_stream_descriptors(c,params);
        flight_dump_value(c,"params",(CFTypeRef)params,0);
    }
}

static void flight_record_session_control(AirPlayReceiverSessionRef session, uint32_t flags,
                                          CFStringRef command, CFTypeRef qualifier,
                                          CFDictionaryRef params, CFDictionaryRef *outParams)
{
    char cbuf[96];
    const char *c=flight_command_cstr(command,cbuf,sizeof(cbuf));
    logf_u2("GEN2 FLIGHT SessionControl enter session=%p flags=%u command=%s commandRef=%p qualifier=%p params=%p outParams=%p",
            session,(unsigned)flags,c,(void *)command,qualifier,params,outParams);
    if(qualifier)
        flight_dump_value(c,"sessionControl.qualifier",qualifier,0);
    if(params){
        flight_log_selected_scalars(c,params);
        if(get_streams(params))
            flight_log_stream_descriptors(c,params);
        flight_dump_value(c,"sessionControl.params",(CFTypeRef)params,0);
    }
}

static void log_stock_url_capability(CFDictionaryRef stock_display, const char *name)
{
    CFStringRef key;
    CFTypeRef value;
    CFTypeID tid;
    if(!stock_display||!name)return;
    key=s_cf(name);
    if(!key)return;
    value=(CFTypeRef)p_CFDictionaryGetValue(stock_display,key);
    p_CFRelease(key);
    if(!value){
        logf_u2("GEN2 stock display URL capability %s=<absent>",name);
        return;
    }
    tid=p_CFGetTypeID(value);
    if(tid==p_CFArrayGetTypeID()){
        CFIndex i,n=p_CFArrayGetCount((CFArrayRef)value);
        logf_u2("GEN2 stock display URL capability %s=array count=%ld",name,(long)n);
        for(i=0;i<n && i<8;++i){
            CFTypeRef item=(CFTypeRef)p_CFArrayGetValueAtIndex((CFArrayRef)value,i);
            if(item && p_CFGetTypeID(item)==p_CFStringGetTypeID()){
                char b[192];
                const char *u=flight_command_cstr((CFStringRef)item,b,sizeof(b));
                logf_u2("GEN2 stock display URL capability %s[%ld]=%s",name,(long)i,u);
            }else{
                logf_u2("GEN2 stock display URL capability %s[%ld]=<type:%lu>",
                        name,(long)i,(unsigned long)(item?p_CFGetTypeID(item):0));
            }
        }
    }else{
        logf_u2("GEN2 stock display URL capability %s=<type:%lu>",
                name,(unsigned long)tid);
    }
}

static CFDictionaryRef gen2_serverinfo_scoped(AirPlayReceiverSessionRef session, CFArrayRef properties, uint8_t *mac, OSStatus *outErr)
{
    CFDictionaryRef base,stock_display;
    CFMutableDictionaryRef info=NULL,alt=NULL,main=NULL;
    CFStringRef kdisplays=NULL;
    CFArrayRef old=NULL;
    CFMutableArrayRef displays=NULL;
    int advertised_fps;
    struct mibr_display_config display;
    struct mibr_viewareas_config views;
    struct mibr_display_scaling_state scaling;
    char scaling_error[96];

    load_display_config(&display);
    load_viewareas_config(&views);
    advertised_fps=current_advertised_fps();

    if(!g_real_serverinfo)g_real_serverinfo=(fn_serverinfo_t)sym_next("AirPlayCopyServerInfo");
    if(!g_real_serverinfo){
        logf_u2("AirPlayCopyServerInfo stock delegate unavailable");
        if(outErr)*outErr=-1;
        return NULL;
    }
    base=g_real_serverinfo(session,properties,mac,outErr);
    if(!g_enabled||!master_enabled()||!base)return base;
    /* Wireless: never advertise a cluster the hook cannot receive (see gen2_wl_advert_allowed). */
    if(!gen2_wl_advert_allowed())return base;

    info=dict_clone(base);
    if(!info)return base;

    /* Reference order: compatibility/root capability first, display transformation second. */
    apply_source_version_persona(info);
    if(!set_reference_enabled_features(info) ||
       !merge_reference_features(info,"extendedFeatures")){
        logf_u2("GEN2 /info capability merge failed; returning stock info");
        p_CFRelease(info);
        return base;
    }

    kdisplays=s_cf("displays");
    old=(CFArrayRef)p_CFDictionaryGetValue(base,kdisplays);
    if(!old || p_CFGetTypeID(old)!=p_CFArrayGetTypeID() || p_CFArrayGetCount(old)<=0){
        logf_u2("GEN2 /info stock displays missing/invalid; returning exact stock info");
        if(kdisplays)p_CFRelease(kdisplays);
        p_CFRelease(info);
        return base;
    }

    stock_display=(CFDictionaryRef)p_CFArrayGetValueAtIndex(old,0);
    if(!stock_display || p_CFGetTypeID(stock_display)!=p_CFDictionaryGetTypeID()){
        logf_u2("GEN2 /info stock display[0] is not a dictionary; returning stock");
        p_CFRelease(kdisplays);p_CFRelease(info);
        return base;
    }
    /* Passive original-main capture, before either clone is transformed. No
     * full /info, URLs, tokens or navigation data are dumped. */
    scaling_log_display("stock-main-before-clone",stock_display);
    if(mibr_display_scaling_load(MIBR_SCALING_PROFILE,&scaling,
                                 scaling_error,sizeof(scaling_error))){
        logf_u2("GEN2 scaling profile invalid: %s; preserve stock /info",scaling_error);
        p_CFRelease(kdisplays);p_CFRelease(info);
        return base;
    }
    /* The cluster retains its independent 200x74 baseline. Main physical
     * dimensions are applied to its clone separately from the OEM baseline. */
    if(mibr_display_physical_dimensions(scaling.physical,
            &display.width_mm,&display.height_mm)){
        logf_u2("GEN2 physical preset invalid; preserve stock /info");
        p_CFRelease(kdisplays);p_CFRelease(info);return base;
    }
    /*
     * iOS 27.2 intersects provider suggestions with receiver-advertised
     * cluster URL capabilities.  Observe the exact stock MU1440 baseline
     * before mutating the clone; do not synthesize capability arrays here.
     */
    {
        CFStringRef key=s_cf("altScreenSuggestUIURLs");
        CFTypeRef value=key?(CFTypeRef)p_CFDictionaryGetValue(base,key):NULL;
        if(!value)logf_u2("GEN2 stock ROOT altScreenSuggestUIURLs=<absent>");
        else if(p_CFGetTypeID(value)==p_CFArrayGetTypeID())
            logf_u2("GEN2 stock ROOT altScreenSuggestUIURLs=array count=%ld",
                    (long)p_CFArrayGetCount((CFArrayRef)value));
        else logf_u2("GEN2 stock ROOT altScreenSuggestUIURLs=invalid-type");
        if(key)p_CFRelease(key);
    }
    log_stock_url_capability(stock_display,"altScreenSuggestUIURLs");
    log_stock_url_capability(stock_display,"altScreenURLs");
    log_stock_url_capability(stock_display,"uiContextURLs");
    {
        OSStatus fe=0, ie=0;
        CFStringRef fk=s_cf("features"), ik=s_cf("primaryInputDevice");
        int64_t fv=p_CFDictionaryGetInt64(stock_display,fk,&fe);
        int64_t iv=p_CFDictionaryGetInt64(stock_display,ik,&ie);
        logf_u2("GEN2 stock display capability baseline: features=%s%lld primaryInputDevice=%s%lld; alt clone removes primaryInputDevice",
                fe?"<absent>":"",(long long)(fe?0:fv),
                ie?"<absent>":"",(long long)(ie?0:iv));
        p_CFRelease(ik); p_CFRelease(fk);
    }
    displays=p_CFArrayCreateMutable(NULL,0,p_array_callbacks);
    main=dict_clone(stock_display);
    alt=dict_clone(stock_display);
    /* A1/A2/A4: full two-display advert or the exact unmodified stock /info.
     * A malformed/missing main UUID must never be replaced by a fake ID. */
    {
        CFStringRef mk=s_cf("uuid");
        CFStringRef main_uuid=mk?(CFStringRef)p_CFDictionaryGetValue(stock_display,mk):NULL;
        CFStringRef uidkey=s_cf("uid");
        char real_uuid[96]={0};
        int valid=main_uuid && p_CFGetTypeID(main_uuid)==p_CFStringGetTypeID() &&
            p_CFStringGetCString(main_uuid,real_uuid,sizeof(real_uuid),CF_UTF8) &&
            strlen(real_uuid)==36u && strcmp(real_uuid,display.uuid)!=0;
        if(valid && main && uidkey){
            p_CFDictionarySetValue(main,uidkey,main_uuid);
            valid=p_CFDictionaryGetValue(main,uidkey)==main_uuid &&
                  add_initial_video_stream(main,main_uuid);
        }else valid=0;
        if(mk)p_CFRelease(mk);
        if(uidkey)p_CFRelease(uidkey);
        if(!valid || !displays || !alt){
            logf_u2("GEN2 /info refused partial display advert: valid main uuid=%u main=%u cluster=%u array=%u",
                    valid?1u:0u,main?1u:0u,alt?1u:0u,displays?1u:0u);
            if(main)p_CFRelease(main);
            if(alt)p_CFRelease(alt);
            if(displays)p_CFRelease(displays);
            p_CFRelease(kdisplays);p_CFRelease(info);
            return base;
        }
        if(scaling_apply_display(main,scaling.main,0)||
           scaling_apply_main_physical(main,scaling.main_physical)){
            logf_u2("GEN2 main scaling construction failed; stock fallback");
            p_CFRelease(main);p_CFRelease(alt);p_CFRelease(displays);
            p_CFRelease(kdisplays);p_CFRelease(info);return base;
        }
        p_CFArrayAppendValue(displays,main);
        p_CFRelease(main);main=NULL;
        /* Retain every other stock display, in its original order and with
         * original ownership/capabilities; never silently erase a third one. */
        {
            CFIndex idx,count=p_CFArrayGetCount(old);
            for(idx=1;idx<count;++idx){
                CFDictionaryRef other=(CFDictionaryRef)p_CFArrayGetValueAtIndex(old,idx);
                CFStringRef uk=s_cf("uuid");
                CFTypeRef oid=(other&&uk&&p_CFGetTypeID(other)==p_CFDictionaryGetTypeID())?
                    p_CFDictionaryGetValue(other,uk):NULL;
                char other_uuid[96]={0};
                int clash=oid && p_CFGetTypeID(oid)==p_CFStringGetTypeID() &&
                    p_CFStringGetCString((CFStringRef)oid,other_uuid,sizeof(other_uuid),CF_UTF8) &&
                    !strcmp(other_uuid,display.uuid);
                if(uk)p_CFRelease(uk);
                if(!other || p_CFGetTypeID(other)!=p_CFDictionaryGetTypeID() || clash){
                    logf_u2("GEN2 /info stock display[%ld] invalid/UUID collision; stock fallback",(long)idx);
                    p_CFRelease(alt);p_CFRelease(displays);p_CFRelease(kdisplays);p_CFRelease(info);
                    return base;
                }
                p_CFArrayAppendValue(displays,other);
            }
        }
    }
    if(displays&&alt){
        char active_url[384];
        active_alt_url_copy(active_url,sizeof(active_url));
        /* Exact reference removal set before AltScreen-specific overrides.
         * The classic single-view profile advertises primaryInputDevice=3 exactly
         * as required by the strict classic single-view compatibility profile; the default M.I.B. profile
         * remains no-HID. */
        if(compat_profile_classic_single_view())set_i64(alt,"primaryInputDevice",3);
        else remove_key(alt,"primaryInputDevice");
        remove_key(alt,"edid");
        remove_key(alt,"platformLayer");
        remove_key(alt,"avcc");
        remove_key(alt,"xOffset");
        remove_key(alt,"yOffset");
        remove_key(alt,"windowWidth");
        remove_key(alt,"windowHeight");

        /*
         * Coherent GEN2 no-HID profile. Do not inherit main-display touch
         * capabilities or cadence. The validated profile and MIBSI parity
         * evidence both identify this secondary display explicitly as type 111.
         */
        if(set_i64(alt,"type",(int64_t)g2_profile.type) ||
           set_i64(alt,"maxFPS",(int64_t)advertised_fps) ||
           set_i64(alt,"features",(int64_t)(compat_profile_classic_single_view()?10u:g2_profile.features)) ||
           set_i64(alt,"widthPixels",(int64_t)display.width) ||
           set_i64(alt,"heightPixels",(int64_t)display.height) ||
           set_i64(alt,"widthPhysical",(int64_t)display.width_mm) ||
           set_i64(alt,"heightPhysical",(int64_t)display.height_mm) ||
           set_str(alt,"uuid",display.uuid) ||
           set_str(alt,"uid",display.uuid) ||
           set_str(alt,"name","Instrument Cluster")){
            logf_u2("GEN2 /info incomplete numeric/identity fields; stock fallback");
            p_CFRelease(alt);p_CFRelease(displays);p_CFRelease(kdisplays);p_CFRelease(info);
            return base;
        }
        {
            CFMutableArrayRef props=p_CFArrayCreateMutable(NULL,0,p_array_callbacks);
            CFStringRef pk=s_cf("properties"),item=s_cf("Instrument Cluster");
            int props_ok=props && pk && item;
            if(props_ok){
                p_CFArrayAppendValue(props,item);
                p_CFDictionarySetValue(alt,pk,props);
            }
            if(item)p_CFRelease(item);
            if(pk)p_CFRelease(pk);
            if(props)p_CFRelease(props);
            if(!props_ok){
                logf_u2("GEN2 /info incomplete cluster properties; returning stock");
                p_CFRelease(alt);p_CFRelease(displays);p_CFRelease(kdisplays);p_CFRelease(info);
                return base;
            }
        }
        {
            CFStringRef stream_uuid=s_cf(display.uuid);
            int stream_ok=stream_uuid && add_initial_video_stream(alt,stream_uuid);
            if(stream_uuid)p_CFRelease(stream_uuid);
            if(!stream_ok){
                logf_u2("GEN2 /info incomplete cluster initialVideoStreams; returning stock");
                p_CFRelease(alt);p_CFRelease(displays);p_CFRelease(kdisplays);p_CFRelease(info);
                return base;
            }
        }
        set_str(alt,"initialURL",active_url);
        /* The URL allowance is an EndpointInfo ROOT capability, not a display-scoped key.
         * Drop any stray inherited value on the synthetic display only. */
        if(!compat_profile_exact_reference())remove_key(alt,"altScreenSuggestUIURLs");
        if(views.enabled && !add_reference_viewarea(alt)){
            logf_u2("GEN2 /info incomplete ViewArea descriptor; returning stock info");
            p_CFRelease(alt);p_CFRelease(displays);p_CFRelease(kdisplays);p_CFRelease(info);
            return base;
        }

        {
            struct g2_view_scaling_cfg vsc;
            struct gen2_settings_scope *vscope=settings_scope();
            unsigned area=vscope?alt111_setting_integer(&vscope->settings,ALTSET_VIEWAREA_SELECTED):0u;
            char eff[8],adv[ALT111_VS_ZOOM_CAP]="";
            g2_vs_load(&vsc);
            g2_vs_zoom_for_area(&vsc,area,scaling.cluster,eff,sizeof(eff));
            if(vsc.enabled){
                /* during a transition the coordinator decides (target, or the last
                 * confirmed zoom while restoring); otherwise the selected view */
                const char *a;
                pthread_mutex_lock(&g2_obs_lock);
                a=alt111_vs_advert_zoom(&g2_vss);
                if(a)snprintf(adv,sizeof(adv),"%s",a);
                pthread_mutex_unlock(&g2_obs_lock);
                if(adv[0])snprintf(eff,sizeof(eff),"%s",adv);
            }
            if(strcmp(eff,scaling.cluster)){
                logf_u2("GEN2 VIEWSCALE /info 111 zoom override area=%u zoom=%s (scaling.conf=%s source=%s%s)",
                        area,eff,scaling.cluster,vsc.source,adv[0]?" transition":"");
                snprintf(scaling.cluster,sizeof(scaling.cluster),"%s",eff);
            }
        }
        if(scaling_apply_display(alt,scaling.cluster,1)){
            logf_u2("GEN2 cluster ZoomFactor construction failed; stock fallback");
            p_CFRelease(alt);p_CFRelease(displays);
            p_CFRelease(kdisplays);p_CFRelease(info);return base;
        }
        logf_u2("GEN2 OBS /info 111 descriptor t=%llu zoomFactor=%s physical=%s mm=%dx%d scaling_rev=%llu",
                (unsigned long long)monotonic_ms(),scaling.cluster,scaling.physical,
                display.width_mm,display.height_mm,(unsigned long long)scaling.revision);
        {
            /* F1: only descriptors that go to the phone count, never the probe's own build */
            struct gen2_settings_scope *oscope=settings_scope();
            if(!oscope || !oscope->internal_build){
                pthread_mutex_lock(&g2_obs_lock);
                alt111_vs_observe_info(&g2_vss,scaling.cluster,monotonic_ms());
                pthread_mutex_unlock(&g2_obs_lock);
            }
        }
        p_CFArrayAppendValue(displays,alt);
        if(p_CFArrayGetCount(displays)!=p_CFArrayGetCount(old)+1){
            p_CFRelease(alt);p_CFRelease(displays);p_CFRelease(kdisplays);p_CFRelease(info);
            return base;
        }
        p_CFDictionarySetValue(info,kdisplays,displays);
        if(p_CFDictionaryGetValue(info,kdisplays)!=displays){
            p_CFRelease(alt);p_CFRelease(displays);p_CFRelease(kdisplays);p_CFRelease(info);
            return base;
        }
        {
            CFStringRef panels=s_cf("displayPanels");
            if(!panels){
                logf_u2("GEN2 /info displayPanels unavailable; return stock");
                p_CFRelease(alt);p_CFRelease(displays);p_CFRelease(kdisplays);p_CFRelease(info);
                return base;
            }
            p_CFDictionarySetValue(info,panels,displays);
            if(p_CFDictionaryGetValue(info,panels)!=displays){
                p_CFRelease(panels);p_CFRelease(alt);p_CFRelease(displays);
                p_CFRelease(kdisplays);p_CFRelease(info);
                return base;
            }
            p_CFRelease(panels);
        }
        if(!compat_profile_exact_reference() && !add_alt_suggest_ui_urls(info)){
            logf_u2("GEN2 /info root altScreenSuggestUIURLs unavailable; stock fallback");
            p_CFRelease(alt);p_CFRelease(displays);p_CFRelease(kdisplays);p_CFRelease(info);
            return base;
        }
        if(settings_scope())settings_scope()->descriptor_complete=1u;
        /* These are called advertised only after the complete two-display
         * descriptor has been assembled and installed in the returned /info. */
        scaling_log_display("advertised-main",
            (CFDictionaryRef)p_CFArrayGetValueAtIndex(displays,0));
        scaling_log_display("advertised-cluster",
            (CFDictionaryRef)p_CFArrayGetValueAtIndex(displays,
                p_CFArrayGetCount(displays)-1));
        scaling_advertised_receipt(&scaling);
        logf_u2("GEN2 scaling advertised revision=%llu main=%s cluster=%s physical=%s main_physical=%s cluster_mm=%ux%u; iPhone effective=UNKNOWN",
                (unsigned long long)scaling.revision,scaling.main,scaling.cluster,
                scaling.physical,scaling.main_physical,(unsigned)display.width_mm,(unsigned)display.height_mm);
        logf_u2("GEN2 /info ready: profile=%s root=altScreen%s type=%u maxFPS=%u features=%u primaryInput=%s geometry=%ux%u physical=%ux%u uuid=%s url=%s",
                compat_profile_classic_single_view()?"classic_single_view":"mibr",
                views.enabled?"+viewAreas":"",
                g2_profile.type,(unsigned)advertised_fps,
                compat_profile_classic_single_view()?10u:g2_profile.features,
                compat_profile_classic_single_view()?"3":"none",
                display.width,display.height,display.width_mm,display.height_mm,
                display.uuid,active_url);
    }else{
        logf_u2("IRC-parity /info: display clone failed");
        if(alt)p_CFRelease(alt);
        if(displays)p_CFRelease(displays);
        p_CFRelease(kdisplays);p_CFRelease(info);
        return base;
    }

    if(alt)p_CFRelease(alt);
    if(displays)p_CFRelease(displays);
    p_CFRelease(kdisplays);
    p_CFRelease(base);
    return info;
}

CFDictionaryRef AirPlayCopyServerInfo(AirPlayReceiverSessionRef session, CFArrayRef properties, uint8_t *mac, OSStatus *outErr)
{
    struct gen2_settings_scope *scope,*previous;
    CFDictionaryRef result;
    {
        unsigned long long nb,np;
        pthread_mutex_lock(&g2_obs_lock);
        nb=++g2_obs.info_builds;np=g2_obs.preflights;
        pthread_mutex_unlock(&g2_obs_lock);
        logf_u2("GEN2 OBS /info build t=%llu count=%llu (of which local preflights=%llu)",
                (unsigned long long)monotonic_ms(),nb,np);
    }
    (void)settings_refresh();
    previous=settings_scope();
    scope=calloc(1,sizeof(*scope));
    if(!g_settings_scope_ready || !scope){
        free(scope);
        if(!g_real_serverinfo)g_real_serverinfo=(fn_serverinfo_t)sym_next("AirPlayCopyServerInfo");
        return g_real_serverinfo ? g_real_serverinfo(session,properties,mac,outErr) : NULL;
    }
    pthread_mutex_lock(&g_settings_lock);
    scope->settings=g_settings_desired;
    scope->valid=g_settings_valid;
    pthread_mutex_unlock(&g_settings_lock);
    if(pthread_setspecific(g_settings_scope_key,scope)!=0){free(scope);return NULL;}
    result=gen2_serverinfo_scoped(session,properties,mac,outErr);
    if(scope->descriptor_complete){
        AirPlayReceiverSessionRef previous_advertised;
        pthread_mutex_lock(&g_settings_lock);
        previous_advertised=g_settings_advertised_session;
        g_settings_advertised=scope->settings;
        g_settings_have_advertised=1u;
        g_settings_advertised_session=session ? (AirPlayReceiverSessionRef)p_CFRetain(session) : NULL;
        snprintf(g_settings_advertised_version,sizeof(g_settings_advertised_version),"%s",scope->actual_source_version);
        pthread_mutex_unlock(&g_settings_lock);
        if(previous_advertised)p_CFRelease(previous_advertised);
    }else{
        AirPlayReceiverSessionRef retired=NULL;
        pthread_mutex_lock(&g_settings_lock);
        if(g_settings_have_advertised && g_settings_advertised_session==session){
            retired=g_settings_advertised_session;
            g_settings_advertised_session=NULL;
            g_settings_have_advertised=0u;
        }
        pthread_mutex_unlock(&g_settings_lock);
        if(retired)p_CFRelease(retired);
    }
    (void)pthread_setspecific(g_settings_scope_key,previous);
    free(scope);
    return result;
}

static const char *command_uuid(void)
{
    struct gen2_settings_scope *scope=settings_scope();
    return scope ? scope->settings.value[ALTSET_DISPLAY_UUID] : NULL;
}

static CFMutableDictionaryRef command_showui(void)
{
    char active_url[384];
    CFMutableDictionaryRef req=dict_new(), params=dict_new();
    if(!req||!params){if(req)p_CFRelease(req);if(params)p_CFRelease(params);return NULL;}
    active_alt_url_copy(active_url,sizeof(active_url));
    set_str(req,"type","showUI"); set_str(params,"uuid",command_uuid()); set_str(params,"url",active_url);
    { CFStringRef k=s_cf("params"); p_CFDictionarySetValue(req,k,params); p_CFRelease(k); }
    p_CFRelease(params); return req;
}

static CFMutableDictionaryRef command_force_keyframe(void)
{
    CFMutableDictionaryRef req=dict_new(), params=dict_new();
    if(!req||!params){if(req)p_CFRelease(req);if(params)p_CFRelease(params);return NULL;}
    set_str(req,"type","forceKeyFrame"); set_str(params,"uuid",command_uuid());
    { CFStringRef k=s_cf("params"); p_CFDictionarySetValue(req,k,params); p_CFRelease(k); }
    p_CFRelease(params); return req;
}

static CFMutableDictionaryRef command_stopui(void)
{
    CFMutableDictionaryRef req=dict_new(), params=dict_new();
    if(!req||!params){if(req)p_CFRelease(req);if(params)p_CFRelease(params);return NULL;}
    set_str(req,"type","stopUI"); set_str(params,"uuid",command_uuid());
    { CFStringRef k=s_cf("params"); p_CFDictionarySetValue(req,k,params); p_CFRelease(k); }
    p_CFRelease(params); return req;
}

static CFMutableDictionaryRef command_update_view(unsigned view)
{
    struct mibr_viewareas_config cfg;
    CFMutableDictionaryRef req=dict_new(), params=dict_new();
    if(!req||!params){if(req)p_CFRelease(req);if(params)p_CFRelease(params);return NULL;}
    load_viewareas_config(&cfg);
    if(!cfg.enabled || view>=cfg.count){
        if(req)p_CFRelease(req);
        if(params)p_CFRelease(params);
        logf_u2("GEN2 updateViewArea rejected index=%u enabled=%u count=%u",
                view,cfg.enabled,cfg.count);
        return NULL;
    }
    set_str(req,"type","updateViewArea");
    set_str(params,"uuid",command_uuid());
    set_i64(params,"viewAreaIndex",(int64_t)view);
    logf_u2("GEN2 OBS updateViewArea build t=%llu viewAreaIndex=%u count=%u transitionMs=%u",
            (unsigned long long)monotonic_ms(),view,cfg.count,cfg.transition_ms);
    set_i64(params,"animationDurationMillis",(int64_t)cfg.transition_ms);
    if(cfg.count>1u)set_adjacent_views(params,view,cfg.count,cfg.view[view].adjacent);
    { CFStringRef k=s_cf("params"); p_CFDictionarySetValue(req,k,params); p_CFRelease(k); }
    p_CFRelease(params); return req;
}

static CFMutableDictionaryRef command_zoom(unsigned direction)
{
    CFMutableDictionaryRef req=NULL,params=NULL;
    CFStringRef key=NULL;
    const char *uuid=command_uuid();
    if(!uuid || (direction!=ALT111_ZOOM_IN && direction!=ALT111_ZOOM_OUT))return NULL;
    req=dict_new();params=dict_new();
    if(!req || !params)goto done;
    set_str(req,"type","changeMapZoomLevel");
    set_str(params,"uuid",uuid);
    set_i64(params,"zoomDirection",(int64_t)direction);
    key=s_cf("params");
    if(!key)goto done;
    p_CFDictionarySetValue(req,key,params);
    p_CFRelease(key);p_CFRelease(params);
    return req;
done:
    if(key)p_CFRelease(key);
    if(params)p_CFRelease(params);
    if(req)p_CFRelease(req);
    return NULL;
}

static CFMutableDictionaryRef gen2_command_dictionary(const struct alt111_command *cmd)
{
    if (!cmd || !command_uuid()) return NULL;
    switch (cmd->type) {
    case ALT111_CMD_SHOW: return command_showui();
    case ALT111_CMD_STOP: return command_stopui();
    case ALT111_CMD_VIEW: return command_update_view(cmd->view);
    case ALT111_CMD_KEYFRAME: return command_force_keyframe();
    default: return NULL;
    }
}

static void gen2_publish_status(void)
{
    char b[8192],tmp[192];
    int fd, n;
    struct alt111_control cs;
    struct alt111_zoom zs;
    struct alt111_video vs;
    struct alt111_resync rs;
    mibr_mode_state_t ms;
    unsigned mode_valid;
    uint64_t mode_sequence;
    unsigned command_ready;
    uint64_t last_dispatched, last_completed;
    int last_completion_status;
    unsigned d2_enabled, d2_pending_sources;
    unsigned nav_query_enabled;
    struct gen2_d2_timing d2_timing;
    char nav_url[384];
    char source_version[32];
    unsigned source_version_stock=0u, source_version_layer=0u;
    uint64_t d2_pending_due_ms, d2_last_request_ms, d2_last_idr_ms;
    uint64_t d2_event_triggers, d2_watchdog_triggers, d2_coalesced;
    char settings_status[3072];
    unsigned i,reconnect_pending=0u,presentation_pending=0u,session_pending=0u;
    pthread_mutex_lock(&g2_core_lock);
    cs = g2_control;
    zs = g2_zoom;
    vs = g2_video;
    rs = g2_resync;
    ms = g2_last_mode_state;
    mode_valid = g2_last_mode_valid;
    mode_sequence = g2_mode_sequence;
    command_ready = g2_command_ready;
    last_dispatched = g2_last_dispatched_request;
    last_completed = g2_last_completed_request;
    last_completion_status = g2_last_completion_status;
    d2_enabled = gen2_d2_enabled();
    d2_pending_sources = g2_d2_pending_sources;
    d2_pending_due_ms = g2_d2_pending_due_ms;
    d2_last_request_ms = g2_d2_last_request_ms;
    d2_last_idr_ms = g2_d2_last_idr_ms;
    d2_event_triggers = g2_d2_event_triggers;
    d2_watchdog_triggers = g2_d2_watchdog_triggers;
    d2_coalesced = g2_d2_coalesced;
    pthread_mutex_unlock(&g2_core_lock);
    pthread_mutex_lock(&g_settings_lock);
    for(i=0;i<ALTSET_COUNT && g_settings_have_active;++i){
        const char *apply=alt111_setting(i)->apply;
        if(!strcmp(g_settings_active.value[i],g_settings_desired.value[i]))continue;
        reconnect_pending|=!strcmp(apply,"reconnect");
        presentation_pending|=!strcmp(apply,"presentation");
        session_pending|=!strcmp(apply,"session");
    }
    snprintf(settings_status,sizeof(settings_status),
        "settings_valid=%u\nsettings_error=%s\nsettings_desired_revision=%llu\n"
        "settings_advertised_revision=%llu\nsettings_active_revision=%llu\n"
        "settings_active_present=%u\nsettings_active_confirmed=%u\n"
        "settings_reconnect_pending=%u\nsettings_session_pending=%u\nsettings_presentation_pending=%u\n"
        "source_version_desired=%s\nsource_version_advertised=%s\nsource_version_active=%s\n"
        "display_uuid_active=%s\nviewarea_selected_desired=%s\n"
        "keyframe_mode_active=%s\nkeyframe_interval_frames_active=%s\nkeyframe_interval_ms_active=%s\n"
        "ownership_backend_desired=%s\nownership_backend_runtime=see_parity_session_state\n",
        g_settings_valid,g_settings_error,(unsigned long long)g_settings_desired.revision,
        (unsigned long long)(g_settings_have_advertised ? g_settings_advertised.revision : 0u),
        (unsigned long long)(g_settings_have_active ? g_settings_active.revision : 0u),
        g_settings_have_active,g_settings_active_confirmed,reconnect_pending,session_pending,presentation_pending,
        g_settings_desired.value[ALTSET_SOURCEVERSION],
        g_settings_have_advertised ? g_settings_advertised_version : "unknown",
        g_settings_have_active ? g_settings_active_version : "unknown",
        g_settings_have_active ? g_settings_active.value[ALTSET_DISPLAY_UUID] : "unknown",
        g_settings_desired.value[ALTSET_VIEWAREA_SELECTED],
        g_settings_have_active ? g_settings_active.value[ALTSET_KEYFRAME_MODE] : "inactive",
        g_settings_have_active ? g_settings_active.value[ALTSET_KEYFRAME_INTERVAL_FRAMES] : "inactive",
        g_settings_have_active ? g_settings_active.value[ALTSET_KEYFRAME_INTERVAL_MS] : "inactive",
        g_settings_desired.value[ALTSET_OWNERSHIP_BACKEND]);
    pthread_mutex_unlock(&g_settings_lock);
    nav_query_enabled = nav_query_is_enabled();
    gen2_d2_timing_load(&d2_timing);
    source_version_value(source_version,sizeof(source_version),
                         &source_version_stock,&source_version_layer);
    active_alt_url_copy(nav_url,sizeof(nav_url));
    n = snprintf(b,sizeof(b),
        "gen2=1\ncontrol_session=%llu\ncommand_ready=%u\nprojection_desired=%u\nshown_ack=%u\nreacquiring=%u\n"
        "view_count=%u\ndesired_view=%u\nacknowledged_view=%d\n"
        "last_dispatched_request=%llu\nlast_completed_request=%llu\nlast_completion_status=%d\n"
        "nav_query_enabled=%u\nnav_url=%s\n"
        "stream_gen=%llu\ncodec_gen=%llu\nconsumer_gen=%llu\nconfig_valid=%u\n"
        "source_aus=%llu\nsource_idrs=%llu\nconsumer_primed=%u\ndelivered_aus=%llu\n"
        "dropped_aus=%llu\nqueue_count=%u\nqueue_bytes=%zu\n"
        "resync_enabled=%u\nresync_state=%u\nresync_reason=%u\nresync_cancel_reason=%u\n"
        "resync_epoch=%llu\nresync_stream_at_arm=%llu\nresync_codec_at_arm=%llu\n"
        "resync_consumer_at_arm=%llu\nresync_au_at_arm=%llu\nresync_idr_at_arm=%llu\n"
        "resync_requests=%llu\nresync_retries=%llu\nresync_completions=%llu\nresync_cancels=%llu\n"
        "resync_last_request_ms=%llu\nresync_next_request_ms=%llu\nresync_completed_ms=%llu\n"
        "resync_retry_ms=%u\n"
        "d2_enabled=%u\nd2_event_delay_ms=%u\nd2_min_gap_ms=%u\nd2_watchdog_ms=%u\n"
        "d2_watchdog_enabled=%u\nd2_config_source=%s\nd2_config_name=%s\n"
        "source_version_persona=%s\nsource_version_source=%s\n"
        "d2_pending_sources=%u\nd2_pending_due_ms=%llu\n"
        "d2_last_request_ms=%llu\nd2_last_idr_ms=%llu\n"
        "d2_event_triggers=%llu\nd2_watchdog_triggers=%llu\nd2_coalesced=%llu\n"
        "mode_valid=%u\nmode_sequence=%llu\nmode_screen=%d\nmode_main_audio=%d\n"
        "mode_speech=%d\nmode_speech_detail=%d\nmode_phone=%d\nmode_turns=%d\n%s",
        (unsigned long long)cs.session,command_ready,cs.desired,cs.shown_ack,cs.reacquiring,
        cs.view_count,cs.desired_view,cs.acknowledged_view,
        (unsigned long long)last_dispatched,(unsigned long long)last_completed,last_completion_status,
        nav_query_enabled,nav_url,
        (unsigned long long)vs.stream,(unsigned long long)vs.codec,
        (unsigned long long)vs.consumer,vs.config_valid,
        (unsigned long long)vs.source_aus,(unsigned long long)vs.source_idrs,
        vs.consumer_primed,(unsigned long long)vs.delivered_aus,
        (unsigned long long)vs.dropped_aus,vs.count,vs.queued_bytes,
        rs.enabled,rs.state,rs.reason,rs.cancel_reason,
        (unsigned long long)rs.epoch,(unsigned long long)rs.stream_at_arm,
        (unsigned long long)rs.codec_at_arm,(unsigned long long)rs.consumer_at_arm,
        (unsigned long long)rs.au_at_arm,(unsigned long long)rs.idr_at_arm,
        (unsigned long long)rs.requests,(unsigned long long)rs.retries,
        (unsigned long long)rs.completions,(unsigned long long)rs.cancels,
        (unsigned long long)rs.last_request_ms,(unsigned long long)rs.next_request_ms,
        (unsigned long long)rs.completed_ms,rs.retry_ms,
        d2_enabled,d2_timing.event_delay_ms,d2_timing.min_gap_ms,d2_timing.watchdog_ms,
        d2_timing.watchdog_ms?1u:0u,config_layer_name(d2_timing.source_layer),g2_d2_config_name,
        source_version,config_layer_name(source_version_layer),
        d2_pending_sources,(unsigned long long)d2_pending_due_ms,
        (unsigned long long)d2_last_request_ms,(unsigned long long)d2_last_idr_ms,
        (unsigned long long)d2_event_triggers,(unsigned long long)d2_watchdog_triggers,
        (unsigned long long)d2_coalesced,
        mode_valid,(unsigned long long)mode_sequence,
        ms.screen,ms.main_audio,ms.speech,ms.speech_detail,ms.phone,ms.turns,settings_status);
    if(n<=0)return;
    if((size_t)n>=sizeof(b))return;
    {
        int more=snprintf(b+n,sizeof(b)-(size_t)n,
           "\nqueue_capacity_aus=%u\nqueue_capacity_bytes=%u\nqueue_overflow_events=%llu\nqueue_stale_events=%llu\nsoft_recovery_epoch=%llu\nsource_last_idr_ordinal=%llu\ndelivered_idr_ordinal=%llu\nresync_candidate_idr_ordinal=%llu\nresync_source_recoveries=%llu\nresync_stage=%s\n",
           (unsigned)ALT111_QUEUE_CAP,(unsigned)ALT111_QUEUE_BYTES,
           (unsigned long long)vs.queue_overflow_events,
           (unsigned long long)vs.queue_stale_events,
           (unsigned long long)vs.soft_recovery_epoch,
           (unsigned long long)vs.last_source_idr_ordinal,
           (unsigned long long)vs.delivered_idr_ordinal,
           (unsigned long long)rs.candidate_idr_ordinal,
           (unsigned long long)rs.source_recoveries,
           rs.state==ALT111_RESYNC_NEED_BRIDGE?"BRIDGE_PENDING":
           rs.state==ALT111_RESYNC_NEED_IDR?"SOURCE_PENDING":"SYNCED");
        if(more<0 || (size_t)more>=sizeof(b)-(size_t)n)return;
        n+=more;
    }
    {
        int zn=snprintf(b+n,sizeof(b)-(size_t)n,
            "\nzoom_session=%llu\nzoom_focus=%u\nzoom_source_visible=%u\nzoom_owner=%u\n"
            "zoom_positive_is_in=%d\nzoom_pending=%d\nzoom_in_flight=%u\n"
            "zoom_accepted=%llu\nzoom_rejected=%llu\nzoom_dropped=%llu\n"
            "zoom_submitted=%llu\nzoom_completed=%llu\nzoom_failed=%llu\nzoom_stale=%llu\n",
            (unsigned long long)zs.session,zs.vc_map_focus,zs.source_visible,zs.owner,
            zs.positive_direction,zs.pending,zs.in_flight,
            (unsigned long long)zs.accepted,(unsigned long long)zs.rejected,
            (unsigned long long)zs.dropped,(unsigned long long)zs.sent,
            (unsigned long long)zs.completed,(unsigned long long)zs.failed,
            (unsigned long long)zs.stale);
        if(zn<0 || (size_t)zn>=sizeof(b)-(size_t)n)return;
        n+=zn;
    }
    {
        struct gen2_obs o;
        int on;
        pthread_mutex_lock(&g2_obs_lock);
        o=g2_obs;
        pthread_mutex_unlock(&g2_obs_lock);
        on=snprintf(b+n,sizeof(b)-(size_t)n,
            "obs_setup110_count=%llu\nobs_setup111_count=%llu\nobs_teardown110_count=%llu\n"
            "obs_teardown111_count=%llu\nobs_teardown_full_count=%llu\nobs_info_build_count=%llu\n"
            "obs_info_preflight_count=%llu\nprobe186_runs=%llu\nprobe186_sent=%llu\nprobe186_done=%llu\n"
            "probe186_failed=%llu\nprobe186_last=%s\nprobe186_last_status=%lld\nprobe186_last_ack_ms=%llu\n",
            o.setup110,o.setup111,o.td110,o.td111,o.tdfull,o.info_builds,o.preflights,
            o.probe_runs,o.probe_sent,o.probe_done,o.probe_failed,o.probe_last,
            o.probe_last_status,o.probe_last_ms);
        if(on<0 || (size_t)on>=sizeof(b)-(size_t)n)return;
        n+=on;
    }
    {
        struct alt111_vs v;
        struct g2_view_scaling_cfg c;
        int vn;
        g2_vs_load(&c);
        pthread_mutex_lock(&g2_obs_lock);
        v=g2_vss;
        pthread_mutex_unlock(&g2_obs_lock);
        vn=snprintf(b+n,sizeof(b)-(size_t)n,
            "viewscale_enabled=%u\nviewscale_source=%s\nviewscale_mode=%s\nviewscale_zoom_area0=%s\n"
            "viewscale_zoom_area1=%s\nviewscale_zoom_area2=%s\nviewscale_state=%s\n"
            "viewscale_active_zoom=%s\nviewscale_target_zoom=%s\nviewscale_target_area=%u\n"
            "viewscale_runs=%llu\nviewscale_confirmed=%llu\nviewscale_failed=%llu\nviewscale_restored=%llu\n"
            "viewscale_skipped_same=%llu\nviewscale_deferred=%llu\nviewscale_pending_reconnect=%llu\n"
            "viewscale_last_result=%s\n",
            c.enabled,c.source,c.cycle?"cycle":"panels",c.zoom[0],c.zoom[1],c.zoom[2],
            alt111_vs_state_name(v.state),v.active[0]?v.active:"unknown",v.target[0]?v.target:"none",
            v.target_area,(unsigned long long)v.runs,(unsigned long long)v.confirmed,
            (unsigned long long)v.failed,(unsigned long long)v.restored,
            (unsigned long long)v.skipped_same,(unsigned long long)v.deferred,
            (unsigned long long)v.pending_reconnect,v.last_result[0]?v.last_result:"none");
        if(vn<0 || (size_t)vn>=sizeof(b)-(size_t)n)return;
        n+=vn;
    }
    pthread_mutex_lock(&g2_status_lock);
    snprintf(tmp,sizeof(tmp),"%s.new.%ld",g2_status_path,(long)getpid());
    fd=open(tmp,O_WRONLY|O_CREAT|O_TRUNC,0644);
    if(fd>=0){
        size_t used=0;
        while(used<(size_t)n){
            ssize_t written=write(fd,b+used,(size_t)n-used);
            if(written<0 && errno==EINTR)continue;
            if(written<=0)break;
            used+=(size_t)written;
        }
        if(close(fd)==0 && used==(size_t)n)(void)rename(tmp,g2_status_path);
        (void)unlink(tmp);
    }
    pthread_mutex_unlock(&g2_status_lock);
}

static void gen2_set_command_ready(unsigned ready)
{
    pthread_mutex_lock(&g2_core_lock);
    g2_command_ready = ready ? 1u : 0u;
    if(!ready && g2_zoom.active)
        (void)alt111_zoom_context(&g2_zoom,g2_zoom.session,0u,0u,0u);
    pthread_cond_broadcast(&g2_core_cv);
    pthread_mutex_unlock(&g2_core_lock);
    gen2_publish_status();
}

static int gen2_control_projection_on(AirPlayReceiverSessionRef session)
{
    struct mibr_viewareas_config vcfg;
    unsigned initial_view=0u, view_count=1u;
    int repeated = 0, rrc = ALT111_OK;

    struct gen2_settings_scope *scope=calloc(1,sizeof(*scope)),*previous=settings_scope();
    if(!scope || !g_settings_scope_ready){free(scope);return 0;}
    pthread_mutex_lock(&g_settings_lock);
    if(g_settings_have_active && session!=g_settings_active_session){
        unsigned long long own_s=(unsigned long long)(uintptr_t)g_settings_active_session,
            own_age=(unsigned long long)(monotonic_ms()-g_settings_active_since_ms);
        unsigned conf=g_settings_active_confirmed;
        pthread_mutex_unlock(&g_settings_lock);free(scope);
        logf_u2("GEN2 SETUP rejected: another private session still owns the active descriptor owner_session=0x%llx owner_age_ms=%llu owner_confirmed=%u new_session=0x%llx",
                own_s,own_age,conf,(unsigned long long)(uintptr_t)session);
        return 0;
    }
    if(g_settings_have_active && session==g_settings_active_session){
        scope->settings=g_settings_active;
    }else if(!g_settings_have_advertised ||
             (g_settings_advertised_session && session!=g_settings_advertised_session)){
        pthread_mutex_unlock(&g_settings_lock);free(scope);
        logf_u2("GEN2 SETUP rejected: no matching advertised settings snapshot");
        return 0;
    }else scope->settings=g_settings_advertised;
    scope->valid=1u;
    pthread_mutex_unlock(&g_settings_lock);
    if(pthread_setspecific(g_settings_scope_key,scope)!=0){free(scope);return 0;}
    load_viewareas_config(&vcfg);
    pthread_mutex_lock(&g_settings_lock);
    if(!g_settings_have_active || session!=g_settings_active_session){
        g_settings_active=scope->settings;g_settings_have_active=1u;
        g_settings_active_session=session ? (AirPlayReceiverSessionRef)p_CFRetain(session) : NULL;
        g_settings_active_since_ms=monotonic_ms();
        g_settings_active_confirmed=session && session==g_settings_advertised_session;
        snprintf(g_settings_active_version,sizeof(g_settings_active_version),"%s",g_settings_advertised_version);
    }
    pthread_mutex_unlock(&g_settings_lock);
    (void)pthread_setspecific(g_settings_scope_key,previous);free(scope);
    if(vcfg.enabled){
        view_count=vcfg.count;
        initial_view=vcfg.initial<vcfg.count?vcfg.initial:0u;
    }

    pthread_mutex_lock(&g2_core_lock);
    g2_control.view_count=view_count;
    if (!g2_control_session) {
        g2_control_session = alt111_control_begin(&g2_control);
        alt111_zoom_begin(&g2_zoom,g2_control_session);
    } else {
        repeated = 1;
        /* A repeated negotiation invalidates previous focus and queued detents. */
        (void)alt111_zoom_context(&g2_zoom,g2_control_session,0u,0u,0u);
    }
    (void)alt111_control_intent(&g2_control,1,initial_view);
    pthread_mutex_lock(&g_settings_lock);
    g_settings_active_control_generation=g2_control_session;
    pthread_mutex_unlock(&g_settings_lock);
    if (repeated)
        rrc = alt111_control_reacquire(&g2_control,g2_control_session);
    pthread_cond_broadcast(&g2_core_cv);
    pthread_mutex_unlock(&g2_core_lock);

    logf_u2("gen2 projection ownership view_count=%u initial_view=%u source=%s",
            view_count,initial_view,config_layer_name(vcfg.source_layer));
    if (repeated)
        logf_u2("gen2 repeated stream111 SETUP -> ownership reacquire rc=%d",rrc);
    gen2_publish_status();
    return 1;
}

static void gen2_control_release(void)
{
    uint64_t s;
    AirPlayReceiverSessionRef previous_active=NULL,previous_advertised=NULL;
    int stop_handed_off = 0;
    pthread_mutex_lock(&g2_core_lock);
    s=g2_control_session;
    alt111_zoom_end(&g2_zoom); /* invalidate outstanding zoom on ANY 111 release */
    alt111_resync_cancel(&g2_resync, ALT111_RESYNC_CANCEL_PROJECTION);
    if(s)(void)alt111_control_intent(&g2_control,0,0);
    pthread_cond_broadcast(&g2_core_cv);
    pthread_mutex_unlock(&g2_core_lock);

    /*
     * Do not confuse SendCommand() queueing with the controller response.
     * During teardown we cannot wait indefinitely for the HTTP completion,
     * but we do wait until either:
     *   - stopUI has completed successfully (may_be_visible == 0), or
     *   - the STOP request has at least been handed to AirPlay's HTTP client.
     * A later callback is generation-checked by the core and may go stale
     * after alt111_control_end(), which is intentional.
     */
    if(s){
        unsigned waitn;
        for(waitn=0; waitn<100; ++waitn){
            pthread_mutex_lock(&g2_core_lock);
            if(!g2_control.may_be_visible){
                stop_handed_off = 1;
            }else if(g2_control.pending.type == ALT111_CMD_STOP &&
                     g2_last_dispatched_request == g2_control.pending.request){
                stop_handed_off = 1;
            }
            pthread_mutex_unlock(&g2_core_lock);
            if(stop_handed_off)break;
            usleep(5000);
        }
        if(!stop_handed_off)
            logf_u2("gen2 stopUI not handed off within bounded teardown window session=%llu",
                    (unsigned long long)s);
    }

    pthread_mutex_lock(&g2_core_lock);
    if(s)(void)alt111_control_end(&g2_control,s);
    g2_control_session=0;
    pthread_mutex_unlock(&g2_core_lock);
    pthread_mutex_lock(&g_settings_lock);
    previous_active=g_settings_active_session;
    if(!g_settings_advertised_session || g_settings_advertised_session==previous_active){
        previous_advertised=g_settings_advertised_session;
        g_settings_advertised_session=NULL;g_settings_have_advertised=0u;
    }
    g_settings_have_active=0u;g_settings_active_confirmed=0u;g_settings_active_session=NULL;
    pthread_mutex_unlock(&g_settings_lock);
    if(previous_active)p_CFRelease(previous_active);
    if(previous_advertised)p_CFRelease(previous_advertised);
    gen2_publish_status();
}

struct gen2_command_context {
    uint64_t session;
    uint64_t request;
    uint64_t dispatch_ms;
    unsigned type;
    unsigned view;
    struct alt111_settings settings;
};

static void gen2_command_completion(OSStatus status, CFDictionaryRef response, void *opaque)
{
    struct gen2_command_context *ctx = (struct gen2_command_context *)opaque;
    int crc = ALT111_STALE;
    int accepted=0;
    uint64_t now=monotonic_ms();
    (void)response;
    if(!ctx)return;

    pthread_mutex_lock(&g2_core_lock);
    accepted=g2_control.active && ctx->session==g2_control.session &&
        ctx->request==g2_control.pending.request &&
        status==K_NO_ERR && now<g2_control.deadline_ms;
    g2_last_completed_request = ctx->request;
    g2_last_completion_status = (int)status;
    crc = alt111_control_complete(&g2_control,ctx->session,ctx->request,
                                  status==K_NO_ERR,now);
    if(accepted && crc==ALT111_OK){
        pthread_mutex_lock(&g_settings_lock);
        if(g_settings_have_active && g_settings_active_control_generation==ctx->session){
            if(ctx->type==ALT111_CMD_SHOW)
                alt111_settings_runtime_overlay(&g_settings_active,&ctx->settings,ALT111_OVERLAY_PRESENTATION);
            if(ctx->type==ALT111_CMD_VIEW){
                pthread_mutex_lock(&g2_obs_lock);
                g2_vs_req_pending=1u;g2_vs_req_area=ctx->view; /* latest wins */
                pthread_mutex_unlock(&g2_obs_lock);
            }
            if(ctx->type==ALT111_CMD_VIEW ||
               (ctx->type==ALT111_CMD_SHOW && g2_control.view_count==1u))
                snprintf(g_settings_active.value[ALTSET_VIEWAREA_SELECTED],
                         ALT111_SETTING_VALUE_CAP,"%u",ctx->view);
        }
        pthread_mutex_unlock(&g_settings_lock);
    }
    pthread_cond_broadcast(&g2_core_cv);
    pthread_mutex_unlock(&g2_core_lock);

    logf_u2("gen2 UI completion type=%u request=%llu status=%d core_rc=%d",
            ctx->type,(unsigned long long)ctx->request,(int)status,crc);
    logf_u2("GEN2 OBS UI completion t=%llu type=%u view=%u request=%llu status=%d accepted=%d ack_ms=%llu",
            (unsigned long long)now,ctx->type,ctx->view,(unsigned long long)ctx->request,(int)status,accepted,
            (unsigned long long)(ctx->dispatch_ms && now>=ctx->dispatch_ms ? now-ctx->dispatch_ms : 0u));
    free(ctx);
    gen2_publish_status();
}

static void gen2_resync_snapshot_locked(struct alt111_resync_snapshot *snap)
{
    memset(snap,0,sizeof(*snap));
    snap->stream = g2_video.stream;
    snap->codec = g2_video.codec;
    snap->consumer = g2_video.consumer;
    snap->source_aus = g2_video.source_aus;
    snap->source_idrs = g2_video.source_idrs;
    snap->last_source_idr_ordinal=g2_video.last_source_idr_ordinal;
    snap->delivered_idr_ordinal=g2_video.delivered_idr_ordinal;
    snap->soft_recovery_epoch=g2_video.soft_recovery_epoch;
    snap->projection_desired = g2_control.desired;
    snap->config_valid = g2_video.config_valid;
    snap->consumer_primed = g2_video.consumer_primed;
}

/* Read passive parity status <=2x/sec, outside all media/CORE locks.
 * File absence, stale samples, mismatched generations or disabled telemetry
 * leave bridge evidence UNKNOWN, never a fabricated recovery success. */
static void gen2_resync_poll(void)
{
    struct alt111_resync_snapshot snap;
    struct gen2_d2_timing d2_timing;
    static struct alt111_bridge_status bridge_cache;
    static uint64_t bridge_read_ms;
    static unsigned bridge_valid;
    if(!bridge_read_ms || monotonic_ms()<bridge_read_ms ||
       monotonic_ms()-bridge_read_ms>=500u){
        char buf[8192];int fd=open(g2_bridge_status_path,O_RDONLY);
        ssize_t n=-1;
        bridge_read_ms=monotonic_ms();bridge_valid=0;
        if(fd>=0){n=read(fd,buf,sizeof(buf)-1u);close(fd);}
        if(n>0 && n<(ssize_t)sizeof(buf)){
            buf[n]=0;
            bridge_valid=alt111_bridge_status_parse(buf,&bridge_cache)==0;
        }
    }
    enum alt111_resync_action action;
    uint64_t now = monotonic_ms();
    uint64_t epoch = 0, idr_at_arm = 0, source_idrs = 0;
    uint64_t requests = 0, retries = 0, completions = 0, cancels = 0;
    unsigned manual_enabled = access(g2_resync_enable_marker,F_OK)==0 ? 1u : 0u;
    unsigned d2_enabled = gen2_d2_enabled();
    unsigned enabled = (manual_enabled || d2_enabled) ? 1u : 0u;
    unsigned arm = access(g2_resync_arm_marker,F_OK)==0 ? 1u : 0u;
    unsigned before_enabled, before_state, before_cancel;
    unsigned auto_reason = ALT111_RESYNC_REASON_NONE;
    unsigned auto_sources = 0;
    int arm_rc = ALT111_WAIT;
    int auto_arm_rc = ALT111_WAIT;
    int keyframe_rc = ALT111_WAIT;
    int changed = 0;

    gen2_d2_timing_load(&d2_timing);
    if(arm) (void)unlink(g2_resync_arm_marker);

    pthread_mutex_lock(&g2_core_lock);
    before_enabled = g2_resync.enabled;
    before_state = g2_resync.state;
    before_cancel = g2_resync.cancel_reason;
    if(g2_resync.state!=ALT111_RESYNC_SYNCED &&
       g2_resync.reason==ALT111_RESYNC_REASON_OVERFLOW)enabled=1u;
    alt111_resync_set_enabled(&g2_resync,enabled);
    gen2_resync_snapshot_locked(&snap);
    if(bridge_valid && alt111_bridge_status_matches(&bridge_cache,
        (uint64_t)monotonic_us(),snap.stream,snap.codec,snap.consumer)){
        snap.bridge_healthy=1u;
        snap.bridge_idr_ordinal=bridge_cache.sequence;
        snap.bridge_blocks=bridge_cache.blocks;
        snap.bridge_sample_us=bridge_cache.snapshot_us;
    }

    if(d2_enabled) {
        if(!g2_d2_was_enabled) {
            g2_d2_was_enabled = 1;
            g2_d2_last_seen_idrs = snap.source_idrs;
            g2_d2_last_idr_ms = now;
            g2_d2_pending_sources = 0;
            g2_d2_pending_due_ms = 0;
            changed = 1;
        } else if(snap.source_idrs != g2_d2_last_seen_idrs) {
            g2_d2_last_seen_idrs = snap.source_idrs;
            g2_d2_last_idr_ms = now;
            changed = 1;
        }
    } else if(g2_d2_was_enabled) {
        g2_d2_was_enabled = 0;
        g2_d2_pending_sources = 0;
        g2_d2_pending_due_ms = 0;
        changed = 1;
    }

    if(arm)
        arm_rc = alt111_resync_arm(&g2_resync,now,ALT111_RESYNC_REASON_MANUAL,&snap);

    if(d2_enabled && !arm && g2_resync.state == ALT111_RESYNC_SYNCED) {
        if(g2_d2_pending_sources && g2_d2_pending_due_ms &&
           now >= g2_d2_pending_due_ms) {
            auto_sources = g2_d2_pending_sources;
            auto_reason = (auto_sources & G2_D2_SOURCE_SUGGEST_UI) ?
                ALT111_RESYNC_REASON_SUGGEST_UI : ALT111_RESYNC_REASON_TURNS;
            auto_arm_rc = alt111_resync_arm(&g2_resync,now,auto_reason,&snap);
            if(auto_arm_rc == ALT111_OK) {
                g2_d2_pending_sources = 0;
                g2_d2_pending_due_ms = 0;
            }
        } else if(!g2_d2_pending_sources && d2_timing.watchdog_ms &&
                  g2_d2_last_idr_ms &&
                  now >= g2_d2_last_idr_ms + d2_timing.watchdog_ms &&
                  (!g2_d2_last_request_ms || !d2_timing.min_gap_ms ||
                   now >= g2_d2_last_request_ms + d2_timing.min_gap_ms)) {
            auto_reason = ALT111_RESYNC_REASON_WATCHDOG;
            auto_arm_rc = alt111_resync_arm(&g2_resync,now,auto_reason,&snap);
            if(auto_arm_rc == ALT111_OK)
                ++g2_d2_watchdog_triggers;
        }
    }

    action = alt111_resync_tick(&g2_resync,now,&snap);
    /*
     * Candidate D recovery must share the normal GEN2 command transaction.
     * Do not send forceKeyFrame through the out-of-band diagnostic dispatcher:
     * that path has independent completion state and can overlap show/stop/view.
     *
     * alt111_control_keyframe() records demand only.  The same control worker
     * calls alt111_control_next() immediately after this poll and therefore
     * serializes the real AirPlay command behind any in-flight UI transaction.
     */
    if(action==ALT111_RESYNC_REQUEST_KEYFRAME && g2_control_session){
        /*
         * Coalesce retries while an earlier keyframe demand is still pending
         * or awaiting controller completion.  Otherwise a 1 s resync tick can
         * increment keyframe_wanted again before the first serialized request
         * has completed and leave a redundant forceKeyFrame queued even after
         * the fresh source IDR has already completed the resync epoch.
         */
        if(g2_control.keyframe_done != g2_control.keyframe_wanted)
            keyframe_rc=ALT111_BUSY;
        else
            keyframe_rc=alt111_control_keyframe(&g2_control,g2_control_session);
        if(keyframe_rc==ALT111_OK && g2_resync.reason!=ALT111_RESYNC_REASON_MANUAL)
            g2_d2_last_request_ms=now;
        pthread_cond_broadcast(&g2_core_cv);
    }
    epoch = g2_resync.epoch;
    idr_at_arm = g2_resync.idr_at_arm;
    source_idrs = snap.source_idrs;
    requests = g2_resync.requests;
    retries = g2_resync.retries;
    completions = g2_resync.completions;
    cancels = g2_resync.cancels;
    if(before_enabled!=g2_resync.enabled || before_state!=g2_resync.state ||
       before_cancel!=g2_resync.cancel_reason || arm ||
       auto_arm_rc==ALT111_OK || action!=ALT111_RESYNC_NONE)
        changed=1;
    pthread_mutex_unlock(&g2_core_lock);

    if(arm){
        if(arm_rc==ALT111_OK)
            logf_u2("GEN2 RESYNC ARM epoch=%llu reason=manual idr_at_arm=%llu source_idrs=%llu",
                    (unsigned long long)epoch,(unsigned long long)idr_at_arm,
                    (unsigned long long)source_idrs);
        else
            logf_u2("GEN2 RESYNC ARM rejected rc=%d enabled=%u projection=%u config=%u primed=%u stream=%llu codec=%llu consumer=%llu",
                    arm_rc,enabled,snap.projection_desired,snap.config_valid,snap.consumer_primed,
                    (unsigned long long)snap.stream,(unsigned long long)snap.codec,
                    (unsigned long long)snap.consumer);
    }

    if(auto_arm_rc==ALT111_OK){
        logf_u2("GEN2 D2 ARM epoch=%llu reason=%u sources=0x%x idr_at_arm=%llu source_idrs=%llu delay_ms=%u watchdog_ms=%u min_gap_ms=%u timing_source=%s",
                (unsigned long long)epoch,auto_reason,auto_sources,
                (unsigned long long)idr_at_arm,(unsigned long long)source_idrs,
                d2_timing.event_delay_ms,d2_timing.watchdog_ms,
                d2_timing.min_gap_ms,config_layer_name(d2_timing.source_layer));
    }else if(auto_reason!=ALT111_RESYNC_REASON_NONE && auto_arm_rc!=ALT111_WAIT){
        logf_u2("GEN2 D2 ARM rejected rc=%d reason=%u sources=0x%x projection=%u config=%u primed=%u",
                auto_arm_rc,auto_reason,auto_sources,
                snap.projection_desired,snap.config_valid,snap.consumer_primed);
    }

    if(action==ALT111_RESYNC_REQUEST_KEYFRAME){
        logf_u2("GEN2 RESYNC REQUEST epoch=%llu request_count=%llu retry_count=%llu idr_at_arm=%llu source_idrs=%llu queue_rc=%d",
                (unsigned long long)epoch,(unsigned long long)requests,
                (unsigned long long)retries,(unsigned long long)idr_at_arm,
                (unsigned long long)source_idrs,keyframe_rc);
        if(keyframe_rc!=ALT111_OK)
            logf_u2("GEN2 RESYNC REQUEST not queued through serialized controller rc=%d session=%llu projection=%u",
                    keyframe_rc,(unsigned long long)g2_control_session,snap.projection_desired);
    }else if(action==ALT111_RESYNC_SOURCE_RECOVERED){
        logf_u2("GEN2 RESYNC SOURCE_RECOVERED epoch=%llu delivered_idr=%llu bridge_pending=1",
            (unsigned long long)epoch,(unsigned long long)snap.delivered_idr_ordinal);
    }else if(action==ALT111_RESYNC_COMPLETED){
        logf_u2("GEN2 RESYNC BRIDGE_RECOVERED epoch=%llu completions=%llu idr_ordinal=%llu accepted_block=1 stable_ms=1000 VC_visibility=unverified",
                (unsigned long long)epoch,(unsigned long long)completions,
                (unsigned long long)snap.bridge_idr_ordinal);
    }else if(action==ALT111_RESYNC_CANCELLED || (changed && cancels)){
        logf_u2("GEN2 RESYNC CANCEL epoch=%llu cancels=%llu",
                (unsigned long long)epoch,(unsigned long long)cancels);
    }

    if(changed) gen2_publish_status();
}

static void gen2_process_diag_markers(void)
{
    struct alt111_recovery_request recovery;
    int recovery_rc=alt111_recovery_take(ALT111_RECOVERY_PATH,&recovery);
    if(recovery_rc==0){
        unsigned reasons=0u;
        pthread_mutex_lock(&g2_core_lock);
        if(recovery.stream==g2_video.stream && recovery.codec==g2_video.codec &&
           recovery.consumer==g2_video.consumer && recovery.ordinal<=g2_video.source_ordinal &&
           (g2_last_recovery.stream!=recovery.stream || g2_last_recovery.codec!=recovery.codec ||
            g2_last_recovery.consumer!=recovery.consumer || recovery.sequence>g2_last_recovery.sequence)){
            g2_last_recovery=recovery;
            reasons=alt111_policy_event(&g2_policy.config,recovery.reasons);
            if(reasons && g2_control_session)
                (void)alt111_control_keyframe_reason(&g2_control,g2_control_session,reasons);
        }
        pthread_mutex_unlock(&g2_core_lock);
        logf_u2("GEN2 recovery request sequence=%llu reasons=0x%x accepted_reasons=0x%x stream=%llu codec=%llu consumer=%llu",
                (unsigned long long)recovery.sequence,recovery.reasons,reasons,
                (unsigned long long)recovery.stream,(unsigned long long)recovery.codec,
                (unsigned long long)recovery.consumer);
    }else if(recovery_rc<0)logf_u2("GEN2 recovery request rejected: invalid bounded record");
    if(access(g2_view_request_path,F_OK)==0){
        char b[16];
        int fd,n,v=-1,rc=ALT111_INVALID;
        fd=open(g2_view_request_path,O_RDONLY);
        if(fd>=0){
            n=(int)read(fd,b,sizeof(b)-1u);
            close(fd);
            if(n>0){
                b[n]='\0';
                if(n==2 && b[1]=='\n')b[1]=0;
                if(!alt111_setting_validate(ALTSET_VIEWAREA_SELECTED,b))v=b[0]-'0';
            }
        }
        unlink(g2_view_request_path);
        if(v==0||v==1){
            struct alt111_settings *next=malloc(sizeof(*next));
            const struct alt111_settings_paths paths={MIBR_CFG_TEMP_ROOT,MIBR_CFG_PERSIST_ROOT};
            unsigned id=ALTSET_VIEWAREA_SELECTED;const char *value=b;char error[256]={0};
            if(next){
                pthread_mutex_lock(&g_settings_io_lock);
                rc=alt111_settings_mutate(&paths,ALT111_TEMP,&id,&value,1u,0u,next,error,sizeof(error));
                pthread_mutex_unlock(&g_settings_io_lock);free(next);
                if(!rc)(void)settings_refresh();
            }
        }
        logf_u2("gen2 VIEWAREA request index=%d rc=%d session=%llu",
                v,rc,(unsigned long long)g2_control_session);
        gen2_publish_status();
    }
    if(access(g2_diag_keyframe_marker,F_OK)==0){
        unlink(g2_diag_keyframe_marker);
        gen2_keyframe_intent(ALT111_KF_MANUAL);
    }
    if(access(g2_diag_show_marker,F_OK)==0){
        unlink(g2_diag_show_marker);
        pthread_mutex_lock(&g2_core_lock);
        if(g2_control_session){
            (void)alt111_control_intent(&g2_control,1u,g2_control.desired_view);
            (void)alt111_control_reacquire(&g2_control,g2_control_session);
        }
        pthread_mutex_unlock(&g2_core_lock);
    }
    if(access(g2_diag_stop_marker,F_OK)==0){
        unlink(g2_diag_stop_marker);
        pthread_mutex_lock(&g2_core_lock);
        if(g2_control_session)(void)alt111_control_intent(&g2_control,0u,g2_control.desired_view);
        pthread_mutex_unlock(&g2_core_lock);
    }
}

static void gen2_apply_selected_view(void)
{
    unsigned selected,valid;
    pthread_mutex_lock(&g_settings_lock);
    valid=g_settings_valid && g_settings_have_active;
    selected=alt111_setting_integer(&g_settings_desired,ALTSET_VIEWAREA_SELECTED);
    pthread_mutex_unlock(&g_settings_lock);
    if(!valid)return;
    pthread_mutex_lock(&g2_core_lock);
    if(g2_control_session && g2_control.desired && selected<g2_control.view_count)
        (void)alt111_control_intent(&g2_control,1u,selected);
    pthread_mutex_unlock(&g2_core_lock);
}

/*
 * Native integration seam for a future independently validated MU1440 DSI
 * adapter. This does NOT hook Java, parse DebugSPI, open any IPC listener or
 * infer VC focus from source111 negotiation. No caller is installed yet.
 * The authoritative VC map-focus + DIRECT ownership observation MUST be
 * established before invoking bind_verified; unknown state is always off.
 */
/* Per-profile zoom signature and auto switch from the platform defaults file
 * (zoom.wheel_source / zoom.tag / zoom.match_window_ms / zoom.wheel_auto).
 * Loaded once per boot; absent or invalid keys keep the compiled defaults. */
static struct {unsigned source,tag,window_ms,wheel_auto;} g2_zoom_cfg={40u,56u,40u,0u};
static pthread_once_t g2_zoom_cfg_once=PTHREAD_ONCE_INIT;
/* 0 absent, 1 valid, -1 invalid (logged, default kept). */
static int g2_zoom_key(const char *buf,const char *key,unsigned lo,unsigned hi,unsigned *out)
{
    char pat[40];
    const char *v=buf;
    unsigned long x;
    char *e;
    snprintf(pat,sizeof(pat),"%s=",key);
    for(;;){
        v=strstr(v,pat);
        if(!v)return 0;
        if(v==buf||v[-1]=='\n')break;
        v+=strlen(pat);
    }
    v+=strlen(pat);
    x=strtoul(v,&e,10);
    if(e==v||(*e&&*e!='\n'&&*e!='\r')||*v=='-'||x<lo||x>hi){
        logf_u2("GEN2 zoom config: invalid %s, default kept",key);
        return -1;
    }
    *out=(unsigned)x;
    return 1;
}
static void gen2_zoom_cfg_load(void)
{
    static char plat[2048];
    ssize_t got;
    int fd;
    g2_zoom_cfg.source=40u;g2_zoom_cfg.tag=56u;g2_zoom_cfg.window_ms=40u;g2_zoom_cfg.wheel_auto=0u;
    fd=open(MIBR_GEN2_PLATFORM_DEFAULTS,O_RDONLY);
    if(fd<0)return;
    got=read(fd,plat,sizeof(plat)-1);
    close(fd);
    if(got<=0)return;
    plat[got]=0;
    (void)g2_zoom_key(plat,"zoom.wheel_source",0u,65535u,&g2_zoom_cfg.source);
    (void)g2_zoom_key(plat,"zoom.tag",0u,65535u,&g2_zoom_cfg.tag);
    (void)g2_zoom_key(plat,"zoom.match_window_ms",1u,500u,&g2_zoom_cfg.window_ms);
    (void)g2_zoom_key(plat,"zoom.wheel_auto",0u,1u,&g2_zoom_cfg.wheel_auto);
    if(g2_zoom_cfg.source!=40u||g2_zoom_cfg.tag!=56u||g2_zoom_cfg.window_ms!=40u||g2_zoom_cfg.wheel_auto)
        logf_u2("GEN2 zoom config: source=%u tag=%u window=%ums auto=%u",
                g2_zoom_cfg.source,g2_zoom_cfg.tag,g2_zoom_cfg.window_ms,g2_zoom_cfg.wheel_auto);
}
static void g2_zoom_cfg_ensure(void){(void)pthread_once(&g2_zoom_cfg_once,gen2_zoom_cfg_load);}
#include "seat_zoom_auto.inc"

int mibr_alt111_zoom_bind_verified(uint64_t session, unsigned vc_map_focus,
                                   unsigned direct_owner, int positive_is_in)
{
    int rc;
    unsigned visible;
    pthread_mutex_lock(&g2_core_lock);
    if(!g2_zoom.active || !session || session!=g2_control_session){
        pthread_mutex_unlock(&g2_core_lock);return ALT111_ZOOM_STALE;
    }
    visible=g2_command_ready && g2_control.active && g2_control.desired &&
        g2_control.shown_ack && !g2_control.reacquiring &&
        g2_video.active && g2_video.config_valid && g2_video.consumer_primed;
    rc=alt111_zoom_polarity(&g2_zoom,session,positive_is_in);
    if(rc==ALT111_ZOOM_OK)
        rc=alt111_zoom_context(&g2_zoom,session,vc_map_focus,visible,direct_owner);
    pthread_mutex_unlock(&g2_core_lock);
    return rc;
}
int mibr_alt111_zoom_observe_encoder2(uint64_t session, int keyboard,
                                      int encoder_id, int signed_steps,
                                      int extra, int effective_validity)
{
    int rc;
    unsigned visible;
    pthread_mutex_lock(&g2_core_lock);
    if(!g2_zoom.active || !session || session!=g2_control_session){
        pthread_mutex_unlock(&g2_core_lock);return ALT111_ZOOM_STALE;
    }
    visible=g2_command_ready && g2_control.active && g2_control.desired &&
        g2_control.shown_ack && !g2_control.reacquiring &&
        g2_video.active && g2_video.config_valid && g2_video.consumer_primed;
    (void)alt111_zoom_context(&g2_zoom,session,g2_zoom.vc_map_focus,
                               visible,g2_zoom.owner);
    rc=alt111_zoom_encoder(&g2_zoom,session,keyboard,encoder_id,signed_steps,
                            extra,effective_validity);
    pthread_mutex_unlock(&g2_core_lock);
    return rc;
}
struct gen2_zoom_context {
    uint64_t session, request;
    unsigned direction;
};
static void gen2_zoom_completion(OSStatus status, CFDictionaryRef response, void *opaque)
{
    struct gen2_zoom_context *ctx=(struct gen2_zoom_context *)opaque;
    int rc;
    (void)response;
    if(!ctx)return;
    pthread_mutex_lock(&g2_core_lock);
    rc=alt111_zoom_complete(&g2_zoom,ctx->session,ctx->request,
                             status==K_NO_ERR,monotonic_ms());
    pthread_mutex_unlock(&g2_core_lock);
    logf_u2("GEN2 ZOOM completion session=%llu request=%llu direction=%u os=%d rc=%d (submission acknowledgement, not visible map proof)",
            (unsigned long long)ctx->session,(unsigned long long)ctx->request,
            ctx->direction,(int)status,rc);
    free(ctx);
}
static void gen2_zoom_worker_tick(void)
{
    struct alt111_zoom_command zcmd;
    struct gen2_zoom_context *ctx=NULL;
    struct gen2_settings_scope *scope=NULL,*prior=settings_scope();
    AirPlayReceiverSessionRef session=NULL;
    CFMutableDictionaryRef req=NULL;
    uint64_t generation;
    int rc,send_rc=-1;
    unsigned visible;

    pthread_mutex_lock(&g2_core_lock);
    if(gen2_seat_zoom_auto_enabled() && access(g2_zoom_v1_arm,F_OK)!=0)
        (void)gen2_seat_zoom_refresh_locked();
    generation=g2_control_session;
    visible=g2_command_ready && g2_control.active && g2_control.desired &&
        g2_control.shown_ack && !g2_control.reacquiring &&
        g2_control.pending.type==ALT111_CMD_NONE &&
        g2_video.active && g2_video.config_valid && g2_video.consumer_primed;
    if(g2_zoom.active){
        (void)alt111_zoom_context(&g2_zoom,generation,g2_zoom.vc_map_focus,
                                   visible,g2_zoom.owner);
    }
    rc=visible ? alt111_zoom_next(&g2_zoom,generation,monotonic_ms(),&zcmd)
               : ALT111_ZOOM_WAIT;
    pthread_mutex_unlock(&g2_core_lock);
    if(rc!=ALT111_ZOOM_OK)return;

    scope=calloc(1,sizeof(*scope));
    pthread_mutex_lock(&g_settings_lock);
    if(scope && g_settings_have_active &&
       g_settings_active_control_generation==zcmd.session &&
       g_settings_active_session){
        scope->settings=g_settings_active;
        scope->valid=1u;
        session=(AirPlayReceiverSessionRef)p_CFRetain(g_settings_active_session);
    }
    pthread_mutex_unlock(&g_settings_lock);
    if(scope && scope->valid && session && g_settings_scope_ready &&
       pthread_setspecific(g_settings_scope_key,scope)==0){
        req=command_zoom(zcmd.direction);
        (void)pthread_setspecific(g_settings_scope_key,prior);
    }
    free(scope);
    ctx=(struct gen2_zoom_context *)calloc(1,sizeof(*ctx));
    if(ctx){
        ctx->session=zcmd.session;ctx->request=zcmd.request;
        ctx->direction=zcmd.direction;
    }
    if(req && session && ctx && g_sendcmd){
        send_rc=(int)g_sendcmd(session,req,gen2_zoom_completion,ctx);
        if(send_rc==K_NO_ERR)ctx=NULL; /* asynchronous completion owns context */
    }
    if(req)p_CFRelease(req);
    if(session)p_CFRelease(session);
    if(ctx){
        free(ctx);
        pthread_mutex_lock(&g2_core_lock);
        (void)alt111_zoom_complete(&g2_zoom,zcmd.session,zcmd.request,0,monotonic_ms());
        pthread_mutex_unlock(&g2_core_lock);
    }else if(send_rc!=K_NO_ERR){
        pthread_mutex_lock(&g2_core_lock);
        (void)alt111_zoom_complete(&g2_zoom,zcmd.session,zcmd.request,0,monotonic_ms());
        pthread_mutex_unlock(&g2_core_lock);
    }
    logf_u2("GEN2 ZOOM submit session=%llu request=%llu direction=%u rc=%d",
            (unsigned long long)zcmd.session,(unsigned long long)zcmd.request,
            zcmd.direction,send_rc);
}

/* ---- r12 display-update probe (marker-only, parked test) ----
 * Marker content (one line): "<variant> <zoom> [gap_ms]"
 *   info    -> {type:updateDisplayInfo,   params:{uuid, displays:[111']}}
 *   infoall -> {type:updateDisplayInfo,   params:{uuid, displays:[110,111']}}
 *   panels  -> {type:updateDisplayPanels, params:{displayPanels:[110,111']}}
 *   cycle   -> panels without 111, wait gap_ms (100..3000, default 500), panels with 111'
 * 111' = the exact GEN2 /info descriptor for 111 (desired settings) with zoomFactor=<zoom>.
 * zoom is restricted to the finite scaling set 70|85|100|125|150. Wire shapes are
 * UNPROVEN on iOS; completion status is a transport answer, not proof of rescale.
 * No retry, no teardown, no reconnect, stream 110 is never touched by us. */
struct gen2_probe_context {
    uint64_t sent_ms;
    char label[48];
};
static void gen2_probe_completion(OSStatus status, CFDictionaryRef response, void *opaque)
{
    struct gen2_probe_context *ctx=(struct gen2_probe_context *)opaque;
    uint64_t now=monotonic_ms(),ms;
    long keys=response?(long)p_CFDictionaryGetCount(response):-1;
    if(!ctx)return;
    ms=now>=ctx->sent_ms?now-ctx->sent_ms:0u;
    pthread_mutex_lock(&g2_obs_lock);
    g2_obs.probe_done++;
    g2_obs.probe_last_status=(long long)status;
    g2_obs.probe_last_ms=ms;
    pthread_mutex_unlock(&g2_obs_lock);
    logf_u2("GEN2 PROBE186 completion t=%llu step=%s status=%d ack_ms=%llu response_keys=%ld",
            (unsigned long long)now,ctx->label,(int)status,(unsigned long long)ms,keys);
    free(ctx);
    gen2_publish_status();
}
static int gen2_probe_send(AirPlayReceiverSessionRef s,CFMutableDictionaryRef req,const char *label)
{
    struct gen2_probe_context *ctx;
    OSStatus e=-1;
    if(!s||!req||!g_sendcmd)return -1;
    ctx=calloc(1,sizeof(*ctx));
    if(!ctx)return -1;
    snprintf(ctx->label,sizeof(ctx->label),"%s",label);
    ctx->sent_ms=monotonic_ms();
    e=g_sendcmd(s,req,gen2_probe_completion,ctx);
    pthread_mutex_lock(&g2_obs_lock);
    if(e==K_NO_ERR)g2_obs.probe_sent++;else g2_obs.probe_failed++;
    snprintf(g2_obs.probe_last,sizeof(g2_obs.probe_last),"%s",label);
    pthread_mutex_unlock(&g2_obs_lock);
    if(e==K_NO_ERR && strncmp(label,"info",4)){
        pthread_mutex_lock(&g2_obs_lock);
        g2_probe186_window_until_ms=ctx->sent_ms+G2_PROBE186_WINDOW_MS;
        pthread_mutex_unlock(&g2_obs_lock);
    }
    logf_u2("GEN2 PROBE186 send t=%llu step=%s rc=%d",(unsigned long long)ctx->sent_ms,label,(int)e);
    if(e!=K_NO_ERR){free(ctx);return -1;}
    return 0;
}
static CFMutableDictionaryRef gen2_probe_command(const char *type,const char *list_key,
                                                 CFDictionaryRef d110,CFDictionaryRef d111,
                                                 const char *uuid)
{
    CFMutableDictionaryRef req=dict_new(),params=dict_new();
    CFMutableArrayRef list=p_CFArrayCreateMutable(NULL,0,p_array_callbacks);
    CFStringRef k=NULL;
    if(!req||!params||!list)goto fail;
    if(d110)p_CFArrayAppendValue(list,d110);
    if(d111)p_CFArrayAppendValue(list,d111);
    if(set_str(req,"type",type))goto fail;
    if(uuid && set_str(params,"uuid",uuid))goto fail;
    k=s_cf(list_key);if(!k)goto fail;
    p_CFDictionarySetValue(params,k,list);p_CFRelease(k);k=NULL;
    k=s_cf("params");if(!k)goto fail;
    p_CFDictionarySetValue(req,k,params);p_CFRelease(k);
    p_CFRelease(params);p_CFRelease(list);
    return req;
fail:
    if(k)p_CFRelease(k);
    if(req)p_CFRelease(req);
    if(params)p_CFRelease(params);
    if(list)p_CFRelease(list);
    return NULL;
}
static int gen2_probe_run(const char *variant,const char *zoom,int gap);
static void gen2_probe186_poll(void)
{
    char b[64],variant[16]={0},zoom[8]={0};
    int fd,n,gap=500,fields;

    if(access(g2_probe186_marker,F_OK)!=0)return;
    fd=open(g2_probe186_marker,O_RDONLY);
    n=fd>=0?(int)read(fd,b,sizeof(b)-1u):-1;
    if(fd>=0)close(fd);
    unlink(g2_probe186_marker); /* one shot, never repeats by itself */
    pthread_mutex_lock(&g2_obs_lock);
    g2_obs.probe_runs++;
    pthread_mutex_unlock(&g2_obs_lock);
    if(n<=0){logf_u2("GEN2 PROBE186 rejected: empty marker");return;}
    b[n]='\0';
    fields=sscanf(b,"%15s %7s %d",variant,zoom,&gap);
    if(fields<2 || (strcmp(variant,"info")&&strcmp(variant,"infoall")&&
                    strcmp(variant,"panels")&&strcmp(variant,"cycle"))){
        logf_u2("GEN2 PROBE186 rejected: variant");return;
    }
    if(!mibr_display_scaling_value_valid(zoom) || !strcmp(zoom,"AUTO")){
        logf_u2("GEN2 PROBE186 rejected: zoom must be 70|85|100|125|150");return;
    }
    if(gap<100||gap>3000){logf_u2("GEN2 PROBE186 rejected: gap_ms 100..3000");return;}
    {
        struct mibr_display_scaling_state sc;
        struct g2_view_scaling_cfg vsc;
        char se[96],eff[8];
        unsigned area;
        if(mibr_display_scaling_load(MIBR_SCALING_PROFILE,&sc,se,sizeof(se))==0){
            g2_vs_load(&vsc);
            pthread_mutex_lock(&g_settings_lock);
            area=alt111_setting_integer(&g_settings_desired,ALTSET_VIEWAREA_SELECTED);
            pthread_mutex_unlock(&g_settings_lock);
            g2_vs_zoom_for_area(&vsc,area,sc.cluster,eff,sizeof(eff));
            if(strcmp(eff,zoom))
                logf_u2("GEN2 PROBE186 WARNING: probe zoom=%s but a re-SETUP(111) would advertise %s (area=%u); set the same zoom first.",zoom,eff,area);
            else logf_u2("GEN2 PROBE186 probe zoom matches the descriptor zoom %s",eff);
        }
    }
    (void)gen2_probe_run(variant,zoom,gap);
}

/* Shared by the operator marker and the per-view scaling transition. */
static int gen2_probe_run(const char *variant,const char *zoom,int gap)
{
    char uuid[ALT111_SETTING_VALUE_CAP];
    unsigned ready;
    int sent=-1;
    struct gen2_settings_scope *scope=NULL,*previous;
    AirPlayReceiverSessionRef s=NULL;
    CFDictionaryRef info=NULL;
    CFArrayRef displays=NULL;
    CFStringRef kd=NULL,kt=NULL;
    CFDictionaryRef d110=NULL,d111=NULL;
    CFMutableDictionaryRef d111z=NULL,req=NULL;
    OSStatus err=0;
    uint8_t mac[6]={0};
    CFIndex i,count;

    pthread_mutex_lock(&g2_core_lock);
    ready=g2_command_ready && g2_control.active && g2_control_session;
    pthread_mutex_unlock(&g2_core_lock);
    scope=calloc(1,sizeof(*scope));
    pthread_mutex_lock(&g_settings_lock);
    if(ready && scope && g_settings_valid && g_settings_have_active && g_settings_active_session){
        s=(AirPlayReceiverSessionRef)p_CFRetain(g_settings_active_session);
        scope->settings=g_settings_desired;scope->valid=1u;scope->internal_build=1u;
    }
    pthread_mutex_unlock(&g_settings_lock);
    if(!s){logf_u2("GEN2 PROBE186 rejected: no active 111 session");free(scope);return -1;}
    snprintf(uuid,sizeof(uuid),"%s",scope->settings.value[ALTSET_DISPLAY_UUID]);

    /* Build the descriptor exactly like /info, but WITHOUT touching the
     * advertised snapshot bookkeeping of AirPlayCopyServerInfo. */
    previous=settings_scope();
    if(g_settings_scope_ready && pthread_setspecific(g_settings_scope_key,scope)==0){
        info=gen2_serverinfo_scoped(s,NULL,mac,&err);
        (void)pthread_setspecific(g_settings_scope_key,previous);
    }
    if(!info || err!=K_NO_ERR || !scope->descriptor_complete){
        logf_u2("GEN2 PROBE186 rejected: descriptor build failed err=%d complete=%u",(int)err,scope->descriptor_complete);
        goto done;
    }
    kd=s_cf("displays");kt=s_cf("type");
    displays=kd?(CFArrayRef)p_CFDictionaryGetValue(info,kd):NULL;
    if(!displays || p_CFGetTypeID(displays)!=p_CFArrayGetTypeID()){logf_u2("GEN2 PROBE186 rejected: no displays");goto done;}
    count=p_CFArrayGetCount(displays);
    for(i=0;i<count;++i){
        CFDictionaryRef d=(CFDictionaryRef)p_CFArrayGetValueAtIndex(displays,i);
        OSStatus te=-1;int64_t t;
        if(!d || p_CFGetTypeID(d)!=p_CFDictionaryGetTypeID())continue;
        t=p_CFDictionaryGetInt64(d,kt,&te);
        if(!te && t==111){if(!d111)d111=d;}
        else if(!d110)d110=d;
    }
    if(!d110||!d111){logf_u2("GEN2 PROBE186 rejected: topology count=%ld has110=%u has111=%u",(long)count,d110?1u:0u,d111?1u:0u);goto done;}
    d111z=dict_clone(d111);
    if(!d111z || scaling_apply_display(d111z,zoom,1)){logf_u2("GEN2 PROBE186 rejected: zoom apply");goto done;}
    scaling_log_display("PROBE186 111'",d111z);
    logf_u2("GEN2 PROBE186 start t=%llu variant=%s zoom=%s gap_ms=%d displays=%ld uuid=%s",
            (unsigned long long)monotonic_ms(),variant,zoom,gap,(long)count,uuid);

    if(!strcmp(variant,"info")){
        req=gen2_probe_command("updateDisplayInfo","displays",NULL,d111z,uuid);
        sent=gen2_probe_send(s,req,"info");
    }else if(!strcmp(variant,"infoall")){
        req=gen2_probe_command("updateDisplayInfo","displays",d110,d111z,uuid);
        sent=gen2_probe_send(s,req,"infoall");
    }else if(!strcmp(variant,"panels")){
        req=gen2_probe_command("updateDisplayPanels","displayPanels",d110,d111z,NULL);
        sent=gen2_probe_send(s,req,"panels");
    }else{
        req=gen2_probe_command("updateDisplayPanels","displayPanels",d110,NULL,NULL);
        if(gen2_probe_send(s,req,"cycleA_without111")==0){
            if(req){p_CFRelease(req);req=NULL;}
            usleep((useconds_t)gap*1000u); /* blocks this control worker for the gap only */
            req=gen2_probe_command("updateDisplayPanels","displayPanels",d110,d111z,NULL);
            sent=gen2_probe_send(s,req,"cycleB_with111");
        }
    }
done:
    if(req)p_CFRelease(req);
    if(d111z)p_CFRelease(d111z);
    if(kd)p_CFRelease(kd);
    if(kt)p_CFRelease(kt);
    if(info)p_CFRelease(info);
    if(s)p_CFRelease(s);
    free(scope);
    gen2_publish_status();
    return sent;
}

/* Per-view scaling transition (#186 r13): an acknowledged updateViewArea queues the
 * selected view; the coordinator (alt111_viewscale.c) decides NOOP / pending_reconnect /
 * one P8 operation / one restore. Applied only on phone evidence (SETUP 111 + /info with
 * the target zoom); one transition at a time, latest request wins; no retry loop. */
static void gen2_view_scaling_tick(void)
{
    struct g2_view_scaling_cfg c;
    struct alt111_vs_config vc;
    enum alt111_vs_action act;
    unsigned pending,area,changed=0u;
    char target[ALT111_VS_ZOOM_CAP],active[ALT111_VS_ZOOM_CAP],result[32];
    int state,rc;
    uint64_t now=monotonic_ms();

    g2_vs_load(&c);
    vc.enabled=c.enabled;vc.min_interval_ms=c.min_interval_ms;vc.confirm_timeout_ms=c.confirm_timeout_ms;
    pthread_mutex_lock(&g2_obs_lock);
    pending=g2_vs_req_pending;area=g2_vs_req_area;g2_vs_req_pending=0u;
    pthread_mutex_unlock(&g2_obs_lock);
    if(pending && c.enabled){
        struct mibr_display_scaling_state sc;
        char se[96],eff[8];
        if(mibr_display_scaling_load(MIBR_SCALING_PROFILE,&sc,se,sizeof(se))!=0)
            snprintf(sc.cluster,sizeof(sc.cluster),"AUTO");
        g2_vs_zoom_for_area(&c,area,sc.cluster,eff,sizeof(eff));
        pthread_mutex_lock(&g2_obs_lock);
        alt111_vs_request(&g2_vss,area,eff);
        pthread_mutex_unlock(&g2_obs_lock);
        logf_u2("GEN2 VIEWSCALE request t=%llu area=%u zoom=%s",(unsigned long long)now,area,eff);
    }
    pthread_mutex_lock(&g2_obs_lock);
    act=alt111_vs_tick(&g2_vss,&vc,now);
    snprintf(target,sizeof(target),"%s",g2_vss.target);
    snprintf(active,sizeof(active),"%s",g2_vss.active);
    pthread_mutex_unlock(&g2_obs_lock);

    if(act==ALT111_VS_ACT_START){
        logf_u2("GEN2 VIEWSCALE start t=%llu zoom %s -> %s mode=%s gap_ms=%u timeout_ms=%u source=%s",
                (unsigned long long)now,active,target,c.cycle?"cycle":"panels",c.gap_ms,
                c.confirm_timeout_ms,c.source);
        rc=gen2_probe_run(c.cycle?"cycle":"panels",target,(int)c.gap_ms);
        pthread_mutex_lock(&g2_obs_lock);
        alt111_vs_sent(&g2_vss,act,rc==0,monotonic_ms());
        pthread_mutex_unlock(&g2_obs_lock);
    }else if(act==ALT111_VS_ACT_RESTORE){
        /* one panel update with 111 at the last confirmed zoom; no removal, no retry */
        logf_u2("GEN2 VIEWSCALE restore t=%llu zoom %s (target %s not confirmed)",
                (unsigned long long)now,active,target);
        rc=gen2_probe_run("panels",active,(int)c.gap_ms);
        pthread_mutex_lock(&g2_obs_lock);
        alt111_vs_sent(&g2_vss,act,rc==0,monotonic_ms());
        pthread_mutex_unlock(&g2_obs_lock);
    }

    pthread_mutex_lock(&g2_obs_lock);
    state=(int)g2_vss.state;
    snprintf(result,sizeof(result),"%s",g2_vss.last_result);
    snprintf(target,sizeof(target),"%s",g2_vss.target);
    snprintf(active,sizeof(active),"%s",g2_vss.active);
    if(state!=g2_vs_logged_state){g2_vs_logged_state=state;changed=1u;}
    pthread_mutex_unlock(&g2_obs_lock);
    if(changed){
        logf_u2("GEN2 VIEWSCALE state=%s active=%s target=%s result=%s",
                alt111_vs_state_name((enum alt111_vs_state)state),active[0]?active:"unknown",
                target[0]?target:"none",result[0]?result:"none");
        gen2_publish_status();
    }
}

static void *gen2_control_worker(void *arg)
{
    uint64_t last_settings_poll=0;
    (void)arg;
    for (;;) {
        struct alt111_command cmd;
        struct gen2_command_context *ctx=NULL;
        int nrc, queued=0;
        CFMutableDictionaryRef req=NULL;
        struct gen2_settings_scope *scope=NULL,*previous=NULL;
        AirPlayReceiverSessionRef s=NULL;
        OSStatus e=-1;
        uint64_t settings_now=monotonic_ms();
        if(!last_settings_poll || settings_now-last_settings_poll>=250u){
            tee_nodelay_poll(); /* live A/B, no disconnect or media-path I/O */
            (void)settings_refresh();gen2_apply_selected_view();gen2_publish_status();
            last_settings_poll=settings_now;
        }

        pthread_mutex_lock(&g2_core_lock);
        if(!g2_command_ready){
            pthread_mutex_unlock(&g2_core_lock);
            usleep(10000);
            continue;
        }
        pthread_mutex_unlock(&g2_core_lock);

        gen2_resync_poll();
        gen2_process_diag_markers();
        gen2_probe186_poll();
        gen2_view_scaling_tick();
        gen2_apply_selected_view();

        if(access(g2_reacquire_marker,F_OK)==0){
            unlink(g2_reacquire_marker);
            pthread_mutex_lock(&g2_core_lock);
            if(g2_control_session){
                int r=alt111_control_reacquire(&g2_control,g2_control_session);
                logf_u2("gen2 explicit reacquire requested rc=%d",r);
            }
            pthread_mutex_unlock(&g2_core_lock);
        }

        pthread_mutex_lock(&g2_core_lock);
        nrc=alt111_control_next(&g2_control,monotonic_ms(),&cmd);
        pthread_mutex_unlock(&g2_core_lock);
        if(nrc!=ALT111_OK){gen2_zoom_worker_tick();usleep(10000);continue;}

        ctx=(struct gen2_command_context *)calloc(1,sizeof(*ctx));
        scope=calloc(1,sizeof(*scope));previous=settings_scope();
        pthread_mutex_lock(&g_settings_lock);
        if(scope && g_settings_have_active && g_settings_active_control_generation==cmd.session){
            scope->settings=g_settings_active;scope->valid=1u;
            alt111_settings_runtime_overlay(&scope->settings,&g_settings_desired,
                 ALT111_OVERLAY_LIVE | (cmd.type==ALT111_CMD_SHOW ? ALT111_OVERLAY_PRESENTATION : 0u));
        }
        pthread_mutex_unlock(&g_settings_lock);
        if(scope && scope->valid && g_settings_scope_ready &&
           pthread_setspecific(g_settings_scope_key,scope)==0){
            req=gen2_command_dictionary(&cmd);
            (void)pthread_setspecific(g_settings_scope_key,previous);
            if(ctx)ctx->settings=scope->settings;
        }
        free(scope);
        pthread_mutex_lock(&g_settings_lock);
        if(g_settings_have_active && g_settings_active_control_generation==cmd.session && g_settings_active_session)
            s=(AirPlayReceiverSessionRef)p_CFRetain(g_settings_active_session);
        pthread_mutex_unlock(&g_settings_lock);
        if(ctx){
            ctx->session=cmd.session;
            ctx->request=cmd.request;
            ctx->type=(unsigned)cmd.type;
            ctx->view=cmd.view;
        }

        if(req&&s&&ctx){
            ctx->dispatch_ms=monotonic_ms();
            e=g_sendcmd(s,req,gen2_command_completion,ctx);
            if(e==K_NO_ERR){
                queued=1;
                pthread_mutex_lock(&g2_core_lock);
                g2_last_dispatched_request=cmd.request;
                pthread_cond_broadcast(&g2_core_cv);
                pthread_mutex_unlock(&g2_core_lock);
                ctx=NULL; /* completion callback owns it */
            }
        }
        if(req)p_CFRelease(req);
        if(s)p_CFRelease(s);

        if(!queued){
            if(ctx)free(ctx);
            pthread_mutex_lock(&g2_core_lock);
            (void)alt111_control_complete(&g2_control,cmd.session,cmd.request,0,monotonic_ms());
            pthread_cond_broadcast(&g2_core_cv);
            pthread_mutex_unlock(&g2_core_lock);
            logf_u2("gen2 UI command dispatch failed type=%u request=%llu os=%d",
                    (unsigned)cmd.type,(unsigned long long)cmd.request,(int)e);
        }else{
            logf_u2("gen2 UI command dispatched type=%u request=%llu awaiting completion",
                    (unsigned)cmd.type,(unsigned long long)cmd.request);
            if(cmd.type==ALT111_CMD_KEYFRAME){
                unsigned bit;
                for(bit=1u;bit<=ALT111_KF_MANUAL;bit<<=1u)
                    if(cmd.keyframe_reasons&bit)
                        logf_u2("GEN2 KEYFRAME request=%llu reason=%s session=%llu",
                            (unsigned long long)cmd.request,alt111_keyframe_reason_name(bit),
                            (unsigned long long)cmd.session);
            }
        }
        gen2_publish_status();
    }
    return NULL;
}


/*
 * V1 PARALLEL Zoom proof, intentionally NOT the later exclusive interception.
 * DebugSPI source 127.0.0.1:15001 is only read; no bytes are sent to it.
 * One physical right detent is admitted only when correlated with the native
 * zoom-specific f904/tag56 record (see private real 11-step dual session).
 * That trace tag is NOT asserted to be an independently decoded Java method.
 *
 * IMPORTANT: The marker is a MANUAL parked-test arm, not automatic proof of
 * visible VC ownership. V1 never alters stock listeners, BAP or scale; the
 * native map WILL zoom as well. Unknown status means no CarPlay command.
 */
static void gen2_zoom_spi_clear(void)
{
    pthread_mutex_lock(&g2_core_lock);
    if(g2_zoom.active)
        (void)alt111_zoom_context(&g2_zoom,g2_zoom.session,0u,0u,0u);
    pthread_mutex_unlock(&g2_core_lock);
}
static void gen2_zoom_spi_pair(void *opaque,uint32_t source_ms,int signed_detent)
{
    int rc=ALT111_ZOOM_WAIT;
    uint64_t session=0;
    unsigned ready;
    (void)opaque;
    /* Revocation is checked at the delivery point as well as in idle poll. */
    if(!gen2_zoom_spi_requested())return;
    pthread_mutex_lock(&g2_core_lock);
    session=g2_control_session;
    ready=g2_command_ready && g2_zoom.active && session &&
        g2_zoom.session==session &&
        g2_control.active && g2_control.desired &&
        g2_control.shown_ack && !g2_control.reacquiring &&
        g2_video.active && g2_video.config_valid && g2_video.consumer_primed;
    if(gen2_seat_zoom_auto_enabled() && access(g2_zoom_v1_arm,F_OK)!=0)
        ready=ready && gen2_seat_zoom_refresh_locked() &&
            seat_zoom_epoch_fresh(&g_seat_zoom_epoch,source_ms,(uint32_t)monotonic_ms());
    if(ready) {
        /* Confirm the wheel polarity in the platform-specific qualification. */
        (void)alt111_zoom_polarity(&g2_zoom,session,1);
        /* In V1, correlation with a native zoom action is the temporary
         * per-detent map-focus predicate, and the explicitly armed test
         * operator confirms visible DIRECT. Neither is a V2 owner feed. */
        (void)alt111_zoom_context(&g2_zoom,session,1u,1u,1u);
        rc=alt111_zoom_encoder(&g2_zoom,session,4,40,
                               signed_detent,0,1);
    }
    pthread_mutex_unlock(&g2_core_lock);
    if(rc==ALT111_ZOOM_OK)
        logf_u2("GEN2 ZOOM V1 matched source_ms=%u detent=%d session=%llu mode=PARALLEL_NATIVE_UNCHANGED",
                (unsigned)source_ms,signed_detent,(unsigned long long)session);
}
static void *gen2_zoom_spi_worker(void *arg)
{
    struct alt111_spi_zoom *decoder;
    int fd=-1;
    unsigned char chunk[8192];
    (void)arg;
    decoder=(struct alt111_spi_zoom*)calloc(1,sizeof(*decoder));
    if(!decoder) {
        logf_u2("GEN2 ZOOM V1: no decoder memory; inactive");
        return NULL;
    }
    g2_zoom_cfg_ensure();
    alt111_spi_zoom_init(decoder);
    (void)alt111_spi_zoom_configure(decoder,g2_zoom_cfg.source,g2_zoom_cfg.tag,g2_zoom_cfg.window_ms);
    for(;;) {
        fd_set rfds;
        struct timeval tv;
        int r;
        if(!gen2_zoom_spi_requested()) {
            if(fd>=0) {close(fd);fd=-1;}
            alt111_spi_zoom_init(decoder);
            (void)alt111_spi_zoom_configure(decoder,g2_zoom_cfg.source,g2_zoom_cfg.tag,g2_zoom_cfg.window_ms);
            gen2_zoom_spi_clear();
            usleep(1000000);
            continue;
        }
        if(fd<0) {
            struct sockaddr_in addr;
            fd=socket(AF_INET,SOCK_STREAM,0);
            if(fd<0){usleep(1000000);continue;}
            memset(&addr,0,sizeof(addr));
            addr.sin_family=AF_INET;
            addr.sin_port=htons(15001u);
            addr.sin_addr.s_addr=htonl(INADDR_LOOPBACK);
            if(connect(fd,(struct sockaddr*)&addr,sizeof(addr))!=0) {
                close(fd);fd=-1;usleep(1000000);continue;
            }
            alt111_spi_zoom_init(decoder);
            (void)alt111_spi_zoom_configure(decoder,g2_zoom_cfg.source,g2_zoom_cfg.tag,g2_zoom_cfg.window_ms);
            logf_u2("GEN2 ZOOM V1 receive-only DebugSPI connected (no OEM writes)");
        }
        FD_ZERO(&rfds);FD_SET(fd,&rfds);
        tv.tv_sec=0;tv.tv_usec=250000;
        r=select(fd+1,&rfds,NULL,NULL,&tv);
        if(r>0 && FD_ISSET(fd,&rfds)) {
            ssize_t n=recv(fd,chunk,sizeof(chunk),0);
            if(n<=0) {
                close(fd);fd=-1;
                alt111_spi_zoom_init(decoder);
                (void)alt111_spi_zoom_configure(decoder,g2_zoom_cfg.source,g2_zoom_cfg.tag,g2_zoom_cfg.window_ms);
                gen2_zoom_spi_clear();
                usleep(250000);
            } else {
                alt111_spi_zoom_feed(decoder,chunk,(size_t)n,
                                     gen2_zoom_spi_pair,NULL);
            }
        } else if(r==0) {
            /* Source events must pair within 40 ms; one 250-ms idle poll
             * expires partial pairs instead of leaving a stale Tag56 armed. */
            decoder->have_wheel=decoder->have_tag=0;
        } else if(r<0 && errno!=EINTR) {
            close(fd);fd=-1;
            alt111_spi_zoom_init(decoder);
            (void)alt111_spi_zoom_configure(decoder,g2_zoom_cfg.source,g2_zoom_cfg.tag,g2_zoom_cfg.window_ms);
            gen2_zoom_spi_clear();
            usleep(250000);
        }
    }
    /* Infinite background observer, detached with process lifetime. */
    return NULL;
}

/*
 * Calibration picture. While the menu's marker exists the phone's frames are not forwarded and a short looped clip
 * takes their place on the same way to the cockpit; the CarPlay session itself stays untouched. The clip is
 * <u32 BE length><AU in 4-byte NAL lengths> records with SPS/PPS in-band, starting with an IDR.
 * Leaving: wait for the phone's next IDR and put the phone's parameter sets in front of it, the bridge caches
 * the last ones it saw. A stale marker ends by itself.
 */
#define G2_CALIB_MAX_BYTES (4u*1024u*1024u)
#define G2_CALIB_MAX_AGE_S 600
#define G2_CALIB_FRAME_US 33333
static const char *g2_calib_marker = "/tmp/mibr-calib.enabled";
/* Test patterns (menu choice, marker content = pattern id): grid is the original clip; the others live next
 * to it as mibr-calib-<id>.avcc. Missing/"1"/unknown content means grid (the former on/off marker). */
static const char *const g2_calib_patterns[]={"grid","black","white","contrast","motion"};
#define G2_CALIB_PATTERN_CAP 16u
#define G2_CALIB_PATTERN_POLL_US 500000L
static pthread_t g2_calib_thread;

/* Reader thread: avcC -> SPS and PPS in 4-byte NAL lengths; nothing if the phone uses another length. */
static void gen2_calib_note_config(const uint8_t *p,size_t n)
{
    size_t pos=6,used=0;
    unsigned count,i,round;
    g2_phone_params_n=0;
    if(n<7||(p[4]&3u)!=3u)return;
    for(round=0;round<2u;++round){
        if(pos>=n)return;
        count=round?p[pos]:(p[5]&31u);
        if(round)++pos;
        for(i=0;i<count;++i){
            size_t len;
            if(pos+2u>n)return;
            len=((size_t)p[pos]<<8)|p[pos+1u];
            pos+=2u;
            if(len>n-pos||len>sizeof(g2_phone_params)-used-4u)return;
            g2_phone_params[used]=0;g2_phone_params[used+1u]=0;
            g2_phone_params[used+2u]=(uint8_t)(len>>8);g2_phone_params[used+3u]=(uint8_t)len;
            memcpy(g2_phone_params+used+4u,p+pos,len);
            used+=4u+len;pos+=len;
        }
    }
    g2_phone_params_n=used;
}

static int gen2_au_has_idr(const uint8_t *p,size_t n)
{
    size_t pos=0;
    while(pos+4u<n){
        size_t len=((size_t)p[pos]<<24)|((size_t)p[pos+1u]<<16)|((size_t)p[pos+2u]<<8)|p[pos+3u];
        pos+=4u;
        if(len>n-pos||!len)return 0;
        if((p[pos]&31u)==5u)return 1;
        pos+=len;
    }
    return 0;
}

/* Reader thread: 1 when the calibration owns this frame. */
static int gen2_calib_take_frame(const uint8_t *p,size_t n,const uint8_t ts[8])
{
    static uint64_t last_request;
    int active,wait_idr;
    uint8_t *with_params;
    pthread_mutex_lock(&g2_core_lock);
    memcpy(g2_calib_ts,ts,8u);
    active=g2_calib_active;wait_idr=g2_calib_wait_idr;
    pthread_mutex_unlock(&g2_core_lock);
    if(active)return 1;
    if(!wait_idr)return 0;
    if(!gen2_au_has_idr(p,n)){
        uint64_t now=monotonic_ms();
        if(now-last_request>=1000u){last_request=now;gen2_keyframe_intent(ALT111_KF_SOURCE_GAP);}
        return 1;
    }
    pthread_mutex_lock(&g2_core_lock);
    g2_calib_wait_idr=0;
    pthread_mutex_unlock(&g2_core_lock);
    with_params=malloc(g2_phone_params_n+n);
    if(!with_params)return 0;
    memcpy(with_params,g2_phone_params,g2_phone_params_n);
    memcpy(with_params+g2_phone_params_n,p,n);
    (void)gen2_video_submit_au(with_params,g2_phone_params_n+n,ts,NULL,NULL);
    free(with_params);
    logf_u2("calibration picture left, phone IDR forwarded");
    return 1;
}

/* Pattern id from the marker; always one of g2_calib_patterns. */
static void gen2_calib_pattern(char out[G2_CALIB_PATTERN_CAP])
{
    char b[G2_CALIB_PATTERN_CAP+8u];
    unsigned i;
    int fd=open(g2_calib_marker,O_RDONLY),n=-1;
    snprintf(out,G2_CALIB_PATTERN_CAP,"%s",g2_calib_patterns[0]);
    if(fd>=0){n=(int)read(fd,b,sizeof(b)-1u);close(fd);}
    if(n<=0)return;
    b[n]='\0';
    for(i=0;b[i];++i)if(b[i]=='\r'||b[i]=='\n'||b[i]==' '||b[i]=='\t'){b[i]='\0';break;}
    for(i=0;i<sizeof(g2_calib_patterns)/sizeof(g2_calib_patterns[0]);++i)
        if(!strcmp(b,g2_calib_patterns[i])){snprintf(out,G2_CALIB_PATTERN_CAP,"%s",b);return;}
}
static uint8_t *gen2_calib_load(const char *pattern,size_t *size)
{
    struct stat st;
    uint8_t *clip;
    size_t off=0;
    char path[160];
    int fd;
    if(!strcmp(pattern,"grid"))snprintf(path,sizeof(path),"%s",MIBR_BIN_DIR "/mibr-calib.avcc");
    else snprintf(path,sizeof(path),MIBR_BIN_DIR "/mibr-calib-%s.avcc",pattern);
    fd=open(path,O_RDONLY);
    if(fd<0)return NULL;
    if(fstat(fd,&st)||st.st_size<8||(size_t)st.st_size>G2_CALIB_MAX_BYTES||!(clip=malloc((size_t)st.st_size))){
        close(fd);
        return NULL;
    }
    while(off<(size_t)st.st_size){
        ssize_t got=read(fd,clip+off,(size_t)st.st_size-off);
        if(got<=0){free(clip);close(fd);return NULL;}
        off+=(size_t)got;
    }
    close(fd);
    *size=off;
    return clip;
}

static int gen2_calib_wanted(void)
{
    struct stat st;
    return !stat(g2_calib_marker,&st)&&time(NULL)-st.st_mtime<G2_CALIB_MAX_AGE_S;
}

static void gen2_calib_nap(long us)
{
    struct timespec d;
    d.tv_sec=us/1000000L;
    d.tv_nsec=(us%1000000L)*1000L;
    (void)nanosleep(&d,NULL);
}

static void *gen2_calib_worker(void *arg)
{
    uint8_t *clip=NULL;
    size_t clip_n=0,at=0;
    uint64_t base=0;
    int64_t started=0,next=0,pattern_checked=0;
    int active=0;
    char pattern[G2_CALIB_PATTERN_CAP]="",want[G2_CALIB_PATTERN_CAP];
    (void)arg;
    for(;;){
        int rc;
        size_t len;
        uint64_t ts_value;
        uint8_t ts[8];
        int64_t now;
        if(!gen2_calib_wanted()||!g_video_config_seen){
            if(active){
                active=0;
                pthread_mutex_lock(&g2_core_lock);
                g2_calib_active=0;g2_calib_wait_idr=1;
                g2_video.foreign_parameters=0;
                pthread_mutex_unlock(&g2_core_lock);
                gen2_keyframe_intent(ALT111_KF_SOURCE_GAP);
                logf_u2("calibration picture off");
            }
            gen2_calib_nap(100000L);
            continue;
        }
        now=monotonic_us();
        if(!clip||now-pattern_checked>=G2_CALIB_PATTERN_POLL_US){
            pattern_checked=now;
            gen2_calib_pattern(want);
            if(clip&&strcmp(want,pattern)){
                /* every clip starts with SPS/PPS + IDR, so a switch restarts cleanly at record 0 */
                free(clip);clip=NULL;clip_n=0;at=0;
                logf_u2("calibration pattern %s -> %s",pattern,want);
            }
        }
        if(!clip){
            if(!(clip=gen2_calib_load(want,&clip_n))&&strcmp(want,"grid")){
                logf_u2("calibration clip %s not readable; grid instead",want);
                snprintf(want,sizeof(want),"grid");
                clip=gen2_calib_load(want,&clip_n);
            }
            if(!clip){
                logf_u2("calibration clip not readable");
                gen2_calib_nap(5000000L);
                continue;
            }
            snprintf(pattern,sizeof(pattern),"%s",want);at=0;
        }
        if(!active){
            /* without the phone's parameter sets there would be no way back */
            if(!g2_phone_params_n){
                logf_u2("calibration refused: phone parameter sets unknown");
                gen2_calib_nap(5000000L);
                continue;
            }
            pthread_mutex_lock(&g2_core_lock);
            memcpy(&base,g2_calib_ts,8u);
            g2_video.foreign_parameters=1;
            g2_calib_active=1;g2_calib_wait_idr=0;
            pthread_mutex_unlock(&g2_core_lock);
            active=1;at=0;
            started=next=monotonic_us();
            logf_u2("calibration picture on pattern=%s",pattern);
        }
        if(at+4u>clip_n)at=0;
        len=((size_t)clip[at]<<24)|((size_t)clip[at+1u]<<16)|((size_t)clip[at+2u]<<8)|clip[at+3u];
        if(len>clip_n-at-4u){
            logf_u2("calibration clip damaged");
            free(clip);clip=NULL;clip_n=0;
            (void)unlink(g2_calib_marker);
            continue;
        }
        /* The same 32.32 clock the phone uses, so the bridge sees no jump in either direction. */
        ts_value=base+(((uint64_t)(monotonic_us()-started)<<32)/1000000u);
        memcpy(ts,&ts_value,8u);
        rc=gen2_video_submit_au(clip+at+4u,len,ts,NULL,NULL);
        if(rc==ALT111_INVALID){
            logf_u2("calibration clip refused by the core");
            (void)unlink(g2_calib_marker);
            continue;
        }
        at+=4u+len;
        next+=G2_CALIB_FRAME_US;
        now=monotonic_us();
        if(next>now)gen2_calib_nap((long)(next-now));
        else next=now;
    }
    return NULL;
}

static int gen2_start_workers(void)
{
    if(g2_workers_started)return 0;
    if(pthread_create(&g2_control_thread,NULL,gen2_control_worker,NULL)!=0)return -1;
    pthread_detach(g2_control_thread);
    if(pthread_create(&g2_output_thread,NULL,gen2_output_worker,NULL)!=0)return -1;
    pthread_detach(g2_output_thread);
    g2_workers_started=1;
    /* Inert without the menu's marker; failure leaves video untouched. */
    if(pthread_create(&g2_calib_thread,NULL,gen2_calib_worker,NULL)==0)
        pthread_detach(g2_calib_thread);
    /* Background worker is inert without the explicit volatile V1 marker.
     * Failure is nonfatal for all stock/CarPlay video/media paths. */
    if(pthread_create(&g2_zoom_spi_thread,NULL,gen2_zoom_spi_worker,NULL)==0)
        pthread_detach(g2_zoom_spi_thread);
    else logf_u2("GEN2 ZOOM V1 worker unavailable; zoom pilot disabled");
    return 0;
}

/* ARM32 absolute jump trampoline: first 8 target bytes must be position-independent prologue. */
static int install_arm_hook_expected(void *target, void *replacement, void **trampoline, const char *name,
                                     uint32_t expected0, uint32_t expected1)
{
#if defined(__arm__)
    uint32_t *src=(uint32_t *)target;
    uint32_t *tr;
    long ps=sysconf(_SC_PAGESIZE);
    uintptr_t page;
    int saved_errno;

    if(ps<=0){
        logf_u2("%s hook sysconf(_SC_PAGESIZE) failed ps=%ld errno=%d %s",
                name,ps,errno,strerror(errno));
        return -1;
    }
    page=((uintptr_t)target)&~((uintptr_t)ps-1u);

    if(src[0]!=expected0||src[1]!=expected1){
        logf_u2("%s prologue mismatch %08x %08x",name,src[0],src[1]);
        return -1;
    }

    /*
     * Keep W^X: never request writable+executable memory at the same time.
     * Older QNX targets may reject RWX even though an RW -> RX transition is
     * permitted.
     */
    errno=0;
    tr=mmap(NULL,16,PROT_READ|PROT_WRITE,MAP_PRIVATE|MAP_ANON,-1,0);
    if(tr==MAP_FAILED){
        saved_errno=errno;
        logf_u2("%s trampoline mmap RW failed errno=%d %s",
                name,saved_errno,strerror(saved_errno));
        return -1;
    }

    tr[0]=src[0];
    tr[1]=src[1];
    tr[2]=0xe51ff004u;
    tr[3]=(uint32_t)((uintptr_t)target+8u);
    __builtin___clear_cache((char *)tr,(char *)tr+16);

    errno=0;
    if(mprotect((void *)tr,16,PROT_READ|PROT_EXEC)!=0){
        saved_errno=errno;
        logf_u2("%s trampoline mprotect RX failed errno=%d %s",
                name,saved_errno,strerror(saved_errno));
        munmap(tr,16);
        return -1;
    }

    errno=0;
    if(mprotect((void *)page,(size_t)ps,PROT_READ|PROT_WRITE)!=0){
        uint8_t *shadow;
        void *fixed;
        saved_errno=errno;
        logf_u2("%s target text page read-only page=%p size=%ld errno=%d %s (expected on QNX); using anonymous MAP_FIXED clone",
                name,(void *)page,ps,saved_errno,strerror(saved_errno));

        /*
         * QNX may refuse write permission on a file-backed executable text
         * mapping. Preserve the already-relocated live page byte-for-byte,
         * replace only that page by private anonymous RW memory at the same
         * virtual address, then restore RX after the 8-byte hook patch.
         *
         * The target functions live in libairplay; this installer executes
         * from the preload library, so replacing the target page does not
         * replace the currently executing code.
         */
        shadow=(uint8_t *)malloc((size_t)ps);
        if(!shadow){
            logf_u2("%s target page shadow allocation failed size=%ld",name,ps);
            munmap(tr,16);
            return -1;
        }
        memcpy(shadow,(const void *)page,(size_t)ps);

        errno=0;
        fixed=mmap((void *)page,(size_t)ps,PROT_READ|PROT_WRITE,
                   MAP_PRIVATE|MAP_ANON|MAP_FIXED,-1,0);
        if(fixed==MAP_FAILED || fixed!=(void *)page){
            saved_errno=errno;
            logf_u2("%s anonymous MAP_FIXED clone failed wanted=%p got=%p size=%ld errno=%d %s",
                    name,(void *)page,fixed,ps,saved_errno,strerror(saved_errno));
            free(shadow);
            munmap(tr,16);
            return -1;
        }
        memcpy(fixed,shadow,(size_t)ps);
        free(shadow);
        src=(uint32_t *)target;
        logf_u2("%s target page cloned private RW at %p size=%ld",
                name,(void *)page,ps);
    }

    src[0]=0xe51ff004u;
    src[1]=(uint32_t)(uintptr_t)replacement;
    __builtin___clear_cache((char *)src,(char *)src+8);

    errno=0;
    if(mprotect((void *)page,(size_t)ps,PROT_READ|PROT_EXEC)!=0){
        saved_errno=errno;
        logf_u2("%s target restore RX failed page=%p size=%ld errno=%d %s",
                name,(void *)page,ps,saved_errno,strerror(saved_errno));
        /* The hook is already installed. Keep the trampoline authoritative. */
    }

    *trampoline=tr;
    logf_u2("installed ARM hook %s target=%p replacement=%p trampoline=%p page=%p pagesize=%ld",
            name,target,replacement,tr,(void *)page,ps);
    return 0;
#else
    (void)target;(void)replacement;(void)trampoline;(void)name;
    (void)expected0;(void)expected1;
    return 0; /* host syntax-test only */
#endif
}

static int install_arm_hook(void *target, void *replacement, void **trampoline, const char *name)
{
    return install_arm_hook_expected(target,replacement,trampoline,name,0xe92d4ff0u,0xed2d8b02u);
}

/* L5: when GEN2 is disabled (constructor returned before the stock delegates were recorded) the exported entry points must
 * still pass straight through. RTLD_NEXT only: RTLD_DEFAULT could resolve to this very export or the hook's seam. */
static void *gen2_lazy_next(const char *name)
{
    void *p=dlsym(RTLD_NEXT,name);
    logf_u2("lazy stock delegate %s=%p (GEN2 disabled pass-through)",name,p);
    return p;
}
static OSStatus call_stock_setup(AirPlayReceiverSessionRef s, CFDictionaryRef request, CFDictionaryRef *outResponse)
{
    fn_setup_t fn = g_setup_trampoline ? g_setup_trampoline : g_real_setup;
    if(!fn && !g_enabled)fn=(fn_setup_t)gen2_lazy_next("AirPlayReceiverSessionSetup");
    if(!fn){
        logf_u2("FATAL no stock SessionSetup delegate");
        return -1;
    }
    return fn(s,request,outResponse);
}

static OSStatus call_stock_start(AirPlayReceiverSessionRef s, void *info)
{
    fn_start_t fn = g_start_trampoline ? g_start_trampoline : g_real_start;
    if(!fn && !g_enabled)fn=(fn_start_t)gen2_lazy_next("AirPlayReceiverSessionStart");
    if(!fn){
        logf_u2("FATAL no stock SessionStart delegate");
        return -1;
    }
    return fn(s,info);
}

static void call_stock_teardown(AirPlayReceiverSessionRef s, CFDictionaryRef request, OSStatus reason, Boolean *outDone)
{
    fn_teardown_t fn = g_teardown_trampoline ? g_teardown_trampoline : g_real_teardown;
    if(!fn && !g_enabled)fn=(fn_teardown_t)gen2_lazy_next("AirPlayReceiverSessionTearDown");
    if(!fn){
        logf_u2("FATAL no stock SessionTearDown delegate");
        if(outDone)*outDone=1;
        return;
    }
    fn(s,request,reason,outDone);
}


static OSStatus call_stock_session_control(AirPlayReceiverSessionRef session, uint32_t flags,
                                           CFStringRef command, CFTypeRef qualifier,
                                           CFDictionaryRef params, CFDictionaryRef *outParams)
{
    fn_session_control_t fn=g_session_control_trampoline?
        g_session_control_trampoline:g_real_session_control;
    if(!fn && !g_enabled)fn=(fn_session_control_t)gen2_lazy_next("AirPlayReceiverSessionControl");
    if(!fn){
        logf_u2("FATAL no stock SessionControl delegate");
        return -1;
    }
    return fn(session,flags,command,qualifier,params,outParams);
}

static OSStatus mibr_session_control(AirPlayReceiverSessionRef session, uint32_t flags,
                                     CFStringRef command, CFTypeRef qualifier,
                                     CFDictionaryRef params, CFDictionaryRef *outParams)
{
    OSStatus e;
    char cbuf[96];
    const char *c;
    int private111_active=0;

    flight_record_session_control(session,flags,command,qualifier,params,outParams);
    e=call_stock_session_control(session,flags,command,qualifier,params,outParams);
    c=flight_command_cstr(command,cbuf,sizeof(cbuf));

    pthread_mutex_lock(&g2_core_lock);
    private111_active = g2_control_session ? 1 : 0;
    pthread_mutex_unlock(&g2_core_lock);

    logf_u2("GEN2 FLIGHT SessionControl exit session=%p command=%s commandRef=%p rc=%d out=%p private111=%d",
            session,c,(void *)command,(int)e,
            (outParams&&*outParams)?(void *)*outParams:NULL,private111_active);
    if(outParams&&*outParams)
        flight_dump_value(c,"sessionControl.outParams",(CFTypeRef)*outParams,0);

    /*
     * Observation-only lifecycle hook.  Exact stock RE proves inbound
     * modesChanged is handled here before PlatformControl fallback.  Do not
     * alter return values or arm Candidate D from this event yet.
     */
    if(c && strcmp(c,"modesChanged")==0){
        mibr_mode_state_t parsed;
        mibr_mode_state_t previous;
        OSStatus prc=-1;
        unsigned previous_valid=0;
        unsigned delta=0;
        uint64_t seq=0, source_idrs=0, source_aus=0;
        unsigned projection=0;

        memset(&parsed,0,sizeof(parsed));
        memset(&previous,0,sizeof(previous));
        if(g_make_mode_state && params)
            prc=g_make_mode_state(session,params,&parsed);

        pthread_mutex_lock(&g2_core_lock);
        previous_valid=g2_last_mode_valid;
        previous=g2_last_mode_state;
        if(prc==K_NO_ERR){
            if(previous_valid){
                if(previous.screen!=parsed.screen) delta|=1u<<0;
                if(previous.main_audio!=parsed.main_audio) delta|=1u<<1;
                if(previous.speech!=parsed.speech) delta|=1u<<2;
                if(previous.speech_detail!=parsed.speech_detail) delta|=1u<<3;
                if(previous.phone!=parsed.phone) delta|=1u<<4;
                if(previous.turns!=parsed.turns) delta|=1u<<5;
            }else{
                delta=0x3fu;
            }
            g2_last_mode_state=parsed;
            g2_last_mode_valid=1;
            ++g2_mode_sequence;
        }
        seq=g2_mode_sequence;
        projection=g2_control.desired;
        source_idrs=g2_video.source_idrs;
        source_aus=g2_video.source_aus;
        pthread_mutex_unlock(&g2_core_lock);

        logf_u2("GEN2 FLIGHT MODES_CHANGED parsed rc=%d seq=%llu delta=0x%02x screen=%d mainAudio=%d speech=%d speechDetail=%d phone=%d turns=%d projection=%u source_aus=%llu source_idrs=%llu private111=%d policy=OBSERVE_ONLY",
                (int)prc,(unsigned long long)seq,delta,
                parsed.screen,parsed.main_audio,parsed.speech,parsed.speech_detail,
                parsed.phone,parsed.turns,projection,
                (unsigned long long)source_aus,(unsigned long long)source_idrs,
                private111_active);
        if(prc==K_NO_ERR && previous_valid && (delta & (1u<<5)))
            gen2_d2_schedule(G2_D2_SOURCE_TURNS,"turns-edge");
        gen2_publish_status();
    }

    return e;
}

OSStatus AirPlayReceiverSessionControl(AirPlayReceiverSessionRef session, uint32_t flags,
                                       CFStringRef command, CFTypeRef qualifier,
                                       CFDictionaryRef params, CFDictionaryRef *outParams)
{
    return mibr_session_control(session,flags,command,qualifier,params,outParams);
}

static OSStatus call_stock_platform_control(AirPlayReceiverSessionRef session, uint32_t flags,
                                            CFStringRef command, CFTypeRef qualifier,
                                            CFDictionaryRef params, CFDictionaryRef *outParams)
{
    fn_platform_control_t fn=g_platform_control_trampoline?
        g_platform_control_trampoline:g_real_platform_control;
    if(!fn && !g_enabled)fn=(fn_platform_control_t)gen2_lazy_next("AirPlayReceiverSessionPlatformControl");
    if(!fn){
        logf_u2("FATAL no stock PlatformControl delegate");
        return -1;
    }
    return fn(session,flags,command,qualifier,params,outParams);
}

static OSStatus mibr_platform_control(AirPlayReceiverSessionRef session, uint32_t flags,
                                      CFStringRef command, CFTypeRef qualifier,
                                      CFDictionaryRef params, CFDictionaryRef *outParams)
{
    OSStatus e;
    char cbuf[96];
    const char *c;
    int private111_active=0;

    flight_record_platform_control(session,flags,command,qualifier,params,outParams);
    e=call_stock_platform_control(session,flags,command,qualifier,params,outParams);
    c=flight_command_cstr(command,cbuf,sizeof(cbuf));

    logf_u2("GEN2 FLIGHT PlatformControl exit session=%p command=%s commandRef=%p rc=%d out=%p",
            session,c,(void *)command,(int)e,
            (outParams&&*outParams)?(void *)*outParams:NULL);
    if(outParams&&*outParams)
        flight_dump_value(c,"outParams",(CFTypeRef)*outParams,0);

    /*
     * Public vehicle-proven MHI2Q AltScreen parity:
     *
     * The Yuedi/LIVI-derived receiver lets stock observe suggestUI, records
     * stock_rc, but acknowledges the command to the phone with success and
     * deliberately does NOT translate the suggested URL list into showUI.
     *
     * MU1440 stock returns kNotHandledErr (-6714) because stock has no
     * auxiliary cluster presenter.  Once our private type-111 control session
     * is active, propagating that stock-only error back to iOS is therefore
     * the wrong ownership contract.  Keep every other PlatformControl command
     * stock-authoritative.
     */
    if(g_enabled && c && strcmp(c,"suggestUI")==0){
        pthread_mutex_lock(&g2_core_lock);
        private111_active = g2_control_session ? 1 : 0;
        pthread_mutex_unlock(&g2_core_lock);
        if(private111_active){
            gen2_d2_schedule(G2_D2_SOURCE_SUGGEST_UI,"suggestUI");
            logf_u2("GEN2 PARITY SUGGEST_UI_ACCEPTED session=%p stock_rc=%d return_rc=0 policy=LIVI_NOOP urls_not_shown=1",
                    session,(int)e);
            return K_NO_ERR;
        }
    }

    return e;
}

OSStatus AirPlayReceiverSessionPlatformControl(AirPlayReceiverSessionRef session, uint32_t flags,
                                               CFStringRef command, CFTypeRef qualifier,
                                               CFDictionaryRef params, CFDictionaryRef *outParams)
{
    return mibr_platform_control(session,flags,command,qualifier,params,outParams);
}

/* iOS can send control SETUP before its next /info. Use the same real
 * descriptor builder as /info for a cold preflight; do not infer readiness
 * merely from request['features'] or a previous session's advert. */
static int gen2_advert_ready_for(AirPlayReceiverSessionRef s)
{
    int ready;
    pthread_mutex_lock(&g_settings_lock);
    ready=s && g_settings_valid && g_settings_have_advertised &&
          g_settings_advertised_session==s &&
          g_settings_advertised.revision==g_settings_desired.revision;
    pthread_mutex_unlock(&g_settings_lock);
    return ready;
}
static int gen2_ensure_advert_preflight(AirPlayReceiverSessionRef s)
{
    CFDictionaryRef check;
    OSStatus err=0;
    uint8_t mac[6]={0};
    if(gen2_advert_ready_for(s))return 1;
    pthread_mutex_lock(&g2_obs_lock);
    g2_obs.preflights++;
    pthread_mutex_unlock(&g2_obs_lock);
    check=AirPlayCopyServerInfo(s,NULL,mac,&err);
    if(check)p_CFRelease(check);
    return check && err==K_NO_ERR && gen2_advert_ready_for(s);
}
static OSStatus mibr_session_setup(AirPlayReceiverSessionRef s, CFDictionaryRef request, CFDictionaryRef *outResponse)
{
    CFDictionaryRef altDesc=NULL;
    CFDictionaryRef stockResp=NULL;
    int other=0,hasAlt=0,control_advert_ready=0,control_attempted=0,alt_ok=0;
    OSStatus e;
    int port=-1;
    uint64_t cid=0;

    log_stream_types("SETUP entry",request);

    /*
     * Recovered IRC ordering: pass the original request to stock first.
     * Only after a successful stock response advertise root capabilities and
     * inspect the original request for stream 111.
     */
    e=call_stock_setup(s,request,&stockResp);
    logf_u2("SETUP stock result=%d response=%s",(int)e,stockResp?"yes":"no");
    if(e==K_NO_ERR && request){
        int t110=contains_stream_type(request,110),t111=contains_stream_type(request,111);
        unsigned long long c110,c111;
        pthread_mutex_lock(&g2_obs_lock);
        if(t110)g2_obs.setup110++;
        if(t111){g2_obs.setup111++;alt111_vs_observe_setup111(&g2_vss,monotonic_ms());}
        c110=g2_obs.setup110;c111=g2_obs.setup111;
        pthread_mutex_unlock(&g2_obs_lock);
        if(t110||t111)
            logf_u2("GEN2 OBS SETUP t=%llu has110=%d has111=%d setup110_count=%llu setup111_count=%llu",
                    (unsigned long long)monotonic_ms(),t110,t111,c110,c111);
    }
    if(e==K_NO_ERR && g_enabled && master_enabled()) set_active_session(s);
    if(e!=K_NO_ERR){
        if(outResponse)*outResponse=stockResp;
        else if(stockResp)p_CFRelease(stockResp);
        return e;
    }

    /*
     * A partially installed inline-hook set must be indistinguishable from
     * stock once the constructor disables GEN2. In particular, do not mutate
     * enabledFeatures when SessionSetup was hooked successfully but a later
     * SessionStart/TearDown hook failed.
     */
    if(!g_enabled || !master_enabled()){
        if(outResponse)*outResponse=stockResp;
        else if(stockResp)p_CFRelease(stockResp);
        return e;
    }

    /* Only a control SETUP carries the phone's feature proposal. Mutating a
     * media SETUP response would falsely suggest another negotiation. */
    {
        CFStringRef fk=s_cf("features");
        CFTypeRef proposal=(request && fk) ? p_CFDictionaryGetValue(request,fk) : NULL;
        if(fk)p_CFRelease(fk);
        if(proposal){
            control_attempted=1;
            control_advert_ready=gen2_wl_advert_allowed() ? gen2_ensure_advert_preflight(s) : 0;
            if(stockResp && control_advert_ready)
                control_advert_ready=set_reference_enabled_features((CFMutableDictionaryRef)stockResp);
            if(!control_advert_ready)
                logf_u2("GEN2 control SETUP: 111 capability withheld; full advert unavailable");
        }
    }

    hasAlt=g_enabled && contains_stream111(request,&altDesc,&other);
    if(!hasAlt){
        if(outResponse)*outResponse=stockResp;
        else if(stockResp)p_CFRelease(stockResp);
        return e;
    }

    cid=stream_connection_id(altDesc);
    logf_u2("GEN2 SETUP contains stream111 cid=%llu otherStreams=%d",
            (unsigned long long)cid,other);
    publish_state("setup");

    if(!control_attempted && !gen2_advert_ready_for(s)){
        uint64_t now=monotonic_ms(),until;
        pthread_mutex_lock(&g2_obs_lock);
        until=g2_probe186_window_until_ms;
        pthread_mutex_unlock(&g2_obs_lock);
        if(until && now<=until){
            int ok=gen2_ensure_advert_preflight(s);
            logf_u2("GEN2 PROBE186 P8 SETUP(111) without features inside probe window: re-advert from desired rc=%d",ok);
        }
    }
    if((control_attempted && !control_advert_ready) ||
       (!control_attempted && !gen2_advert_ready_for(s))){
        logf_u2("GEN2 stream111 SETUP withheld: no full same-session display advert");
        publish_state("setup_advert_unavailable");
    }else if(!cid){
        logf_u2("stream111 SETUP fail-soft: missing streamConnectionID");
        publish_state("setup_failed");
    }else{
        port=start_alt_receiver(s,cid);
        if(port>0 && stockResp){
            if(gen2_control_projection_on(s)){
                if(append_alt_setup_response((CFMutableDictionaryRef)stockResp,altDesc,port)){
                    alt_ok=1;
                    logf_u2("GEN2 stream111 SETUP accepted cid=%llu dataPort=%d response=cloned-request+streamID111; UI acquisition armed",
                            (unsigned long long)cid,port);
                }else{
                    logf_u2("GEN2 stream111 SETUP descriptor incomplete; preserving stock streams only");
                    gen2_control_release();
                    stop_alt_receiver();clear_video_observer();publish_state("setup_descriptor_failed");
                }
            }else{
                stop_alt_receiver();clear_video_observer();publish_state("setup_settings_unbound");
            }
        }else{
            if(port>0) stop_alt_receiver();
            clear_video_observer();
            logf_u2("stream111 SETUP fail-soft: receiver/key setup failed cid=%llu",
                    (unsigned long long)cid);
            publish_state("setup_failed");
        }
    }

    if(!alt_ok && !other){
        /* Pure 111 request: stock's unsupported-stream success is not a
         * successful 111 setup. Never hand iOS a fake-success empty reply. */
        if(stockResp)p_CFRelease(stockResp);
        if(outResponse)*outResponse=NULL;
        logf_u2("GEN2 stream111 SETUP failed: pure 111 request return=-6700; stock 110 unaffected");
        return -6700;
    }
    /* Mixed 110/111: preserve the successful stock streams even if optional
     * 111 fails. Never fail the established main-screen contract. */
    if(outResponse)*outResponse=stockResp;
    else if(stockResp)p_CFRelease(stockResp);
    return e;
}

static OSStatus mibr_session_start(AirPlayReceiverSessionRef s, void *info)
{
    OSStatus e=call_stock_start(s,info);
    if(e==K_NO_ERR && g_enabled && master_enabled()) {
        set_active_session(s);
        gen2_set_command_ready(1);
    }
    /* Gen-2 ownership commands are serialized by gen2_control_worker. */
    return e;
}

static void clear_master_key(void)
{
    pthread_mutex_lock(&g_lock);
    memset(g_master_key, 0, sizeof(g_master_key));
    g_master_valid = 0;
    pthread_mutex_unlock(&g_lock);
    logf_u2("cleared captured CarPlay master AES key");
}

static void mibr_session_teardown(AirPlayReceiverSessionRef s, CFDictionaryRef request, OSStatus reason, Boolean *outDone)
{
    int other=0;
    int has_alt;

    if(!g_enabled){
        call_stock_teardown(s,request,reason,outDone);
        return;
    }

    has_alt = request && contains_stream111(request,NULL,&other);
    int has_main = request && contains_stream_type(request,110);
    /*
     * Lifecycle-decoupling probe:
     *
     * Stream 111 is a private secondary display and must not be destroyed just
     * because stock tears down screen 110.  Only an explicit 111 teardown or a
     * true whole-session teardown (NULL request) owns private111 cleanup.
     *
     * Keep the retained AirPlay session reference for the probe so showUI /
     * forceKeyFrame can still be exercised after a 110-only lifecycle event.
     * If the underlying AirPlay session is actually dead, SendCommand will
     * fail and the diagnostic log will tell us; do not hide that by rebuilding
     * 111 or by adding timing workarounds here.
     */
    int full_session = (request == NULL);

    logf_u2("GEN2 TEARDOWN entry request=%s reason=%d alt=%d main110=%d otherStreams=%d private111_decoupled=1",
            request?"dict":"NULL",(int)reason,has_alt,has_main,other);
    {
        unsigned long long c110,c111,cf;
        pthread_mutex_lock(&g2_obs_lock);
        if(full_session){g2_obs.tdfull++;alt111_vs_observe_full_teardown(&g2_vss);}
        if(has_main)g2_obs.td110++;
        if(has_alt)g2_obs.td111++;
        c110=g2_obs.td110;c111=g2_obs.td111;cf=g2_obs.tdfull;
        pthread_mutex_unlock(&g2_obs_lock);
        logf_u2("GEN2 OBS TEARDOWN t=%llu full=%d has110=%d has111=%d td110_count=%llu td111_count=%llu tdfull_count=%llu",
                (unsigned long long)monotonic_ms(),full_session,has_main,has_alt,c110,c111,cf);
    }

    {
        unsigned long long own_s=0,own_age=0;unsigned have;
        pthread_mutex_lock(&g_settings_lock);
        have=g_settings_have_active;
        if(have){own_s=(unsigned long long)(uintptr_t)g_settings_active_session;own_age=(unsigned long long)(monotonic_ms()-g_settings_active_since_ms);}
        pthread_mutex_unlock(&g_settings_lock);
        logf_u2("GEN2 TEARDOWN DECISION full=%d why=%s has111=%d active_owner=%u owner_session=0x%llx owner_age_ms=%llu req_session=0x%llx descriptor_release=%s",
                full_session,request?"request_is_dict_not_NULL":"request_NULL",has_alt,have,own_s,own_age,
                (unsigned long long)(uintptr_t)s,has_alt?"yes_explicit111":"NO_no111_in_request");
    }

    if(has_alt){
        logf_u2("GEN2 TEARDOWN explicit stream111 otherStreams=%d main110=%d",other,has_main);
        gen2_control_release();
        if(full_session) gen2_set_command_ready(0);
        stop_alt_receiver();
        clear_video_observer();
        publish_state("idle");
        if(other==0){if(outDone)*outDone=0;return;}
        {
            CFMutableDictionaryRef f=clone_without_111(request);
            call_stock_teardown(s,f?f:request,reason,outDone);
            if(f)p_CFRelease(f);
        }
        if(full_session) {
            set_active_session(NULL);
            clear_master_key();
        }
        return;
    }

    if(full_session) {
        logf_u2("GEN2 TEARDOWN whole-session -> private111 cleanup");
        gen2_control_release();
        gen2_set_command_ready(0);
        stop_alt_receiver();
        clear_video_observer();
        publish_state("idle");
    } else if(has_main) {
        logf_u2("GEN2 TEARDOWN stock110-only -> preserving private111 transport/control state");
    }

    call_stock_teardown(s,request,reason,outDone);

    if(full_session) {
        set_active_session(NULL);
        clear_master_key();
    }
}

OSStatus AirPlayReceiverSessionSetup(AirPlayReceiverSessionRef s, CFDictionaryRef request, CFDictionaryRef *outResponse)
{
    return mibr_session_setup(s,request,outResponse);
}

OSStatus AirPlayReceiverSessionStart(AirPlayReceiverSessionRef s, void *info)
{
    return mibr_session_start(s,info);
}

void AirPlayReceiverSessionTearDown(AirPlayReceiverSessionRef s, CFDictionaryRef request, OSStatus reason, Boolean *outDone)
{
    mibr_session_teardown(s,request,reason,outDone);
}

/* Capture the master session key at the exact stock SetSecurityInfo caller. */
__attribute__((noinline))
OSStatus AES_CBCFrame_Init(void *ctx, const uint8_t key[16], const uint8_t iv[16], Boolean encrypt)
{
    void *ra=__builtin_return_address(0);
    OSStatus e;
    if(!g_real_aes_cbc_init)g_real_aes_cbc_init=(fn_aes_cbc_init_t)sym_next("AES_CBCFrame_Init");
    e=g_real_aes_cbc_init(ctx,key,iv,encrypt);
    if(g_enabled && e==K_NO_ERR && !encrypt && g_security_fn &&
       (uintptr_t)ra>=g_security_fn && (uintptr_t)ra<g_security_fn+0x100u){
        pthread_mutex_lock(&g_lock); memcpy(g_master_key,key,16); g_master_valid=1; pthread_mutex_unlock(&g_lock);
        logf_u2("captured stock CarPlay master AES key at SetSecurityInfo caller");
    }
    return e;
}

#ifndef ALT111_GEN2_HOST_TEST
__attribute__((constructor))
#endif
static void altscreen111_init(void)
{
    char active_url[384];
    void *setup,*start,*td,*platform,*control;
    signal(SIGPIPE,SIG_IGN);
    (void)settings_refresh();
    {
        struct mibr_display_config dcfg;
        struct mibr_viewareas_config vcfg;
        g_enabled=env_i("ALTSCREEN111_ENABLED",1);
        g_alt_port=env_i("ALTSCREEN111_PORT",6031);
        g_tee_port=env_i("ALTSCREEN111_TEE_PORT",19820);
        g_capture_port=env_i("ALTSCREEN111_CAPTURE_PORT",19821);
        g_width=env_i("ALTSCREEN111_WIDTH",1010);
        g_height=env_i("ALTSCREEN111_HEIGHT",376);
        g_width_mm=env_i("ALTSCREEN111_WIDTH_MM",200);
        g_height_mm=env_i("ALTSCREEN111_HEIGHT_MM",
                          g_width>0 ? (200*g_height)/g_width : 74);
        g_fps=env_i("ALTSCREEN111_FPS",30);

        /* Keep env defaults for backward compatibility, then overlay file config. */
        env_s("ALTSCREEN111_PARITY_UUID",g_alt_uuid,sizeof(g_alt_uuid),ALT_UUID_DEFAULT);
        env_s("ALTSCREEN111_PARITY_URL",g_alt_url,sizeof(g_alt_url),ALT_URL_DEFAULT);
        load_display_config(&dcfg);
        g_width=dcfg.width;
        g_height=dcfg.height;
        g_width_mm=dcfg.width_mm;
        g_height_mm=dcfg.height_mm;
        snprintf(g_alt_uuid,sizeof(g_alt_uuid),"%s",dcfg.uuid);

        load_viewareas_config(&vcfg);
        g_viewareas=vcfg.enabled ? 1 : 0;
    }

    /* Gen-2 control worker owns UI acquisition. */
    g_auto_show=0;
    clear_video_observer();
    publish_state(g_enabled ? "initializing" : "disabled");
    if(!g_enabled)return;
    if(init_api()!=0){
        g_enabled=0;
        publish_state("error");
        logf_u2("GEN2 disabled: API initialization failed");
        return;
    }

    alt111_profile_mu1440(&g2_profile,0);
    if(g_width<=0 || g_height<=0 || g_width_mm<=0 || g_height_mm<=0 ||
       g_fps<=0 || g_fps>60){
        logf_u2("gen2 invalid runtime geometry/fps %dx%d physical=%dx%d fps=%d",
                g_width,g_height,g_width_mm,g_height_mm,g_fps);
        publish_state("error");
        return;
    }
    if(strlen(g_alt_uuid)!=36u){
        logf_u2("gen2 invalid secondary display UUID length=%zu",strlen(g_alt_uuid));
        publish_state("error");
        return;
    }
    memcpy(g2_profile.uuid,g_alt_uuid,37u);
    g2_profile.width=(uint32_t)g_width;
    g2_profile.height=(uint32_t)g_height;
    g2_profile.width_mm=(uint32_t)g_width_mm;
    g2_profile.height_mm=(uint32_t)g_height_mm;
    g2_profile.max_fps=(uint32_t)g_fps;
    g2_profile.view_count=2u;
    g2_profile.initial_view=0u;
    g2_profile.views[0].area.x=0u;
    g2_profile.views[0].area.y=0u;
    g2_profile.views[0].area.width=g2_profile.width;
    g2_profile.views[0].area.height=g2_profile.height;
    g2_profile.views[0].safe=g2_profile.views[0].area;
    g2_profile.views[1].area=g2_profile.views[0].area;
    g2_profile.views[1].safe=g2_profile.views[0].area;
    if(alt111_profile_validate(&g2_profile)!=ALT111_OK){
        g_enabled=0;
        logf_u2("gen2 runtime profile validation failed; disabled fail-closed");
        publish_state("error");
        return;
    }
    alt111_zoom_init(&g2_zoom);
    if(alt111_control_init(&g2_control,g2_profile.view_count)!=ALT111_OK){
        g_enabled=0;
        logf_u2("gen2 control init failed; disabled fail-closed");
        publish_state("error");
        return;
    }
    alt111_video_init(&g2_video);
    alt111_resync_init(&g2_resync);
    if(gen2_start_workers()!=0){
        g_enabled=0;
        logf_u2("gen2 worker start failed; disabled fail-closed");
        publish_state("error");
        return;
    }
    if(start_tee_server()!=0){
        g_enabled=0;
        publish_state("error");
        logf_u2("cannot start local H264 tee; AltScreen disabled fail-closed");
        return;
    }
    /*
     * Diagnostic mirror failure is non-fatal. The production tee/remux path
     * must remain usable even if the optional capture port cannot bind.
     */
    if(start_capture_server()!=0)
        logf_u2("GEN2 diagnostic H264 capture mirror unavailable; production path unchanged");
    setup=sym_next("AirPlayReceiverSessionSetup");
    start=sym_next("AirPlayReceiverSessionStart");
    td=sym_next("AirPlayReceiverSessionTearDown");
    platform=sym_next("AirPlayReceiverSessionPlatformControl");
    control=sym_next("AirPlayReceiverSessionControl");
    g_make_mode_state=(fn_make_mode_state_t)sym_next("AirPlayReceiverSessionMakeModeStateFromDictionary");
    g_real_setup=(fn_setup_t)setup;
    g_real_start=(fn_start_t)start;
    g_real_teardown=(fn_teardown_t)td;
    g_real_platform_control=(fn_platform_control_t)platform;
    g_real_session_control=(fn_session_control_t)control;
    if(!setup||!start||!td||!platform||!control){
        logf_u2("missing direct-hook target(s) setup=%p start=%p teardown=%p platform=%p control=%p",
                setup,start,td,platform,control);
        g_enabled=0;
        publish_state("error");
        return;
    }
    logf_u2("hook destinations setup=%p start=%p teardown=%p platform=%p control=%p modeParser=%p",
            (void *)mibr_session_setup,(void *)mibr_session_start,(void *)mibr_session_teardown,
            (void *)mibr_platform_control,(void *)mibr_session_control,(void *)g_make_mode_state);
    if(install_arm_hook(setup,(void *)mibr_session_setup,(void **)&g_setup_trampoline,"SessionSetup")!=0 ||
       install_arm_hook(start,(void *)mibr_session_start,(void **)&g_start_trampoline,"SessionStart")!=0 ||
       install_arm_hook(td,(void *)mibr_session_teardown,(void **)&g_teardown_trampoline,"SessionTearDown")!=0 ||
       install_arm_hook_expected(platform,(void *)mibr_platform_control,
                                 (void **)&g_platform_control_trampoline,"PlatformControl",
                                 0xe92d4ff0u,0xed2d8b04u)!=0 ||
       install_arm_hook_expected(control,(void *)mibr_session_control,
                                 (void **)&g_session_control_trampoline,"SessionControl",
                                 0xe92d4ff0u,0xe1a06002u)!=0){
        g_enabled=0;
        publish_state("error");
        logf_u2("direct hook install failed; disabled fail-closed");
        return;
    }
    publish_state("ready");
    active_alt_url_copy(active_url,sizeof(active_url));
    logf_u2("GEN2 candidate active: 111=%dx%d@%d physical=%dx%d altPort=%d tee=%d capture=%d URL=%s uuid=%s viewAreas=%d autoShow=%d",
            g_width,g_height,g_fps,g_width_mm,g_height_mm,g_alt_port,g_tee_port,g_capture_port,active_url,g_alt_uuid,
            g_viewareas,g_auto_show);
    {
        struct gen2_d2_timing d2_timing;
        char source_version[32];
        unsigned source_stock=0u, source_layer=0u;
        gen2_d2_timing_load(&d2_timing);
        source_version_value(source_version,sizeof(source_version),
                             &source_stock,&source_layer);
        logf_u2("GEN2 Candidate-D manual=%s D2_keyframes=%s eventDelayMs=%u watchdogMs=%u minGapMs=%u configSource=%s configName=%s sourceVersion=%s sourceVersionSource=%s",
                access(g2_resync_enable_marker,F_OK)==0 ? "enabled" : "disabled",
                gen2_d2_enabled() ? "enabled" : "disabled",
                d2_timing.event_delay_ms,d2_timing.watchdog_ms,d2_timing.min_gap_ms,
                config_layer_name(d2_timing.source_layer),g2_d2_config_name,
                source_version,config_layer_name(source_layer));
    }
}
