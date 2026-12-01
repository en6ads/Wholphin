// SPDX-License-Identifier: GPL-2.0-or-later
/* JNI bridge of the Blu-ray 3D (MVC) player core for Mvc3dNative (util/Mvc3d.kt). */
#include <android/log.h>
#include <jni.h>
#include <stdint.h>

#include "mvc3d_player.h"

#define FN(name) Java_com_github_damontecres_wholphin_util_Mvc3dNative_##name

static void log_line(void *ctx, const char *line)
{
	(void)ctx;
	__android_log_print(ANDROID_LOG_INFO, "WholphinMvc3d", "%s", line);
}

static mvc3d_player *P(jlong handle)
{
	return (mvc3d_player *)(intptr_t)handle;
}

/* a direct buffer's bytes from offset, NULL if not direct or out of range */
static const uint8_t *bytes(JNIEnv *env, jobject buffer, jint offset, jint size)
{
	uint8_t *b = buffer ? (*env)->GetDirectBufferAddress(env, buffer) : NULL;
	jlong cap = b ? (*env)->GetDirectBufferCapacity(env, buffer) : -1;

	if (!b || offset < 0 || size < 0 || (jlong)offset + size > cap)
		return NULL;
	return b + offset;
}

JNIEXPORT jboolean JNICALL FN(nativeAvailable)(JNIEnv *env, jobject thiz)
{
	(void)env;
	(void)thiz;
	return mvc3d_player_available() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL FN(nativeOpen)(JNIEnv *env, jobject thiz, jint width, jint height, jint vsCompUs)
{
	(void)env;
	(void)thiz;
	return (jlong)(intptr_t)mvc3d_player_open(width, height, vsCompUs, log_line, NULL);
}

JNIEXPORT jboolean JNICALL FN(nativeUi3d)(JNIEnv *env, jobject thiz, jlong handle)
{
	(void)env;
	(void)thiz;
	return handle && mvc3d_player_ui3d(P(handle)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL FN(nativeEyes)(JNIEnv *env, jobject thiz, jlong handle, jboolean rightFirst)
{
	(void)env;
	(void)thiz;
	return handle && mvc3d_player_eyes(P(handle), rightFirst == JNI_TRUE) == 0 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL FN(nativeConfig)(JNIEnv *env, jobject thiz, jlong handle, jobject buffer, jint offset,
					    jint size)
{
	const uint8_t *b = bytes(env, buffer, offset, size);

	(void)thiz;
	if (!handle || !b)
		return JNI_FALSE;
	mvc3d_player_config(P(handle), b, (size_t)size);
	return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL FN(nativeAu)(JNIEnv *env, jobject thiz, jlong handle, jobject buffer, jint offset,
					jint size, jlong ptsUs)
{
	const uint8_t *b = bytes(env, buffer, offset, size);

	(void)thiz;
	if (!handle || !b)
		return JNI_FALSE;
	return mvc3d_player_au(P(handle), b, (size_t)size, ptsUs) == 0 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL FN(nativeRender)(JNIEnv *env, jobject thiz, jlong handle, jlong ptsUs, jlong releaseNs)
{
	(void)env;
	(void)thiz;
	if (handle)
		mvc3d_player_render(P(handle), ptsUs, releaseNs);
}

JNIEXPORT void JNICALL FN(nativeDrop)(JNIEnv *env, jobject thiz, jlong handle, jlong ptsUs)
{
	(void)env;
	(void)thiz;
	if (handle)
		mvc3d_player_drop(P(handle), ptsUs);
}

JNIEXPORT void JNICALL FN(nativeFlush)(JNIEnv *env, jobject thiz, jlong handle)
{
	(void)env;
	(void)thiz;
	if (handle)
		mvc3d_player_flush(P(handle));
}

JNIEXPORT jstring JNICALL FN(nativeClose)(JNIEnv *env, jobject thiz, jlong handle)
{
	char stats[200] = "";

	(void)thiz;
	if (handle)
		mvc3d_player_close(P(handle), stats, sizeof(stats));
	return (*env)->NewStringUTF(env, stats);
}
