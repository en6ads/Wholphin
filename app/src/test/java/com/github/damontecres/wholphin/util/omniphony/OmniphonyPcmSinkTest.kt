// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util.omniphony

import org.junit.Assert.assertEquals
import org.junit.Test

class OmniphonyPcmSinkTest {
    /** The player's menu names the channels the PCM path renders, which Omniphony's PCM bridge leaves unnamed */
    @Test
    fun namesTheLayoutOfTheChannels() {
        assertEquals("Mono", OmniphonyPcmSink.layoutName(1))
        assertEquals("Stereo", OmniphonyPcmSink.layoutName(2))
        assertEquals("5.1 channels", OmniphonyPcmSink.layoutName(6))
        assertEquals("7.1 channels", OmniphonyPcmSink.layoutName(8))
        assertEquals(OmniphonyPcmSink.LABELS.size, 8)
    }
}
