@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util

import android.net.Uri
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Gives image subtitles from Blu-ray discs (PGS) their right colours.
 *
 * media3 reads a PGS palette as BT.601 with levels from 0 to 255. Discs use levels from 16 to 235 and BT.709, so white
 * comes out grey, black does too, and colours are a little off.
 *
 * Most 4K discs with HDR go further: their palettes are BT.2020 with the HDR10 (PQ) curve, like the picture. Read as
 * ordinary colours, a white of 250 nits has little more than half the signal it needs. pannal's CoreELEC build for
 * Amlogic devices converts these too ("pgshdrtosdr"), and takes every PGS track on an HDR10 or Dolby Vision film for
 * one. Some of these films have ordinary palettes, though. Their white is far above anything a disc asks for in HDR,
 * which tells the two apart.
 *
 * [extractors] makes the film's extractors with a given subtitle parser factory. Each film gets its own, because the
 * colours of its subtitles depend on its video track.
 */
class PgsColorsExtractorsFactory(
    private val parsers: SubtitleParser.Factory,
    private val white: SubtitleWhite = SubtitleWhite.ofThisDevice(),
    private val extractors: (SubtitleParser.Factory) -> ExtractorsFactory,
) : ExtractorsFactory {
    @Synchronized
    override fun createExtractors(): Array<Extractor> = forOneFilm { it.createExtractors() }

    @Synchronized
    override fun createExtractors(
        uri: Uri,
        responseHeaders: Map<String, List<String>>,
    ): Array<Extractor> = forOneFilm { it.createExtractors(uri, responseHeaders) }

    private fun forOneFilm(create: (ExtractorsFactory) -> Array<Extractor>): Array<Extractor> {
        val film = PgsFilm(white)
        val created = create(extractors(PgsColorsParserFactory(parsers, film)))
        return Array(created.size) { PgsFilmExtractor(created[it], film) }
    }
}

/** How the device shows white in menus and subtitles while it sends HDR: how bright, and with which curve below it. */
class SubtitleWhite(
    val nits: Double,
    val gamma: Double,
) {
    companion object {
        /** BT.2408's white for graphics */
        val STANDARD = SubtitleWhite(203.0, 2.2)

        /** Measured in the chip, just before HDMI: 305 nits and 2.18 in HDR10, 298 nits and 2.34 in Dolby Vision */
        val FIRE_TV_CUBE_3 = SubtitleWhite(300.0, 2.26)

        fun ofThisDevice() = if (Build.MODEL == "AFTGAZL") FIRE_TV_CUBE_3 else STANDARD
    }
}

/** What the subtitles of one film need to know about it. */
internal class PgsFilm(
    val white: SubtitleWhite,
) {
    /** Whether the picture is HDR10 or Dolby Vision. The extractor knows before it reads the first subtitle. */
    @Volatile
    var isHdr = false
}

private class PgsFilmExtractor(
    delegate: Extractor,
    private val film: PgsFilm,
) : ForwardingExtractor(delegate) {
    override fun init(output: ExtractorOutput) {
        super.init(
            object : ForwardingExtractorOutput(output) {
                override fun track(
                    id: Int,
                    type: Int,
                ): TrackOutput {
                    val track = super.track(id, type)
                    if (type != C.TRACK_TYPE_VIDEO) return track
                    return object : ForwardingTrackOutput(track) {
                        override fun format(format: Format) {
                            if (format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION ||
                                format.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084
                            ) {
                                film.isHdr = true
                            }
                            super.format(format)
                        }
                    }
                }
            },
        )
    }
}

internal class PgsColorsParserFactory(
    private val delegate: SubtitleParser.Factory,
    private val film: PgsFilm,
) : SubtitleParser.Factory by delegate {
    override fun create(format: Format): SubtitleParser {
        val parser = delegate.create(format)
        return if (format.sampleMimeType == MimeTypes.APPLICATION_PGS) PgsColorsParser(parser, film) else parser
    }
}

/** Changes the palettes in a subtitle so that media3's formula arrives at the right colours. */
internal class PgsColorsParser(
    private val delegate: SubtitleParser,
    private val film: PgsFilm,
) : SubtitleParser by delegate {
    private val inflated = ParsableByteArray()
    private val inflater by lazy { Inflater() }

    /**
     * Subtitles so far with a white that no HDR palette has, and those without one. In real films, all have it or next to
     * none: one HDR film has 2 among 1,214. So a single one doesn't decide for the whole track. It counts for more than a
     * dark one, though, which any film can have. Kept when the user seeks.
     */
    private var withOrdinaryWhite = 0
    private var others = 0

    override fun parse(
        data: ByteArray,
        offset: Int,
        length: Int,
        outputOptions: SubtitleParser.OutputOptions,
        output: Consumer<CuesWithTiming>,
    ) {
        val stored = ParsableByteArray(data.copyOfRange(offset, offset + length))
        val subtitle = if (Util.maybeInflate(stored, inflated, inflater)) inflated else stored
        convertPalettes(subtitle.data, subtitle.limit())
        delegate.parse(subtitle.data, 0, subtitle.limit(), outputOptions, output)
    }

    // A default method in Java, which Kotlin does not hand on by itself
    override fun reset() = delegate.reset()

    private fun convertPalettes(
        data: ByteArray,
        limit: Int,
    ) {
        fun at(position: Int) = data[position].toInt() and 0xFF

        // Sections: type, length, content. The composition has the size of the picture that the subtitle was made for.
        val entries = mutableListOf<Int>()
        var isSd = false
        var position = 0
        while (position + SECTION_HEADER <= limit) {
            val type = at(position)
            val length = at(position + 1) shl 8 or at(position + 2)
            val start = position + SECTION_HEADER
            position = start + length
            if (position > limit) break
            if (type == SECTION_COMPOSITION && length >= 4) {
                isSd = (at(start + 2) shl 8 or at(start + 3)) <= 576
            } else if (type == SECTION_PALETTE && length % ENTRY == 2) {
                // Two bytes, then index, Y, Cr, Cb and opacity of each colour
                entries += (start + 2 until position step ENTRY)
            }
        }

        val brightest = entries.filter { at(it + 4) > 0 }.maxOfOrNull { at(it + 1) }
        when {
            brightest == null -> Unit
            brightest > BRIGHTEST_HDR_LUMA -> withOrdinaryWhite++
            else -> others++
        }
        val ordinaryColors = withOrdinaryWhite * WEIGHT_OF_WHITE > others
        // Only 4K discs have HDR palettes, never subtitles made for an SD picture
        val white = film.white.takeIf { film.isHdr && !isSd && !ordinaryColors }
        for (entry in entries) {
            val color = pgsColor(at(entry + 1), at(entry + 2), at(entry + 3), isSd, white)
            val stored = asMedia3Reads(color)
            for (i in stored.indices) data[entry + 1 + i] = stored[i].toByte()
        }
    }

    private companion object {
        const val SECTION_HEADER = 3
        const val SECTION_PALETTE = 0x14
        const val SECTION_COMPOSITION = 0x16
        const val ENTRY = 5

        /**
         * About 1,500 nits as HDR. Of 114 HDR films, 98 have a white from 137 to 178 (895 nits), the others one from 205
         * (2,800 nits).
         */
        const val BRIGHTEST_HDR_LUMA = 190

        const val WEIGHT_OF_WHITE = 4
    }
}

/**
 * Red, green and blue (0 to 255) of a palette's colour. [white] is only there for HDR colours: the result then shows them
 * with the brightness the disc asks for, up to that white. A brighter colour keeps its hue.
 */
internal fun pgsColor(
    y: Int,
    cr: Int,
    cb: Int,
    isSd: Boolean = false,
    white: SubtitleWhite? = null,
): IntArray {
    val (redShare, blueShare) =
        when {
            white != null -> 0.2627 to 0.0593
            isSd -> 0.299 to 0.114
            else -> 0.2126 to 0.0722
        }
    val luma = (y - 16) / 219.0
    val red = luma + 2 * (1 - redShare) * (cr - 128) / 224
    val blue = luma + 2 * (1 - blueShare) * (cb - 128) / 224
    val green = (luma - redShare * red - blueShare * blue) / (1 - redShare - blueShare)
    if (white == null) return screenLevels(red, green, blue)

    val r = pqNits(red) / white.nits
    val g = pqNits(green) / white.nits
    val b = pqNits(blue) / white.nits
    // BT.2020 to BT.709
    val light =
        doubleArrayOf(
            1.660496 * r - 0.587656 * g - 0.072840 * b,
            -0.124546 * r + 1.132895 * g - 0.008348 * b,
            -0.018154 * r - 0.100597 * g + 1.118751 * b,
        )
    val brightest = maxOf(1.0, light.max())
    val (red709, green709, blue709) = light.map { (it / brightest).coerceAtLeast(0.0).pow(1 / white.gamma) }
    return screenLevels(red709, green709, blue709)
}

private fun screenLevels(vararg shares: Double) = IntArray(shares.size) { (shares[it].coerceIn(0.0, 1.0) * 255).roundToInt() }

/** The light of an HDR10 (SMPTE ST 2084) signal from 0 to 1 */
private fun pqNits(signal: Double): Double {
    val p = signal.coerceIn(0.0, 1.0).pow(32 / 2523.0)
    return 10000 * ((p - 0.8359375).coerceAtLeast(0.0) / (18.8515625 - 18.6875 * p)).pow(16384 / 2610.0)
}

/** The Y, Cr and Cb that media3's PgsParser turns into the colour, or into the nearest one it can make */
internal fun asMedia3Reads(color: IntArray): IntArray {
    val (red, green, blue) = color
    val luma = 0.299 * red + 0.587 * green + 0.114 * blue
    val exact = listOf(luma, 128 + (red - luma) / 1.402, 128 + (blue - luma) / 1.772).map { it.roundToInt() }
    var best = IntArray(3)
    var smallest = Int.MAX_VALUE
    // Rounding three numbers can add up to two levels, and media3 cuts fractions off. A neighbour is often nearer.
    for (y in exact[0] - 1..exact[0] + 1) {
        for (cr in exact[1] - 1..exact[1] + 1) {
            for (cb in exact[2] - 1..exact[2] + 1) {
                if (minOf(y, cr, cb) < 0 || maxOf(y, cr, cb) > 255) continue
                val r = (y + 1.40200 * (cr - 128)).toInt().coerceIn(0, 255)
                val g = (y - 0.34414 * (cb - 128) - 0.71414 * (cr - 128)).toInt().coerceIn(0, 255)
                val b = (y + 1.77200 * (cb - 128)).toInt().coerceIn(0, 255)
                val difference = 2 * maxOf(abs(r - red), abs(g - green), abs(b - blue)) + abs(r - red) + abs(g - green) + abs(b - blue)
                if (difference < smallest) {
                    smallest = difference
                    best = intArrayOf(y, cr, cb)
                }
            }
        }
    }
    return best
}
