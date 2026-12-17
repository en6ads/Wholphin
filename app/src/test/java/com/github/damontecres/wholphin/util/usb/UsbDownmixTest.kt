// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util.usb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The downmixes against Jellyfin's pan filters (as Jam Tart Windows has them), with the inputs in Android's order:
 * 5.1 FL FR FC LFE, surround pair; 6.1 the same and BC; 7.1 FL FR FC LFE BL BR SL SR.
 */
class UsbDownmixTest {
    private val delta = 1e-6f

    private fun stereo(
        downmix: UsbDownmix,
        channels: Int,
    ) = checkNotNull(UsbDownmixes.toStereo(downmix, channels))

    /** pan=stereo|c0=0.374107*c2+0.529067*c0+0.458186*c4+0.264534*c5+0.374107*c3|c1=(the mirror) */
    @Test
    fun rfc7845FiveOne() {
        val mix = stereo(UsbDownmix.RFC_7845, 6)
        assertArrayEquals(floatArrayOf(0.529067f, 0f, 0.374107f, 0.374107f, 0.458186f, 0.264534f), mix.row(0), delta)
        assertArrayEquals(floatArrayOf(0f, 0.529067f, 0.374107f, 0.374107f, 0.264534f, 0.458186f), mix.row(1), delta)
        // Its rows sum to 2: limited
        assertTrue(mix.limit)
    }

    /** FFmpeg's 6.1 is FL FR FC LFE BC SL SR: Jellyfin's c4 is the back centre, here the last channel */
    @Test
    fun rfc7845SixOne() {
        val mix = stereo(UsbDownmix.RFC_7845, 7)
        assertArrayEquals(
            floatArrayOf(0.455310f, 0f, 0.321953f, 0.321953f, 0.394310f, 0.227655f, 0.278819f),
            mix.row(0),
            delta,
        )
        assertArrayEquals(
            floatArrayOf(0f, 0.455310f, 0.321953f, 0.321953f, 0.227655f, 0.394310f, 0.278819f),
            mix.row(1),
            delta,
        )
    }

    @Test
    fun rfc7845SevenOne() {
        val mix = stereo(UsbDownmix.RFC_7845, 8)
        assertArrayEquals(
            floatArrayOf(0.388631f, 0f, 0.274804f, 0.274804f, 0.336565f, 0.194316f, 0.336565f, 0.194316f),
            mix.row(0),
            delta,
        )
    }

    /** RFC 7845's 3.0 and quad rows sum to 1: not limited */
    @Test
    fun rfc7845Small() {
        val three = stereo(UsbDownmix.RFC_7845, 3)
        assertArrayEquals(floatArrayOf(0.585786f, 0f, 0.414214f), three.row(0), delta)
        assertFalse(three.limit)
        val quad = stereo(UsbDownmix.RFC_7845, 4)
        assertArrayEquals(floatArrayOf(0f, 0.422650f, 0.211325f, 0.366025f), quad.row(1), delta)
        assertFalse(quad.limit)
    }

    /** Dave750 on 7.1: its 5.1 formula after the back and side pairs are folded at -3 dB each */
    @Test
    fun dave750() {
        val five = stereo(UsbDownmix.DAVE750, 6)
        assertArrayEquals(floatArrayOf(0.707f, 0f, 0.5f, 0.5f, 0.707f, 0f), five.row(0), delta)
        assertTrue(five.limit)
        val seven = stereo(UsbDownmix.DAVE750, 8)
        val folded = 0.707f * 0.707f
        assertArrayEquals(floatArrayOf(0.707f, 0f, 0.5f, 0.5f, folded, 0f, folded, 0f), seven.row(0), delta)
        assertArrayEquals(floatArrayOf(0f, 0.707f, 0.5f, 0.5f, 0f, folded, 0f, folded), seven.row(1), delta)
    }

    @Test
    fun nightMode() {
        val mix = stereo(UsbDownmix.NIGHT_MODE, 6)
        assertArrayEquals(floatArrayOf(0.30f, 0f, 1f, 0f, 0.30f, 0f), mix.row(0), delta)
        assertTrue(mix.limit)
    }

    @Test
    fun ac4() {
        assertArrayEquals(floatArrayOf(1f, 0f, 0.707f), stereo(UsbDownmix.AC4, 3).row(0), delta)
        assertArrayEquals(floatArrayOf(0f, 1f, 0.707f, 0f, 0.707f), stereo(UsbDownmix.AC4, 5).row(1), delta)
        assertArrayEquals(floatArrayOf(1f, 0f, 0.707f, 0f, 0.707f, 0f), stereo(UsbDownmix.AC4, 6).row(0), delta)
    }

    /** ITU: centre and surrounds at -3 dB, no LFE, scaled so the row sums to 1 */
    @Test
    fun itu() {
        val mix = stereo(UsbDownmix.ITU, 6)
        val sum = 1f + 0.707f + 0.707f
        assertArrayEquals(floatArrayOf(1 / sum, 0f, 0.707f / sum, 0f, 0.707f / sum, 0f), mix.row(0), delta)
        assertFalse(mix.limit)
        // 6.1's back centre at -6 dB on both sides
        val sixOne = stereo(UsbDownmix.ITU, 7)
        assertEquals(sixOne.row(0)[6], sixOne.row(1)[6], delta)
        val backCentre = 0.707f * 0.707f
        assertEquals(backCentre / (1f + 0.707f * 2 + backCentre), sixOne.row(0)[6], delta)
    }

    /** A formula without a mix of its own for a layout (Dave750 on quad, AC-4 on 6.1) uses ITU's */
    @Test
    fun ituFallback() {
        assertArrayEquals(stereo(UsbDownmix.ITU, 4).weights, stereo(UsbDownmix.DAVE750, 4).weights, 0f)
        assertArrayEquals(stereo(UsbDownmix.ITU, 7).weights, stereo(UsbDownmix.AC4, 7).weights, 0f)
    }

    @Test
    fun noStereoMixForStereo() {
        assertNull(UsbDownmixes.toStereo(UsbDownmix.RFC_7845, 2))
        assertNull(UsbDownmixes.toStereo(UsbDownmix.RFC_7845, 9))
    }

    /** 7.1 to 5.1: back and side pairs together at -3 dB each; 6.1: the back centre into both surrounds */
    @Test
    fun foldTo51() {
        val seven = checkNotNull(UsbDownmixes.foldTo51(8))
        assertEquals(6, seven.rows)
        for (row in 0..3) assertArrayEquals(FloatArray(8) { if (it == row) 1f else 0f }, seven.row(row), 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f, 0.707f, 0f, 0.707f, 0f), seven.row(4), 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f, 0f, 0.707f, 0f, 0.707f), seven.row(5), 0f)
        assertTrue(seven.limit)
        val six = checkNotNull(UsbDownmixes.foldTo51(7))
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f, 1f, 0f, 0.707f), six.row(4), 0f)
        assertNull(UsbDownmixes.foldTo51(6))
    }

    /** A mix onto a DAC's channels: mono on both of a stereo DAC's, stereo on a 5.1 DAC's fronts */
    @Test
    fun onto() {
        val mono = checkNotNull(UsbDownmixes.asTheyAre(1)).onto(intArrayOf(0, 0))
        assertArrayEquals(floatArrayOf(1f, 1f), mono.weights, 0f)
        assertFalse(mono.limit)
        val stereo = checkNotNull(UsbDownmixes.asTheyAre(2)).onto(intArrayOf(0, 1, -1, -1, -1, -1))
        assertEquals(6, stereo.rows)
        assertArrayEquals(floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f), stereo.weights, 0f)
    }
}
