import re
def upmix_patch(source):
    """Stereo-UpMix-only (Type 100), no 5.1 advertisement, text level file, no CQNXSoundIF interposers."""
    def r(s, old, new):
        if s.count(old) != 1: raise ValueError('upmix patch anchor %r count %d' % (old[:70], s.count(old)))
        return s.replace(old, new)
    source = r(source, '#ifndef MHI2_NV_SIX_CHANNEL_QUALIFIED\n', '#ifndef MHI2_UPMIX_STEREO_UPMIX_ONLY\n#define MHI2_UPMIX_STEREO_UPMIX_ONLY 1\n#endif\n#ifndef MHI2_NV_SIX_CHANNEL_QUALIFIED\n')
    source = r(source, '    modeValue = getenv(SPA_AUDIO_ATMOS_MODE_ENV);\n',
        '#if MHI2_UPMIX_STEREO_UPMIX_ONLY\n'
        '    /* Type-100 stereo UpMix only: no Atmos/APAC/103, realtime scene upmix, backend fixed, no LFE assist */\n'
        '    spa_audio_config_value.atmos = 0; spa_audio_config_value.buffered = 0;\n'
        '    spa_audio_config_value.realtimePCM = MHI2_NV_SIX_CHANNEL_QUALIFIED;\n'
        '    spa_audio_config_value.realtimeUpmix = 1;\n'
        '    spa_audio_config_value.stereoUpmixBackend = SPA_STEREO_UPMIX_SCENE;\n'
        '    spa_audio_config_value.stereoLfeAssist = 0;\n'
        '#endif\n    modeValue = getenv(SPA_AUDIO_ATMOS_MODE_ENV);\n')
    source = r(source, 'if (spa_enabled() && streamType == 100 /* main audio only */)', 'if (!MHI2_UPMIX_STEREO_UPMIX_ONLY && spa_enabled() && streamType == 100 /* main audio only */)')
    source = r(source, 'if (spa_enabled() && fmt == ((uint64_t)1 << bit) && asbd) {', 'if (!MHI2_UPMIX_STEREO_UPMIX_ONLY && spa_enabled() && fmt == ((uint64_t)1 << bit) && asbd) {')
    m = re.search(r'int spa_upmix_level_reload\(void\)\n\{\n    FILE \*f = fopen\(SPA_UPMIX_LEVEL_FILE, "r"\);.*?\n    return ok;\n\}\n', source, re.S)
    if not m: raise ValueError('upmix level reload anchor')
    new = r'''#ifndef SPA_UPMIX_MENU_FILE
#define SPA_UPMIX_MENU_FILE "/mnt/app/root/mibr/config/features/audio-upmix.conf"
#endif
static int spa_upmix_parse(char *s, int *level)
{
    size_t n = strlen(s);
    while (n && (s[n - 1] == '\n' || s[n - 1] == '\r' || s[n - 1] == ' ' || s[n - 1] == '\t')) s[--n] = 0;
    if (!strcasecmp(s, "off")) { *level = SPA_UPMIX_LEVEL_OFF; return 1; }
    if (!strcasecmp(s, "normal")) { *level = SPA_UPMIX_LEVEL_NORMAL; return 1; }
    if (!strcasecmp(s, "intense")) { *level = SPA_UPMIX_LEVEL_FULL; return 1; }
    return 0;
}
static int spa_upmix_read(const char *path, int keyed, int *level)
{
    /* keyed=0: the whole file is the value. keyed=1: durable menu file, one "value=<level>" line among MIBR_AUDIO_UPMIX/1 header lines. */
    char buf[256], *p, *nl;
    size_t n;
    int ok = 0;
    FILE *f = fopen(path, "r");
    if (!f) return 0;
    n = fread(buf, 1, sizeof(buf) - 1, f);
    fclose(f);
    buf[n] = 0;
    if (!keyed) return spa_upmix_parse(buf, level);
    for (p = buf; p && *p; p = nl ? nl + 1 : NULL) {
        nl = strchr(p, '\n');
        if (nl) *nl = 0;
        if (!strncmp(p, "value=", 6)) { ok = spa_upmix_parse(p + 6, level); break; }
    }
    return ok;
}
int spa_upmix_level_reload(void)
{
    /* Source order: (1) /tmp/mhi2_audio_level = explicit session override (audio.ksh level), (2) the menu switch's durable file
     * (broker-owned, "value=off|normal|intense", read only here), (3) OFF. Missing/unreadable/invalid everywhere => OFF = stock. */
    int level = SPA_UPMIX_LEVEL_OFF, ok;
    ok = spa_upmix_read(SPA_UPMIX_LEVEL_FILE, 0, &level);
    if (!ok) ok = spa_upmix_read(SPA_UPMIX_MENU_FILE, 1, &level);
    if (!ok) level = SPA_UPMIX_LEVEL_OFF;
    spa_upmix_level = level;
    return ok;
}
'''
    source = source[:m.start()] + new + source[m.end():]
    source = r(source, '#define SPA_UPMIX_LEVEL_POLL_NS UINT64_C(200000000)', '#define SPA_UPMIX_LEVEL_POLL_NS UINT64_C(1000000000)')
    source = r(source, '        spa_stereo_upmix_set_level(&spa_rt_upmix.upmix, spa_upmix_level);\n', '        (void)spa_upmix_level_poll();\n        spa_stereo_upmix_set_level(&spa_rt_upmix.upmix, spa_upmix_level);\n')
    for sym in ('_ZN3dio11CQNXSoundIFINS_18SingleThreadPolicyEE14createMetadataEjjjNS_15en_encryption_tENS_10en_codec_tE',
                '_ZN3dio11CQNXSoundIFINS_16ObjectLockPolicyILNS_6CMutex10en_mutex_tE2ELNS_14en_lock_type_tE0EEEE14createMetadataEjjjNS_15en_encryption_tENS_10en_codec_tE'):
        source = r(source, 'HOOK_EXPORT int ' + sym + '(', 'static __attribute__((unused)) int ' + sym + '(')
    anchor = '    if (!real) real = (int (*)(void *))dlsym(RTLD_NEXT, "AudioStreamPrepare");\n'
    source = r(source, anchor, '    (void)hook_framework_init(); /* no AirPlay seams exported; arm lazily here (dio_manager only) */\n' + anchor)
    return source
