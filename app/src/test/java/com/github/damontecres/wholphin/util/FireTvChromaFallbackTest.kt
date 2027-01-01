// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util

import android.system.ErrnoException
import android.system.OsConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A module that does not know the color filter request refuses it with EINVAL. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [30])
class FireTvChromaFallbackTest {
    private val written = mutableListOf<Int>()

    private fun ask(
        modes: List<Int>,
        refuse: Map<Int, Int> = emptyMap(),
    ) = FireTvChroma.firstKnown(modes) { mode ->
        written += mode
        refuse[mode]?.let { throw ErrnoException("write", it) }
    }

    @Test
    fun stopsAtTheFirstRequestTheModuleTakes() {
        ask(listOf(18, 2))
        assertEquals(listOf(18), written)
    }

    @Test
    fun asksAgainWithoutTheFilterOnAnOlderModule() {
        ask(listOf(18, 2), mapOf(18 to OsConstants.EINVAL))
        assertEquals(listOf(18, 2), written)
    }

    @Test
    fun givesUpOnAnyOtherRefusal() {
        for (errno in listOf(OsConstants.EOPNOTSUPP, OsConstants.EBUSY, OsConstants.EAGAIN, OsConstants.ENODEV)) {
            written.clear()
            val refused = assertThrows(ErrnoException::class.java) { ask(listOf(18, 2), mapOf(18 to errno)) }
            assertEquals(errno, refused.errno)
            assertEquals(listOf(18), written)
        }
    }

    @Test
    fun givesUpWhenNothingIsLeftToAskFor() {
        assertThrows(ErrnoException::class.java) { ask(listOf(16), mapOf(16 to OsConstants.EINVAL)) }
        assertEquals(listOf(16), written)
    }
}
