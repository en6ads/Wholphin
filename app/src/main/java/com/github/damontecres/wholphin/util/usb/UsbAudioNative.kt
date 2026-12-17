// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util.usb

import timber.log.Timber
import java.nio.ByteBuffer

/**
 * The direct USB audio engine (native/usb-audio/usb_audio_jni.c): streams PCM to a USB DAC through usbfs, past
 * Android's audio. Only in builds made with its library (scripts/build-firetv-usb-audio.sh); without it the player
 * plays through Android's audio as before.
 */
@Suppress("TooManyFunctions") // one per call into the engine
object UsbAudioNative {
    val isAvailable: Boolean by lazy {
        try {
            System.loadLibrary("usb_audio_jni")
            true
        } catch (e: UnsatisfiedLinkError) {
            Timber.i("Direct USB audio is not in this build (%s)", e.message)
            false
        }
    }

    /** The usbfs speed of the device behind [fd]: 1 low, 2 full, 3 high, 5 super and up; negative when unknown. */
    @JvmStatic
    external fun nativeSpeed(fd: Int): Int

    /**
     * Starts streaming silence to [endpoint], [dacChannels] channels a frame; 0 when it could not start. The PCM
     * written then has [sourceChannels] channels (1 to 8); [mix] gives each of the DAC's channels from them, row by row
     * ([UsbMix]): a row with a single weight of 1 passes that channel on as it is (bit for bit at full volume), one of
     * zeros is silence, others mix. [limit]: a mix can pass full scale, so mixed channels are softly limited.
     */
    @Suppress("LongParameterList")
    @JvmStatic
    external fun nativeOpen(
        fd: Int,
        endpoint: Int,
        interval: Int,
        maxPacket: Int,
        feedbackEndpoint: Int,
        feedbackMaxPacket: Int,
        feedbackInterval: Int,
        highSpeed: Boolean,
        sampleRate: Int,
        subslotBytes: Int,
        dacChannels: Int,
        sourceChannels: Int,
        mix: FloatArray,
        limit: Boolean,
    ): Long

    /** Queues what fits of [size] bytes of PCM in media3's [encoding]; returns the bytes taken, or -1. */
    @Suppress("LongParameterList")
    @JvmStatic
    external fun nativeWrite(
        handle: Long,
        buffer: ByteBuffer,
        offset: Int,
        size: Int,
        encoding: Int,
        channels: Int,
    ): Int

    @JvmStatic
    external fun nativeSetPlaying(
        handle: Long,
        playing: Boolean,
    )

    @JvmStatic
    external fun nativeFlush(handle: Long)

    @JvmStatic
    external fun nativePlayedFrames(handle: Long): Long

    @JvmStatic
    external fun nativePendingFrames(handle: Long): Long

    @JvmStatic
    external fun nativeCapacityFrames(handle: Long): Long

    @JvmStatic
    external fun nativeSetGain(
        handle: Long,
        gain: Float,
    )

    @JvmStatic
    external fun nativeTakeUnderruns(handle: Long): Int

    /** The errno that stopped the stream (19, ENODEV, when the DAC was unplugged), or 0. */
    @JvmStatic
    external fun nativeError(handle: Long): Int

    @JvmStatic
    external fun nativeMeasuredRate(handle: Long): Double

    @JvmStatic
    external fun nativeClose(handle: Long)
}
