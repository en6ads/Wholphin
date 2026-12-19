@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.extractor.DtsUtil
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class DtsHdFrameCountAudioSinkTest {
    private val delegate = mockk<AudioSink>(relaxed = true)
    private val sink = DtsHdFrameCountAudioSink(delegate)

    init {
        every { delegate.handleBuffer(any(), any(), any()) } returns true
    }

    private fun configure(
        mimeType: String,
        sampleRate: Int,
    ) = sink.configure(
        AudioSink.AudioSinkConfig
            .Builder(
                Format
                    .Builder()
                    .setSampleMimeType(mimeType)
                    .setSampleRate(sampleRate)
                    .setChannelCount(6)
                    .build(),
            ).build(),
    )

    /** Sends one buffer and returns the access-unit count the wrapped sink got. */
    private fun countPassedOn(buffer: ByteBuffer): Int {
        var passed = -1
        every { delegate.handleBuffer(buffer, 0L, any()) } answers {
            passed = thirdArg()
            true
        }
        sink.handleBuffer(buffer, 0L, 1)
        return passed
    }

    @Test
    fun dtsHdAt192kHzCountsEachAccessUnitAsFour() {
        configure(MimeTypes.AUDIO_DTS_HD, 192_000)
        assertEquals(4, countPassedOn(coreFrame(SFREQ_48000)))
    }

    @Test
    fun dtsHdAt96kHzCountsEachAccessUnitAsTwo() {
        configure(MimeTypes.AUDIO_DTS_HD, 96_000)
        assertEquals(2, countPassedOn(coreFrame(SFREQ_48000)))
    }

    @Test
    fun dtsHdAt176kHzWithA44kHzCoreCountsEachAccessUnitAsFour() {
        configure(MimeTypes.AUDIO_DTS_HD, 176_400)
        assertEquals(4, countPassedOn(coreFrame(SFREQ_44100)))
    }

    @Test
    fun dtsHdAt48kHzIsUnchanged() {
        configure(MimeTypes.AUDIO_DTS_HD, 48_000)
        assertEquals(1, countPassedOn(coreFrame(SFREQ_48000)))
    }

    @Test
    fun eachAccessUnitThenLastsItsCoresDuration() {
        for (rate in listOf(48_000, 96_000, 192_000)) {
            configure(MimeTypes.AUDIO_DTS_HD, rate)
            val buffer = coreFrame(SFREQ_48000)
            val frames = DtsUtil.parseDtsAudioSampleCount(buffer).toLong() * countPassedOn(buffer)
            assertEquals("at $rate Hz", 512 * 1_000_000L / 48_000, frames * 1_000_000L / rate)
        }
    }

    @Test
    fun otherFormatsAreUnchanged() {
        configure(MimeTypes.AUDIO_DTS, 96_000)
        assertEquals(1, countPassedOn(coreFrame(SFREQ_48000)))
        configure(MimeTypes.AUDIO_TRUEHD, 192_000)
        assertEquals(1, countPassedOn(coreFrame(SFREQ_48000)))
        configure(MimeTypes.AUDIO_RAW, 192_000)
        assertEquals(1, countPassedOn(coreFrame(SFREQ_48000)))
    }

    @Test
    fun dtsHdWithoutACoreIsUnchanged() {
        configure(MimeTypes.AUDIO_DTS_HD, 192_000)
        val buffer = ByteBuffer.wrap(byteArrayOf(0x64, 0x58, 0x20, 0x25) + ByteArray(12))
        assertEquals(1, countPassedOn(buffer))
    }

    @Test
    fun aCoreWithAnUnknownChannelArrangementIsUnchanged() {
        for (rate in listOf(48_000, 96_000, 192_000)) {
            for (amode in listOf(16, 17, 63)) {
                configure(MimeTypes.AUDIO_DTS_HD, rate)
                assertEquals("AMODE $amode at $rate Hz", 1, countPassedOn(coreFrame(SFREQ_48000, amode)))
            }
        }
    }

    @Test
    fun aShortFirstBufferIsPassedOnAndTheNextOneDecides() {
        configure(MimeTypes.AUDIO_DTS_HD, 192_000)
        assertEquals(1, countPassedOn(ByteBuffer.wrap(ByteArray(8))))
        assertEquals(4, countPassedOn(coreFrame(SFREQ_48000)))
    }

    @Test
    fun theScaleIsKeptUntilTheNextConfigure() {
        configure(MimeTypes.AUDIO_DTS_HD, 192_000)
        assertEquals(4, countPassedOn(coreFrame(SFREQ_48000)))
        assertEquals(4, countPassedOn(ByteBuffer.wrap(ByteArray(32))))
        configure(MimeTypes.AUDIO_DTS_HD, 48_000)
        assertEquals(1, countPassedOn(coreFrame(SFREQ_48000)))
    }

    @Test
    fun theBufferIsLeftWhereItWas() {
        configure(MimeTypes.AUDIO_DTS_HD, 192_000)
        val buffer = ByteBuffer.wrap(ByteArray(3) + coreFrame(SFREQ_48000).array())
        buffer.position(3)
        assertEquals(4, DtsHdFrameCountAudioSink.accessUnitScale(192_000, buffer))
        assertEquals(3, buffer.position())
        sink.handleBuffer(buffer, 0L, 1)
        verify { delegate.handleBuffer(buffer, 0L, 4) }
        assertEquals(3, buffer.position())
    }

    private companion object {
        const val SFREQ_44100 = 8
        const val SFREQ_48000 = 13
        const val AMODE_5_CHANNELS = 9

        /** A 16-bit big-endian DTS core frame header (ETSI TS 102 114 5.3): 512 samples, 5.1 by default. */
        fun coreFrame(
            sfreq: Int,
            amode: Int = AMODE_5_CHANNELS,
        ): ByteBuffer {
            val bits = StringBuilder()

            fun put(
                value: Int,
                width: Int,
            ) = bits.append(Integer.toBinaryString(value).padStart(width, '0').takeLast(width))
            put(0x7FFE8001, 32) // SYNC
            put(1, 1) // FTYPE: normal frame
            put(31, 5) // SHORT
            put(0, 1) // CPF
            put(15, 7) // NBLKS: 16 blocks of 32 samples
            put(1999, 14) // FSIZE
            put(amode, 6) // AMODE
            put(sfreq, 4) // SFREQ
            put(24, 5) // RATE
            put(0, 10) // MIX .. ASPF
            put(2, 2) // LFF: LFE present
            while (bits.length < 32 * 8) bits.append('0')
            return ByteBuffer.wrap(ByteArray(32) { bits.substring(it * 8, it * 8 + 8).toInt(2).toByte() })
        }
    }
}
