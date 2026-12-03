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
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.decoder.CryptoConfig
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer

/**
 * Plays TrueHD, E-AC-3 and DTS through Omniphony ([OmniphonyDecoder]) while headphones are connected and the setting
 * is on; first among the audio renderers, so it is chosen ahead of passthrough, FFmpeg and MediaCodec for those
 * formats. Otherwise it supports nothing and the others play them as before. Connecting or removing headphones
 * makes the player choose again, so passthrough comes back with HDMI.
 */
class OmniphonyAudioRenderer(
    private val context: Context,
    private val settings: OmniphonySettings,
    eventHandler: Handler?,
    eventListener: AudioRendererEventListener?,
    audioSink: AudioSink,
    /** The sink's PCM path, told while this renderer plays so it does not render the output again. */
    private val pcmSink: OmniphonyPcmSink?,
) : DecoderAudioRenderer<OmniphonyDecoder>(eventHandler, eventListener, audioSink) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val deviceCallback =
        object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = onRendererCapabilitiesChanged()

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = onRendererCapabilitiesChanged()
        }

    init {
        audioManager?.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
    }

    override fun getName() = "OmniphonyAudioRenderer"

    override fun supportsFormatInternal(format: Format): Int {
        if (OmniphonyDecoder.codecFor(format.sampleMimeType) == null) return C.FORMAT_UNSUPPORTED_TYPE
        if (!settings.binauralOnHeadphones || !settings.objects) return C.FORMAT_UNSUPPORTED_TYPE
        if (!OmniphonyNative.isAvailable(context) || !OmniphonyOutput.headphonesConnected(context)) {
            return C.FORMAT_UNSUPPORTED_TYPE
        }
        if (format.cryptoType != C.CRYPTO_TYPE_NONE) return C.FORMAT_UNSUPPORTED_DRM
        val sampleRate = format.sampleRate.takeIf { it > 0 } ?: DEFAULT_SAMPLE_RATE
        val output = Util.getPcmFormat(C.ENCODING_PCM_FLOAT, 2, sampleRate)
        return if (sinkSupportsFormat(output)) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_SUBTYPE
    }

    override fun createDecoder(
        format: Format,
        cryptoConfig: CryptoConfig?,
    ): OmniphonyDecoder {
        val codec = requireNotNull(OmniphonyDecoder.codecFor(format.sampleMimeType))
        return OmniphonyDecoder(format, codec, OmniphonyOutput.prepare(context, settings, channels = null))
    }

    override fun getOutputFormat(decoder: OmniphonyDecoder): Format =
        Util.getPcmFormat(C.ENCODING_PCM_FLOAT, decoder.channelCount, decoder.sampleRate)

    override fun onEnabled(
        joining: Boolean,
        mayRenderStartOfStream: Boolean,
    ) {
        pcmSink?.objectRendererActive = true
        super.onEnabled(joining, mayRenderStartOfStream)
    }

    override fun onDisabled() {
        pcmSink?.objectRendererActive = false
        super.onDisabled()
    }

    override fun onRelease() {
        audioManager?.unregisterAudioDeviceCallback(deviceCallback)
        super.onRelease()
    }

    private companion object {
        const val DEFAULT_SAMPLE_RATE = 48_000
    }
}
