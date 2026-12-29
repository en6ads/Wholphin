@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.SubtitleParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.random.Random

/**
 * Times are in frames here: picture 5 has the decode time 5 * [FRAME_US]. The output checks every sample's bytes too,
 * because a held sample's data has to be found again behind the data written since.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [30])
class Vc1FrameTimesTest {
    private val output = RecordingTrack()
    private val track = Vc1FrameTimesTrackOutput(output)
    private var next = 0

    @Test
    fun readsWhetherASequenceHasInterlacedPictures() {
        assertEquals(false, vc1Interlace(PROGRESSIVE, PROGRESSIVE.size))
        assertEquals(true, vc1Interlace(INTERLACED, INTERLACED.size))
        assertEquals(true, vc1Interlace(byteArrayOf(9, 9) + INTERLACED, INTERLACED.size + 2))
        // Cut short, no header, and Main Profile
        assertNull(vc1Interlace(PROGRESSIVE, 9))
        assertNull(vc1Interlace(frame(0xC0), 5))
        assertNull(vc1Interlace(bytes(0, 0, 1, 0x0F, 0x4A, 0, 0, 0, 0, 0), 10))
    }

    @Test
    fun readsTheFrameRate() {
        // FRAMERATE_FLAG 1, FRAMERATEIND 0, FRAMERATENR, FRAMERATEDR
        assertEquals(24000 / 1001f, vc1FrameRate(sequence("10" + "00000001" + "0010")))
        assertEquals(24f, vc1FrameRate(sequence("10" + "00000001" + "0001")))
        assertEquals(25f, vc1FrameRate(sequence("10" + "00000010" + "0001")))
        assertEquals(30000 / 1001f, vc1FrameRate(sequence("10" + "00000011" + "0010")))
        assertEquals(60000 / 1001f, vc1FrameRate(sequence("10" + "00000101" + "0010")))
        // FRAMERATEIND 1, FRAMERATEEXP: 768 / 32
        assertEquals(24f, vc1FrameRate(sequence("11" + "0000001011111111")))
        // Behind an aspect ratio, one from the table and one of its own
        assertEquals(24f, vc1FrameRate(sequence("10" + "00000001" + "0001", aspect = "1" + "0001")))
        assertEquals(24f, vc1FrameRate(sequence("10" + "00000001" + "0001", aspect = "1" + "1111" + "0001000000001001")))
        // Behind bytes which need emulation prevention
        val escaped = sequence("10" + "00000001" + "0001", displaySize = "0".repeat(28))
        assertTrue(escaped.drop(4).windowed(3).any { it == listOf<Byte>(0, 0, 3) })
        assertEquals(24f, vc1FrameRate(escaped))
        // In front of the entry point header, as in a file
        assertEquals(24f, vc1FrameRate(sequence("10" + "00000001" + "0001") + bytes(0, 0, 1, 0x0E, 0x5A, 0xDF)))
    }

    @Test
    fun hasNoFrameRateWithoutOneInTheHeader() {
        assertNull("no display extension", vc1FrameRate(PROGRESSIVE))
        assertNull("no frame rate", vc1FrameRate(sequence("0")))
        assertNull("unknown numerator", vc1FrameRate(sequence("10" + "00001000" + "0001")))
        assertNull("unknown denominator", vc1FrameRate(sequence("10" + "00000001" + "0011")))
        assertNull("out of range", vc1FrameRate(sequence("11" + "1111111111111111")))
        assertNull("Main Profile", vc1FrameRate(bytes(0, 0, 1, 0x0F, 0x4A) + ByteArray(20)))
        assertNull("no header", vc1FrameRate(frame(I, 60)))
        val whole = sequence("10" + "00000001" + "0001")
        for (size in 0..whole.size - 3) assertNull("cut to $size", vc1FrameRate(whole.copyOf(size)))
    }

    @Test
    fun passesTheFrameRateOnToTheDecoder() {
        start(FILM)
        assertEquals(24000 / 1001f, output.format?.frameRate)
        assertEquals(listOf(FILM.toList()), output.format?.initializationData?.map { it.toList() })

        start()
        assertEquals("none in the header", Format.NO_VALUE.toFloat(), output.format?.frameRate)

        track.format(vc1Format(FILM).buildUpon().setFrameRate(25f).build())
        assertEquals("the file's own", 25f, output.format?.frameRate)
    }

    @Test
    fun tellsReferencePicturesFromBPictures() {
        // PTYPE: P 0, B 10, I 110, BI 1110, skipped 1111
        assertEquals("P B I BI skipped", listOf(true, false, true, false, true), references(false, 0x00, 0x80, 0xC0, 0xE0, 0xF2))
        assertEquals("the bits after the type", listOf(true, false, true, false), references(false, 0x7F, 0xBF, 0xDF, 0xEF))
        // FCM 0, a progressive picture
        assertEquals(listOf(true, false, true, false, true), references(true, 0x00, 0x40, 0x60, 0x70, 0x78))
        // FCM 10, an interlaced frame
        assertEquals(listOf(true, false, true, false, true), references(true, 0x80, 0xA0, 0xB0, 0xB8, 0xBC))
        // FCM 11, two fields: I/I I/P P/I P/P B/B B/BI BI/B BI/BI
        assertEquals(
            listOf(true, true, true, true, false, false, false, false),
            references(true, 0xC0, 0xC8, 0xD0, 0xD8, 0xE0, 0xE8, 0xF0, 0xF8),
        )
    }

    @Test
    fun findsThePictureBehindItsHeadersAndWithoutAStartCode() {
        assertFalse(isVc1ReferencePicture(PROGRESSIVE + frame(B), PROGRESSIVE.size + 5, false))
        assertFalse(isVc1ReferencePicture(bytes(B, 1, 2, 3), 4, false))
        assertTrue(isVc1ReferencePicture(bytes(I, 1, 2, 3), 4, false))
        // Headers only, and nothing
        assertTrue(isVc1ReferencePicture(PROGRESSIVE, PROGRESSIVE.size, false))
        assertTrue(isVc1ReferencePicture(ByteArray(0), 0, false))
    }

    @Test
    fun givesAReferencePictureTheTimeOfTheNextOne() {
        start()
        write(I, P, B, B, P, B, P)
        assertTimes(1, 4, 2, 3, 6, 5)

        track.endOfInput()

        assertTimes(1, 4, 2, 3, 6, 5, 7)
    }

    @Test
    fun showsEveryPictureInDisplayOrderOneFrameApart() {
        start()
        write(I, P, B, B, P, B, B, P, SKIPPED, P, B, I, B, B, P, SKIPPED, SKIPPED, B, P, P)
        track.endOfInput()

        assertEquals((1..20).map { it * FRAME_US }, output.samples.map { it.timeUs }.sorted())
        // B pictures keep their own time
        output.samples.filterIndexed { i, _ -> i in listOf(2, 3, 5, 6, 10, 12, 13, 17) }.forEach {
            assertEquals(it.number * FRAME_US, it.timeUs)
        }
    }

    @Test
    fun treatsInterlacedPicturesTheSame() {
        start(INTERLACED)
        write(0xC8, 0xD8, 0xE0, 0xE8, 0xD8, 0xF0, 0xD8)
        assertTimes(1, 4, 2, 3, 6, 5)
    }

    @Test
    fun followsASequenceHeaderInTheStream() {
        start()
        // 0xD8 is an I picture in a progressive sequence and P/P fields in an interlaced one; 0xE0 is BI and B/B.
        writeData(INTERLACED + frame(0xC8))
        write(0xD8, 0xE0, 0xD8, 0x40, 0xD8)
        assertTimes(1, 3, 2, 5, 4)
    }

    @Test
    fun leavesDisplayTimesAlone() {
        start()
        // A file which has the times this class would make
        writeAll(I to 0, P to 3, B to 1, B to 2, P to 5, B to 4)
        assertTimes(0, 3, 1, 2, 5, 4)

        track.endOfInput()

        assertEquals(6, output.samples.size)
    }

    @Test
    fun leavesAStreamWithoutBPicturesAlone() {
        start()
        write(I, *IntArray(30) { P })
        assertTimes(*IntArray(8) { it })

        track.endOfInput()

        assertTimes(*IntArray(31) { it })
    }

    @Test
    fun leavesDisplayTimesAloneAfterALongStartWithoutBPictures() {
        start()
        write(I, *IntArray(23) { P })
        writeAll(P to 26, B to 24, B to 25, P to 27)
        assertTimes(*IntArray(24) { it }, 26, 24, 25, 27)
    }

    @Test
    fun changesTheTimesOnceABPictureTells() {
        start()
        write(I, *IntArray(22) { if (it % 3 == 0) SKIPPED else P })
        assertEquals(0, output.samples.size)

        write(P)
        assertTimes(0)
        write(B, P)

        // Only the first picture had to go before: it stays for two frames.
        assertTimes(0, *IntArray(22) { it + 2 }, 25, 24)
    }

    @Test
    fun handlesAStartWithoutBPicturesOfAnyLength() {
        for (count in 1..60) {
            val shown = (0..<count).map { P to it }
            // Display times stay
            output.reset()
            start()
            writeAll(*shown.toTypedArray(), P to count + 2, B to count, B to count + 1, P to count + 4, B to count + 3)
            track.endOfInput()
            assertTimes(*IntArray(count) { it }, count + 2, count, count + 1, count + 4, count + 3)

            // Decode times change, and every picture is shown for one frame, but for one at most
            output.reset()
            start()
            next = 0
            write(*IntArray(count) { P }, P, B, B, P, B)
            track.endOfInput()
            val times = output.samples.map { (it.timeUs / FRAME_US).toInt() }
            assertEquals(listOf(count + 3, count + 1, count + 2, count + 5, count + 4), times.drop(count))
            val passed = maxOf(0, count + 2 - 24)
            assertEquals((0..<count).map { if (it < passed) it else it + 1 }, times.take(count))
        }
    }

    @Test
    fun holdsNoMoreThanASecond() {
        start()
        for (i in 1..200) {
            write(if (i % 50 == 1) I else P)
            assertEquals(maxOf(0, i - 23), output.samples.size)
        }
    }

    @Test
    fun isNotMisledByBPicturesWithoutTheirReferencePicture() {
        // After a seek or missing data, the first B pictures follow each other: with display times they go up as well.
        start()
        write(I, P)
        seek()
        writeAll(B to 51, B to 52, P to 56, B to 54, B to 55)
        assertTimes(51, 52, 56, 54, 55)
        seek()
        next = 80
        write(P, P)
        assertTimes(80, 81)
    }

    @Test
    fun keepsLookingAfterASeek() {
        start()
        write(I, P, P)
        seek()
        next = 50
        write(I, P, B, P)
        assertTimes(51, 53, 52)
    }

    @Test
    fun treatsRandomFilesByTheirTimes() {
        val random = Random(17)
        repeat(300) { round ->
            // Pictures in decode order, with their place in display order
            val pictures = mutableListOf<Pair<Int, Int>>()
            var time = 0
            val withoutB = random.nextInt(40)
            while (pictures.size < 120) {
                val between = if (pictures.size <= withoutB) 0 else random.nextInt(4)
                pictures += (if (random.nextInt(9) == 0) I else P) to time + between
                repeat(between) { pictures += B to time + it }
                time += between + 1
            }
            output.reset()
            start()
            writeAll(*pictures.toTypedArray())
            track.endOfInput()
            assertEquals("display times, round $round", pictures.map { it.second * FRAME_US }, output.samples.map { it.timeUs })

            output.reset()
            start()
            next = 0
            write(*pictures.map { it.first }.toIntArray())
            track.endOfInput()
            // One frame later than in display order, once the first B picture has told
            val passed = maxOf(0, pictures.indexOfFirst { it.first == B } + 1 - 24)
            val expected = pictures.mapIndexed { i, (_, place) -> (if (i < passed) place else place + 1) * FRAME_US }
            assertEquals("decode times, round $round", expected, output.samples.map { it.timeUs })
        }
    }

    @Test
    fun keepsOwnTimesWhenAShortFileEndsUndecided() {
        start()
        write(I, P, P)
        track.endOfInput()
        assertTimes(0, 1, 2)
    }

    @Test
    fun doesNotHoldAPictureOverMissingData() {
        start()
        write(I, P, B, P, B)
        next = 200
        write(P, B, P)
        // The P picture before the gap is shown right after the last B picture, not 195 frames later.
        assertTimes(1, 3, 2, 5, 4, 202, 201)
    }

    @Test
    fun keepsGoingWhenTimesJumpBack() {
        start()
        write(I, P, B, P, B)
        next = 0
        write(P, B, P)
        assertTimes(1, 3, 2, 5, 4, 2, 1)
    }

    @Test
    fun doesNotHoldBPicturesWithoutAReferencePictureBeforeThem() {
        start()
        write(I, P, B, P)
        seek()
        next = 50
        write(B, B, I, B, P)
        assertTimes(50, 51, 54, 53)
    }

    @Test
    fun dropsHeldPicturesOnASeek() {
        start()
        write(I, P, B, P, B)
        assertTimes(1, 3, 2)
        seek()
        next = 100
        write(I, P, B, P)

        // Decode times are known by now: nothing is held to find out again.
        assertTimes(101, 103, 102)
    }

    @Test
    fun givesUpHoldingWhenNoReferencePictureComes() {
        start()
        write(I, P, *IntArray(40) { B })
        assertEquals(42, output.samples.size)
        output.samples.drop(2).forEach { assertEquals(it.number * FRAME_US, it.timeUs) }
    }

    @Test
    fun keepsFlagsAndSizes() {
        start()
        writeAt(0, frame(I, 300), C.BUFFER_FLAG_KEY_FRAME)
        next = 1
        write(P, B)
        writeAt(3 * FRAME_US, frame(I, 7), C.BUFFER_FLAG_KEY_FRAME)
        writeAt(4 * FRAME_US, frame(P, 9))
        assertEquals(listOf(C.BUFFER_FLAG_KEY_FRAME, 0, 0, C.BUFFER_FLAG_KEY_FRAME), output.samples.map { it.flags })
        assertArrayEquals(frame(I, 300), output.samples[0].data)
        assertArrayEquals(frame(I, 7), output.samples[3].data)
    }

    @Test
    fun leavesOtherTracksAlone() {
        val h264 =
            vc1Format(FILM)
                .buildUpon()
                .setSampleMimeType(MimeTypes.VIDEO_H264)
                .build()
        val mp4 =
            vc1Format(FILM)
                .buildUpon()
                .setContainerMimeType(MimeTypes.VIDEO_MP4)
                .build()
        val withoutHeader =
            vc1Format(PROGRESSIVE)
                .buildUpon()
                .setInitializationData(emptyList())
                .build()
        listOf(h264, mp4, withoutHeader).forEach { format ->
            val plain = RecordingTrack()
            val other = Vc1FrameTimesTrackOutput(plain)
            other.format(format)
            listOf(I, P, B, P).forEachIndexed { i, picture ->
                val data = frame(picture)
                other.sampleData(ParsableByteArray(data), data.size)
                other.sampleMetadata(i * FRAME_US, 0, data.size, 0, null)
                assertEquals("passed at once", i + 1, plain.samples.size)
            }
            assertEquals(listOf(0, 1, 2, 3).map { it * FRAME_US }, plain.samples.map { it.timeUs })
            assertEquals(format, plain.format)
        }
    }

    /** Through media3's own Matroska reader, which has to mark the track as this class expects it. */
    @Test
    fun repairsAMatroskaFile() {
        val pictures = listOf(I, P, B, B, P, B, SKIPPED, B, P)
        val file = matroska(pictures.map { frame(it, 40) })
        val video = RecordingTrack()
        val delegate = ExtractorsFactory { arrayOf<Extractor>(MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED)) }
        val extractor = Vc1FrameTimesExtractorsFactory(delegate).createExtractors().single()
        extractor.init(
            object : ExtractorOutput {
                override fun track(
                    id: Int,
                    type: Int,
                ): TrackOutput = video

                override fun endTracks() = Unit

                override fun seekMap(seekMap: SeekMap) = Unit
            },
        )

        read(extractor, file)

        assertEquals(MimeTypes.VIDEO_VC1, video.format?.sampleMimeType)
        assertEquals("the reader has none itself", 24000 / 1001f, video.format?.frameRate)
        // The file has whole milliseconds, 40 for each frame.
        assertEquals(listOf(1, 4, 2, 3, 6, 5, 8, 7, 9).map { it * 40_000L }, video.samples.map { it.timeUs })
        pictures.forEachIndexed { i, picture -> assertArrayEquals(frame(picture, 40), video.samples[i].data) }

        // Again after a seek to the pictures, the way the player does it
        val cluster = file.indexOfFirstCluster()
        video.reset()
        extractor.seek(cluster.toLong(), 0)
        read(extractor, file, cluster)
        assertEquals(listOf(1, 4, 2, 3, 6, 5, 8, 7, 9).map { it * 40_000L }, video.samples.map { it.timeUs })
    }

    private fun read(
        extractor: Extractor,
        file: ByteArray,
        start: Int = 0,
    ) {
        val stream = ByteArrayInputStream(file, start, file.size - start)
        val input =
            DefaultExtractorInput(
                { buffer, offset, length -> stream.read(buffer, offset, length) },
                start.toLong(),
                file.size.toLong(),
            )
        val position = PositionHolder()
        var result = Extractor.RESULT_CONTINUE
        while (result == Extractor.RESULT_CONTINUE) result = extractor.read(input, position)
        assertEquals(Extractor.RESULT_END_OF_INPUT, result)
    }

    private fun ByteArray.indexOfFirstCluster(): Int {
        val id = bytes(0x1F, 0x43, 0xB6, 0x75)
        return (0..size - 4).first { copyOfRange(it, it + 4).contentEquals(id) }
    }

    /** The player empties the output when it seeks. */
    private fun seek() {
        output.reset()
        track.seek()
    }

    private fun start(header: ByteArray = PROGRESSIVE) = track.format(vc1Format(header))

    private fun vc1Format(header: ByteArray): Format =
        Format
            .Builder()
            .setSampleMimeType(MimeTypes.VIDEO_VC1)
            .setContainerMimeType(MimeTypes.VIDEO_MATROSKA)
            .setInitializationData(listOf(header))
            .build()

    /** One picture for each header byte, at the next decode times. */
    private fun write(vararg pictures: Int) = pictures.forEach { writeData(frame(it, 5 + next % 7)) }

    private fun writeData(data: ByteArray) = writeAt(next * FRAME_US, data).also { next++ }

    /** Pictures with times of their own, in frames. */
    private fun writeAll(vararg pictures: Pair<Int, Int>) = pictures.forEach { (picture, time) -> writeAt(time * FRAME_US, frame(picture)) }

    /** Writes a sample the way the Matroska reader does: in parts, from the file or from memory. */
    private fun writeAt(
        timeUs: Long,
        data: ByteArray,
        flags: Int = 0,
    ) {
        if (output.written % 2 == 0) {
            track.sampleData(ParsableByteArray(data), 3)
            track.sampleData(ParsableByteArray(data.copyOfRange(3, data.size)), data.size - 3)
        } else {
            val stream = ByteArrayInputStream(data)
            var left = data.size
            while (left > 0) left -= track.sampleData(DataReader { b, o, l -> stream.read(b, o, minOf(l, 2)) }, left, false)
        }
        track.sampleMetadata(timeUs, flags, data.size, 0, null)
    }

    private fun assertTimes(vararg frames: Int) =
        assertEquals(frames.toList(), output.samples.map { (it.timeUs / FRAME_US).toInt() }).also {
            output.samples.forEach { assertEquals(0L, it.timeUs % FRAME_US) }
        }

    private fun references(
        interlaced: Boolean,
        vararg pictures: Int,
    ) = pictures.map { isVc1ReferencePicture(frame(it), 5, interlaced) }

    private class Recorded(
        val timeUs: Long,
        val flags: Int,
        val data: ByteArray,
        /** Its place in decode order. */
        val number: Int,
    )

    /** Finds each sample's data the way media3's sample queue does. */
    private class RecordingTrack : TrackOutput {
        private val bytes = ByteArrayOutputStream()
        val samples = mutableListOf<Recorded>()
        var format: Format? = null
        val written get() = bytes.size()
        private var end = 0

        override fun format(format: Format) {
            this.format = format
        }

        override fun sampleData(
            input: DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            sampleDataPart: Int,
        ): Int {
            val buffer = ByteArray(length + 3)
            val read = input.read(buffer, 3, length)
            if (read > 0) bytes.write(buffer, 3, read)
            return read
        }

        override fun sampleData(
            data: ParsableByteArray,
            length: Int,
            sampleDataPart: Int,
        ) {
            val buffer = ByteArray(length)
            data.readBytes(buffer, 0, length)
            bytes.write(buffer)
        }

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?,
        ) {
            val start = bytes.size() - offset - size
            assertEquals("the sample follows the one before it", end, start)
            end = start + size
            samples += Recorded(timeUs, flags, bytes.toByteArray().copyOfRange(start, end), samples.size)
        }

        fun reset() {
            bytes.reset()
            samples.clear()
            end = 0
        }
    }

    private companion object {
        const val FRAME_US = 41_708L

        // The first byte of a picture in a progressive sequence
        const val I = 0xC0
        const val P = 0x00
        const val B = 0x80
        const val SKIPPED = 0xF2

        fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

        /** Advanced Profile, 1920x1080. The last byte has PULLDOWN, INTERLACE and TFCNTRFLAG. */
        val PROGRESSIVE = bytes(0, 0, 1, 0x0F, 0xDA, 0x3E, 0x3B, 0xF2, 0x1B, 0x80)
        val INTERLACED = bytes(0, 0, 1, 0x0F, 0xDA, 0x3E, 0x3B, 0xF2, 0x1B, 0xC0)

        /** PROGRESSIVE with a display extension: DISP_HORIZ_SIZE and DISP_VERT_SIZE, the aspect ratio and the frame rate. */
        fun sequence(
            rate: String,
            aspect: String = "0",
            displaySize: String = "00011101111111" + "00010000110111",
        ): ByteArray {
            val start = PROGRESSIVE.drop(4).take(5).joinToString("") { (it.toInt() and 0xFF).toString(2).padStart(8, '0') }
            // PULLDOWN INTERLACE TFCNTRFLAG FINTERPFLAG RESERVED PSF DISPLAY_EXT, and a 1 at the end
            val bits = start + "1000101" + displaySize + aspect + rate + "1"
            val data = bits.padEnd((bits.length + 7) / 8 * 8, '0').chunked(8).map { it.toInt(2) }
            val escaped = mutableListOf(0, 0, 1, 0x0F)
            var zeros = 0
            data.forEach {
                if (zeros == 2 && it <= 3) {
                    escaped += 3
                    zeros = 0
                }
                escaped += it
                zeros = if (it == 0) zeros + 1 else 0
            }
            return bytes(*escaped.toIntArray())
        }

        /** 23.976 pictures per second */
        val FILM = sequence("10" + "00000001" + "0010")

        fun frame(
            picture: Int,
            size: Int = 5,
        ) = bytes(0, 0, 1, 0x0D, picture) + ByteArray(size - 5) { (it * 31 or 1).toByte() }

        private fun element(
            id: Long,
            content: ByteArray,
        ): ByteArray {
            val idBytes = (7 downTo 0).map { (id shr 8 * it).toByte() }.dropWhile { it == 0.toByte() }.toByteArray()
            val size = ByteArray(4) { (content.size shr 8 * (3 - it)).toByte() }
            return idBytes + bytes(0x10 or size[0].toInt(), size[1].toInt(), size[2].toInt(), size[3].toInt()) + content
        }

        private fun number(
            id: Long,
            value: Int,
        ) = element(id, bytes(value shr 24, value shr 16, value shr 8, value))

        /** A Matroska file with one V_MS/VFW/FOURCC WVC1 track and a frame every 40 ms. */
        fun matroska(frames: List<ByteArray>): ByteArray {
            val bitmapInfo = ByteArray(40)
            "WVC1".toByteArray().copyInto(bitmapInfo, 16)
            val track =
                number(0xD7, 1) + number(0x73C5, 1) + number(0x83, 1) +
                    element(0x86, "V_MS/VFW/FOURCC".toByteArray()) +
                    element(0x63A2, bitmapInfo + byteArrayOf(0) + FILM) +
                    element(0xE0, number(0xB0, 1920) + number(0xBA, 1080))
            val blocks =
                frames.mapIndexed { i, data -> element(0xA3, bytes(0x81, i * 40 shr 8, i * 40, if (i == 0) 0x80 else 0) + data) }
            return element(0x1A45DFA3, element(0x4282, "matroska".toByteArray())) +
                element(
                    0x18538067,
                    element(0x1549A966, number(0x2AD7B1, 1_000_000)) +
                        element(0x1654AE6B, element(0xAE, track)) +
                        element(0x1F43B675, number(0xE7, 0) + blocks.reduce { a, b -> a + b }),
                )
        }
    }
}
