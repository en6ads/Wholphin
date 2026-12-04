// SPDX-License-Identifier: GPL-2.0-or-later
@file:OptIn(UnstableApi::class)

package com.github.damontecres.wholphin.util.omniphony

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.github.damontecres.wholphin.util.usb.UsbDirect
import timber.log.Timber
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Renders the PCM the player decoded itself (AAC, FLAC, AC-3 and the rest, and the object formats with the objects
 * setting off) binaurally on headphones, through Omniphony's PCM bridge: each channel a virtual speaker where its
 * label puts it, as T5 does for what Kodi decodes. The sink behind gets stereo float with the same timing.
 *
 * Not an AudioProcessor: DefaultAudioSink runs those only on 16-bit PCM when float output is on, as on the Cube,
 * and FFmpeg decodes to float there. Passthrough, the object renderer's own output ([objectRendererActive]) and
 * everything while headphones are not connected go to the sink behind unchanged. It renders with [OmniphonyLive]'s
 * settings: when the player's menu changes them, the session starts again with them where the old one stopped.
 */
class OmniphonyPcmSink(
    sink: AudioSink,
    private val context: Context,
    /** The USB DAC the player holds, if any: it counts as headphones until it is unplugged. */
    private val usbDirect: UsbDirect?,
) : ForwardingAudioSink(sink) {
    /** Set by [OmniphonyAudioRenderer] while it plays: its output is rendered already. */
    @Volatile
    var objectRendererActive = false

    private var handle = 0L
    private var input: Format? = null

    /** The settings the session renders with (or was last asked to). */
    private var sessionSettings = OmniphonyLive.settings
    private var mapping: IntArray? = null
    private var sendHeader = true
    private var staging: ByteBuffer = ByteBuffer.allocateDirect(0)
    private var output: ByteBuffer = ByteBuffer.allocateDirect(INITIAL_OUTPUT_BYTES).order(ByteOrder.nativeOrder())
    private var pending: ByteBuffer? = null
    private var pendingFrames = 0
    private val result = LongArray(2)

    // Headphones connected or removed, or binaural rendering turned on or off in the player's menu: the next buffer
    // configures again, so PCM already playing follows.
    private var lastConfig: AudioSink.AudioSinkConfig? = null
    private var binauralChecked = OmniphonyLive.settings.binauralOnHeadphones

    @Volatile
    private var routeChanged = false

    // A buffer passed on as it came that the sink behind has not taken whole: DefaultAudioSink must be offered it
    // again, unchanged, so the path changes only once it is taken.
    private var passingOn = false
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val deviceCallback =
        object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                routeChanged = true
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                routeChanged = true
            }
        }

    // The DAC the player holds, unplugged: Android heard it go when it was taken, so only UsbDirect tells
    private val dacChanged: () -> Unit = { routeChanged = true }

    init {
        audioManager?.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
        usbDirect?.addDacListener(dacChanged)
    }

    // The output's timeline: the first rendered frame's time, and the frames passed on since.
    private var firstOutputUs = C.TIME_UNSET
    private var framesOut = 0L

    // Described when the audio starts and then once a second while it changes, for the log and the player's menu.
    private var framesSinceDescribed = Long.MAX_VALUE
    private var description: String? = null

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        val format = audioSinkConfig.format
        lastConfig = audioSinkConfig
        release(handle)
        handle = 0L
        input = null
        sessionSettings = OmniphonyLive.settings
        if (wanted(format)) {
            val channels = format.channelCount
            handle = start(format, sessionSettings)
            if (handle == 0L) {
                Timber.w("Omniphony: no PCM session for %d ch at %d Hz; playing it as before", channels, format.sampleRate)
            } else {
                input = format
                mapping = audioSinkConfig.outputChannelMapping?.toArray()
                resetTimeline()
                framesSinceDescribed = Long.MAX_VALUE
                Timber.i("Omniphony: %d ch PCM (%s) at %d Hz -> binaural", channels, encodingName(format.pcmEncoding), format.sampleRate)
                val stereo =
                    Format
                        .Builder()
                        .setSampleMimeType(MimeTypes.AUDIO_RAW)
                        .setPcmEncoding(C.ENCODING_PCM_FLOAT)
                        .setChannelCount(OmniphonyNative.nativeChannelCount(handle))
                        .setSampleRate(format.sampleRate)
                        .build()
                super.configure(
                    AudioSink.AudioSinkConfig
                        .Builder(stereo)
                        .setTimeline(audioSinkConfig.timeline)
                        .setMediaPeriodId(audioSinkConfig.mediaPeriodId)
                        .build(),
                )
                return
            }
        }
        super.configure(audioSinkConfig)
    }

    private fun start(
        format: Format,
        settings: OmniphonySettings,
    ): Long {
        val config = OmniphonyOutput.prepare(context, settings, format.channelCount)
        return OmniphonyNative.nativeCreate(OmniphonyNative.bridgeFor(null), "pcm", format.sampleRate, config)
    }

    /**
     * The settings changed while a session renders: it starts again with them (the old settings again if they do not
     * start), going on in the output's timeline where the old one stopped.
     */
    private fun restart(
        format: Format,
        wanted: OmniphonySettings,
    ) {
        val previous = sessionSettings
        sessionSettings = wanted
        release(handle)
        handle = start(format, wanted)
        if (handle == 0L) {
            Timber.w("Omniphony: no PCM session with the new settings; back to the previous ones")
            handle = start(format, previous)
        }
        if (handle == 0L) {
            // Not even those: the audio plays as it was decoded, as when a session does not start at all
            input = null
            lastConfig?.let { configure(it) }
            return
        }
        sendHeader = true
        framesSinceDescribed = Long.MAX_VALUE
    }

    private fun wanted(format: Format): Boolean =
        OmniphonyLive.settings.binauralOnHeadphones &&
            !objectRendererActive &&
            format.sampleMimeType == MimeTypes.AUDIO_RAW &&
            format.pcmEncoding in ENCODINGS &&
            format.channelCount in 1..LABELS.size &&
            format.sampleRate > 0 &&
            OmniphonyNative.isAvailable(context) &&
            OmniphonyOutput.headphonesConnected(context)

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        val settings = OmniphonyLive.settings
        if ((routeChanged || settings.binauralOnHeadphones != binauralChecked) && pending == null && !passingOn) {
            routeChanged = false
            binauralChecked = settings.binauralOnHeadphones
            val config = lastConfig
            if (config != null && wanted(config.format) != (input != null)) configure(config)
        }
        val format = input ?: return passOn(buffer, presentationTimeUs, encodedAccessUnitCount)
        // What was rendered last goes first; until the sink takes it all, this buffer waits.
        if (!drainPending()) return false
        if (settings != sessionSettings) {
            val channels = format.channelCount
            if (settings.yaml(channels) == sessionSettings.yaml(channels)) sessionSettings = settings else restart(format, settings)
            if (input == null) return passOn(buffer, presentationTimeUs, encodedAccessUnitCount)
        }
        if (!buffer.hasRemaining()) return true

        val staged = stage(buffer, format)
        while (true) {
            output.clear()
            val status =
                OmniphonyNative.nativeProcess(handle, staged, 0, staged.limit(), presentationTimeUs, output, result)
            when {
                status > 0 -> {
                    output = ByteBuffer.allocateDirect(output.capacity() * 2).order(ByteOrder.nativeOrder())
                }

                status < 0 -> {
                    Timber.w("Omniphony: PCM render failed (%d); dropping %d bytes", status, buffer.remaining())
                    buffer.position(buffer.limit())
                    return true
                }

                else -> {
                    break
                }
            }
        }
        buffer.position(buffer.limit())
        val frames = result[0].toInt()
        if (frames > 0) {
            if (firstOutputUs == C.TIME_UNSET) {
                val latency = OmniphonyNative.nativeLatencySamples(handle).takeIf { it <= format.sampleRate } ?: 0L
                firstOutputUs = result[1] - latency * MICROS_PER_SECOND / format.sampleRate
            }
            describe(frames, format.sampleRate)
            output.position(0)
            output.limit(frames * OUTPUT_CHANNELS * Float.SIZE_BYTES)
            pending = output
            pendingFrames = frames
            drainPending()
        }
        return true
    }

    /** Passes [buffer] on as it came (passthrough, or PCM not rendered here); false while the sink behind is full. */
    private fun passOn(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount).also { passingOn = !it }

    /** Passes on what was rendered; false while the sink behind is still full. */
    private fun drainPending(): Boolean {
        val rendered = pending ?: return true
        val format = checkNotNull(input)
        val timeUs = firstOutputUs + framesOut * MICROS_PER_SECOND / format.sampleRate
        if (!super.handleBuffer(rendered, timeUs, 1)) return false
        // Taken whole: the next render may write over it.
        framesOut += pendingFrames
        pending = null
        return true
    }

    /**
     * The input as OPCM for the bridge: the header at the start of a stream, then the samples as float, channels in
     * the order the sink's channel mapping asks for.
     */
    private fun stage(
        buffer: ByteBuffer,
        format: Format,
    ): ByteBuffer {
        val channels = format.channelCount
        val inBytes = sampleBytes(format.pcmEncoding)
        val frames = buffer.remaining() / (inBytes * channels)
        val header = if (sendHeader) HEADER_BYTES + channels else 0
        val needed = header + frames * channels * Float.SIZE_BYTES
        if (staging.capacity() < needed) staging = ByteBuffer.allocateDirect(needed * 2).order(ByteOrder.LITTLE_ENDIAN)
        staging.clear()
        if (sendHeader) {
            staging.put("OPCM".toByteArray(Charsets.US_ASCII))
            staging.putShort(1) // version
            staging.putShort(channels.toShort())
            staging.putInt(format.sampleRate)
            staging.put(1) // 32-bit float samples
            staging.put(0)
            for (label in LABELS[channels - 1]) staging.put(label.toByte())
            sendHeader = false
        }
        val source = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val start = source.position()
        val map = mapping
        for (f in 0 until frames) {
            val frameStart = start + f * channels * inBytes
            for (c in 0 until channels) {
                val from = map?.getOrNull(c) ?: c
                staging.putFloat(sample(source, frameStart + from * inBytes, format.pcmEncoding))
            }
        }
        staging.flip()
        return staging
    }

    private fun describe(
        frames: Int,
        sampleRate: Int,
    ) {
        if (framesSinceDescribed < sampleRate) {
            framesSinceDescribed += frames
            return
        }
        framesSinceDescribed = frames.toLong()
        // The PCM bridge names no format ("unnamed"): the channels it was given say what plays
        val now = OmniphonyNative.nativeDescribe(handle).replaceFirst(UNNAMED, layoutName(input?.channelCount ?: 0))
        if (now != description) {
            description = now
            Timber.i("Omniphony: %s", now)
            OmniphonyLive.describe(this, now)
        }
    }

    override fun handleDiscontinuity() {
        if (input != null) resetSession()
        super.handleDiscontinuity()
    }

    override fun flush() {
        if (input != null) resetSession()
        passingOn = false
        super.flush()
    }

    override fun playToEndOfStream() {
        if (drainPending()) super.playToEndOfStream()
    }

    override fun hasPendingData(): Boolean = pending != null || super.hasPendingData()

    override fun isEnded(): Boolean = pending == null && super.isEnded()

    override fun reset() {
        release(handle)
        handle = 0L
        input = null
        passingOn = false
        super.reset()
    }

    override fun release() {
        release(handle)
        handle = 0L
        input = null
        audioManager?.unregisterAudioDeviceCallback(deviceCallback)
        usbDirect?.removeDacListener(dacChanged)
        super.release()
    }

    private fun resetSession() {
        OmniphonyNative.nativeReset(handle)
        resetTimeline()
    }

    private fun resetTimeline() {
        sendHeader = true
        pending = null
        firstOutputUs = C.TIME_UNSET
        framesOut = 0L
    }

    private fun release(session: Long) {
        if (session != 0L) OmniphonyNative.nativeDestroy(session)
        description = null
        OmniphonyLive.describe(this, null)
    }

    companion object {
        private const val OUTPUT_CHANNELS = 2
        private const val HEADER_BYTES = 14
        private const val INITIAL_OUTPUT_BYTES = 64 * 1024
        private const val MICROS_PER_SECOND = 1_000_000L

        private val ENCODINGS =
            setOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT)

        // Omniphony's channel labels (bridge_api RChannelLabel)
        private const val L = 0
        private const val R = 1
        private const val C_ = 2
        private const val LFE = 3
        private const val LS = 4
        private const val RS = 5
        private const val LB = 14
        private const val RB = 15
        private const val CB = 16

        /**
         * The speakers of 1 to 8 channels in Android's order (Util.getAudioTrackChannelConfig). Four and five
         * channels and 5.1 take side surrounds, as most such mixes and FFmpeg's layouts for AC-3 and DTS do; 7.1
         * adds the back pair.
         */
        internal val LABELS =
            arrayOf(
                intArrayOf(C_),
                intArrayOf(L, R),
                intArrayOf(L, R, C_),
                intArrayOf(L, R, LS, RS),
                intArrayOf(L, R, C_, LS, RS),
                intArrayOf(L, R, C_, LFE, LS, RS),
                intArrayOf(L, R, C_, LFE, LS, RS, CB),
                intArrayOf(L, R, C_, LFE, LB, RB, LS, RS),
            )

        /** The layouts of [LABELS], as the player's menu names what plays. */
        private val LAYOUTS = arrayOf("Mono", "Stereo", "3.0", "4.0", "5.0", "5.1", "6.1", "7.1")
        private const val UNNAMED = "unnamed"

        internal fun layoutName(channels: Int): String =
            when (channels) {
                1, 2 -> LAYOUTS[channels - 1]
                in 3..LAYOUTS.size -> "${LAYOUTS[channels - 1]} channels"
                else -> "$channels channels"
            }

        private fun sampleBytes(encoding: Int) =
            when (encoding) {
                C.ENCODING_PCM_16BIT -> 2
                C.ENCODING_PCM_24BIT -> 3
                else -> 4
            }

        private fun sample(
            source: ByteBuffer,
            at: Int,
            encoding: Int,
        ): Float =
            when (encoding) {
                C.ENCODING_PCM_16BIT -> {
                    source.getShort(at) / 32768f
                }

                C.ENCODING_PCM_24BIT -> {
                    val value =
                        (source.get(at).toInt() and 0xff) or
                            ((source.get(at + 1).toInt() and 0xff) shl 8) or
                            (source.get(at + 2).toInt() shl 16)
                    value / 8388608f
                }

                C.ENCODING_PCM_32BIT -> {
                    source.getInt(at) / 2147483648f
                }

                else -> {
                    source.getFloat(at)
                }
            }

        private fun encodingName(encoding: Int) =
            when (encoding) {
                C.ENCODING_PCM_16BIT -> "16-bit"
                C.ENCODING_PCM_24BIT -> "24-bit"
                C.ENCODING_PCM_32BIT -> "32-bit"
                else -> "float"
            }
    }
}
