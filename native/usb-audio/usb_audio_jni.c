// SPDX-License-Identifier: GPL-2.0-or-later
// Plays PCM straight to a USB Audio Class DAC through usbfs isochronous transfers, past Android's mixer, volume and
// resampler (util/usb/UsbAudioNative.kt). Kotlin claims the interfaces, picks the alternate setting, sets the sample
// rate and hands over the usbfs file descriptor; this streams. Built by scripts/build-firetv-usb-audio.sh.
//
// The PCM written here is converted to int32 frames of the DAC's channels (left-justified, so 16-bit and 24-bit input
// stays bit-exact) into a ring: on a stereo setting one or two channels as they are and more mixed down to stereo, on
// a multichannel one each channel where Kotlin's channel map puts it (UsbChannelMap). A thread keeps data URBs in
// flight, filling each packet with as many frames as the DAC's feedback asks for
// (asynchronous DACs) or the nominal rate (the others). Without a feedback endpoint a fractional accumulator spreads
// the rate over the packets.
#include <errno.h>
#include <jni.h>
#include <linux/usbdevice_fs.h>
#include <math.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <time.h>
#include <unistd.h>
#include <android/log.h>

#define TAG "UsbAudio"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

#define JNI_FN(name) Java_com_github_damontecres_wholphin_util_usb_UsbAudioNative_##name

#define DATA_URBS 6
#define FEEDBACK_URBS 2
#define URB_MICROS 4000 // each data URB carries about 4 ms
#define MAX_PACKETS 64
#define RING_MILLIS 250
#define MAX_DAC_CHANNELS 32

// media3's C.ENCODING_* values (the same as AudioFormat's).
#define ENC_PCM_16 2
#define ENC_PCM_FLOAT 4
#define ENC_PCM_24 21
#define ENC_PCM_32 22

typedef struct DataUrb {
    struct usbdevfs_urb urb; // must come first: iso_frame_desc follows it in memory
    struct usbdevfs_iso_packet_desc packets[MAX_PACKETS];
    uint8_t *buffer;
    int real_frames;     // frames from the ring (not silence) in this URB
    uint32_t generation; // flush generation the frames belong to
    int in_flight;
} DataUrb;

typedef struct FeedbackUrb {
    struct usbdevfs_urb urb;
    struct usbdevfs_iso_packet_desc packets[1];
    uint8_t buffer[8];
    int in_flight;
} FeedbackUrb;

typedef struct Engine {
    int fd;
    unsigned char ep_out, ep_feedback;
    int high_speed;
    int rate, subslot, max_packet;
    int channels;                  // the DAC's, per frame
    int mapped;                    // whether map applies (else a stereo setting: stereo as it is, more mixed down)
    int map[MAX_DAC_CHANNELS];     // for each DAC channel, the written PCM's channel that plays on it, or -1
    int32_t *scratch;              // one packet's samples
    int packet_micros; // service interval of the data endpoint
    int packets_per_urb;
    int feedback_max_packet;
    int feedback_interval_frames; // the feedback endpoint's service interval, in (micro)frames
    int data_interval_frames;     // the data endpoint's, in (micro)frames

    // Ring of int32 frames of the DAC's channels, guarded by lock.
    pthread_mutex_t lock;
    int32_t *ring;
    uint64_t ring_frames, written, read;
    uint32_t generation;

    _Atomic int playing;
    _Atomic int running;
    _Atomic int error;
    _Atomic int underruns;
    _Atomic float gain;

    // Frames per data packet in Q16.16: nominal, then what the DAC's feedback asks.
    _Atomic uint32_t frames_q16;
    uint32_t nominal_q16;
    uint32_t accumulator;
    int feedback_shift_known, feedback_shift, feedback_shift_logged;

    // Position: real frames of the current generation whose URBs completed, when the last one did, and the real
    // frames of the URB after it (the most the position may run ahead between completions).
    _Atomic uint64_t played;
    _Atomic int64_t played_at_ns;
    _Atomic int next_real;

    DataUrb data[DATA_URBS];
    FeedbackUrb feedback[FEEDBACK_URBS];
    int pending; // URBs submitted and not reaped
    pthread_t thread;
} Engine;

static int64_t now_ns(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000000000LL + ts.tv_nsec;
}

// The frames for the next packet, from the feedback (or nominal) rate and the fraction carried over.
static int frames_for_packet(Engine *e) {
    e->accumulator += atomic_load(&e->frames_q16);
    int frames = (int)(e->accumulator >> 16);
    e->accumulator &= 0xFFFF;
    int max_frames = e->max_packet / (e->subslot * e->channels);
    if (frames > max_frames) frames = max_frames;
    return frames;
}

static void pack(Engine *e, uint8_t *out, const int32_t *frames, int count) {
    int samples = count * e->channels;
    switch (e->subslot) {
    case 2:
        for (int i = 0; i < samples; i++) {
            int32_t s = frames[i];
            out[2 * i] = (uint8_t)(s >> 16);
            out[2 * i + 1] = (uint8_t)(s >> 24);
        }
        break;
    case 3:
        for (int i = 0; i < samples; i++) {
            int32_t s = frames[i];
            out[3 * i] = (uint8_t)(s >> 8);
            out[3 * i + 1] = (uint8_t)(s >> 16);
            out[3 * i + 2] = (uint8_t)(s >> 24);
        }
        break;
    default:
        memcpy(out, frames, (size_t)samples * 4);
        break;
    }
}

// Fills a data URB: packets sized by the feedback, frames from the ring while playing, silence otherwise.
static void fill(Engine *e, DataUrb *d) {
    int32_t *scratch = e->scratch;
    int ch = e->channels;
    uint8_t *cursor = d->buffer;
    int real = 0, starved = 0;
    pthread_mutex_lock(&e->lock);
    int playing = atomic_load(&e->playing);
    for (int p = 0; p < e->packets_per_urb; p++) {
        int frames = frames_for_packet(e);
        int from_ring = 0;
        if (playing) {
            uint64_t available = e->written - e->read;
            from_ring = frames < (int)available ? frames : (int)available;
            for (int i = 0; i < from_ring; i++) {
                uint64_t at = (e->read + i) % e->ring_frames;
                memcpy(scratch + (size_t)ch * i, e->ring + (size_t)ch * at, (size_t)ch * sizeof(int32_t));
            }
            e->read += from_ring;
            if (from_ring < frames && e->written > 0) starved = 1;
        }
        memset(scratch + (size_t)ch * from_ring, 0, (size_t)(frames - from_ring) * ch * sizeof(int32_t));
        pack(e, cursor, scratch, frames);
        d->packets[p].length = (unsigned int)(frames * e->subslot * ch);
        cursor += d->packets[p].length;
        real += from_ring;
    }
    d->generation = e->generation;
    pthread_mutex_unlock(&e->lock);
    if (starved) atomic_fetch_add(&e->underruns, 1);
    d->real_frames = real;
    memset(&d->urb, 0, sizeof(d->urb));
    d->urb.type = USBDEVFS_URB_TYPE_ISO;
    d->urb.endpoint = e->ep_out;
    d->urb.flags = USBDEVFS_URB_ISO_ASAP;
    d->urb.buffer = d->buffer;
    d->urb.buffer_length = (int)(cursor - d->buffer);
    d->urb.number_of_packets = e->packets_per_urb;
    d->urb.usercontext = d;
}

static int submit(Engine *e, struct usbdevfs_urb *urb, int *in_flight) {
    if (ioctl(e->fd, USBDEVFS_SUBMITURB, urb) < 0) {
        int err = errno;
        LOGW("submit to endpoint 0x%02x failed: %s", urb->endpoint, strerror(err));
        atomic_store(&e->error, err);
        return -1;
    }
    *in_flight = 1;
    e->pending++;
    return 0;
}

static void submit_feedback(Engine *e, FeedbackUrb *f) {
    memset(&f->urb, 0, sizeof(f->urb));
    f->urb.type = USBDEVFS_URB_TYPE_ISO;
    f->urb.endpoint = e->ep_feedback;
    f->urb.flags = USBDEVFS_URB_ISO_ASAP;
    f->urb.buffer = f->buffer;
    f->urb.buffer_length = e->feedback_max_packet;
    f->urb.number_of_packets = 1;
    f->packets[0].length = (unsigned int)e->feedback_max_packet;
    f->urb.usercontext = f;
    submit(e, &f->urb, &f->in_flight);
}

// A feedback value, in frames per (micro)frame of the bus: Q16.16 on high speed, Q10.14 in three bytes on full speed.
// Devices disagree on the scale (some send per packet, some per frame), so like Linux this finds the shift that brings
// a value near the nominal rate, and keeps it while the values stay near that rate. Just after the rate is set a DAC
// can still report its old one (96 kHz read as 48 kHz sent per packet, say): a value off the rate is not used, and
// the shift is found again from the next one, as Linux does.
static void on_feedback(Engine *e, const uint8_t *data, int length) {
    uint32_t raw;
    if (length >= 4) raw = data[0] | (data[1] << 8) | (data[2] << 16) | ((uint32_t)data[3] << 24);
    else if (length == 3) raw = (data[0] | (data[1] << 8) | (data[2] << 16)) << 2;
    else return;
    if (raw == 0) return;
    // The nominal frames per bus (micro)frame, in Q16.16.
    uint64_t per_frame = ((uint64_t)e->nominal_q16) / (uint64_t)e->data_interval_frames;
    if (!e->feedback_shift_known) {
        for (int shift = -4; shift <= 4; shift++) {
            uint64_t v = shift < 0 ? raw >> -shift : (uint64_t)raw << shift;
            if (v > per_frame - per_frame / 4 && v < per_frame + per_frame / 4) {
                if (!e->feedback_shift_logged || shift != e->feedback_shift) {
                    LOGI("feedback 0x%08x, shift %d (nominal 0x%08llx per frame)", raw, shift,
                         (unsigned long long)per_frame);
                }
                e->feedback_shift = shift;
                e->feedback_shift_known = 1;
                e->feedback_shift_logged = 1;
                break;
            }
        }
        if (!e->feedback_shift_known) return;
    }
    uint64_t v = e->feedback_shift < 0 ? raw >> -e->feedback_shift : (uint64_t)raw << e->feedback_shift;
    // A DAC's clock is off its nominal rate by far less than an eighth: anything further is not its rate.
    if (v < per_frame - per_frame / 8 || v > per_frame + per_frame / 8) {
        e->feedback_shift_known = 0;
        return;
    }
    // Per bus (micro)frame to per data packet.
    atomic_store(&e->frames_q16, (uint32_t)(v * (uint64_t)e->data_interval_frames));
}

static void *stream(void *arg) {
    Engine *e = arg;
    for (int i = 0; i < DATA_URBS; i++) {
        fill(e, &e->data[i]);
        if (submit(e, &e->data[i].urb, &e->data[i].in_flight) < 0) break;
    }
    if (e->ep_feedback) {
        for (int i = 0; i < FEEDBACK_URBS; i++) submit_feedback(e, &e->feedback[i]);
    }
    while (e->pending > 0) {
        struct usbdevfs_urb *urb = NULL;
        if (ioctl(e->fd, USBDEVFS_REAPURB, &urb) < 0) {
            if (errno == EINTR) continue;
            atomic_store(&e->error, errno);
            LOGW("reap failed: %s", strerror(errno));
            break;
        }
        e->pending--;
        int running = atomic_load(&e->running);
        if (urb->endpoint == e->ep_feedback && e->ep_feedback) {
            FeedbackUrb *f = urb->usercontext;
            f->in_flight = 0;
            if (urb->status == 0 && f->packets[0].status == 0) on_feedback(e, f->buffer, (int)f->packets[0].actual_length);
            if (running) submit_feedback(e, f);
            continue;
        }
        DataUrb *d = urb->usercontext;
        d->in_flight = 0;
        if (urb->status == -ENODEV || urb->status == -ESHUTDOWN) {
            atomic_store(&e->error, ENODEV);
            running = 0;
        }
        pthread_mutex_lock(&e->lock);
        if (d->generation == e->generation) {
            atomic_fetch_add(&e->played, (uint64_t)d->real_frames);
            atomic_store(&e->played_at_ns, now_ns());
        }
        pthread_mutex_unlock(&e->lock);
        if (!running) continue;
        fill(e, d);
        atomic_store(&e->next_real, d->real_frames);
        submit(e, &d->urb, &d->in_flight);
    }
    return NULL;
}

JNIEXPORT jint JNICALL JNI_FN(nativeSpeed)(JNIEnv *env, jclass cls, jint fd) {
    (void)env;
    (void)cls;
    int speed = ioctl(fd, USBDEVFS_GET_SPEED);
    return speed < 0 ? -errno : speed;
}

JNIEXPORT jlong JNICALL JNI_FN(nativeOpen)(JNIEnv *env, jclass cls, jint fd, jint epOut, jint dataInterval,
                                           jint maxPacket, jint epFeedback, jint feedbackMaxPacket,
                                           jint feedbackInterval, jboolean highSpeed, jint rate, jint subslot,
                                           jint dacChannels, jintArray channelMap) {
    (void)cls;
    // A map for each of the DAC's channels, or none on a stereo setting.
    jsize mapLength = channelMap ? (*env)->GetArrayLength(env, channelMap) : 0;
    if (dacChannels < 1 || dacChannels > MAX_DAC_CHANNELS || subslot < 2 || subslot > 4) return 0;
    if (channelMap ? mapLength != dacChannels : dacChannels != 2) return 0;
    Engine *e = calloc(1, sizeof(Engine));
    if (!e) return 0;
    e->channels = dacChannels;
    if (channelMap) {
        e->mapped = 1;
        (*env)->GetIntArrayRegion(env, channelMap, 0, mapLength, e->map);
    }
    // Its own descriptor: the connection may be closed (DAC unplugged, output turned off) while this still runs.
    e->fd = dup(fd);
    if (e->fd < 0) {
        free(e);
        return 0;
    }
    e->ep_out = (unsigned char)epOut;
    e->ep_feedback = (unsigned char)epFeedback;
    e->high_speed = highSpeed;
    e->rate = rate;
    e->subslot = subslot;
    e->max_packet = maxPacket;
    // bInterval is 2^(n-1) (micro)frames for isochronous endpoints on both speeds.
    e->data_interval_frames = 1 << (dataInterval > 0 ? dataInterval - 1 : 0);
    e->feedback_interval_frames = 1 << (feedbackInterval > 0 ? feedbackInterval - 1 : 0);
    e->packet_micros = (highSpeed ? 125 : 1000) * e->data_interval_frames;
    e->packets_per_urb = URB_MICROS / e->packet_micros;
    if (e->packets_per_urb < 1) e->packets_per_urb = 1;
    if (e->packets_per_urb > MAX_PACKETS) e->packets_per_urb = MAX_PACKETS;
    e->feedback_max_packet = feedbackMaxPacket > 0 && feedbackMaxPacket <= 8 ? feedbackMaxPacket : 4;
    e->nominal_q16 = (uint32_t)(((uint64_t)rate << 16) * (uint64_t)e->packet_micros / 1000000ULL);
    atomic_store(&e->frames_q16, e->nominal_q16);
    atomic_store(&e->gain, 1.0f);
    e->ring_frames = (uint64_t)rate * RING_MILLIS / 1000;
    e->ring = calloc(e->ring_frames * (uint64_t)e->channels, sizeof(int32_t));
    // One packet's samples: at most what its largest size holds
    e->scratch = calloc((size_t)maxPacket / (size_t)subslot + 1, sizeof(int32_t));
    int allocated = e->ring != NULL && e->scratch != NULL;
    for (int i = 0; i < DATA_URBS; i++) {
        e->data[i].buffer = calloc((size_t)e->packets_per_urb, (size_t)maxPacket);
        if (!e->data[i].buffer) allocated = 0;
    }
    pthread_mutex_init(&e->lock, NULL);
    atomic_store(&e->running, 1);
    LOGI("open: %d Hz, %d ch%s, %d-byte subslot, endpoint 0x%02x (%d us packets, %d per URB, max %d bytes), "
         "feedback 0x%02x",
         rate, e->channels, e->mapped ? " mapped" : "", subslot, e->ep_out, e->packet_micros, e->packets_per_urb,
         maxPacket, e->ep_feedback);
    if (!allocated || pthread_create(&e->thread, NULL, stream, e) != 0) {
        for (int i = 0; i < DATA_URBS; i++) free(e->data[i].buffer);
        pthread_mutex_destroy(&e->lock);
        close(e->fd);
        free(e->ring);
        free(e->scratch);
        free(e);
        return 0;
    }
    return (jlong)(intptr_t)e;
}

static inline int32_t from_float(float f, float gain) {
    double v = (double)f * gain * 2147483648.0;
    if (v >= 2147483647.0) return INT32_MAX;
    if (v <= -2147483648.0) return INT32_MIN;
    return (int32_t)lrint(v);
}

static inline int32_t scaled(int32_t s, float gain) {
    if (gain == 1.0f) return s; // bit-exact
    double v = (double)s * gain;
    if (v >= 2147483647.0) return INT32_MAX;
    if (v <= -2147483648.0) return INT32_MIN;
    return (int32_t)lrint(v);
}

static inline int32_t sample_at(const uint8_t *p, int encoding, int index) {
    switch (encoding) {
    case ENC_PCM_16: {
        const uint8_t *s = p + 2 * index;
        return (int32_t)((uint32_t)s[0] << 16 | (uint32_t)s[1] << 24);
    }
    case ENC_PCM_24: {
        const uint8_t *s = p + 3 * index;
        return (int32_t)((uint32_t)s[0] << 8 | (uint32_t)s[1] << 16 | (uint32_t)s[2] << 24);
    }
    case ENC_PCM_32: {
        int32_t v;
        memcpy(&v, p + 4 * index, 4);
        return v;
    }
    default:
        return 0;
    }
}

// Stereo from up to eight channels in Android's order (FL FR FC LFE BL BR SL SR, with 3-7 channel layouts the same
// prefix): centre and surrounds at -3 dB, LFE left out, and the sum scaled so it cannot clip.
static void downmix(const float *in, int channels, float *l, float *r) {
    const float k = 0.70710678f;
    float fl = in[0], fr = in[1], c = 0, sl = 0, sr = 0;
    int surround_pairs = 0;
    switch (channels) {
    case 3: c = in[2]; break;
    case 4: sl = in[2]; sr = in[3]; surround_pairs = 1; break;
    case 5: c = in[2]; sl = in[3]; sr = in[4]; surround_pairs = 1; break;
    case 6: c = in[2]; sl = in[4]; sr = in[5]; surround_pairs = 1; break;
    case 7: c = in[2]; sl = in[5] + k * in[4]; sr = in[6] + k * in[4]; surround_pairs = 1; break;
    default: c = in[2]; sl = in[4] + in[6]; sr = in[5] + in[7]; surround_pairs = 2; break;
    }
    float norm = 1.0f / (1.0f + (channels == 4 ? 0 : k) + k * (float)surround_pairs);
    *l = (fl + k * c + k * sl) * norm;
    *r = (fr + k * c + k * sr) * norm;
}

// Converts and queues what fits; returns the bytes taken.
JNIEXPORT jint JNICALL JNI_FN(nativeWrite)(JNIEnv *env, jclass cls, jlong handle, jobject buffer, jint offset,
                                           jint size, jint encoding, jint channels) {
    (void)cls;
    Engine *e = (Engine *)(intptr_t)handle;
    const uint8_t *base = (*env)->GetDirectBufferAddress(env, buffer);
    if (!base || channels < 1 || channels > 8) return -1;
    base += offset;
    int bytes_per_sample = encoding == ENC_PCM_16 ? 2 : encoding == ENC_PCM_24 ? 3 : 4;
    int frame_bytes = bytes_per_sample * channels;
    int frames = size / frame_bytes;
    float gain = atomic_load(&e->gain);

    pthread_mutex_lock(&e->lock);
    uint64_t space = e->ring_frames - (e->written - e->read);
    if ((uint64_t)frames > space) frames = (int)space;
    if (e->mapped) {
        // Each of the DAC's channels from the channel the map puts there: as written, or silence
        int ch = e->channels;
        for (int i = 0; i < frames; i++) {
            const uint8_t *frame = base + (size_t)i * frame_bytes;
            int32_t *out = e->ring + (size_t)ch * ((e->written + i) % e->ring_frames);
            for (int c = 0; c < ch; c++) {
                int source = e->map[c];
                if (source < 0 || source >= channels) {
                    out[c] = 0;
                } else if (encoding == ENC_PCM_FLOAT) {
                    float f;
                    memcpy(&f, frame + 4 * source, 4);
                    out[c] = from_float(f, gain);
                } else {
                    out[c] = scaled(sample_at(frame, encoding, source), gain);
                }
            }
        }
        e->written += frames;
        pthread_mutex_unlock(&e->lock);
        return frames * frame_bytes;
    }
    for (int i = 0; i < frames; i++) {
        const uint8_t *frame = base + (size_t)i * frame_bytes;
        int32_t l, r;
        if (channels <= 2) {
            if (encoding == ENC_PCM_FLOAT) {
                float fl, fr;
                memcpy(&fl, frame, 4);
                if (channels == 2) memcpy(&fr, frame + 4, 4); else fr = fl;
                l = from_float(fl, gain);
                r = from_float(fr, gain);
            } else {
                l = scaled(sample_at(frame, encoding, 0), gain);
                r = channels == 2 ? scaled(sample_at(frame, encoding, 1), gain) : l;
            }
        } else {
            float in[8], fl, fr;
            for (int c = 0; c < channels; c++) {
                if (encoding == ENC_PCM_FLOAT) memcpy(&in[c], frame + 4 * c, 4);
                else in[c] = (float)sample_at(frame, encoding, c) / 2147483648.0f;
            }
            downmix(in, channels, &fl, &fr);
            l = from_float(fl, gain);
            r = from_float(fr, gain);
        }
        uint64_t at = (e->written + i) % e->ring_frames;
        e->ring[2 * at] = l;
        e->ring[2 * at + 1] = r;
    }
    e->written += frames;
    pthread_mutex_unlock(&e->lock);
    return frames * frame_bytes;
}

JNIEXPORT void JNICALL JNI_FN(nativeSetPlaying)(JNIEnv *env, jclass cls, jlong handle, jboolean playing) {
    (void)env;
    (void)cls;
    Engine *e = (Engine *)(intptr_t)handle;
    if (playing && !atomic_load(&e->playing)) atomic_store(&e->played_at_ns, now_ns());
    atomic_store(&e->playing, playing ? 1 : 0);
}

JNIEXPORT void JNICALL JNI_FN(nativeFlush)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    Engine *e = (Engine *)(intptr_t)handle;
    pthread_mutex_lock(&e->lock);
    e->read = e->written = 0;
    e->generation++;
    atomic_store(&e->played, 0);
    atomic_store(&e->next_real, 0);
    pthread_mutex_unlock(&e->lock);
}

// Frames played: those of completed URBs, plus the time since the last completed, up to the next URB's frames.
JNIEXPORT jlong JNICALL JNI_FN(nativePlayedFrames)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    Engine *e = (Engine *)(intptr_t)handle;
    uint64_t played = atomic_load(&e->played);
    if (!atomic_load(&e->playing)) return (jlong)played;
    int64_t elapsed = now_ns() - atomic_load(&e->played_at_ns);
    int64_t ahead = elapsed > 0 ? elapsed * e->rate / 1000000000LL : 0;
    int next = atomic_load(&e->next_real);
    if (ahead > next) ahead = next;
    return (jlong)(played + (uint64_t)ahead);
}

// Frames queued and not yet played: the ring and the URBs in flight.
JNIEXPORT jlong JNICALL JNI_FN(nativePendingFrames)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    Engine *e = (Engine *)(intptr_t)handle;
    pthread_mutex_lock(&e->lock);
    uint64_t pending = e->written - atomic_load(&e->played);
    pthread_mutex_unlock(&e->lock);
    return (jlong)pending;
}

JNIEXPORT jlong JNICALL JNI_FN(nativeCapacityFrames)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    return (jlong)((Engine *)(intptr_t)handle)->ring_frames;
}

JNIEXPORT void JNICALL JNI_FN(nativeSetGain)(JNIEnv *env, jclass cls, jlong handle, jfloat gain) {
    (void)env;
    (void)cls;
    atomic_store(&((Engine *)(intptr_t)handle)->gain, gain);
}

JNIEXPORT jint JNICALL JNI_FN(nativeTakeUnderruns)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    return atomic_exchange(&((Engine *)(intptr_t)handle)->underruns, 0);
}

JNIEXPORT jint JNICALL JNI_FN(nativeError)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    return atomic_load(&((Engine *)(intptr_t)handle)->error);
}

// The DAC's rate as its feedback reports it, in Hz (the nominal rate without feedback).
JNIEXPORT jdouble JNICALL JNI_FN(nativeMeasuredRate)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    Engine *e = (Engine *)(intptr_t)handle;
    return (double)atomic_load(&e->frames_q16) / 65536.0 * 1000000.0 / e->packet_micros;
}

JNIEXPORT void JNICALL JNI_FN(nativeClose)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    Engine *e = (Engine *)(intptr_t)handle;
    atomic_store(&e->running, 0);
    // Cancel what is in flight; the thread reaps the cancelled URBs and ends.
    for (int i = 0; i < DATA_URBS; i++) {
        if (e->data[i].in_flight) ioctl(e->fd, USBDEVFS_DISCARDURB, &e->data[i].urb);
    }
    for (int i = 0; i < FEEDBACK_URBS; i++) {
        if (e->feedback[i].in_flight) ioctl(e->fd, USBDEVFS_DISCARDURB, &e->feedback[i].urb);
    }
    pthread_join(e->thread, NULL);
    close(e->fd);
    for (int i = 0; i < DATA_URBS; i++) free(e->data[i].buffer);
    pthread_mutex_destroy(&e->lock);
    free(e->ring);
    free(e->scratch);
    free(e);
}
