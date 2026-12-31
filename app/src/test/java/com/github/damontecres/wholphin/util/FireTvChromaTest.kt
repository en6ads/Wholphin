// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FireTvChromaTest {
    @Test
    fun asksFor1080pOnlyWhereTheDeinterlacerMovesColor() {
        val sizes = listOf(1920 to 1080, 1920 to 1088, 1920 to 800, 1440 to 1080, 1916 to 1036)
        for ((width, height) in sizes) {
            for (type in listOf(MimeTypes.VIDEO_H264, MimeTypes.VIDEO_H265, MimeTypes.VIDEO_AV1, MimeTypes.VIDEO_MPEG2)) {
                assertEquals(type, true, FireTvChroma.inScope(type, width, height))
            }
            for (other in listOf(MimeTypes.VIDEO_VC1, MimeTypes.VIDEO_VP9, MimeTypes.VIDEO_DOLBY_VISION, MimeTypes.VIDEO_MP4V, null)) {
                assertEquals("$other", false, FireTvChroma.inScope(other, width, height))
            }
        }
    }

    @Test
    fun leavesSmallerAndUnknownSizesAlone() {
        for ((width, height) in listOf(
            1280 to 720,
            1280 to 534,
            720 to 576,
            2560 to 1440,
            1920 to 200,
            -1 to -1,
            0 to 1080,
            4098 to 2160,
        )) {
            for (type in listOf(MimeTypes.VIDEO_H264, MimeTypes.VIDEO_H265, MimeTypes.VIDEO_AV1, MimeTypes.VIDEO_MPEG2)) {
                assertEquals("$type $width x $height", false, FireTvChroma.inScope(type, width, height))
            }
        }
    }

    @Test
    fun asksFor4k() {
        for (type in listOf(MimeTypes.VIDEO_H265, MimeTypes.VIDEO_H264, MimeTypes.VIDEO_AV1, MimeTypes.VIDEO_DOLBY_VISION)) {
            for ((width, height) in listOf(3840 to 2160, 3840 to 1600, 3200 to 240, 4096 to 2160)) {
                assertEquals(true, FireTvChroma.inScope(type, width, height))
            }
            assertEquals(false, FireTvChroma.inScope(type, 3840, 2162))
        }
        for (other in listOf(MimeTypes.VIDEO_MPEG2, MimeTypes.VIDEO_VP9, null)) {
            assertEquals("$other", false, FireTvChroma.inScope(other, 3840, 2160))
        }
        for (location in listOf(0, 1, 2, 3, 4, 5, ChromaSps.UNSPECIFIED)) {
            assertEquals(true, FireTvChroma.allowed(3840, 2160, location, 2))
            assertEquals(location in 2..5, FireTvChroma.allowed(3840, 2160, location, 0))
            assertEquals(location in 2..5, FireTvChroma.allowed(3840, 2160, location, 4))
        }
    }

    @Test
    fun aMeasuredPlaceReplacesOnlyTheTypesThatDifferInHeight() {
        for (declared in listOf(0, 2, ChromaSps.UNSPECIFIED)) {
            assertEquals(declared, ChromaHeight.location(declared, null))
            assertEquals(0, ChromaHeight.location(declared, ChromaHeight.Place.MIDDLE))
            assertEquals(2, ChromaHeight.location(declared, ChromaHeight.Place.UPPER_LINE))
        }
        for (declared in listOf(1, 3, 4, 5, null)) {
            for (place in ChromaHeight.Place.entries) assertEquals(declared, ChromaHeight.location(declared, place))
        }
    }

    @Test
    fun av1IsTrustedOnTheUpperLineOnly() {
        for (type in listOf(MimeTypes.VIDEO_H265, MimeTypes.VIDEO_DOLBY_VISION, MimeTypes.VIDEO_AV1)) {
            val middle = if (type == MimeTypes.VIDEO_AV1) null else ChromaHeight.Place.MIDDLE
            assertEquals(middle, FireTvChroma.trusted(ChromaHeight.Place.MIDDLE, type))
            assertEquals(ChromaHeight.Place.UPPER_LINE, FireTvChroma.trusted(ChromaHeight.Place.UPPER_LINE, type))
            assertNull(FireTvChroma.trusted(null, type))
        }
    }

    @Test
    fun aMeasuredPlaceCountsAt4kOnly() {
        for (place in ChromaHeight.Place.entries) {
            for (declared in listOf(0, 2)) {
                assertEquals(declared, FireTvChroma.location(1920, 1080, declared, place))
                assertEquals(ChromaHeight.location(declared, place), FireTvChroma.location(3840, 2160, declared, place))
            }
        }
        // A film that says "top-left" but was measured in the middle needs no correction, only the bypass
        val location = FireTvChroma.location(3840, 1600, 2, ChromaHeight.Place.MIDDLE)
        assertEquals(listOf(18, 2), FireTvChroma.modes(3840, 1600, location, 2) { true })
        assertEquals(listOf(16), FireTvChroma.modes(3840, 1600, location, 0) { true })
        assertEquals(emptyList<Int>(), FireTvChroma.modes(3840, 1600, location, 4) { false })
    }

    @Test
    fun skipsTheDeinterlacerAt1080pOnlyForCenteredColor() {
        for (location in listOf(0, 1, 2, 3, 4, 5, ChromaSps.UNSPECIFIED)) {
            assertEquals("$location", location !in 2..5, FireTvChroma.allowed(1920, 1080, location, 2))
            assertEquals(false, FireTvChroma.allowed(1920, 1080, location, 0))
            assertEquals(false, FireTvChroma.allowed(1920, 1080, location, 4))
        }
    }

    @Test
    fun asksToSwitchOffTheColorFilterOnlyForOriginal4k() {
        for (location in listOf(0, 1, 2, 3, 4, 5, ChromaSps.UNSPECIFIED)) {
            // HDR10 and SDR, Dolby Vision, profile 7 with its second layer
            assertEquals(listOf(18, 2), FireTvChroma.modes(3840, 2160, location, 2) { true })
            assertEquals(if (location in 2..5) listOf(16, 0) else listOf(16), FireTvChroma.modes(3840, 2160, location, 0) { true })
            assertEquals(if (location in 2..5) listOf(20, 4) else listOf(16), FireTvChroma.modes(3840, 1600, location, 4) { true })
            // Compressed again by the server, and 1080p: as before
            assertEquals(listOf(2), FireTvChroma.modes(3840, 2160, location, 2) { false })
            assertEquals(if (location in 2..5) listOf(0) else emptyList(), FireTvChroma.modes(3840, 2160, location, 0) { false })
            assertEquals(if (location in 2..5) emptyList() else listOf(2), FireTvChroma.modes(1920, 1080, location, 2) { true })
        }
        // Without a known color position only the filter is left to ask for
        assertEquals(listOf(16), FireTvChroma.modes(3840, 2160, null, 2) { true })
        assertEquals(emptyList<Int>(), FireTvChroma.modes(3840, 2160, null, 2) { false })
        assertEquals(emptyList<Int>(), FireTvChroma.modes(1920, 1080, null, 2) { true })
    }

    // Finding out if it is the original video can take a question to the server
    @Test
    fun asksForTheOriginalVideoOnlyAt4k() {
        var asked = 0
        val original = {
            asked++
            true
        }
        FireTvChroma.modes(1920, 1080, ChromaSps.UNSPECIFIED, 2, original)
        assertEquals(0, asked)
        FireTvChroma.modes(3840, 2160, ChromaSps.UNSPECIFIED, 2, original)
        assertEquals(1, asked)
    }

    @Test
    fun writesTheRequest() {
        assertEquals(listOf(1, 2, 18, 0, 0x00, 0x0F, 0x70, 0x08), FireTvChroma.request(3840, 2160, 2, 18).map { it.toInt() })
        assertEquals(listOf(1, -1, 16, 0, 0x00, 0x0F, 0x40, 0x06), FireTvChroma.request(3840, 1600, null, 16).map { it.toInt() })
    }

    // x264, 1920x1080: progressive, and the same video coded as interlaced.
    @Test
    fun readsProgressive1080pAndRefusesInterlaced() {
        assertEquals(ChromaSps.UNSPECIFIED, ChromaSps.read(listOf(annexB(PROGRESSIVE)), false))
        assertNull(ChromaSps.read(listOf(annexB(INTERLACED)), false))
    }

    // x265, 1920x1080, 8 bits, without a color position.
    @Test
    fun reads1080pHevc() {
        assertEquals(ChromaSps.UNSPECIFIED, ChromaSps.read(listOf(annexB(HEVC)), MimeTypes.VIDEO_H265))
    }

    private fun annexB(hex: String) = ("00000001" + hex).chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private companion object {
        const val PROGRESSIVE = "6742c028da01e0089f97011000000300100000030300f1832a"
        const val HEVC = "42010121600000030090000003000003007ba003c08010e5964a924c2e6a0202020800001f480002ee0040"
        const val INTERLACED = "674d4028f403c0227ef011000003000100000300301f162ea0"
    }
}
