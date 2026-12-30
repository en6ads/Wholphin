@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util

import android.graphics.Bitmap
import android.graphics.Color
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream
import kotlin.math.abs
import kotlin.math.pow

/**
 * Subtitles go through media3's real PgsParser here. If media3 ever corrects its own formula, these tests fail, and the
 * conversion has to go.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [30])
class PgsColorsTest {
    private val cube = SubtitleWhite.FIRE_TV_CUBE_3

    @Test
    fun showsOrdinaryColorsAsTheyAre() {
        // BT.709: white, black, red, green, blue
        val shown = parser(hdr = false).show(listOf(WHITE, BLACK, c(63, 240, 102), c(173, 26, 42), c(32, 118, 240)))
        assertColors(listOf(rgb(255, 255, 255), rgb(0, 0, 0), rgb(255, 0, 0), rgb(0, 255, 0), rgb(0, 0, 255)), shown)
    }

    @Test
    fun usesTheStandardDefinitionFormulaForItsPictures() {
        val red = c(81, 240, 90) // BT.601
        assertColors(listOf(rgb(255, 0, 0)), parser(hdr = false).show(listOf(red), height = 576))
        assertColors(listOf(rgb(255, 0, 0)), parser(hdr = false).show(listOf(red), height = 480))
    }

    @Test
    fun readsStandardDefinitionPalettesAsOrdinaryOnesOnHdrFilms() {
        // A gray and a red that could be HDR colors, with no brighter one to tell. Only 4K discs have those.
        val colors = listOf(c(126), c(81, 240, 90))
        for (height in listOf(480, 576)) {
            assertColors(listOf(rgb(128, 128, 128), rgb(255, 0, 0)), parser(hdr = true).show(colors, height = height))
        }
        assertTrue(Color.red(parser(hdr = true).show(colors, height = 1080)[0]) > 140)
    }

    @Test
    fun keepsTheBrightnessOfHdrColors() {
        // The whites of real discs, and a grey. The light that the Cube makes of the result has to be the disc's.
        for (luma in listOf(90, 137, 140, 143, 148)) {
            val shown = parser(hdr = true).show(listOf(c(luma)))[0]
            assertEquals(Color.red(shown), Color.green(shown))
            assertEquals(Color.red(shown), Color.blue(shown))
            val nits = cube.nits * (Color.red(shown) / 255.0).pow(cube.gamma)
            assertEquals("luma $luma", 1.0, nits / NITS.getValue(luma), 0.015)
        }
    }

    @Test
    fun stopsAtWhiteAndKeepsTheHue() {
        assertColors(listOf(rgb(255, 255, 255), rgb(0, 0, 0)), parser(hdr = true).show(listOf(c(178), BLACK)))
        // 800 nits of yellow
        val yellow = parser(hdr = true).show(listOf(c(171, 131, 93)))[0]
        assertEquals(255, maxOf(Color.red(yellow), Color.green(yellow)))
        assertTrue(Color.blue(yellow) < 160)
    }

    @Test
    fun convertsWideColorsToTheScreensOnes() {
        // BT.709 red, green and blue of 203 nits white, as BT.2020 with the PQ curve
        val standard = SubtitleWhite.STANDARD
        val shown = parser(hdr = true, white = standard).show(listOf(c(98, 152, 110), c(132, 118, 106), c(69, 135, 167)))
        assertColors(listOf(rgb(255, 0, 0), rgb(0, 255, 0), rgb(0, 0, 255)), shown, tolerance = 14)
    }

    @Test
    fun knowsAnHdrFilmWithOrdinaryPalettes() {
        val parser = parser(hdr = true)
        assertColors(listOf(rgb(255, 255, 255), rgb(0, 0, 0)), parser.show(listOf(WHITE, BLACK)))
        // From then on, dark ones too
        assertColors(listOf(rgb(128, 128, 128)), parser.show(listOf(c(126))))
        assertColors(listOf(rgb(220, 220, 220)), parser(hdr = true).show(listOf(c(205))))
    }

    @Test
    fun keepsWhatItKnowsWhenTheUserSeeks() {
        val parser = parser(hdr = true)
        val gray = listOf(c(148))
        // Nothing tells the two kinds apart yet
        assertTrue(Color.red(parser.show(gray)[0]) > 230)
        parser.show(listOf(WHITE))
        assertColors(listOf(rgb(154, 154, 154)), parser.show(gray))
        parser.reset()
        assertColors(listOf(rgb(154, 154, 154)), parser.show(gray))
    }

    @Test
    fun doesNotLetOneOddSubtitleDecideForAnHdrFilm() {
        // As in a real film: 1,212 subtitles with a white of 147, and 2 with one of 192
        val white = listOf(c(147))
        val odd = listOf(c(192))
        val parser = parser(hdr = true)
        val usual = parser.show(white)
        repeat(10) { parser.show(white) }
        assertColors(listOf(rgb(255, 255, 255)), parser.show(odd))
        assertColors(usual, parser.show(white))

        // Started right at the odd one, it is right again after a few
        val resumed = parser(hdr = true)
        resumed.show(odd)
        repeat(3) { resumed.show(white) }
        assertColors(usual, resumed.show(white))
    }

    @Test
    fun doesNotCountInvisibleSubtitles() {
        val parser = parser(hdr = true)
        parser.show(listOf(WHITE))
        repeat(10) { parser.show(listOf(Entry(16, 128, 128, 0))) }
        assertColors(listOf(rgb(154, 154, 154)), parser.show(listOf(c(148))))
    }

    @Test
    fun doesNotLookAtInvisibleColors() {
        val shown = parser(hdr = true).show(listOf(c(148), Entry(235, 128, 128, 0)))
        assertTrue(Color.red(shown[0]) > 230)
    }

    @Test
    fun keepsTheOpacity() {
        val shown = parser(hdr = false).show(listOf(Entry(235, 128, 128, 128)))
        assertEquals(128, Color.alpha(shown[0]))
    }

    @Test
    fun readsCompressedSubtitles() {
        val plain = subtitle(listOf(WHITE, BLACK), 1080)
        val packed = ByteArrayOutputStream().also { DeflaterOutputStream(it).use { out -> out.write(plain) } }.toByteArray()
        assertColors(listOf(rgb(255, 255, 255), rgb(0, 0, 0)), parser(hdr = false).show(packed, 2))
    }

    @Test
    fun leavesTheReadersDataAlone() {
        val data = byteArrayOf(9, 9) + subtitle(listOf(WHITE, BLACK), 1080)
        val copy = data.copyOf()
        parser(hdr = false).parse(data, 2, data.size - 2, SubtitleParser.OutputOptions.allCues()) {}
        assertArrayEquals(copy, data)
    }

    @Test
    fun survivesBrokenSubtitles() {
        val data = subtitle(listOf(WHITE, BLACK), 1080)
        for (length in 0 until data.size) parser(hdr = true).parse(data, 0, length, SubtitleParser.OutputOptions.allCues()) {}
    }

    @Test
    fun findsColorsForMedia3sFormula() {
        val levels = (0..255 step 15).toList()
        for (r in levels) {
            for (g in levels) {
                for (b in levels) {
                    val (y, cr, cb) = asMedia3Reads(intArrayOf(r, g, b))
                    assertTrue("$r $g $b", listOf(y, cr, cb).all { it in 0..255 })
                    assertColors(listOf(rgb(r, g, b)), listOf(media3(y, cr, cb)), tolerance = 2)
                }
            }
        }
        for (v in 0..255) assertEquals(rgb(v, v, v), asMedia3Reads(intArrayOf(v, v, v)).let { (y, cr, cb) -> media3(y, cr, cb) })
    }

    @Test
    fun takesHdrFromTheFilmsOwnVideoTrack() {
        val hdr10 =
            Format
                .Builder()
                .setSampleMimeType(MimeTypes.VIDEO_H265)
                .setColorInfo(color(C.COLOR_TRANSFER_ST2084))
                .build()
        val dolbyVision = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).build()
        val sdr =
            Format
                .Builder()
                .setSampleMimeType(MimeTypes.VIDEO_H264)
                .setColorInfo(color(C.COLOR_TRANSFER_SDR))
                .build()
        val unknown = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build()
        val parsers = mutableListOf<SubtitleParser>()
        val factory =
            PgsColorsExtractorsFactory(DefaultSubtitleParserFactory(), cube) { factory ->
                parsers += factory.create(PGS)
                ExtractorsFactory { arrayOf(FilmExtractor) }
            }
        for (format in listOf(hdr10, sdr, dolbyVision, unknown)) {
            factory.createExtractors().single().init(Output)
            FilmExtractor.output!!.track(1, C.TRACK_TYPE_VIDEO).format(format)
            FilmExtractor.output!!.track(2, C.TRACK_TYPE_TEXT).format(PGS)
        }
        // All read after the last film was opened: none may take another one's picture for its own
        val white = parsers.map { Color.red(it.show(listOf(c(148)))[0]) }
        assertEquals(listOf(235, 154, 235, 154), white)
    }

    @Test
    fun leavesOtherSubtitlesAlone() {
        val text = Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_SUBRIP).build()
        val parser = DefaultSubtitleParserFactory().create(text)
        val delegate =
            object : SubtitleParser.Factory by DefaultSubtitleParserFactory() {
                override fun create(format: Format) = parser
            }
        val factory = PgsColorsParserFactory(delegate, PgsFilm(cube))
        assertSame(parser, factory.create(text))
        assertTrue(factory.create(PGS) is PgsColorsParser)
        assertTrue(factory.supportsFormat(PGS))
    }

    private class Entry(
        val y: Int,
        val cr: Int,
        val cb: Int,
        val opacity: Int = 255,
    )

    private object FilmExtractor : Extractor {
        var output: ExtractorOutput? = null

        override fun init(output: ExtractorOutput) {
            this.output = output
        }

        override fun sniff(input: ExtractorInput) = true

        override fun read(
            input: ExtractorInput,
            seekPosition: PositionHolder,
        ) = Extractor.RESULT_END_OF_INPUT

        override fun seek(
            position: Long,
            timeUs: Long,
        ) = Unit

        override fun release() = Unit
    }

    private object Output : ExtractorOutput {
        override fun track(
            id: Int,
            type: Int,
        ) = object : TrackOutput {
            override fun format(format: Format) = Unit

            override fun sampleData(
                input: DataReader,
                length: Int,
                allowEndOfInput: Boolean,
                sampleDataPart: Int,
            ) = length

            override fun sampleData(
                data: ParsableByteArray,
                length: Int,
                sampleDataPart: Int,
            ) = Unit

            override fun sampleMetadata(
                timeUs: Long,
                flags: Int,
                size: Int,
                offset: Int,
                cryptoData: TrackOutput.CryptoData?,
            ) = Unit
        }

        override fun endTracks() = Unit

        override fun seekMap(seekMap: SeekMap) = Unit
    }

    private companion object {
        val PGS: Format = Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_PGS).build()
        val WHITE = Entry(235, 128, 128)
        val BLACK = Entry(16, 128, 128)

        /** What the lumas mean on the PQ curve, worked out with another program */
        val NITS = mapOf(90 to 16.0, 137 to 154.7, 140 to 176.7, 143 to 201.5, 148 to 250.4)

        fun c(
            y: Int,
            cr: Int = 128,
            cb: Int = 128,
        ) = Entry(y, cr, cb)

        fun rgb(
            r: Int,
            g: Int,
            b: Int,
        ) = Color.rgb(r, g, b)

        fun media3(
            y: Int,
            cr: Int,
            cb: Int,
        ) = rgb(
            (y + 1.40200 * (cr - 128)).toInt().coerceIn(0, 255),
            (y - 0.34414 * (cb - 128) - 0.71414 * (cr - 128)).toInt().coerceIn(0, 255),
            (y + 1.77200 * (cb - 128)).toInt().coerceIn(0, 255),
        )

        fun color(transfer: Int): ColorInfo =
            ColorInfo
                .Builder()
                .setColorTransfer(transfer)
                .build()

        fun parser(
            hdr: Boolean,
            white: SubtitleWhite = SubtitleWhite.FIRE_TV_CUBE_3,
        ): SubtitleParser = PgsColorsParserFactory(DefaultSubtitleParserFactory(), PgsFilm(white).also { it.isHdr = hdr }).create(PGS)

        /** A subtitle with one row that has a pixel of each colour */
        fun subtitle(
            colors: List<Entry>,
            height: Int,
        ): ByteArray {
            val out = ByteArrayOutputStream()

            fun section(
                type: Int,
                vararg content: Int,
            ) {
                out.write(byteArrayOf(type.toByte(), (content.size shr 8).toByte(), content.size.toByte()))
                content.forEach(out::write)
            }

            fun short(value: Int) = intArrayOf(value shr 8, value and 255)
            section(0x16, *short(height * 16 / 9), *short(height), 0x10, 0, 0, 0x80, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0)
            section(0x14, 0, 0, *colors.flatMapIndexed { i, e -> listOf(i + 1, e.y, e.cr, e.cb, e.opacity) }.toIntArray())
            val pixels = IntArray(colors.size) { it + 1 } + intArrayOf(0, 0)
            val length = pixels.size + 4
            section(0x15, 0, 0, 0, 0xC0, 0, *short(length), *short(colors.size), 0, 1, *pixels)
            section(0x80)
            return out.toByteArray()
        }

        fun SubtitleParser.show(
            colors: List<Entry>,
            height: Int = 1080,
        ) = show(subtitle(colors, height), colors.size)

        fun SubtitleParser.show(
            data: ByteArray,
            count: Int,
        ): List<Int> {
            var bitmap: Bitmap? = null
            parse(data, 0, data.size, SubtitleParser.OutputOptions.allCues()) { bitmap = it.cues.single().bitmap }
            return List(count) { bitmap!!.getPixel(it, 0) }
        }

        fun assertColors(
            expected: List<Int>,
            shown: List<Int>,
            tolerance: Int = 2,
        ) {
            assertEquals(expected.size, shown.size)
            for ((e, s) in expected.zip(shown)) {
                val difference =
                    maxOf(
                        abs(Color.red(e) - Color.red(s)),
                        abs(Color.green(e) - Color.green(s)),
                        abs(Color.blue(e) - Color.blue(s)),
                    )
                assertTrue("expected #%08X, shown #%08X".format(e, s), difference <= tolerance)
            }
        }
    }
}
