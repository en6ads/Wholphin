// SPDX-License-Identifier: GPL-2.0-or-later
// Decodes one key frame, HEVC with FFmpeg or AV1 with dav1d, and measures how high its colour sits.
#include "chroma_height.h"

#include <dav1d/dav1d.h>
#include <jni.h>
#include <libavcodec/avcodec.h>

enum { THREADS = 2 };

// A decoded 4:2:0 picture. Strides count bytes. 8-bit pictures are brought to the scale of 10 bits.
static int measure(void *const planes[3], const ptrdiff_t strides[2], int width, int height, int bits, float curve[CHROMA_HEIGHTS]) {
    struct chroma_picture picture = {.width = width, .height = height};
    if (width <= 0 || height <= 0) return -1;
    if (bits == 10) {
        picture.luma = planes[0];
        picture.cb = planes[1];
        picture.cr = planes[2];
        picture.luma_stride = strides[0] / 2;
        picture.chroma_stride = strides[1] / 2;
        return chroma_height_curve(&picture, curve);
    }
    if (bits != 8) return -1;
    size_t across = (size_t) (width + 1) / 2, down = (size_t) (height + 1) / 2;
    uint16_t *samples = av_malloc_array(6 * across, down * sizeof(*samples)), *to = samples;
    if (!samples) return -1;
    for (int plane = 0; plane < 3; plane++) {
        size_t columns = plane ? across : 2 * across, lines = plane ? down : 2 * down;
        size_t given = plane ? across : (size_t) width, last = plane ? down : (size_t) height;
        for (size_t y = 0; y < lines; y++, to += columns) {
            const uint8_t *from = (const uint8_t *) planes[plane] + (ptrdiff_t) (y < last ? y : last - 1) * strides[plane > 0];
            for (size_t x = 0; x < columns; x++) to[x] = (uint16_t) (from[x < given ? x : given - 1] * 4);
        }
    }
    picture.luma = samples;
    picture.cb = samples + 4 * across * down;
    picture.cr = picture.cb + across * down;
    picture.luma_stride = (ptrdiff_t) (2 * across);
    picture.chroma_stride = (ptrdiff_t) across;
    int blocks = chroma_height_curve(&picture, curve);
    av_free(samples);
    return blocks;
}

// The buffer has AV_INPUT_BUFFER_PADDING_SIZE bytes of zeros behind it.
static int hevc(uint8_t *data, int size, float curve[CHROMA_HEIGHTS]) {
    const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_HEVC);
    AVCodecContext *context = codec ? avcodec_alloc_context3(codec) : NULL;
    AVPacket *packet = av_packet_alloc();
    AVFrame *frame = av_frame_alloc();
    int blocks = -1;
    if (context && packet && frame) {
        packet->data = data;
        packet->size = size;
        packet->flags |= AV_PKT_FLAG_KEY;
        context->thread_count = THREADS;
        context->thread_type = FF_THREAD_SLICE;
        // The empty packet makes the decoder hand over the picture without waiting for more.
        if (avcodec_open2(context, codec, NULL) >= 0 && avcodec_send_packet(context, packet) >= 0 &&
            avcodec_send_packet(context, NULL) >= 0 && avcodec_receive_frame(context, frame) >= 0 &&
            !(frame->flags & AV_FRAME_FLAG_CORRUPT) && !frame->decode_error_flags) {
            int bits = frame->format == AV_PIX_FMT_YUV420P10 ? 10 : frame->format == AV_PIX_FMT_YUV420P || frame->format == AV_PIX_FMT_YUVJ420P ? 8 : 0;
            void *const planes[3] = {frame->data[0], frame->data[1], frame->data[2]};
            const ptrdiff_t strides[2] = {frame->linesize[0], frame->linesize[1]};
            blocks = measure(planes, strides, frame->width, frame->height, bits, curve);
        }
    }
    av_frame_free(&frame);
    av_packet_free(&packet);
    avcodec_free_context(&context);
    return blocks;
}

static void nothing_to_free(const uint8_t *data, void *cookie) {
    (void) data;
    (void) cookie;
}

static int av1(const uint8_t *bytes, size_t size, float curve[CHROMA_HEIGHTS]) {
    Dav1dSettings settings;
    dav1d_default_settings(&settings);
    settings.n_threads = THREADS;
    settings.max_frame_delay = 1;
    settings.apply_grain = 0;  // Film grain is added after decoding and says nothing about the film.
    settings.frame_size_limit = 8192 * 8192;
    settings.logger.callback = NULL;
    Dav1dContext *context = NULL;
    Dav1dData data = {0};
    Dav1dPicture picture = {0};
    int blocks = -1;
    if (dav1d_open(&context, &settings) < 0) return -1;
    if (dav1d_data_wrap(&data, bytes, size, nothing_to_free, NULL) >= 0) {
        int sent = 0, got = DAV1D_ERR(EAGAIN);
        while (got == DAV1D_ERR(EAGAIN) && data.sz > 0) {
            sent = dav1d_send_data(context, &data);
            if (sent < 0 && sent != DAV1D_ERR(EAGAIN)) break;
            got = dav1d_get_picture(context, &picture);
        }
        if (got == DAV1D_ERR(EAGAIN) && sent >= 0) got = dav1d_get_picture(context, &picture);
        if (got >= 0) {
            blocks = measure(picture.data, picture.stride, picture.p.w, picture.p.h, picture.p.layout == DAV1D_PIXEL_LAYOUT_I420 ? picture.p.bpc : 0, curve);
            dav1d_picture_unref(&picture);
        }
        dav1d_data_unref(&data);
    }
    dav1d_close(&context);
    return blocks;
}

JNIEXPORT jint JNICALL Java_com_github_damontecres_wholphin_util_ChromaHeightDecoder_nativeCurve(
        JNIEnv *env, jclass type, jboolean is_av1, jbyteArray header, jbyteArray data, jfloatArray out) {
    (void) type;
    if (!header || !data || !out || (*env)->GetArrayLength(env, out) != CHROMA_HEIGHTS) return -1;
    jsize first = (*env)->GetArrayLength(env, header), second = (*env)->GetArrayLength(env, data);
    if (first > 1 << 20 || second > 64 << 20 || first + second == 0) return -1;
    uint8_t *bytes = av_mallocz((size_t) first + second + AV_INPUT_BUFFER_PADDING_SIZE);
    if (!bytes) return -1;
    (*env)->GetByteArrayRegion(env, header, 0, first, (jbyte *) bytes);
    (*env)->GetByteArrayRegion(env, data, 0, second, (jbyte *) bytes + first);
    float curve[CHROMA_HEIGHTS];
    int blocks = is_av1 ? av1(bytes, (size_t) first + second, curve) : hevc(bytes, first + second, curve);
    av_free(bytes);
    if (blocks > 0) (*env)->SetFloatArrayRegion(env, out, 0, CHROMA_HEIGHTS, curve);
    return blocks;
}

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void) vm;
    (void) reserved;
    av_log_set_level(AV_LOG_QUIET);
    return JNI_VERSION_1_6;
}
