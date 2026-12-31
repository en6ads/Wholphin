@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util

import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.AudioDeviceInfoBuilder

/** What the player may send without decoding, with an HDMI display that takes Dolby and DTS. Media3's own sink is used. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class UsbDacFormatsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val bitstreams =
        listOf(
            MimeTypes.AUDIO_AC3,
            MimeTypes.AUDIO_E_AC3,
            MimeTypes.AUDIO_E_AC3_JOC,
            MimeTypes.AUDIO_TRUEHD,
            MimeTypes.AUDIO_DTS,
            MimeTypes.AUDIO_DTS_HD,
        )

    private fun connect(vararg types: Int) =
        shadowOf(audioManager).setOutputDevices(types.map { AudioDeviceInfoBuilder.newBuilder().setType(it).build() })

    private fun sink(): DefaultAudioSink {
        @Suppress("DEPRECATION") // Fire OS sends it, and it has to be there before the player starts
        context.sendStickyBroadcast(
            Intent(AudioManager.ACTION_HDMI_AUDIO_PLUG)
                .putExtra(AudioManager.EXTRA_AUDIO_PLUG_STATE, 1)
                .putExtra(AudioManager.EXTRA_MAX_CHANNEL_COUNT, 8)
                .putExtra(
                    AudioManager.EXTRA_ENCODINGS,
                    intArrayOf(
                        AudioFormat.ENCODING_AC3,
                        AudioFormat.ENCODING_E_AC3,
                        AudioFormat.ENCODING_E_AC3_JOC,
                        AudioFormat.ENCODING_DOLBY_TRUEHD,
                        AudioFormat.ENCODING_DTS,
                        AudioFormat.ENCODING_DTS_HD,
                    ),
                ),
        )
        return DefaultAudioSink
            .Builder(context)
            .setAudioOutputProvider(
                CubeAudioOutputProvider(
                    AudioTrackAudioOutputProvider.Builder(context).build(),
                    usbDacConnected = { isUsbDacConnected(context) },
                ),
            ).build()
    }

    private fun DefaultAudioSink.sends(mimeType: String): Boolean =
        supportsFormat(
            Format
                .Builder()
                .setSampleMimeType(mimeType)
                .setChannelCount(6)
                .setSampleRate(48000)
                .setPcmEncoding(if (mimeType == MimeTypes.AUDIO_RAW) C.ENCODING_PCM_16BIT else Format.NO_VALUE)
                .build(),
        )

    @Test
    fun withoutADacTheDisplayDecides() {
        connect(AudioDeviceInfo.TYPE_HDMI)
        val sink = sink()
        assertEquals(bitstreams + MimeTypes.AUDIO_RAW, (bitstreams + MimeTypes.AUDIO_RAW).filter { sink.sends(it) })
    }

    @Test
    fun withADacOnlyPcmIsSent() {
        for (dac in listOf(
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_ACCESSORY,
        )) {
            connect(AudioDeviceInfo.TYPE_HDMI, dac)
            val sink = sink()
            assertEquals(listOf(MimeTypes.AUDIO_RAW), (bitstreams + MimeTypes.AUDIO_RAW).filter { sink.sends(it) })
        }
    }

    @Test
    fun aDacPluggedInOrOutCountsAtOnce() {
        connect(AudioDeviceInfo.TYPE_HDMI)
        val sink = sink()
        assertEquals(true, sink.sends(MimeTypes.AUDIO_AC3))
        connect(AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_USB_HEADSET)
        assertEquals(false, sink.sends(MimeTypes.AUDIO_AC3))
        connect(AudioDeviceInfo.TYPE_HDMI)
        assertEquals(true, sink.sends(MimeTypes.AUDIO_AC3))
    }
}
