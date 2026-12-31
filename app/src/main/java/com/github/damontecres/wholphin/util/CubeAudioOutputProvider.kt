@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import timber.log.Timber

internal class CubeAudioOutputProvider(
    private val delegate: AudioOutputProvider,
    private val usbDacConnected: () -> Boolean = { false },
) : AudioOutputProvider by delegate {
    private var flushingForSeek = false
    private var savedOutput: AudioOutput? = null
    private var savedConfig: AudioOutputProvider.OutputConfig? = null
    private var releaseHandler: Handler? = null
    private val expireOutput = Runnable { releaseSavedOutput() }

    // All output operations, including expiry, run on the playback looper.
    fun flushForSeek(flush: () -> Unit) {
        flushingForSeek = true
        try {
            flush()
        } finally {
            flushingForSeek = false
        }
    }

    fun releaseSavedOutput() {
        releaseHandler?.removeCallbacks(expireOutput)
        savedOutput?.release()
        savedOutput = null
        savedConfig = null
    }

    override fun release() {
        releaseSavedOutput()
        delegate.release()
    }

    /**
     * Only PCM while a USB DAC is connected, so that the player decodes everything else. Fire OS plays all sound on the
     * DAC then, but on Android 9 Media3 still goes by what the HDMI display takes, and Fire OS refuses the bitstream.
     */
    override fun getFormatSupport(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.FormatSupport =
        if (formatConfig.format.sampleMimeType != MimeTypes.AUDIO_RAW && usbDacConnected()) {
            AudioOutputProvider.FormatSupport.UNSUPPORTED
        } else {
            delegate.getFormatSupport(formatConfig)
        }

    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
        val previous = savedOutput
        if (previous != null && config == savedConfig) {
            releaseHandler?.removeCallbacks(expireOutput)
            savedOutput = null
            savedConfig = null
            Timber.i("Reusing DD+ output after seek")
            return seekableOutput(config, previous)
        }
        releaseSavedOutput()
        if ((config.encoding == C.ENCODING_E_AC3 || config.encoding == C.ENCODING_E_AC3_JOC) &&
            !config.isOffload && !config.isTunneling
        ) {
            val output = delegate.getAudioOutput(config)
            val actualConfig = config.buildUpon().setAudioSessionId(output.audioSessionId).build()
            return seekableOutput(actualConfig, output)
        }
        // A new lossless passthrough session must not inherit the old direct output's counter
        // while Fire OS is still processing its asynchronous flush.
        val freshConfig =
            if ((config.encoding == C.ENCODING_DOLBY_TRUEHD || config.encoding == C.ENCODING_DTS_HD) && !config.isOffload &&
                !config.isTunneling
            ) {
                config.buildUpon().setAudioSessionId(C.AUDIO_SESSION_ID_UNSET).build()
            } else {
                config
            }
        return delegate.getAudioOutput(freshConfig)
    }

    private fun seekableOutput(
        config: AudioOutputProvider.OutputConfig,
        output: AudioOutput,
    ): AudioOutput =
        object : AudioOutput by output {
            private val listeners = mutableSetOf<AudioOutput.Listener>()

            override fun addListener(listener: AudioOutput.Listener) {
                listeners.add(listener)
                output.addListener(listener)
            }

            override fun removeListener(listener: AudioOutput.Listener) {
                listeners.remove(listener)
                output.removeListener(listener)
            }

            override fun release() {
                if (!flushingForSeek) {
                    output.release()
                    return
                }
                // Keep the DD+ track for the next buffer. Stopping before flushing resets
                // the Cube's native playback counter before Media3 starts reading it again.
                try {
                    output.pause()
                    output.stop()
                    output.flush()
                } catch (error: IllegalStateException) {
                    Timber.w(error, "Releasing unusable DD+ output")
                    output.release()
                    return
                }
                for (listener in listeners) {
                    output.removeListener(listener)
                    listener.onReleased()
                }
                listeners.clear()
                savedConfig = config
                savedOutput = output
                val handler = releaseHandler ?: Handler(checkNotNull(Looper.myLooper())).also { releaseHandler = it }
                handler.postDelayed(expireOutput, 1500)
            }
        }
}

/** Whether a USB sound device with an output is connected. A USB microphone or webcam has none. */
internal fun isUsbDacConnected(context: Context): Boolean =
    (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
        .getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .any {
            it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
        }
