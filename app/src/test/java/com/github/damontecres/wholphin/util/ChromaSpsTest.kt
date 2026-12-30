// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util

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
        assertEquals(2, ChromaSps.inBand(input, 3, sps.size, true))
        assertEquals(pos, input.position())
        assertNull(ChromaSps.inBand(input, 3, 100, true))
    }
}
