// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.preferences

import com.github.damontecres.wholphin.util.omniphony.OmniphonySettings
import com.github.damontecres.wholphin.util.omniphony.OmniphonySettings.Response
import com.github.damontecres.wholphin.util.omniphony.OmniphonySettings.Room
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OmniphonyPreferenceTest {
    private fun preferences(settings: OmniphonySettings): AppPreferences =
        AppPreferences
            .newBuilder()
            .setExperimentalPreferences(ExperimentalPreferences.newBuilder().setOmniphony(settings.toPreferences()))
            .build()

    private fun AppPreferences.omniphony() = OmniphonySettings.from(experimentalPreferences)

    /** Reset puts every spatial audio setting back to its default and leaves spatial audio on */
    @Test
    fun resetKeepsSpatialAudioOn() {
        val changed =
            OmniphonySettings(
                binauralOnHeadphones = true,
                objects = false,
                response = Response.MODELLED_PINNA,
                pinnaStrengthPercent = 60,
                room = Room.LARGE,
                levelDb = -7.5f,
                lfeBoostDb = 4.5f,
            )

        val reset = OmniphonyPreference.reset(preferences(changed)).omniphony()

        assertEquals(OmniphonySettings.DEFAULT.copy(binauralOnHeadphones = true), reset)
    }

    /** Reset leaves spatial audio off when it was off */
    @Test
    fun resetKeepsSpatialAudioOff() {
        val reset = OmniphonyPreference.reset(preferences(OmniphonySettings(levelDb = 5f))).omniphony()

        assertEquals(OmniphonySettings.DEFAULT, reset)
    }

    /** Omniphony's switch turned on brings spatial audio on with it, the other settings as they were */
    @Test
    fun switchOnTurnsSpatialAudioOn() {
        val settings = OmniphonySettings(room = Room.LARGE, levelDb = -3f)

        val on = OmniphonyPreference.enable(preferences(settings), true)

        assertTrue(on.experimentalPreferences.omniphonyEnabled)
        assertEquals(settings.copy(binauralOnHeadphones = true), on.omniphony())
    }

    /** Turned off, its settings are kept for when it is turned on again */
    @Test
    fun switchOffKeepsTheSettings() {
        val settings = OmniphonySettings(binauralOnHeadphones = true, room = Room.LARGE)
        val on = OmniphonyPreference.enable(preferences(settings), true)

        val off = OmniphonyPreference.enable(on, false)

        assertFalse(off.experimentalPreferences.omniphonyEnabled)
        assertEquals(settings, off.omniphony())
    }
}
