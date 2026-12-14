// SPDX-License-Identifier: GPL-2.0-or-later
@file:OptIn(UnstableApi::class)

package com.github.damontecres.wholphin.util.usb

import android.media.AudioTrack
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioOutputProvider.FormatConfig
import androidx.media3.exoplayer.audio.AudioOutputProvider.FormatSupport
import androidx.media3.exoplayer.audio.AudioOutputProvider.OutputConfig
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import timber.log.Timber
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Plays PCM to the USB DAC [usbDirect] holds, when it plays the rate; other PCM (and everything while no DAC is held)
 * goes to [delegate], Android's audio. While the DAC is held, streams are not passed through to HDMI: the player
 * decodes them, so they play on the DAC too.
 */
class UsbDirectOutputProvider(
    private val usbDirect: UsbDirect,
    private val delegate: AudioOutputProvider,
) : AudioOutputProvider {
    private val listeners = CopyOnWriteArraySet<AudioOutputProvider.Listener>()
    private val dacChanged = { listeners.forEach(AudioOutputProvider.Listener::onFormatSupportChanged) }

    init {
        usbDirect.addDacListener(dacChanged)
    }

    private fun plays(formatConfig: FormatConfig): Boolean {
        val format = formatConfig.format
        return format.sampleMimeType == MimeTypes.AUDIO_RAW && !formatConfig.enableTunneling &&
            usbDirect.plays(format.pcmEncoding, format.sampleRate, format.channelCount)
    }

    override fun getFormatSupport(formatConfig: FormatConfig): FormatSupport =
        when {
            plays(formatConfig) -> {
                FormatSupport.Builder().setFormatSupportLevel(AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY).build()
            }

            usbDirect.dac != null && formatConfig.format.sampleMimeType != MimeTypes.AUDIO_RAW -> {
                FormatSupport.Builder().setFormatSupportLevel(AudioOutputProvider.FORMAT_UNSUPPORTED).build()
            }

            else -> {
                delegate.getFormatSupport(formatConfig)
            }
        }

    override fun getOutputConfig(formatConfig: FormatConfig): OutputConfig {
        if (!plays(formatConfig)) return delegate.getOutputConfig(formatConfig)
        val format = formatConfig.format
        val frameBytes = Util.getPcmFrameSize(format.pcmEncoding, format.channelCount)
        return OutputConfig
            .Builder()
            .setEncoding(format.pcmEncoding)
            .setSampleRate(format.sampleRate)
            .setChannelMask(Util.getAudioTrackChannelConfig(format.channelCount))
            .setBufferSize(format.sampleRate / BUFFERS_PER_SECOND * frameBytes)
            .setAudioAttributes(formatConfig.audioAttributes)
            .setAudioSessionId(formatConfig.audioSessionId)
            .setVirtualDeviceId(formatConfig.virtualDeviceId)
            .build()
    }

    override fun getAudioOutput(outputConfig: OutputConfig): AudioOutput {
        val channels = Integer.bitCount(outputConfig.channelMask)
        if (!outputConfig.isOffload && !outputConfig.isTunneling &&
            usbDirect.plays(outputConfig.encoding, outputConfig.sampleRate, channels)
        ) {
            usbDirect.openOutput(outputConfig, channels)?.let { return it }
            Timber.w("USB DAC: could not start a stream, playing through Android")
        }
        return AndroidOutput(delegate.getAudioOutput(outputConfig), outputConfig, channels)
    }

    /**
     * Android's output. A DAC taken after it was opened (plugged in while the video plays) leaves it without its device:
     * its next write then fails, recoverably, as the DAC's own output does when unplugged. The player chooses its
     * renderers again, with the DAC there (passthrough gives way to decoding), and the sink's next output plays to it.
     */
    private inner class AndroidOutput(
        output: AudioOutput,
        private val config: OutputConfig,
        private val channels: Int,
    ) : ForwardingAudioOutput(output) {
        private val dacWhenOpened = usbDirect.dac

        private fun superseded(): Boolean {
            val dac = usbDirect.dac
            return dac != null && dac !== dacWhenOpened &&
                (!Util.isEncodingLinearPcm(config.encoding) || usbDirect.plays(config.encoding, config.sampleRate, channels))
        }

        override fun write(
            buffer: ByteBuffer,
            encodedAccessUnitCount: Int,
            presentationTimeUs: Long,
        ): Boolean {
            if (superseded()) throw AudioOutput.WriteException(AudioTrack.ERROR_DEAD_OBJECT, true)
            return super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
        }

        override fun canReuseAudioOutput(
            newConfig: OutputConfig,
            newFormat: FormatConfig,
            oldConfig: OutputConfig,
        ): Boolean = !superseded() && super.canReuseAudioOutput(newConfig, newFormat, oldConfig)
    }

    override fun addListener(listener: AudioOutputProvider.Listener) {
        listeners += listener
        delegate.addListener(listener)
    }

    override fun removeListener(listener: AudioOutputProvider.Listener) {
        listeners -= listener
        delegate.removeListener(listener)
    }

    override fun setClock(clock: Clock) = delegate.setClock(clock)

    override fun hasPendingReleases() = delegate.hasPendingReleases()

    override fun release() {
        usbDirect.removeDacListener(dacChanged)
        delegate.release()
    }

    private companion object {
        /** A quarter of a second, as the engine's ring holds. */
        const val BUFFERS_PER_SECOND = 4
    }
}
