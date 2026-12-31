// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer

class ChromaSpsTest {
    private fun annexB(hex: String) = ("00000001" + hex).chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private val top = annexB("420101022000000300900000030000030096a001e020021c4d96566924c2e6a1220136c2000007d20000bb8010")
    private val centre = annexB("420101022000000300900000030000030096a001e020021c4d96566924c2e6a122013c2000007d20000bb801")

    @Test
    fun readsVerticalLocationFromSps() {
        assertEquals(2, ChromaSps.read(listOf(top), true))
        assertEquals(0, ChromaSps.read(listOf(centre), true))
        assertEquals(2, ChromaSps.read(listOf(annexB("6742c028da01e0089f962dc0000003004000000c03c60ca8")), false))
    }

    @Test
    fun ignoresMissingTruncatedAndConflictingHeaders() {
        assertNull(ChromaSps.read(emptyList(), true))
        assertNull(ChromaSps.read(listOf(top + centre), true))
        assertNull(ChromaSps.read(listOf(top.copyOf(18)), true))
        assertNull(ChromaSps.read(listOf(annexB("4201ffffff")), true))
    }

    @Test
    fun handlesInBandHev1WithoutMovingTheInput() {
        val sps =
            annexB("420101222000000300900000030000030099a001e020021c4d96566924caf016a1220136c2000007d20000bb80c13920bc00005d75c80000baeb91")
        val input = ByteBuffer.allocateDirect(100)
        input.position(3)
        input.put(sps)
        val pos = input.position()
        assertEquals(2, ChromaSps.inBand(input, 3, sps.size, MimeTypes.VIDEO_H265))
        assertEquals(pos, input.position())
        assertNull(ChromaSps.inBand(input, 3, 100, MimeTypes.VIDEO_H265))
    }

    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    // Sequence headers of SVT-AV1 (8 bits) and libaom (10 bits), 1920x1080, each with the start of its first picture.
    private fun av1(hex: String) = ChromaSps.read(listOf(bytes(hex)), MimeTypes.VIDEO_AV1)

    @Test
    fun readsAv1SequenceHeader() {
        assertEquals(ChromaSps.UNSPECIFIED, av1("0a0b00000042abbfc371abe60132bfb00210008c"))
        assertEquals(ChromaSps.UNSPECIFIED, av1("0a0b00000042abbfc3776be501328fad03100086"))
        // With color primaries, and with a temporal delimiter in front
        assertEquals(ChromaSps.UNSPECIFIED, av1("0a0e00000042abbfc3776be1404040413293e219"))
        assertEquals(0, av1("12000a0b00000042abbfc371abe60932bfb0"))
        assertEquals(0, av1("12000a0b00000042abbfc3776be509328fad"))
        assertEquals(2, av1("12000a0b00000042abbfc371abe61132bfb0"))
        assertEquals(2, av1("12000a0b00000042abbfc3776be511328fad"))
        // libaom, 3840x2160 HDR10, 10 bits: as encoded, and with the position set to top left by av1_metadata
        assertEquals(ChromaSps.UNSPECIFIED, av1("12000a0f00000062efbfe1bdcaf850910090403280c34114003a505000"))
        assertEquals(2, av1("12000a0f00000062efbfe1bdcaf850910094403280c34114003a505000"))
    }

    @Test
    fun leavesOtherAv1Alone() {
        assertNull(av1("12000a0b00000042abbfc3776be519328fad")) // reserved position
        assertNull(av1("0a0b20000042abbfc3776be4083290f60610")) // 4:4:4
        assertNull(av1("0a0b40000042abbfc3776be50232b4f20410")) // 4:2:2
        assertNull(av1("0a0b00000042abbfc3776be4a832cdbd0210")) // monochrome
        assertNull(av1("0a0c40000042abbfc3776be58c2032adaa03")) // 12 bits
        assertNull(av1("32bfb00210008ce081860c")) // no sequence header
        assertNull(av1("0a0b00000042abbf")) // cut off
        assertNull(av1("0a0300000042")) // too short
        assertNull(ChromaSps.read(listOf(byteArrayOf()), MimeTypes.VIDEO_AV1))
        assertNull(ChromaSps.read(emptyList(), MimeTypes.VIDEO_AV1))
    }

    // Media3 removes the container's header from an AV1 format, so the first access unit is the only place.
    @Test
    fun readsAv1InBandWithoutMovingTheInput() {
        val unit = bytes("12000a0b00000042abbfc371abe60932ffff07") + ByteArray(200_000)
        val input = ByteBuffer.allocateDirect(unit.size + 10)
        input.position(5)
        input.put(unit)
        assertEquals(0, ChromaSps.inBand(input, 5, unit.size, MimeTypes.VIDEO_AV1))
        assertEquals(5 + unit.size, input.position())
        assertNull(ChromaSps.inBand(input, 5, unit.size + 6, MimeTypes.VIDEO_AV1))
    }

    // FFmpeg, 1920x1080: sequence header, sequence extension and the start of the next header.
    @Test
    fun readsOnlyProgressiveMpeg2() {
        val header = "000001b378043831c35032a8"
        val progressive = bytes(header + "000001b5144a00010000")
        assertEquals(0, ChromaSps.read(listOf(progressive), MimeTypes.VIDEO_MPEG2))
        assertNull(ChromaSps.read(listOf(bytes(header + "000001b5144200010000")), MimeTypes.VIDEO_MPEG2)) // interlaced
        assertNull(ChromaSps.read(listOf(bytes(header + "000001b5182c00010000")), MimeTypes.VIDEO_MPEG2)) // 4:2:2
        assertNull(ChromaSps.read(listOf(bytes(header)), MimeTypes.VIDEO_MPEG2)) // MPEG-1
        assertNull(ChromaSps.read(listOf(progressive.copyOf(17)), MimeTypes.VIDEO_MPEG2))
        assertNull(ChromaSps.read(listOf(bytes("000001b5"), byteArrayOf()), MimeTypes.VIDEO_MPEG2))
        // other extensions only
        assertNull(ChromaSps.read(listOf(bytes(header + "000001b52305050505000000" + "000001b58fffffffff")), MimeTypes.VIDEO_MPEG2))
        val input = ByteBuffer.allocateDirect(100)
        input.position(3)
        input.put(progressive)
        assertEquals(0, ChromaSps.inBand(input, 3, progressive.size, MimeTypes.VIDEO_MPEG2))
        assertEquals(3 + progressive.size, input.position())
        assertNull(ChromaSps.inBand(input, 3, 98, MimeTypes.VIDEO_MPEG2))
    }
}
