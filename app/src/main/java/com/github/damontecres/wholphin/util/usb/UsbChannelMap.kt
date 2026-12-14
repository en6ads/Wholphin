// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util.usb

/**
 * Which of the player's channels plays on each of a USB DAC's channels, by speaker position.
 *
 * The player's PCM is in Android's order for its channel count, as media3 lays it out (Util.getAudioTrackChannelConfig):
 * FL FR; FL FR FC; FL FR, surround pair; FL FR FC, surround pair; 5.1 FL FR FC LFE, surround pair; 6.1 the same and
 * BC; 7.1 FL FR FC LFE BL BR SL SR. A DAC's channels come in the order of the positions its descriptors give
 * ([UsbAudioAlternate.channelConfig]), USB Audio's bits, which are in the same order; then any without a position.
 *
 * Each channel goes to the DAC's speaker of the same position. The surround pair of quad, 5.0, 5.1 and 6.1 goes to
 * the side pair when the DAC has one (as a receiver plays 5.1 on 7.1 speakers), else to the back pair. A DAC that
 * gives no positions takes the channels in order. A channel the DAC has no speaker for makes the layout unplayable
 * on it: nothing is dropped.
 */
object UsbChannelMap {
    // USB Audio's speaker positions: bit numbers of a channel config
    const val FL = 0
    const val FR = 1
    const val FC = 2
    const val LFE = 3
    const val BL = 4
    const val BR = 5
    const val FLC = 6
    const val FRC = 7
    const val BC = 8
    const val SL = 9
    const val SR = 10
    const val TC = 11

    private const val POSITION_BITS = 31

    private val NAMES =
        mapOf(
            FL to "FL",
            FR to "FR",
            FC to "FC",
            LFE to "LFE",
            BL to "BL",
            BR to "BR",
            FLC to "FLC",
            FRC to "FRC",
            BC to "BC",
            SL to "SL",
            SR to "SR",
            TC to "TC",
        )

    private val SURROUND_LEFT = listOf(SL, BL)
    private val SURROUND_RIGHT = listOf(SR, BR)

    /** For each of the player's [channels] channels, the DAC positions it may play on, in order of preference. */
    private fun sourcePositions(channels: Int): List<List<Int>>? =
        when (channels) {
            1 -> listOf(listOf(FL), listOf(FR))

            // one channel, played on both fronts (see map)
            2 -> listOf(listOf(FL), listOf(FR))

            3 -> listOf(listOf(FL), listOf(FR), listOf(FC))

            4 -> listOf(listOf(FL), listOf(FR), SURROUND_LEFT, SURROUND_RIGHT)

            5 -> listOf(listOf(FL), listOf(FR), listOf(FC), SURROUND_LEFT, SURROUND_RIGHT)

            6 -> listOf(listOf(FL), listOf(FR), listOf(FC), listOf(LFE), SURROUND_LEFT, SURROUND_RIGHT)

            7 -> listOf(listOf(FL), listOf(FR), listOf(FC), listOf(LFE), SURROUND_LEFT, SURROUND_RIGHT, listOf(BC))

            8 -> listOf(FL, FR, FC, LFE, BL, BR, SL, SR).map { listOf(it) }

            else -> null
        }

    /** The position of each of a DAC's [channels] channels from its [config]: null for one without a position. */
    fun dacPositions(
        channels: Int,
        config: Int,
    ): List<Int?> {
        val given = (0 until POSITION_BITS).filter { config and (1 shl it) != 0 }
        return List(channels) { given.getOrNull(it) }
    }

    /**
     * For each of the DAC's [dacChannels] channels, the player's channel that plays on it, or -1 for silence; null when
     * the player's [sourceChannels] channels cannot each have a speaker of their own there.
     */
    @Suppress("ReturnCount")
    fun map(
        sourceChannels: Int,
        dacChannels: Int,
        dacConfig: Int,
    ): IntArray? {
        val wanted = sourcePositions(sourceChannels) ?: return null
        val out = IntArray(dacChannels) { -1 }
        if (dacConfig == 0) {
            // No positions: the channels in order (one channel on the first two)
            if (wanted.size > dacChannels) return null
            for (i in wanted.indices) out[i] = if (sourceChannels == 1) 0 else i
            return out
        }
        val positions = dacPositions(dacChannels, dacConfig)
        for ((index, choices) in wanted.withIndex()) {
            val slot =
                choices.firstNotNullOfOrNull { position ->
                    positions.indices.firstOrNull { positions[it] == position && out[it] < 0 }
                } ?: return null
            out[slot] = if (sourceChannels == 1) 0 else index
        }
        return out
    }

    /** The positions in [config], by name, for the log. */
    fun names(config: Int): String =
        (0 until POSITION_BITS)
            .filter { config and (1 shl it) != 0 }
            .joinToString(" ") { NAMES[it] ?: "bit $it" }
            .ifEmpty { "no positions" }
}
