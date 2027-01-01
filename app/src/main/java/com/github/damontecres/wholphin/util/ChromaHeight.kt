// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * How high the color of a 4:2:0 film sits, worked out from pictures of the film. The header says it too, but on some
 * 4K discs it says "top-left" while the color was made for the middle between two lines.
 *
 * For every picture, native/chroma compares color with brightness for [HEIGHTS] heights and returns what is left
 * unexplained at each of them. The lowest point is where the color sits, in lines below the upper one: 0 is on the
 * upper line (UHD discs), 0.5 between the two lines (all other video).
 */
object ChromaHeight {
    const val HEIGHTS = 17
    private const val FIRST = -1.5
    private const val STEP = 0.25

    /** Halfway between the two places in use. */
    private const val BORDER = 0.25
    private const val REACH = 0.75

    /** A film counts as measured when its height is this many times its own uncertainty away from [BORDER]. */
    private const val SURE = 3.0
    private const val LEAST_UNCERTAINTY = 0.02

    /** With fewer, the first pictures of a film can agree by chance: stopping at 8 gave three times as many wrong answers. */
    const val LEAST_PICTURES = 16

    /** Closer than this, two pictures are the same one. The closest two of a film were 0.0025 apart (23,286 pictures, 451 films). */
    private const val REPEATED = 0.001

    enum class Place { UPPER_LINE, MIDDLE }

    data class Height(
        val lines: Double,
        val uncertainty: Double,
    )

    /** The height over all pictures, and how much it depends on single ones: each is left out once. */
    fun height(curves: List<FloatArray>): Height? {
        val n = curves.size
        if (n < 2) return null
        val sum = DoubleArray(HEIGHTS) { i -> curves.sumOf { it[i].toDouble() } }
        val without = curves.map { curve -> lowest(DoubleArray(HEIGHTS) { sum[it] - curve[it] }) }
        val mean = without.average()
        return Height(lowest(sum), sqrt((n - 1.0) / n * without.sumOf { (it - mean) * (it - mean) }))
    }

    /**
     * Whether this picture was already looked at, as in a loop, a still or a very short video. Counted again it would
     * make a result look certain that rests on a single picture.
     */
    fun isRepeated(
        curve: FloatArray,
        curves: List<FloatArray>,
    ): Boolean {
        val limit = REPEATED * curve.maxOf { abs(it) }
        return curves.any { other -> curve.indices.all { abs(curve[it] - other[it]) <= limit } }
    }

    /** Where the color sits, or null while that is not certain. */
    fun place(curves: List<FloatArray>): Place? {
        if (curves.size < LEAST_PICTURES) return null
        val (lines, uncertainty) = height(curves) ?: return null
        val margin = SURE * max(uncertainty, LEAST_UNCERTAINTY)
        return when {
            // Further away than this from both places nothing is certain: something else is going on in this film.
            lines - margin < BORDER - REACH || lines + margin > BORDER + REACH -> null

            lines + margin < BORDER -> Place.UPPER_LINE

            lines - margin > BORDER -> Place.MIDDLE

            else -> null
        }
    }

    /** The lowest point of a curve, between its steps: the bottom of a parabola through three of them. */
    private fun lowest(curve: DoubleArray): Double {
        val i = curve.indices.minBy { curve[it] }.coerceIn(1, HEIGHTS - 2)
        val bend = curve[i - 1] - 2 * curve[i] + curve[i + 1]
        val shift = if (bend > 0) (curve[i - 1] - curve[i + 1]) / (2 * bend) else 0.0
        return FIRST + STEP * (i + shift)
    }

    /** The location type to work with. Only the types that differ in nothing but the height are ever changed. */
    fun location(
        declared: Int?,
        measured: Place?,
    ): Int? =
        when {
            measured == null || declared !in setOf(LEFT, TOP_LEFT, ChromaSps.UNSPECIFIED) -> declared
            measured == Place.MIDDLE -> LEFT
            else -> TOP_LEFT
        }

    /** The place in the film, from 0 to 1, of the nth picture: spread evenly however many are needed in the end. */
    fun position(n: Int): Double = 0.07 + 0.83 * ((0.5 + n * 0.6180339887498949) % 1.0)

    private const val LEFT = 0
    private const val TOP_LEFT = 2
}
