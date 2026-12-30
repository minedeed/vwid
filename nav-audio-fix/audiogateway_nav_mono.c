/*
 * libaudiogateway_nav_mono.so
 *
 * Workaround for VW ICAS3 S2995 firmware channel-count mismatch on Android
 * announcement/navigation streams:
 *   - Android audio_policy_configuration.xml configures BUS01_SYS_NOTIFICATION,
 *     BUS02_NAV_GUIDANCE, and BUS03_PHONE as 48000 Hz 2-channel S16_LE (192 KB/s).
 *   - AGL audiogateway opens ANN_AMP_ANDROID_NAV (241), ANN_AMP_ANDROID_TONE_SYSTEM
 *     (243), and ANN_AMP_ANDROID_TONE_MESSAGING (244) on pcm2p as 48000 Hz 1-channel
 *     S16_LE (96 KB/s), causing 0.5x slow playback if raw stereo PCM is passed through.
 *
 * Interposes sm_playback(int app_id, const void *buf, size_t *len_ptr, const void *flag_ptr)
 * via LD_PRELOAD on audiogateway.service and downmixes stereo S16_LE [L, R] -> mono S16_LE
 * [(L + R) >> 1] for app_id in {241, 243, 244}. All other streams (including stereo media
 * 240/195 and 24 kHz mono mic 246) pass through untouched.
 *
 * Hooking sm_playback directly avoids audiogateway's shared static path buffer race in
 * vPipeReadThread::sourceGetVbpipe() when multiple vbpipe opens block concurrently.
 */

#include <stddef.h>
#include <stdint.h>

#define RTLD_NEXT ((void *)-1L)

#define APP_ID_ANDROID_NAV        241 /* 0xf1: androidNavigation */
#define APP_ID_ANDROID_SYS_TONE   243 /* 0xf3: androidSystemTones */
#define APP_ID_ANDROID_MSG_TONE   244 /* 0xf4: androidMessaging */

#define CHUNK_FRAMES 1024u /* 1024 stereo frames = 4096 in bytes -> 2048 mono bytes on stack */

extern void *dlsym(void *handle, const char *symbol);

typedef int (*sm_playback_fn_t)(int app_id, const void *buf, size_t *len_ptr, const void *flag_ptr);

static sm_playback_fn_t real_sm_playback = NULL;

struct carry_state {
    uint8_t len;
    uint8_t bytes[4];
};

/* Per-app_id carry state (each app_id has its own dedicated soundPlayThread) */
static struct carry_state app_carry[3];

struct nav_mono_diag {
    uint64_t magic;
    uint64_t calls_total;
    uint64_t calls_downmixed;
    uint64_t in_bytes;
    uint64_t out_bytes;
    uint64_t errors;
    int32_t  last_app_id;
    int32_t  last_ret;
    uint32_t last_in_len;
    uint32_t last_out_len;
    uint32_t preview_captured;
    uint32_t reserved;
    int16_t  sample_preview[16]; /* First 8 non-zero stereo frames [L0, R0, ...] */
};

/* Exported in .data so it is easy to inspect live via /proc/<pid>/mem */
struct nav_mono_diag g_nav_mono_diag = {
    .magic = 0x314F4E4F4D56414EULL, /* "NAVMONO1" */
};

static int app_slot(int app_id) {
    if (app_id == APP_ID_ANDROID_NAV)      return 0;
    if (app_id == APP_ID_ANDROID_SYS_TONE) return 1;
    if (app_id == APP_ID_ANDROID_MSG_TONE) return 2;
    return -1;
}

static sm_playback_fn_t resolve_sm_playback(void) {
    sm_playback_fn_t fn = __atomic_load_n(&real_sm_playback, __ATOMIC_ACQUIRE);
    if (!fn) {
        fn = (sm_playback_fn_t)dlsym(RTLD_NEXT, "sm_playback");
        if (fn) {
            __atomic_store_n(&real_sm_playback, fn, __ATOMIC_RELEASE);
        }
    }
    return fn;
}

__attribute__((constructor))
static void nav_mono_init(void) {
    (void)resolve_sm_playback();
}

static inline int16_t read_s16le(const uint8_t *p) {
    return (int16_t)((uint16_t)p[0] | ((uint16_t)p[1] << 8));
}

static inline void write_s16le(uint8_t *p, int16_t v) {
    uint16_t u = (uint16_t)v;
    p[0] = (uint8_t)(u & 0xffu);
    p[1] = (uint8_t)((u >> 8) & 0xffu);
}

int sm_playback(int app_id, const void *buf, size_t *len_ptr, const void *flag_ptr) {
    sm_playback_fn_t fn = resolve_sm_playback();
    if (!fn) {
        return -1;
    }

    __atomic_add_fetch(&g_nav_mono_diag.calls_total, 1, __ATOMIC_RELAXED);
    g_nav_mono_diag.last_app_id = app_id;

    int slot = app_slot(app_id);
    if (slot < 0 || !buf || !len_ptr) {
        return fn(app_id, buf, len_ptr, flag_ptr);
    }

    size_t in_len = *len_ptr;
    if (in_len == 0) {
        return fn(app_id, buf, len_ptr, flag_ptr);
    }

    const uint8_t *src = (const uint8_t *)buf;
    struct carry_state *cs = &app_carry[slot];
    uint8_t mono_buf[CHUNK_FRAMES * 2u];

    size_t pos = 0;
    size_t total_mono_out = 0;
    int last_rc = 0;

    /* Capture one non-zero stereo sample preview for live verification */
    if (slot == 0 && !__atomic_load_n(&g_nav_mono_diag.preview_captured, __ATOMIC_RELAXED) && in_len >= 32u) {
        int nonzero = 0;
        for (size_t i = 0; i < 32u; i++) {
            if (src[i] != 0) {
                nonzero = 1;
                break;
            }
        }
        if (nonzero) {
            for (size_t i = 0; i < 16u; i++) {
                g_nav_mono_diag.sample_preview[i] = read_s16le(src + i * 2u);
            }
            __atomic_store_n(&g_nav_mono_diag.preview_captured, 1, __ATOMIC_RELEASE);
        }
    }

    /* Complete a carried partial 4-byte stereo frame if any */
    if (cs->len > 0 && cs->len < 4u) {
        while (cs->len < 4u && pos < in_len) {
            cs->bytes[cs->len++] = src[pos++];
        }
        if (cs->len == 4u) {
            int16_t l = read_s16le(cs->bytes);
            int16_t r = read_s16le(cs->bytes + 2);
            int16_t m = (int16_t)(((int32_t)l + (int32_t)r) >> 1);
            write_s16le(mono_buf, m);
            cs->len = 0;

            size_t rem_bytes = in_len - pos;
            size_t extra_frames = rem_bytes / 4u;
            if (extra_frames > CHUNK_FRAMES - 1u) {
                extra_frames = CHUNK_FRAMES - 1u;
            }
            for (size_t i = 0; i < extra_frames; i++) {
                const uint8_t *p = src + pos + i * 4u;
                int16_t fl = read_s16le(p);
                int16_t fr = read_s16le(p + 2);
                int16_t fm = (int16_t)(((int32_t)fl + (int32_t)fr) >> 1);
                write_s16le(mono_buf + (i + 1u) * 2u, fm);
            }
            pos += extra_frames * 4u;

            size_t chunk_out = (1u + extra_frames) * 2u;
            size_t req_out = chunk_out;
            last_rc = fn(app_id, mono_buf, &chunk_out, flag_ptr);
            total_mono_out += chunk_out;
            if (last_rc != 0 || chunk_out < req_out) {
                goto done;
            }
        }
    }

    /* Main stereo -> mono loop */
    while (in_len - pos >= 4u) {
        size_t frames = (in_len - pos) / 4u;
        if (frames > CHUNK_FRAMES) {
            frames = CHUNK_FRAMES;
        }
        for (size_t i = 0; i < frames; i++) {
            const uint8_t *p = src + pos + i * 4u;
            int16_t l = read_s16le(p);
            int16_t r = read_s16le(p + 2);
            int16_t m = (int16_t)(((int32_t)l + (int32_t)r) >> 1);
            write_s16le(mono_buf + i * 2u, m);
        }
        pos += frames * 4u;

        size_t chunk_out = frames * 2u;
        size_t req_out = chunk_out;
        last_rc = fn(app_id, mono_buf, &chunk_out, flag_ptr);
        total_mono_out += chunk_out;
        if (last_rc != 0 || chunk_out < req_out) {
            goto done;
        }
    }

    /* Save any trailing 1..3 bytes into carry buffer */
    while (pos < in_len && cs->len < 4u) {
        cs->bytes[cs->len++] = src[pos++];
    }

done:
    __atomic_add_fetch(&g_nav_mono_diag.calls_downmixed, 1, __ATOMIC_RELAXED);
    __atomic_add_fetch(&g_nav_mono_diag.in_bytes, (uint64_t)in_len, __ATOMIC_RELAXED);
    __atomic_add_fetch(&g_nav_mono_diag.out_bytes, (uint64_t)total_mono_out, __ATOMIC_RELAXED);
    if (last_rc != 0) {
        __atomic_add_fetch(&g_nav_mono_diag.errors, 1, __ATOMIC_RELAXED);
    }
    g_nav_mono_diag.last_ret = last_rc;
    g_nav_mono_diag.last_in_len = (uint32_t)in_len;
    g_nav_mono_diag.last_out_len = (uint32_t)total_mono_out;

    if (last_rc != 0) {
        *len_ptr = pos;
    }
    return last_rc;
}
