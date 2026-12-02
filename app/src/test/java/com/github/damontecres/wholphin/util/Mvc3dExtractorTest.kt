@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.TrackOutput
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MVC (Blu-ray 3D) tracks are recognised by the "mvcC" mapping in the first MB of the stream and marked on their
 * video Format; nothing else is marked. The Cluster header parser of the corrupt-data recovery reads timestamps.
 */
class Mvc3dExtractorTest {
    private val videoTrack = mockk<TrackOutput>(relaxed = true)
    private val audioTrack = mockk<TrackOutput>(relaxed = true)
    private val output = mockk<ExtractorOutput>(relaxed = true)
    private val extractor = mockk<Extractor>(relaxed = true)
    private val delegate =
        mockk<ExtractorsFactory> {
            every { createExtractors() } returns arrayOf(extractor)
        }

    @Test
    fun blockAddIdTypeSignatureIsMvc() {
        assertTrue(isMvcCSignature(history(0x00, 0x41, 0xe7, 0x84, 'm', 'v', 'c', 'C')))
    }

    @Test
    fun legacyCodecPrivateExtensionIsMvc() {
        assertTrue(isMvcCSignature(history(0x00, 0x00, 0x00, 0x2a, 'm', 'v', 'c', 'C')))
    }

    @Test
    fun mvcCAnywhereElseIsNot() {
        assertFalse(isMvcCSignature(history('x', 'y', 'z', 'w', 'm', 'v', 'c', 'C')))
        assertFalse(isMvcCSignature(history(0x00, 0x41, 0xe7, 0x84, 'a', 'v', 'c', 'C')))
    }

    @Test
    fun marksTheH264TrackOfAStreamWithAnMvcMapping() {
        val video = sniffed(bytesWithMvcMapping())

        video.format(h264())

        val published = slot<Format>()
        verify { videoTrack.format(capture(published)) }
        assertTrue(Mvc3d.isMvc(published.captured))
    }

    @Test
    fun readsAStereoMode() {
        assertEquals(14, mkvStereoMode(history(0x00, 0x00, 0x00, 0x00, 0x53, 0xb8, 0x81, 0x0e)))
        assertEquals(13, mkvStereoMode(history(0x00, 0x00, 0x00, 0x00, 0x53, 0xb8, 0x81, 0x0d)))
        assertNull(mkvStereoMode(history(0x00, 0x00, 0x00, 0x00, 0x53, 0xb9, 0x81, 0x0e)))
        assertNull(mkvStereoMode(history(0x00, 0x00, 0x00, 0x00, 0x53, 0xb8, 0x81, 0x2e)))
    }

    @Test
    fun marksARightFirstMvcTrack() {
        val video = sniffed(bytesWithMvcMapping(stereoMode = 14))

        video.format(h264())

        val published = slot<Format>()
        verify { videoTrack.format(capture(published)) }
        assertTrue(Mvc3d.isMvc(published.captured))
        assertTrue(Mvc3d.isRightFirst(published.captured))
    }

    @Test
    fun aLeftFirstMvcTrackIsNotRightFirst() {
        val video = sniffed(bytesWithMvcMapping(stereoMode = 13))

        video.format(h264())

        val published = slot<Format>()
        verify { videoTrack.format(capture(published)) }
        assertTrue(Mvc3d.isMvc(published.captured))
        assertFalse(Mvc3d.isRightFirst(published.captured))
    }

    @Test
    fun leavesAnH264TrackWithoutAnMvcMappingAlone() {
        val format = h264()
        val video = sniffed(ByteArray(4096) { (it * 7).toByte() })

        video.format(format)

        val published = slot<Format>()
        verify { videoTrack.format(capture(published)) }
        assertSame(format, published.captured)
        assertFalse(Mvc3d.isMvc(published.captured))
    }

    @Test
    fun neverMarksAnAudioTrack() {
        val audio = sniffedTrack(bytesWithMvcMapping(), AUDIO_ID, C.TRACK_TYPE_AUDIO)
        val format =
            Format
                .Builder()
                .setSampleMimeType(MimeTypes.AUDIO_AC3)
                .build()

        audio.format(format)

        verify { audioTrack.format(format) }
    }

    @Test
    fun readsAClusterTimestamp() {
        // size vint 01 xx xx xx xx xx xx xx (8 bytes), Timestamp E7 82 0F A0 = 4000 ms
        val b = byteArrayOf(0x01, 0, 0, 0, 0, 0x12, 0x34, 0x56, 0xe7.toByte(), 0x82.toByte(), 0x0f, 0xa0.toByte())
        assertEquals(4_000_000L, mkvClusterTimeUs(b, 0))
    }

    @Test
    fun refusesWhatIsNotAClusterHeader() {
        // no Timestamp element after the size
        assertNull(mkvClusterTimeUs(byteArrayOf(0x81.toByte(), 0x42, 0x82.toByte(), 0, 0), 0))
        // size vint of 0x00: not a vint
        assertNull(mkvClusterTimeUs(byteArrayOf(0, 0xe7.toByte(), 0x81.toByte(), 1), 0))
        // the Timestamp runs past the buffer
        assertNull(mkvClusterTimeUs(byteArrayOf(0x81.toByte(), 0xe7.toByte(), 0x84.toByte(), 1), 0))
    }

    private fun sniffed(bytes: ByteArray): TrackOutput = sniffedTrack(bytes, VIDEO_ID, C.TRACK_TYPE_VIDEO)

    /** The factory's extractor, fed [bytes] through its input by the wrapped extractor's first read. */
    private fun sniffedTrack(
        bytes: ByteArray,
        id: Int,
        type: Int,
    ): TrackOutput {
        every { output.track(VIDEO_ID, C.TRACK_TYPE_VIDEO) } returns videoTrack
        every { output.track(AUDIO_ID, C.TRACK_TYPE_AUDIO) } returns audioTrack
        val wrappedOutput = slot<ExtractorOutput>()
        every { extractor.init(capture(wrappedOutput)) } returns Unit
        val input =
            mockk<ExtractorInput>(relaxed = true) {
                every { position } returns 0L
                every { read(any(), any(), any()) } answers {
                    val dst = firstArg<ByteArray>()
                    val off = secondArg<Int>()
                    val n = minOf(thirdArg<Int>(), bytes.size)
                    System.arraycopy(bytes, 0, dst, off, n)
                    n
                }
            }
        every { extractor.read(any(), any()) } answers {
            val i = firstArg<ExtractorInput>()
            i.read(ByteArray(bytes.size), 0, bytes.size)
            Extractor.RESULT_CONTINUE
        }
        val sniffing = Mvc3dExtractorsFactory(delegate).createExtractors().single()
        sniffing.init(output)
        sniffing.read(input, PositionHolder())
        return wrappedOutput.captured.track(id, type)
    }

    private fun bytesWithMvcMapping(stereoMode: Int? = null): ByteArray {
        val b = ByteArray(4096) { (it * 7).toByte() }
        // BlockAdditionMapping: BlockAddIDType 41 E7, size 84, "mvcC"
        byteArrayOf(0x41, 0xe7.toByte(), 0x84.toByte(), 'm'.code.toByte(), 'v'.code.toByte(), 'c'.code.toByte(), 'C'.code.toByte())
            .copyInto(b, 1000)
        // the Video element's StereoMode 53 B8, size 81, after the mapping (MakeMKV's order)
        stereoMode?.let { byteArrayOf(0x53, 0xb8.toByte(), 0x81.toByte(), it.toByte()).copyInto(b, 1100) }
        return b
    }

    private fun h264(): Format =
        Format
            .Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .setWidth(1920)
            .setHeight(1080)
            .build()

    /** 8 bytes, the first one read first (it ends up in the high byte). */
    private fun history(vararg b: Any): Long =
        b.fold(0L) { h, x ->
            val v =
                when (x) {
                    is Char -> x.code
                    is Int -> x
                    else -> error("byte")
                }
            (h shl 8) or (v.toLong() and 0xff)
        }

    companion object {
        const val VIDEO_ID = 1
        const val AUDIO_ID = 2
    }
}
