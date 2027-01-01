@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorsFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.zip.CRC32

/** key_frames.mkv: 6 seconds of FFmpeg's testsrc2 in HEVC, a key frame every second, with sound between the pictures. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [30])
class KeyFrameReaderTest {
    private val file = checkNotNull(javaClass.getResourceAsStream("/key_frames.mkv")).readBytes()

    /** Size and checksum of every key frame, with start codes. Made without Media3. */
    private val frames =
        listOf(
            1260 to 0x5e728795L,
            1663 to 0x6b430cf7L,
            1787 to 0xf566350eL,
            1762 to 0x1efc9a81L,
            1624 to 0xb32a5c31L,
            1903 to 0x8f31004bL,
        )

    private class Counting(
        private val source: DataSource,
    ) : DataSource by source {
        var opened = 0
        var closed = 0
        var bytes = 0

        override fun open(dataSpec: DataSpec): Long = source.open(dataSpec).also { opened++ }

        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int = source.read(buffer, offset, minOf(length, 1000)).also { if (it > 0) bytes += it }

        override fun close() {
            closed++
            source.close()
        }
    }

    private fun reader(
        source: DataSource,
        largest: Int = 1 shl 20,
    ) = KeyFrameReader(source, Uri.parse("http://server/film"), DefaultExtractorsFactory(), largest)

    private fun check(
        frame: ByteArray?,
        expected: Pair<Int, Long>,
    ) = assertEquals(expected, frame?.let { it.size to CRC32().apply { update(it) }.value })

    @Test
    fun readsTheKeyFrameAtOrBeforeATime() {
        reader(ByteArrayDataSource(file)).use {
            val format = checkNotNull(it.open())
            assertEquals(MimeTypes.VIDEO_H265, format.sampleMimeType)
            assertTrue(KeyFrameReader.canRead(format) && KeyFrameReader.header(format).contentEquals(format.initializationData.single()))
            assertTrue(it.durationUs in 5_900_000..6_200_000)
            for (second in listOf(3, 0, 5, 1, 1, 4, 2)) check(it.read(second * 1_000_000L + 700_000), frames[second])
        }
    }

    /** key_frames_later.mkv: its second cluster starts at 5.04 s, the first key frame in it is at 5.83 s. */
    @Test
    fun passesOverPicturesBeforeTheKeyFrame() {
        val later = checkNotNull(javaClass.getResourceAsStream("/key_frames_later.mkv")).readBytes()
        reader(ByteArrayDataSource(later)).use {
            it.open()
            check(it.read(6_000_000), 196 to 0x8e428252L)
            check(it.read(0), 132 to 0xb7e3170L)
        }
    }

    /** key_frames_shared.mkv: two clusters, each with two key frames, at 0, 1, 2 and 3 s. */
    @Test
    fun takesTheFirstKeyFrameOfASharedCluster() {
        val shared = checkNotNull(javaClass.getResourceAsStream("/key_frames_shared.mkv")).readBytes()
        reader(ByteArrayDataSource(shared)).use {
            it.open()
            check(it.read(3_500_000), 1023 to 0x93c51f1cL)
            check(it.read(500_000), 811 to 0x3a6110dL)
        }
    }

    /** key_frames_av1: 4 seconds of testsrc2 in AV1, 10 bits, top-left color, a key frame every second. Sizes and checksums from ffprobe. */
    @Test
    fun readsAv1FromBothContainers() {
        val expected =
            listOf(
                2130 to 0xfbabf5ebL,
                2405 to 0x3d22a139L,
                2462 to 0x2df49a19L,
                2524 to 0x7388e829L,
            )
        for (container in listOf("mkv", "mp4")) {
            val film = checkNotNull(javaClass.getResourceAsStream("/key_frames_av1.$container")).readBytes()
            reader(ByteArrayDataSource(film)).use {
                val format = checkNotNull(it.open())
                assertEquals(MimeTypes.VIDEO_AV1, format.sampleMimeType)
                assertTrue(KeyFrameReader.canRead(format))
                val header = KeyFrameReader.header(format)
                assertEquals("$container: a sequence header with its size", 0x0A, header.first().toInt())
                assertEquals(2, ChromaSps.read(listOf(header), format.sampleMimeType))
                for (second in listOf(3, 0, 2, 1)) check(it.read(second * 1_001_000L + 500_000), expected[second])
            }
        }
    }

    @Test
    fun leavesOutWhatLiesBetween() {
        val source = Counting(ByteArrayDataSource(file))
        reader(source).use {
            it.open()
            val before = source.bytes
            it.read(4_000_000)
            assertTrue("${source.bytes - before} bytes for a picture of ${frames[4].first}", source.bytes - before < frames[4].first + 4000)
        }
        assertTrue(source.closed >= source.opened)
    }

    @Test
    fun refusesWhatItCannotUse() {
        reader(ByteArrayDataSource(ByteArray(5000) { it.toByte() })).use { assertNull(it.open()) }
        reader(ByteArrayDataSource(file), largest = 1000).use {
            it.open()
            assertThrows(IOException::class.java) { it.read(2_000_000) }
        }
    }

    @Test
    fun anInterruptStopsIt() {
        reader(ByteArrayDataSource(file)).use {
            it.open()
            Thread.currentThread().interrupt()
            assertThrows(InterruptedException::class.java) { it.read(2_000_000) }
            Thread.interrupted()
        }
    }
}
