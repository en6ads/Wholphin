@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CubeAudioOutputProviderTest {
    @Test
    fun losslessReplacementRequestsFreshSessionWithoutChangingAudioFormat() {
        val delegate = mockk<AudioOutputProvider>()
        val output = mockk<AudioOutput>()
        val config =
            AudioOutputProvider.OutputConfig
                .Builder()
                .setEncoding(C.ENCODING_DOLBY_TRUEHD)
                .setSampleRate(96000)
                .setChannelMask(252)
                .setBufferSize(768000)
                .setAudioSessionId(105)
                .build()
        val captured = slot<AudioOutputProvider.OutputConfig>()
        every { delegate.getAudioOutput(capture(captured)) } returns output
        val provider = CubeAudioOutputProvider(delegate)
        for (encoding in listOf(C.ENCODING_DOLBY_TRUEHD, C.ENCODING_DTS_HD)) {
            assertSame(output, provider.getAudioOutput(config.buildUpon().setEncoding(encoding).build()))
            assertEquals(C.AUDIO_SESSION_ID_UNSET, captured.captured.audioSessionId)
            assertEquals(96000, captured.captured.sampleRate)
            assertEquals(768000, captured.captured.bufferSize)
            assertEquals(252, captured.captured.channelMask)
        }
    }

    @Test
    fun otherCodecsAndOffloadAndTunnelingKeepSession() {
        val delegate = mockk<AudioOutputProvider>()
        val output = mockk<AudioOutput>()
        every { output.audioSessionId } returns 105
        val captured = slot<AudioOutputProvider.OutputConfig>()
        every { delegate.getAudioOutput(capture(captured)) } returns output
        val provider = CubeAudioOutputProvider(delegate)
        val base =
            AudioOutputProvider.OutputConfig
                .Builder()
                .setEncoding(C.ENCODING_DOLBY_TRUEHD)
                .setAudioSessionId(105)
        for (config in listOf(
            base.setIsOffload(true).build(),
            base.setIsOffload(false).setIsTunneling(true).build(),
            base.setIsTunneling(false).setEncoding(C.ENCODING_DTS).build(),
            base.setEncoding(C.ENCODING_E_AC3).build(),
        )) {
            provider.getAudioOutput(config)
            assertSame(config, captured.captured)
        }
    }

    @Test
    fun ddPlusSeekFlushesQueuedAudioAndKeepsTheNativeOutput() {
        val delegate = mockk<AudioOutputProvider>()
        val output = mockk<AudioOutput>(relaxed = true)
        val listener = mockk<AudioOutput.Listener>(relaxed = true)
        val config =
            AudioOutputProvider.OutputConfig
                .Builder()
                .setEncoding(C.ENCODING_E_AC3)
                .setAudioSessionId(105)
                .build()
        every { delegate.getAudioOutput(config) } returns output
        every { output.audioSessionId } returns 105
        val provider = CubeAudioOutputProvider(delegate)
        val first = provider.getAudioOutput(config)
        first.addListener(listener)
        provider.flushForSeek { first.release() }
        verifyOrder {
            output.pause()
            output.stop()
            output.flush()
            output.removeListener(listener)
            listener.onReleased()
        }

        val next = provider.getAudioOutput(config)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        verify(exactly = 1) { delegate.getAudioOutput(any()) }
        verify(exactly = 0) { output.release() }
        next.release()
        verify(exactly = 1) { output.release() }
    }

    @Test
    fun releasesDdPlusWhenSeekIsAbandoned() {
        val delegate = mockk<AudioOutputProvider>()
        val output = mockk<AudioOutput>(relaxed = true)
        val config =
            AudioOutputProvider.OutputConfig
                .Builder()
                .setEncoding(C.ENCODING_E_AC3_JOC)
                .build()
        every { delegate.getAudioOutput(config) } returns output
        val provider = CubeAudioOutputProvider(delegate)
        val first = provider.getAudioOutput(config)
        provider.flushForSeek { first.release() }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        verify(exactly = 1) { output.release() }
    }

    @Test
    fun switchingFormatsReleasesTheSavedDdPlusTrack() {
        val delegate = mockk<AudioOutputProvider>()
        val ddPlus = mockk<AudioOutput>(relaxed = true)
        val pcm = mockk<AudioOutput>()
        val encodedConfig =
            AudioOutputProvider.OutputConfig
                .Builder()
                .setEncoding(C.ENCODING_E_AC3)
                .build()
        val pcmConfig = encodedConfig.buildUpon().setEncoding(C.ENCODING_PCM_16BIT).build()
        every { delegate.getAudioOutput(encodedConfig) } returns ddPlus
        every { delegate.getAudioOutput(pcmConfig) } returns pcm
        val provider = CubeAudioOutputProvider(delegate)
        val first = provider.getAudioOutput(encodedConfig)
        provider.flushForSeek { first.release() }

        assertSame(pcm, provider.getAudioOutput(pcmConfig))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        verify(exactly = 1) { ddPlus.release() }
    }
}
