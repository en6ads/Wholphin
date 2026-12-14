// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util.usb

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsbDirectVolumeTest {
    @After
    fun off() = UsbDirectVolume.configure(enabled = false, db = 0)

    @Test
    fun offTheAudioGoesOutUntouchedWhateverThePlayersVolume() {
        UsbDirectVolume.configure(enabled = false, db = -20)
        assertNull(UsbDirectVolume.db.value)
        assertEquals(1f, UsbDirectVolume.gain(1f))
        // The player's volume and its ducking are not applied either
        assertEquals(1f, UsbDirectVolume.gain(0.2f))
    }

    @Test
    fun offTheMenuCannotTurnItDown() {
        UsbDirectVolume.configure(enabled = false, db = 0)
        UsbDirectVolume.setDb(-30)
        assertNull(UsbDirectVolume.db.value)
        assertEquals(1f, UsbDirectVolume.gain(1f))
    }

    @Test
    fun onAtFullTheGainIsExactlyOne() {
        UsbDirectVolume.configure(enabled = true, db = 0)
        assertEquals(1f, UsbDirectVolume.gain(1f))
    }

    @Test
    fun onItStartsAtTheVolumeKeptAndFollowsTheMenu() {
        UsbDirectVolume.configure(enabled = true, db = -20)
        assertEquals(0.1f, UsbDirectVolume.gain(1f), 1e-6f)
        UsbDirectVolume.setDb(-6)
        assertEquals(-6, UsbDirectVolume.db.value)
        assertEquals(0.501f, UsbDirectVolume.gain(1f), 0.001f)
    }

    @Test
    fun onThePlayersVolumeAndDuckingApplyToo() {
        UsbDirectVolume.configure(enabled = true, db = -20)
        assertEquals(0.02f, UsbDirectVolume.gain(0.2f), 1e-6f)
    }

    @Test
    fun staysWithinFullAndTheBottom() {
        UsbDirectVolume.configure(enabled = true, db = 6)
        assertEquals(0, UsbDirectVolume.db.value)
        UsbDirectVolume.setDb(-100)
        assertEquals(UsbDirectVolume.MIN_DB, UsbDirectVolume.db.value)
    }

    @Test
    fun listenersHearEachChange() {
        var heard = 0
        val listener: () -> Unit = { heard++ }
        UsbDirectVolume.addListener(listener)
        try {
            UsbDirectVolume.configure(enabled = true, db = 0)
            UsbDirectVolume.setDb(-3)
        } finally {
            UsbDirectVolume.removeListener(listener)
        }
        assertEquals(2, heard)
    }
}
