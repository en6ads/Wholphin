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
import com.github.damontecres.wholphin.util.usb.UsbDirect

/**
 * Plays TrueHD, E-AC-3 and DTS through Omniphony ([OmniphonyDecoder]) while headphones are connected and the setting
 * is on; first among the audio renderers, so it is chosen ahead of passthrough, FFmpeg and MediaCodec for those
 * formats. Otherwise it supports nothing and the others play them as before. Connecting or removing headphones, or
 * turning binaural rendering or the objects on or off in the player's menu, makes the player choose again, so
 * passthrough comes back with HDMI. It renders with [OmniphonyLive]'s settings, which that menu changes.
 */
class OmniphonyAudioRenderer(
    private val context: Context,
    eventHandler: Handler?,
    eventListener: AudioRendererEventListener?,
    audioSink: AudioSink,
    /** The sink's PCM path, told while this renderer plays so it does not render the output again. */
    private val pcmSink: OmniphonyPcmSink?,
    /** The USB DAC the player holds, if any: it counts as headphones until it is unplugged. */
    private val usbDirect: UsbDirect?,
) : DecoderAudioRenderer<OmniphonyDecoder>(eventHandler, eventListener, audioSink) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val deviceCallback =
        object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = onRendererCapabilitiesChanged()

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = onRendererCapabilitiesChanged()
        }

    // The DAC the player holds, unplugged: Android heard it go when it was taken, so only UsbDirect tells
    private val dacChanged: () -> Unit = { onRendererCapabilitiesChanged() }

    /** Whether it played its formats when the player last chose (null: it has not chosen for one of them yet). */
    @Volatile
    private var chosen: Boolean? = null

    init {
        audioManager?.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
        usbDirect?.addDacListener(dacChanged)
        OmniphonyLive.attach(this)
    }

    override fun getName() = "OmniphonyAudioRenderer"

    override fun supportsFormatInternal(format: Format): Int {
        if (OmniphonyDecoder.codecFor(format.sampleMimeType) == null) return C.FORMAT_UNSUPPORTED_TYPE
        val plays = plays()
        chosen = plays
        if (!plays) return C.FORMAT_UNSUPPORTED_TYPE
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
        return OmniphonyDecoder(
            format,
            codec,
            prepare = { OmniphonyOutput.prepare(context, it, channels = null) },
            settings = { OmniphonyLive.settings },
        )
    }

    /** With the settings on, the libraries in the build and headphones connected, it plays its formats. */
    private fun plays(): Boolean {
        val settings = OmniphonyLive.settings
        return settings.binauralOnHeadphones &&
            settings.objects &&
            OmniphonyNative.isAvailable(context) &&
            OmniphonyOutput.headphonesConnected(context)
    }

    /** Binaural rendering or the objects turned on or off: the player chooses its audio renderer again. */
    fun onSettingsChanged() = onRendererCapabilitiesChanged()

    /**
     * Whether it now plays its formats or not, unlike when the player last chose (false before it has chosen for one
     * of them): [OmniphonyTrackSelector] chooses again only then. Other devices coming and going (HDMI's, as the TV
     * turns on and off) and the device callback's first call, made at once with the devices already there, leave what
     * plays alone.
     */
    internal fun playsChanged(): Boolean {
        val before = chosen ?: return false
        return plays() != before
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
        usbDirect?.removeDacListener(dacChanged)
        super.onRelease()
    }

    private companion object {
        const val DEFAULT_SAMPLE_RATE = 48_000
    }
}
