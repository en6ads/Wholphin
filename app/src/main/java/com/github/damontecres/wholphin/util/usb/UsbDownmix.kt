// SPDX-License-Identifier: GPL-2.0-or-later
@file:Suppress("MagicNumber") // the formulas' coefficients

package com.github.damontecres.wholphin.util.usb

import kotlin.math.abs

/**
 * How audio with more channels than a USB DAC has is mixed down to stereo: Jellyfin's downmix formulas (the server's
 * DownMixAlgorithmsHelper, as Jam Tart Windows has them), so audio mixed down here sounds as it does mixed down by the
 * server. A formula without a mix of its own for a layout uses ITU's.
 */
enum class UsbDownmix(
    val label: String,
) {
    /** RFC 7845 (Opus): with a little of each surround in the other side. */
    RFC_7845("RFC 7845"),

    /** ITU coefficients (FFmpeg's default): centre and surrounds at -3 dB, LFE left out, scaled so nothing clips. */
    ITU("ITU"),

    /** Dave750: centre and LFE at -6 dB, fronts and surrounds at -3 dB. */
    DAVE750("Dave750"),

    /** Night mode: the centre (dialogue) at full level, the rest at -10 dB. */
    NIGHT_MODE("Night mode"),

    /** AC-4: Dolby's coefficients, centre and surrounds at -3 dB. */
    AC4("AC-4"),
}

/**
 * A mix of [columns] input channels into [rows] outputs: [weights] row by row. [limit]: a row's weights sum past 1, so
 * an output can pass full scale; it is softly limited then (unchanged up to 0.9 of full scale, easing towards it after).
 */
class UsbMix(
    val rows: Int,
    val columns: Int,
    val weights: FloatArray,
) {
    init {
        require(weights.size == rows * columns)
    }

    val limit: Boolean = (0 until rows).any { row -> row(row).sumOf { abs(it).toDouble() } > 1 + TOLERANCE }

    fun row(row: Int): FloatArray = weights.copyOfRange(row * columns, (row + 1) * columns)

    /**
     * This mix played on a DAC by [map] (for each of its channels, the output of this mix that plays on it, or -1 for
     * silence: [UsbChannelMap.map]): a mix of the same inputs into the DAC's channels.
     */
    fun onto(map: IntArray): UsbMix {
        val out = FloatArray(map.size * columns)
        map.forEachIndexed { channel, row -> if (row >= 0) row(row).copyInto(out, channel * columns) }
        return UsbMix(map.size, columns, out)
    }

    private companion object {
        // The formulas' coefficients are rounded to 6 places: a row of a normalised one can sum to 1.000001
        const val TOLERANCE = 1e-4
    }
}

/**
 * The mixes, from the player's channels in Android's order for their count ([UsbChannelMap]): the channels as they
 * are, 7.1 or 6.1 folded to 5.1, or stereo by a [UsbDownmix].
 */
object UsbDownmixes {
    private const val FL = 0
    private const val FR = 1
    private const val FC = 2
    private const val LFE = 3

    // The surround pair (of quad, 5.0, 5.1, 6.1; 7.1's side pair), 7.1's back pair and 6.1's back centre
    private const val SL = 4
    private const val SR = 5
    private const val BL = 6
    private const val BR = 7
    private const val BC = 8

    private const val MINUS_3_DB = 0.707f
    private const val MAX_CHANNELS = 8

    /** Each position's channel in the player's [channels] channels, or null for a count without a layout here. */
    private fun indices(channels: Int): Map<Int, Int>? =
        when (channels) {
            3 -> mapOf(FL to 0, FR to 1, FC to 2)
            4 -> mapOf(FL to 0, FR to 1, SL to 2, SR to 3)
            5 -> mapOf(FL to 0, FR to 1, FC to 2, SL to 3, SR to 4)
            6 -> mapOf(FL to 0, FR to 1, FC to 2, LFE to 3, SL to 4, SR to 5)
            7 -> mapOf(FL to 0, FR to 1, FC to 2, LFE to 3, SL to 4, SR to 5, BC to 6)
            8 -> mapOf(FL to 0, FR to 1, FC to 2, LFE to 3, BL to 4, BR to 5, SL to 6, SR to 7)
            else -> null
        }

    /** The right side's position for a left one (centres and LFE are their own). */
    private fun mirror(position: Int) =
        when (position) {
            FL -> FR
            FR -> FL
            SL -> SR
            SR -> SL
            BL -> BR
            BR -> BL
            else -> position
        }

    /** The left output's weights by position (Jellyfin's pan filters); the right is the mirror image. */
    private fun left(
        downmix: UsbDownmix,
        channels: Int,
    ): Map<Int, Float>? =
        when (downmix) {
            UsbDownmix.RFC_7845 -> {
                rfc7845(channels)
            }

            UsbDownmix.DAVE750 -> {
                fiveOne(channels, mapOf(FL to MINUS_3_DB, FC to 0.5f, SL to MINUS_3_DB, LFE to 0.5f))
            }

            UsbDownmix.NIGHT_MODE -> {
                fiveOne(channels, mapOf(FC to 1f, FL to 0.30f, SL to 0.30f))
            }

            UsbDownmix.AC4 -> {
                when (channels) {
                    3 -> mapOf(FL to 1f, FC to MINUS_3_DB)
                    5 -> mapOf(FL to 1f, FC to MINUS_3_DB, SL to MINUS_3_DB)
                    else -> fiveOne(channels, mapOf(FL to 1f, FC to MINUS_3_DB, SL to MINUS_3_DB))
                }
            }

            UsbDownmix.ITU -> {
                null
            }
        }

    private fun rfc7845(channels: Int): Map<Int, Float>? =
        when (channels) {
            3 -> {
                mapOf(FL to 0.585786f, FC to 0.414214f)
            }

            4 -> {
                mapOf(FL to 0.422650f, SL to 0.366025f, SR to 0.211325f)
            }

            5 -> {
                mapOf(FL to 0.650802f, FC to 0.460186f, SL to 0.563611f, SR to 0.325401f)
            }

            6 -> {
                mapOf(FL to 0.529067f, FC to 0.374107f, SL to 0.458186f, SR to 0.264534f, LFE to 0.374107f)
            }

            7 -> {
                mapOf(
                    FL to 0.455310f,
                    FC to 0.321953f,
                    SL to 0.394310f,
                    SR to 0.227655f,
                    BC to 0.278819f,
                    LFE to 0.321953f,
                )
            }

            8 -> {
                mapOf(
                    FL to 0.388631f,
                    FC to 0.274804f,
                    SL to 0.336565f,
                    SR to 0.194316f,
                    BL to 0.336565f,
                    BR to 0.194316f,
                    LFE to 0.274804f,
                )
            }

            else -> {
                null
            }
        }

    /** A 5.1 formula: on 5.1 as it is, on 7.1 after its back and side pairs are folded together ([foldTo51]). */
    private fun fiveOne(
        channels: Int,
        formula: Map<Int, Float>,
    ): Map<Int, Float>? =
        when (channels) {
            6 -> {
                formula
            }

            8 -> {
                buildMap {
                    for ((position, weight) in formula) {
                        if (position == SL) {
                            put(SL, weight * MINUS_3_DB)
                            put(BL, weight * MINUS_3_DB)
                        } else {
                            put(position, weight)
                        }
                    }
                }
            }

            else -> {
                null
            }
        }

    /** ITU's, as FFmpeg mixes by default: centre, surrounds and back pair at -3 dB, back centre at -6 dB, no LFE. */
    private fun ituLeft(channels: Int): Map<Int, Float>? {
        val positions = indices(channels)?.keys ?: return null
        return buildMap {
            put(FL, 1f)
            if (FC in positions) put(FC, MINUS_3_DB)
            if (SL in positions) put(SL, MINUS_3_DB)
            if (BL in positions) put(BL, MINUS_3_DB)
            if (BC in positions) put(BC, MINUS_3_DB * MINUS_3_DB)
        }
    }

    /** The player's [channels] (1 to 8) as they are. */
    fun asTheyAre(channels: Int): UsbMix? =
        if (channels in 1..MAX_CHANNELS) {
            UsbMix(channels, channels, FloatArray(channels * channels) { if (it / channels == it % channels) 1f else 0f })
        } else {
            null
        }

    /** Stereo (left, right) from the player's [channels] (3 to 8) by [downmix]; null for other counts. */
    fun toStereo(
        downmix: UsbDownmix,
        channels: Int,
    ): UsbMix? {
        val index = indices(channels) ?: return null
        val own = left(downmix, channels)
        val left = own ?: ituLeft(channels) ?: return null
        val weights = FloatArray(2 * channels)
        for ((position, weight) in left) {
            index[position]?.let { weights[it] += weight }
            index[mirror(position)]?.let { weights[channels + it] += weight }
        }
        if (own == null) {
            // ITU's is scaled so that the louder row's weights sum to 1: it cannot pass full scale
            val most = (0 until 2).maxOf { row -> (0 until channels).sumOf { abs(weights[row * channels + it]).toDouble() } }
            if (most > 1) for (i in weights.indices) weights[i] = (weights[i] / most).toFloat()
        }
        return UsbMix(2, channels, weights)
    }

    /**
     * 5.1 (FL FR FC LFE, surround pair) from 7.1 or 6.1, for a DAC with 5.1 speakers: the fronts, centre and LFE as
     * they are; 7.1's back and side pairs together at -3 dB each (as Jellyfin's Dave750, Night mode and AC-4 fold 7.1
     * first), or 6.1's back centre into both surrounds at -3 dB (as FFmpeg does). Null for other counts.
     */
    fun foldTo51(channels: Int): UsbMix? {
        val index = indices(channels) ?: return null
        val surroundLeft: Map<Int, Float>
        val surroundRight: Map<Int, Float>
        when (channels) {
            8 -> {
                surroundLeft = mapOf(SL to MINUS_3_DB, BL to MINUS_3_DB)
                surroundRight = mapOf(SR to MINUS_3_DB, BR to MINUS_3_DB)
            }

            7 -> {
                surroundLeft = mapOf(SL to 1f, BC to MINUS_3_DB)
                surroundRight = mapOf(SR to 1f, BC to MINUS_3_DB)
            }

            else -> {
                return null
            }
        }
        val rows = listOf(mapOf(FL to 1f), mapOf(FR to 1f), mapOf(FC to 1f), mapOf(LFE to 1f), surroundLeft, surroundRight)
        val weights = FloatArray(rows.size * channels)
        rows.forEachIndexed { row, terms ->
            for ((position, weight) in terms) weights[row * channels + checkNotNull(index[position])] += weight
        }
        return UsbMix(rows.size, channels, weights)
    }
}
