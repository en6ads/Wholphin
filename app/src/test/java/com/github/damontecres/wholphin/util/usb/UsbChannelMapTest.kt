// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util.usb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbChannelMapTest {
    private val stereoConfig = 0x3

    /** FL FR FC LFE BL BR */
    private val config51Back = 0x3F

    /** FL FR FC LFE SL SR */
    private val config51Side = 0x60F

    /** FL FR FC LFE BL BR SL SR */
    private val config71 = 0x63F

    /** FL FR FC LFE BL BR FLC FRC: 7.1 with front centres instead of sides */
    private val config71Wide = 0xFF

    /** 5.1 on a 5.1 DAC: each channel on its own speaker, in order */
    @Test
    fun surround51() {
        assertArrayEquals(intArrayOf(0, 1, 2, 3, 4, 5), UsbChannelMap.map(6, 6, config51Back))
        assertArrayEquals(intArrayOf(0, 1, 2, 3, 4, 5), UsbChannelMap.map(6, 6, config51Side))
    }

    /** 5.1's surround pair goes to a 7.1 DAC's side pair, as a receiver plays it; the backs are silent */
    @Test
    fun surround51OnA71Dac() {
        assertArrayEquals(intArrayOf(0, 1, 2, 3, -1, -1, 4, 5), UsbChannelMap.map(6, 8, config71))
    }

    /** 7.1 on a 7.1 DAC, in order; not on a DAC without side speakers, nor on a 5.1 one */
    @Test
    fun surround71() {
        assertArrayEquals(intArrayOf(0, 1, 2, 3, 4, 5, 6, 7), UsbChannelMap.map(8, 8, config71))
        assertNull(UsbChannelMap.map(8, 8, config71Wide))
        assertNull(UsbChannelMap.map(8, 6, config51Back))
    }

    /** A channel without a speaker of its own makes the layout unplayable: 5.1's LFE on a DAC without one */
    @Test
    fun nothingDropped() {
        assertNull(UsbChannelMap.map(6, 5, 0x37)) // FL FR FC BL BR
    }

    /** Stereo and mono on a multichannel DAC: on the fronts, the rest silent */
    @Test
    fun stereoAndMono() {
        assertArrayEquals(intArrayOf(0, 1, -1, -1, -1, -1, -1, -1), UsbChannelMap.map(2, 8, config71))
        assertArrayEquals(intArrayOf(0, 0), UsbChannelMap.map(1, 2, stereoConfig))
        assertArrayEquals(intArrayOf(0, 0, -1, -1, -1, -1), UsbChannelMap.map(1, 6, config51Back))
    }

    /** A DAC that gives no positions takes the channels in order */
    @Test
    fun noPositions() {
        assertArrayEquals(intArrayOf(0, 1, 2, 3, 4, 5, -1, -1), UsbChannelMap.map(6, 8, 0))
        assertArrayEquals(intArrayOf(0, 1, 2, 3, 4, 5), UsbChannelMap.map(6, 6, 0))
        assertNull(UsbChannelMap.map(8, 6, 0))
    }

    /** Positions past those the config gives are channels without a position: silent */
    @Test
    fun dacPositions() {
        assertEquals(listOf(0, 1, null, null), UsbChannelMap.dacPositions(4, stereoConfig))
        assertEquals("FL FR FC LFE SL SR", UsbChannelMap.names(config51Side))
        assertEquals("no positions", UsbChannelMap.names(0))
    }

    private fun alternate(
        setting: Int,
        channels: Int,
        bits: Int,
        config: Int,
    ) = UsbAudioAlternate(
        interfaceNumber = 1,
        alternateSetting = setting,
        terminalLink = 1,
        channels = channels,
        subslotBytes = if (bits > 16) 4 else 2,
        bitResolution = bits,
        sampleRates = emptyList(),
        continuousRates = null,
        endpoint = 1,
        maxPacketBytes = 1024,
        interval = 1,
        syncType = 1,
        feedbackEndpoint = null,
        feedbackMaxPacketBytes = 0,
        feedbackInterval = 1,
        hasRateControl = false,
        channelConfig = config,
    )

    /** For each DAC channel, the source channel it passes on as it is, -1 for silence, or null for a mixed one */
    private fun passes(route: UsbDacRoute): List<Int?> =
        (0 until route.mix.rows).map { row ->
            val weights = route.mix.row(row)
            val used = weights.indices.filter { weights[it] != 0f }
            when {
                used.isEmpty() -> -1
                used.size == 1 && weights[used.single()] == 1f -> used.single()
                else -> null
            }
        }

    /** A DAC with stereo and 7.1 settings: stereo as it is on the stereo one, 5.1 and 7.1 on the 7.1 one */
    @Test
    fun routes() {
        val stereo16 = alternate(1, 2, 16, stereoConfig)
        val stereo24 = alternate(2, 2, 24, stereoConfig)
        val surround = alternate(3, 8, 24, config71)
        val playable = listOf(stereo16, stereo24, surround)

        val forStereo = checkNotNull(UsbDac.route(playable, 2, UsbDownmix.RFC_7845))
        assertEquals(stereo24, forStereo.alternate)
        assertEquals(listOf(0, 1), passes(forStereo))
        assertFalse(forStereo.mix.limit)

        val forMono = checkNotNull(UsbDac.route(playable, 1, UsbDownmix.RFC_7845))
        assertEquals(stereo24, forMono.alternate)
        assertEquals(listOf(0, 0), passes(forMono))

        val for51 = checkNotNull(UsbDac.route(playable, 6, UsbDownmix.RFC_7845))
        assertEquals(surround, for51.alternate)
        assertEquals(listOf(0, 1, 2, 3, -1, -1, 4, 5), passes(for51))

        val for71 = checkNotNull(UsbDac.route(playable, 8, UsbDownmix.RFC_7845))
        assertEquals(surround, for71.alternate)
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 7), passes(for71))
    }

    /** On a stereo DAC, more than two channels are mixed down to stereo by the downmix chosen */
    @Test
    fun routeMixedDown() {
        val stereo = alternate(1, 2, 24, stereoConfig)
        val route = checkNotNull(UsbDac.route(listOf(stereo), 6, UsbDownmix.DAVE750))
        assertEquals(stereo, route.alternate)
        assertArrayEquals(UsbDownmixes.toStereo(UsbDownmix.DAVE750, 6)!!.weights, route.mix.weights, 0f)
        assertTrue(route.mix.limit)
    }

    /** 7.1 on a DAC with 5.1 speakers and no side pair: folded to 5.1, its surround pair on the back pair */
    @Test
    fun routeFoldedTo51() {
        val stereo = alternate(1, 2, 24, stereoConfig)
        val wide = alternate(2, 8, 24, config71Wide)
        val route = checkNotNull(UsbDac.route(listOf(stereo, wide), 8, UsbDownmix.RFC_7845))
        assertEquals(wide, route.alternate)
        // FL FR FC LFE as they are, the back pair mixed, the front centres (FLC FRC) silent
        assertEquals(listOf(0, 1, 2, 3, null, null, -1, -1), passes(route))
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f, 0.707f, 0f, 0.707f, 0f), route.mix.row(4), 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f, 0f, 0.707f, 0f, 0.707f), route.mix.row(5), 0f)
        assertTrue(route.mix.limit)

        val five = alternate(3, 6, 24, config51Side)
        val on51 = checkNotNull(UsbDac.route(listOf(stereo, five), 8, UsbDownmix.RFC_7845))
        assertEquals(five, on51.alternate)
        assertEquals(listOf(0, 1, 2, 3, null, null), passes(on51))
    }

    /** Stereo mixed down onto a DAC without a stereo setting: on its fronts. Nothing that fits: no route */
    @Test
    fun routeWithoutStereoSetting() {
        val quad = alternate(1, 4, 24, 0x33) // FL FR BL BR
        val route = checkNotNull(UsbDac.route(listOf(quad), 6, UsbDownmix.RFC_7845))
        assertEquals(quad, route.alternate)
        assertEquals(listOf(null, null, -1, -1), passes(route))
        assertNull(UsbDac.route(emptyList(), 2, UsbDownmix.RFC_7845))
        assertNull(UsbDac.route(listOf(alternate(2, 2, 24, stereoConfig)), 9, UsbDownmix.RFC_7845))
    }

    /** Among multichannel settings: the most bits first, then the fewest channels */
    @Test
    fun routeMostBits() {
        val six16 = alternate(1, 6, 16, config51Back)
        val eight24 = alternate(2, 8, 24, config71)
        val six24 = alternate(3, 6, 24, config51Back)
        assertEquals(eight24, UsbDac.route(listOf(six16, eight24), 6, UsbDownmix.RFC_7845)?.alternate)
        assertEquals(six24, UsbDac.route(listOf(six16, eight24, six24), 6, UsbDownmix.RFC_7845)?.alternate)
    }
}
