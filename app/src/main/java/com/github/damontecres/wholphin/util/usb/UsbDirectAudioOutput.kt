// SPDX-License-Identifier: GPL-2.0-or-later
@file:OptIn(UnstableApi::class)

package com.github.damontecres.wholphin.util.usb

import android.media.AudioTrack
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArraySet

/**
 * A media3 [AudioOutput] that plays to a USB DAC directly (a stream started by [UsbDac.start]): PCM goes from the
 * player to the DAC with no Android mixer, volume or resampler between. With the USB DAC volume control off (the
 * default) no volume is applied: 16-bit and 24-bit audio reaches the DAC bit for bit, as decoded. On, the volume is the
 * player's (its ducking included) times the control's ([UsbDirectVolume]). The DAC's own volume and mute are left as
 * they are.
 *
 * Its calls to the native stream hold [lock]: [detach] stops the stream from another thread while the player still
 * has the output.
 */
@Suppress("TooManyFunctions") // AudioOutput's
class UsbDirectAudioOutput(
    private val handle: Long,
    private val config: AudioOutputProvider.OutputConfig,
    private val channels: Int,
    private val onReleased: (UsbDirectAudioOutput) -> Unit,
) : AudioOutput {
    private val listeners = CopyOnWriteArraySet<AudioOutput.Listener>()
    private var playing = false
    private var advancing = false
    private var ended = false
    private val lock = Any()
    private var released = false

    /** The native stream is closed: by [release], or by [detach]. Under [lock]. */
    private var closed = false
    private var detached = false
    private var lastFrames = 0L
    private val capacityFrames = UsbAudioNative.nativeCapacityFrames(handle)

    private var scratch: ByteBuffer? = null

    @Volatile
    private var playerVolume = 1f
    private val volumeChanged: () -> Unit = { applyGain() }

    init {
        UsbDirectVolume.addListener(volumeChanged)
        applyGain()
    }

    /**
     * The DAC is handed back while the player still has this output: the stream stops now, and the output's next
     * write fails, recoverably, so that the player opens a new output (Android's) and plays on there.
     */
    fun detach() {
        synchronized(lock) {
            if (closed) return
            closed = true
            detached = true
            UsbAudioNative.nativeClose(handle)
        }
    }

    override fun play() {
        playing = true
        synchronized(lock) { if (!closed) UsbAudioNative.nativeSetPlaying(handle, true) }
    }

    override fun pause() {
        playing = false
        advancing = false
        synchronized(lock) { if (!closed) UsbAudioNative.nativeSetPlaying(handle, false) }
    }

    override fun write(
        buffer: ByteBuffer,
        encodedAccessUnitCount: Int,
        presentationTimeUs: Long,
    ): Boolean {
        val underran: Boolean
        synchronized(lock) {
            // Handed back: recoverable, a new output goes to Android's audio
            if (detached) throw AudioOutput.WriteException(AudioTrack.ERROR_DEAD_OBJECT, true)
            val error = UsbAudioNative.nativeError(handle)
            if (error != 0) {
                // ENODEV: the DAC was unplugged. Recoverable: a new output goes to Android's audio.
                throw AudioOutput.WriteException(error, true)
            }
            ended = false
            val taken =
                if (buffer.isDirect) {
                    UsbAudioNative.nativeWrite(handle, buffer, buffer.position(), buffer.remaining(), config.encoding, channels)
                } else {
                    val copy = directCopy(buffer)
                    UsbAudioNative.nativeWrite(handle, copy, 0, copy.remaining(), config.encoding, channels)
                }
            if (taken < 0) throw AudioOutput.WriteException(taken, false)
            buffer.position(buffer.position() + taken)
            underran = UsbAudioNative.nativeTakeUnderruns(handle) > 0
        }
        if (underran && playing && !ended) {
            for (listener in listeners) listener.onUnderrun()
        }
        return !buffer.hasRemaining()
    }

    private fun directCopy(buffer: ByteBuffer): ByteBuffer {
        val size = buffer.remaining()
        val copy =
            scratch?.takeIf { it.capacity() >= size }
                ?: ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder()).also { scratch = it }
        copy.clear()
        copy.put(buffer.duplicate())
        copy.flip()
        return copy
    }

    override fun flush() {
        advancing = false
        synchronized(lock) { if (!closed) UsbAudioNative.nativeFlush(handle) }
    }

    override fun stop() {
        // The written audio plays out; the position reaches its end, and then the sink knows it has ended.
        ended = true
    }

    override fun release() {
        UsbDirectVolume.removeListener(volumeChanged)
        synchronized(lock) {
            if (released) return
            released = true
            onReleased(this)
            if (!closed) {
                closed = true
                UsbAudioNative.nativeClose(handle)
            }
        }
        for (listener in listeners) listener.onReleased()
    }

    /** The errno that stopped the stream, or 0 (also once released). Safe from any thread. */
    val errorCode: Int get() = synchronized(lock) { if (closed) 0 else UsbAudioNative.nativeError(handle) }

    /** The player's volume, and its ducking: applied only with the USB DAC volume control on ([UsbDirectVolume.gain]). */
    override fun setVolume(volume: Float) {
        playerVolume = volume
        applyGain()
    }

    /** A gain of exactly 1 (the control off, or everything at full) the native stream passes bit for bit. */
    private fun applyGain() {
        val gain = UsbDirectVolume.gain(playerVolume)
        synchronized(lock) { if (!closed) UsbAudioNative.nativeSetGain(handle, gain) }
    }

    override fun getPositionUs(): Long {
        // Once closed, where it stopped
        val frames = synchronized(lock) { if (closed) lastFrames else UsbAudioNative.nativePlayedFrames(handle) }
        lastFrames = frames
        if (playing && !advancing && frames > 0) {
            advancing = true
            val startedMs = System.currentTimeMillis() - frames * MILLIS_PER_SECOND / config.sampleRate
            for (listener in listeners) listener.onPositionAdvancing(startedMs)
        }
        return frames * MICROS_PER_SECOND / config.sampleRate
    }

    /** The DAC's clock as its feedback reports it, in Hz. */
    val measuredRate: Double
        get() = synchronized(lock) { if (closed) 0.0 else UsbAudioNative.nativeMeasuredRate(handle) }

    override fun getBufferSizeInFrames(): Long = capacityFrames

    override fun isOffloadedPlayback() = false

    override fun getAudioSessionId() = config.audioSessionId

    override fun getSampleRate() = config.sampleRate

    override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT

    override fun isStalled() = false

    override fun addListener(listener: AudioOutput.Listener) {
        listeners += listener
    }

    override fun removeListener(listener: AudioOutput.Listener) {
        listeners -= listener
    }

    override fun setPlaybackParameters(playbackParams: PlaybackParameters) = Unit

    override fun setOffloadDelayPadding(
        delayInFrames: Int,
        paddingInFrames: Int,
    ) = Unit

    override fun setOffloadEndOfStream() = Unit

    override fun attachAuxEffect(effectId: Int) = Unit

    override fun setAuxEffectSendLevel(level: Float) = Unit

    override fun setPreferredDevice(preferredDevice: android.media.AudioDeviceInfo?) = Unit

    private companion object {
        const val MICROS_PER_SECOND = 1_000_000L
        const val MILLIS_PER_SECOND = 1_000L
    }
}
