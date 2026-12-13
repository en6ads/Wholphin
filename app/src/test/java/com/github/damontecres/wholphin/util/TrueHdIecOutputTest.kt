@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util

import android.media.AudioFormat
import android.media.AudioTrack
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class TrueHdIecOutputTest {
    private val trueHd =
        AudioOutputProvider.OutputConfig
            .Builder()
            .setEncoding(C.ENCODING_DOLBY_TRUEHD)
            .setSampleRate(48000)
            .setChannelMask(AudioFormat.CHANNEL_OUT_7POINT1_SURROUND)
            .setBufferSize(768000)
            .build()

    @Test
    fun otherFormatsOffloadAndTunnelingGoToTheDelegateUnchanged() {
        val delegate = mockk<AudioOutputProvider>()
        val output = mockk<AudioOutput>()
        val captured = slot<AudioOutputProvider.OutputConfig>()
        every { delegate.getAudioOutput(capture(captured)) } returns output
        val provider = TrueHdIecOutputProvider(delegate, TrueHdIecTrackFormat())
        for (config in listOf(
            trueHd.buildUpon().setEncoding(C.ENCODING_E_AC3).build(),
            trueHd.buildUpon().setEncoding(C.ENCODING_DTS_HD).build(),
            trueHd.buildUpon().setIsOffload(true).build(),
            trueHd.buildUpon().setIsTunneling(true).build(),
        )) {
            assertSame(output, provider.getAudioOutput(config))
            assertSame(config, captured.captured)
        }
    }

    @Test
    fun trueHdGetsAnIecTrackAtTheBurstRate() {
        for ((trueHdRate, burstRate) in listOf(48000 to 192000, 96000 to 192000, 44100 to 176400, 88200 to 176400)) {
            val delegate = mockk<AudioOutputProvider>()
            val captured = slot<AudioOutputProvider.OutputConfig>()
            every { delegate.getAudioOutput(capture(captured)) } returns iecOutput()
            val provider = TrueHdIecOutputProvider(delegate, TrueHdIecTrackFormat())

            val output = provider.getAudioOutput(trueHd.buildUpon().setSampleRate(trueHdRate).build())

            assertTrue(output is TrueHdIecAudioOutput)
            assertEquals(trueHdRate, output.sampleRate)
            assertEquals(C.ENCODING_PCM_16BIT, captured.captured.encoding)
            assertEquals(burstRate, captured.captured.sampleRate)
            assertEquals(AudioFormat.CHANNEL_OUT_7POINT1_SURROUND, captured.captured.channelMask)
            assertEquals(0, captured.captured.bufferSize % TrueHdMatPacker.BURST_SIZE)
        }
    }

    @Test
    fun theTrackIsSwitchedToIec61937OnlyWhileTheProviderBuildsIt() {
        val trackFormat = TrueHdIecTrackFormat()
        val config =
            trueHd
                .buildUpon()
                .setEncoding(C.ENCODING_PCM_16BIT)
                .setSampleRate(192000)
                .build()
        val outside = mockk<AudioTrack.Builder>(relaxed = true)
        trackFormat.builderModifier.accept(outside, config)
        verify(exactly = 0) { outside.setAudioFormat(any()) }

        val inside = mockk<AudioTrack.Builder>(relaxed = true)
        val format = slot<AudioFormat>()
        every { inside.setAudioFormat(capture(format)) } returns inside
        trackFormat.iec61937 { trackFormat.builderModifier.accept(inside, config) }

        assertEquals(AudioFormat.ENCODING_IEC61937, format.captured.encoding)
        assertEquals(192000, format.captured.sampleRate)
        assertEquals(AudioFormat.CHANNEL_OUT_7POINT1_SURROUND, format.captured.channelMask)
    }

    @Test
    fun aTrackThatIsNotIec61937IsReleasedAndRawTrueHdUsed() {
        val delegate = mockk<AudioOutputProvider>()
        val pcm = iecOutput(AudioFormat.ENCODING_PCM_16BIT)
        val raw = mockk<AudioOutput>()
        every { delegate.getAudioOutput(match { it.encoding == C.ENCODING_PCM_16BIT }) } returns pcm
        every { delegate.getAudioOutput(trueHd) } returns raw

        assertSame(raw, TrueHdIecOutputProvider(delegate, TrueHdIecTrackFormat()).getAudioOutput(trueHd))
        verify { pcm.release() }
    }

    @Test
    fun aRefusedIecTrackFallsBackToRawTrueHd() {
        val delegate = mockk<AudioOutputProvider>()
        val raw = mockk<AudioOutput>()
        every { delegate.getAudioOutput(match { it.encoding == C.ENCODING_PCM_16BIT }) } throws
            AudioOutputProvider.InitializationException()
        every { delegate.getAudioOutput(trueHd) } returns raw

        assertSame(raw, TrueHdIecOutputProvider(delegate, TrueHdIecTrackFormat()).getAudioOutput(trueHd))
    }

    @Test
    fun aBufferIsOnlyConsumedOnceItsBurstsAreWritten() {
        // The track takes one burst per call
        val track = ScriptedTrack(listOf(TrueHdMatPacker.BURST_SIZE))
        val output = TrueHdIecAudioOutput(track.output, 48000)
        // More bursts from one buffer than the pending buffer first holds (two)
        val stream = TrueHdTestStreams.steadyStream(72)
        val bursts = burstCount(stream)
        assertTrue(bursts >= 3)
        val buffer = trueHdBuffer(stream)
        val size = buffer.remaining()

        repeat(bursts - 1) {
            assertFalse(output.write(buffer, 4, 0))
            // Media3 takes a buffer with nothing remaining as handled: it must stay whole for the retry
            assertEquals(size, buffer.remaining())
        }
        assertTrue(output.write(buffer, 4, 0))
        assertFalse(buffer.hasRemaining())
        assertEquals(bursts * TrueHdMatPacker.BURST_SIZE, track.taken.size())
    }

    @Test
    fun zeroByteAndMidBurstWritesMatchAnUninterruptedWrite() {
        // 100 access units: 4 full frames and a partial one
        val stream = TrueHdTestStreams.steadyStream(100, size = 2000)
        val reference = TrueHdMatPacker()
        val expected = java.io.ByteArrayOutputStream()
        for (au in stream) reference.pack(au, 0, au.size)
        reference.finish()
        while (true) expected.write(reference.nextBurst() ?: break)

        val uninterrupted = play(stream, 10, ScriptedTrack(listOf(Int.MAX_VALUE)))
        val interrupted = play(stream, 10, ScriptedTrack(listOf(0, 1000, 0, TrueHdMatPacker.BURST_SIZE, 30001, 0, 200000)))

        assertEquals(5 * TrueHdMatPacker.BURST_SIZE, uninterrupted.size)
        assertArrayEquals(expected.toByteArray(), uninterrupted)
        assertArrayEquals(uninterrupted, interrupted)
    }

    @Test
    fun theTailIsWrittenOnceBeforeTheTrackStops() {
        val track = ScriptedTrack(listOf(Int.MAX_VALUE))
        val output = TrueHdIecAudioOutput(track.output, 48000)
        // 30 access units: one full frame, and six in the frame being filled
        assertTrue(output.write(trueHdBuffer(TrueHdTestStreams.steadyStream(30, size = 2000)), 30, 0))
        assertEquals(TrueHdMatPacker.BURST_SIZE, track.taken.size())

        output.stop()
        repeat(3) { output.positionUs }

        assertEquals(1, track.stops)
        assertEquals(2 * TrueHdMatPacker.BURST_SIZE, track.takenAtStop)
        assertEquals(2 * TrueHdMatPacker.BURST_SIZE, track.taken.size())
    }

    @Test
    fun aShortWriteOfTheTailIsFinishedBeforeTheTrackStops() {
        val track = ScriptedTrack(listOf(Int.MAX_VALUE))
        val output = TrueHdIecAudioOutput(track.output, 48000)
        assertTrue(output.write(trueHdBuffer(TrueHdTestStreams.steadyStream(30, size = 2000)), 30, 0))
        // The track is full when the stream ends
        track.accept = listOf(0, 1000, 0, 30000)

        output.stop()
        assertEquals(0, track.stops)
        while (track.stops == 0) output.positionUs
        repeat(3) { output.positionUs }

        assertEquals(1, track.stops)
        assertEquals(2 * TrueHdMatPacker.BURST_SIZE, track.takenAtStop)
        assertEquals(2 * TrueHdMatPacker.BURST_SIZE, track.taken.size())
    }

    @Test
    fun endingOnAFrameBoundaryAddsNoBurst() {
        // 24 access units fill one frame, 48 two
        for (frames in 1..2) {
            val stream = TrueHdTestStreams.steadyStream(24 * frames, size = 2000)
            assertEquals(frames * TrueHdMatPacker.BURST_SIZE, play(stream, 8, ScriptedTrack(listOf(Int.MAX_VALUE))).size)
        }
    }

    @Test
    fun flushDropsPendingBurstsAndThePackersState() {
        val track = ScriptedTrack(listOf(0))
        val output = TrueHdIecAudioOutput(track.output, 48000)
        val buffer = trueHdBuffer(TrueHdTestStreams.steadyStream(48))
        assertFalse(output.write(buffer, 3, 0))
        assertTrue(buffer.hasRemaining())

        output.flush()

        verify { track.output.flush() }
        // Nothing pending: an empty buffer is handled at once, without writing to the track
        assertTrue(output.write(ByteBuffer.allocateDirect(0), 0, 0))
        assertEquals(1, track.writes)
    }

    @Test
    fun flushDiscardsTheFrameBeingFilled() {
        val track = ScriptedTrack(listOf(Int.MAX_VALUE))
        val output = TrueHdIecAudioOutput(track.output, 48000)
        // Ten access units: no burst yet, all in the frame being filled
        assertTrue(output.write(trueHdBuffer(TrueHdTestStreams.steadyStream(10, size = 2000)), 10, 0))
        assertEquals(0, track.writes)

        output.flush()
        output.stop()

        // Nothing from before the seek plays after it
        assertEquals(0, track.writes)
        assertEquals(1, track.stops)
    }

    @Test
    fun reportsTrueHdTimingAndKeepsTheBurstsAtUnity() {
        val track = mockk<AudioOutput>(relaxed = true)
        every { track.sampleRate } returns 192000
        every { track.bufferSizeInFrames } returns 38400L // 200 ms
        val output = TrueHdIecAudioOutput(track, 48000)

        assertEquals(48000, output.sampleRate)
        // Media3 divides by TrueHD's maximum byte rate: 200 ms of it
        assertEquals(612500L, output.bufferSizeInFrames)
        output.setVolume(0.5f)
        verify(exactly = 0) { track.setVolume(any()) }
    }

    /** An IEC track taking [accept] bytes per write, in turn, and recording what it took. */
    private class ScriptedTrack(
        var accept: List<Int>,
    ) {
        val taken = java.io.ByteArrayOutputStream()
        var writes = 0
        var stops = 0
        var takenAtStop = -1
        val output =
            mockk<AudioOutput>(relaxed = true).also { track ->
                every { track.write(any(), any(), any()) } answers {
                    val pending = firstArg<ByteBuffer>()
                    val bytes = ByteArray(minOf(pending.remaining(), accept[writes++ % accept.size]))
                    pending.get(bytes)
                    taken.write(bytes)
                    !pending.hasRemaining()
                }
                every { track.stop() } answers {
                    stops++
                    takenAtStop = taken.size()
                }
                every { track.positionUs } returns 0L
            }
    }

    /**
     * Plays [stream] as Media3 does: each buffer of [accessUnitsPerBuffer] retried until it is handled, then stop
     * and position polls until the track stops. Returns what the track took.
     */
    private fun play(
        stream: List<ByteArray>,
        accessUnitsPerBuffer: Int,
        track: ScriptedTrack,
    ): ByteArray {
        val output = TrueHdIecAudioOutput(track.output, 48000)
        for (accessUnits in stream.chunked(accessUnitsPerBuffer)) {
            val buffer = trueHdBuffer(accessUnits)
            val size = buffer.remaining()
            var tries = 0
            while (!output.write(buffer, accessUnits.size, 0)) {
                assertEquals(size, buffer.remaining())
                assertTrue(++tries < 1000)
            }
            assertFalse(buffer.hasRemaining())
        }
        output.stop()
        var polls = 0
        while (track.stops == 0) {
            output.positionUs
            assertTrue(++polls < 1000)
        }
        repeat(3) { output.positionUs }
        assertEquals(1, track.stops)
        assertEquals(track.taken.size(), track.takenAtStop)
        return track.taken.toByteArray()
    }

    private fun burstCount(stream: List<ByteArray>): Int {
        val packer = TrueHdMatPacker()
        var bursts = 0
        for (au in stream) {
            packer.pack(au, 0, au.size)
            while (packer.nextBurst() != null) bursts++
        }
        return bursts
    }

    private fun iecOutput(encoding: Int = AudioFormat.ENCODING_IEC61937): AudioTrackAudioOutput {
        val track = mockk<AudioTrack>()
        every { track.audioFormat } returns encoding
        return mockk<AudioTrackAudioOutput>(relaxed = true).also { every { it.audioTrack } returns track }
    }

    private fun trueHdBuffer(accessUnits: List<ByteArray>): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(accessUnits.sumOf { it.size }).order(ByteOrder.nativeOrder())
        for (au in accessUnits) buffer.put(au)
        buffer.flip()
        return buffer
    }
}
