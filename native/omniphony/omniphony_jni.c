// SPDX-License-Identifier: GPL-3.0-or-later
// JNI glue between OmniphonyNative (Kotlin) and Omniphony's engine (liborender, the orender.h C API, ABI 0.x).
// Built with the NDK by scripts/build-firetv-omniphony.sh against the liborender.so it links to; no other source.
#include <jni.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

typedef struct OrenderRenderer OrenderRenderer;

// orender.h's OrenderConfig, which is frozen at ABI major 0 (field order and types never change).
typedef struct OrenderConfig {
    uint32_t sample_rate;
    const char *config_yaml_path;
    const char *speaker_layout_path;
    const char *bridge_path;
    const char *codec;
    int osc_enabled;
    uint16_t osc_port_in;
    uint16_t osc_port_out;
    const char *osc_bind;
    const char *osc_host;
} OrenderConfig;

OrenderRenderer *orender_create(const OrenderConfig *cfg);
void orender_destroy(OrenderRenderer *r);
int orender_process(OrenderRenderer *r, const uint8_t *pkt, uintptr_t pkt_len, int64_t pts_us, float *out,
                    uintptr_t out_cap_samples, uintptr_t *out_frames, uint32_t *out_channels, int64_t *out_pts_us);
int orender_output_packet_pts(const OrenderRenderer *r, int64_t *pts_us);
int orender_set_option(OrenderRenderer *r, const char *key, const char *value);
uint32_t orender_channel_count(const OrenderRenderer *r);
uint64_t orender_output_latency_samples(const OrenderRenderer *r);
void orender_reset(OrenderRenderer *r);
uint32_t orender_source_label(const OrenderRenderer *r, char *out, uint32_t cap);
uint32_t orender_hrir_in_use(const OrenderRenderer *r, char *out, uint32_t cap);
int orender_has_objects(const OrenderRenderer *r);
int orender_object_count(const OrenderRenderer *r);
uint32_t orender_version_major(void);
uint32_t orender_version_minor(void);
const char *orender_build_id(void);

#define JNI_FN(name) Java_com_github_damontecres_wholphin_util_omniphony_OmniphonyNative_##name

static const char *chars(JNIEnv *env, jstring s) { return s ? (*env)->GetStringUTFChars(env, s, NULL) : NULL; }
static void release(JNIEnv *env, jstring s, const char *c) {
    if (s && c) (*env)->ReleaseStringUTFChars(env, s, c);
}
static OrenderRenderer *renderer(jlong handle) { return (OrenderRenderer *)(intptr_t)handle; }

JNIEXPORT jstring JNICALL JNI_FN(nativeVersion)(JNIEnv *env, jclass cls) {
    (void)cls;
    char version[160];
    const char *build = orender_build_id();
    snprintf(version, sizeof version, "%u.%u (%s)", orender_version_major(), orender_version_minor(),
             build ? build : "?");
    return (*env)->NewStringUTF(env, version);
}

// A session renders `codec` (truehd, eac3, ac3, dts; for the PCM bridge the source's family, or pcm) through the
// decoder bridge at `bridge`, with the config and optional speaker layout at those paths. 0 when it does not start.
JNIEXPORT jlong JNICALL JNI_FN(nativeCreate)(JNIEnv *env, jclass cls, jstring bridge, jstring codec, jint sampleRate,
                                             jstring config, jstring layout) {
    (void)cls;
    const char *bridgeText = chars(env, bridge), *codecText = chars(env, codec);
    const char *configText = chars(env, config), *layoutText = chars(env, layout);
    OrenderConfig cfg;
    memset(&cfg, 0, sizeof cfg);
    cfg.sample_rate = (uint32_t)sampleRate;
    cfg.bridge_path = bridgeText;
    cfg.codec = codecText;
    cfg.config_yaml_path = configText;
    cfg.speaker_layout_path = layoutText;
    OrenderRenderer *r = orender_create(&cfg);
    release(env, bridge, bridgeText);
    release(env, codec, codecText);
    release(env, config, configText);
    release(env, layout, layoutText);
    return (jlong)(intptr_t)r;
}

// 0 = applied, <0 = refused (unknown key or value).
JNIEXPORT jint JNICALL JNI_FN(nativeSetOption)(JNIEnv *env, jclass cls, jlong handle, jstring key, jstring value) {
    (void)cls;
    const char *keyText = chars(env, key), *valueText = chars(env, value);
    int status = orender_set_option(renderer(handle), keyText, valueText);
    release(env, key, keyText);
    release(env, value, valueText);
    return status;
}

JNIEXPORT jint JNICALL JNI_FN(nativeChannelCount)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    return (jint)orender_channel_count(renderer(handle));
}

JNIEXPORT jlong JNICALL JNI_FN(nativeLatencySamples)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    return (jlong)orender_output_latency_samples(renderer(handle));
}

JNIEXPORT void JNICALL JNI_FN(nativeReset)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    orender_reset(renderer(handle));
}

JNIEXPORT void JNICALL JNI_FN(nativeDestroy)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    if (handle) orender_destroy(renderer(handle));
}

// What the session renders, for the log and the player's information: format, objects, head model, latency.
JNIEXPORT jstring JNICALL JNI_FN(nativeDescribe)(JNIEnv *env, jclass cls, jlong handle) {
    (void)cls;
    OrenderRenderer *r = renderer(handle);
    char label[200] = {0}, hrir[64] = {0}, text[400];
    uint32_t n = orender_source_label(r, label, sizeof label);
    if (n == 0 || n >= sizeof label) snprintf(label, sizeof label, "unnamed");
    n = orender_hrir_in_use(r, hrir, sizeof hrir);
    if (n == 0 || n >= sizeof hrir) snprintf(hrir, sizeof hrir, "?");
    int objects = orender_object_count(r);
    snprintf(text, sizeof text, "%s, %d objects, HRIR %s, latency %llu samples", label,
             orender_has_objects(r) == 1 && objects > 0 ? objects : 0, hrir,
             (unsigned long long)orender_output_latency_samples(r));
    return (*env)->NewStringUTF(env, text);
}

// Renders `length` bytes of `input` (a direct buffer, from `offset`) into `output` (a direct buffer of floats, the
// output's channels interleaved). result[0] = frames written, result[1] = the pts of the packet the audio came from.
// Returns 0 (OK, maybe 0 frames), >0 = `output` too small (call again with the same input and a bigger one; the
// engine keeps the audio), <0 = error.
JNIEXPORT jint JNICALL JNI_FN(nativeProcess)(JNIEnv *env, jclass cls, jlong handle, jobject input, jint offset,
                                             jint length, jlong ptsUs, jobject output, jlongArray result) {
    (void)cls;
    const uint8_t *in = (*env)->GetDirectBufferAddress(env, input);
    float *out = (*env)->GetDirectBufferAddress(env, output);
    jlong capacityBytes = (*env)->GetDirectBufferCapacity(env, output);
    if (!in || !out || capacityBytes < 0 || offset < 0 || length < 0) return -100;

    uintptr_t frames = 0;
    uint32_t channels = 0;
    int64_t outPts = 0;
    int status = orender_process(renderer(handle), in + offset, (uintptr_t)length, ptsUs, out,
                                 (uintptr_t)capacityBytes / sizeof(float), &frames, &channels, &outPts);
    if (status != 0) return status;
    if (channels != 0 && channels != orender_channel_count(renderer(handle))) frames = 0;

    int64_t packetPts = ptsUs;
    if (frames > 0 && orender_output_packet_pts(renderer(handle), &packetPts) != 1) packetPts = ptsUs;
    jlong values[2] = {(jlong)frames, (jlong)packetPts};
    (*env)->SetLongArrayRegion(env, result, 0, 2, values);
    return 0;
}
