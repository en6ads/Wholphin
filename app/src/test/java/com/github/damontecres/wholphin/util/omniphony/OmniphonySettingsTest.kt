package com.github.damontecres.wholphin.util.omniphony

import com.github.damontecres.wholphin.preferences.ExperimentalPreferences
import com.github.damontecres.wholphin.preferences.OmniphonyPreferences
import com.github.damontecres.wholphin.util.omniphony.OmniphonySettings.Response
import com.github.damontecres.wholphin.util.omniphony.OmniphonySettings.Room
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class OmniphonySettingsTest {
    @Test
    fun usesT5DefaultsUntilTheFirstChange() {
        assertEquals(OmniphonySettings.DEFAULT, OmniphonySettings.from(ExperimentalPreferences.getDefaultInstance()))
        with(OmniphonySettings.DEFAULT) {
            assertFalse(binauralOnHeadphones)
            assertTrue(objects)
            assertEquals(Response.BUILT_IN, response)
            assertEquals(Room.MEDIUM, room)
            assertEquals(10, reverbPercent)
            assertEquals(2f, speakerDistanceM)
            assertEquals(-3f, levelDb)
            assertEquals(0f, lfeBoostDb)
            assertFalse(cascade)
        }
    }

    @Test
    fun storesEverySetting() {
        val settings =
            OmniphonySettings(
                binauralOnHeadphones = true,
                objects = false,
                response = Response.MODELLED_PINNA,
                pinnaStrengthPercent = 60,
                pinnaShapePercent = 120,
                room = Room.LARGE,
                reverbPercent = 35,
                speakerDistanceM = 3.5f,
                levelDb = -7.5f,
                lfeBoostDb = 4.5f,
                cascade = true,
            )

        val stored = ExperimentalPreferences.newBuilder().setOmniphony(settings.toPreferences()).build()

        assertEquals(settings, OmniphonySettings.from(stored))
    }

    @Test
    fun clampsStoredValuesToTheirRanges() {
        val stored =
            OmniphonyPreferences
                .newBuilder()
                .setPinnaStrengthPercent(250)
                .setPinnaShapePercent(0)
                .setReverbPercent(-5)
                .setSpeakerDistanceDm(0)
                .setLevelTenthDb(500)
                .setLfeBoostTenthDb(-20)
                .setResponseValue(42)
                .setRoomValue(42)
                .build()

        with(OmniphonySettings.from(stored)) {
            assertEquals(OmniphonySettings.PINNA_STRENGTH_MAX, pinnaStrengthPercent)
            assertEquals(OmniphonySettings.PINNA_SHAPE_MIN, pinnaShapePercent)
            assertEquals(0, reverbPercent)
            assertEquals(OmniphonySettings.DISTANCE_MIN_M, speakerDistanceM)
            assertEquals(OmniphonySettings.LEVEL_MAX_DB, levelDb)
            assertEquals(0f, lfeBoostDb)
            assertEquals(OmniphonySettings.DEFAULT.response, response)
            assertEquals(OmniphonySettings.DEFAULT.room, room)
        }
    }

    @Test
    fun matchesTheLevelOfANormalizedStereoFold() {
        val settings = OmniphonySettings.DEFAULT
        // -3 dB less the 9.5 dB of a normalised fold; objects, stereo and 5.1 have no summing correction
        assertEquals(-12.5f, settings.masterGainDb(null), DELTA)
        assertEquals(-12.5f, settings.masterGainDb(2), DELTA)
        assertEquals(-12.5f, settings.masterGainDb(6), DELTA)
        // 7.1 sums more sources into the ears: 10 log10(6 / 8)
        assertEquals(-13.749f, settings.masterGainDb(8), DELTA)
        // Fewer channels than 5.1 are not made louder
        assertEquals(-12.5f, settings.masterGainDb(4), DELTA)
    }

    @Test
    fun writesT5sTuning() {
        val yaml = OmniphonySettings.DEFAULT.yaml(null)

        assertTrue(yaml.contains("  master_gain: -12.5\n"))
        assertTrue(yaml.contains("  auto_gain: false\n"))
        assertTrue(yaml.contains("  render_backend: volumetric\n"))
        assertTrue(yaml.contains("    output_mode: binaural\n"))
        assertTrue(yaml.contains("    sphere_coordinates: true\n"))
        assertTrue(yaml.contains("    hrir_source: saf\n"))
        assertTrue(yaml.contains("    unit_scale_m: 2\n"))
        assertTrue(yaml.contains("    head_radius_m: 0.0875\n"))
        assertTrue(yaml.contains("    air_absorption: true\n"))
        assertTrue(yaml.contains("    diffuse_field_eq: true\n"))
        assertTrue(yaml.contains("      room_width_m: 4\n      room_depth_m: 5\n      room_height_m: 2.7\n"))
        assertTrue(yaml.contains("    reverb:\n      enabled: true\n      level: 0.1\n      rt60_s: 0.35\n"))
        assertFalse(yaml.contains("mode: cascaded"))
    }

    @Test
    fun trimsBothLfeChannels() {
        val yaml = OmniphonySettings(lfeBoostDb = 4.5f).yaml(6)

        assertTrue(yaml.contains("{ name: LFE, coord_mode: cartesian, x: 0, y: 1, z: 0, spatialize: false, gain_db: 4.5 }"))
        assertTrue(yaml.contains("{ name: LFE2, coord_mode: cartesian, x: 0, y: 1, z: 0, spatialize: false, gain_db: 4.5 }"))
    }

    @Test
    fun cascadesObjectStreamsOnly() {
        val settings = OmniphonySettings(cascade = true)

        assertTrue(settings.yaml(null).contains("    mode: cascaded\n"))
        assertFalse(settings.yaml(8).contains("cascaded"))
    }

    @Test
    fun dropsReflectionsAndReverbWithoutARoom() {
        val yaml = OmniphonySettings(room = Room.OFF, reverbPercent = 50).yaml(null)

        assertTrue(yaml.contains("    reflections:\n      enabled: false\n"))
        assertTrue(yaml.contains("    reverb:\n      enabled: false\n"))
    }

    @Test
    fun selectsTheModelledPinna() {
        assertTrue(OmniphonySettings(response = Response.MODELLED_PINNA).yaml(null).contains("hrir_source: pinna\n"))
        val shaped =
            OmniphonySettings(response = Response.MODELLED_PINNA, pinnaShapePercent = 120, pinnaStrengthPercent = 60)
        assertTrue(shaped.yaml(null).contains("hrir_source: \"pinna:pbnh:120:60\"\n"))
        // The ear settings shape only the modelled pinna
        val other = OmniphonySettings(response = Response.MODELLED_EARS, pinnaStrengthPercent = 60)
        assertTrue(other.yaml(null).contains("hrir_source: prtf\n"))
    }

    @Test
    fun writesNumbersTheSameInEveryLanguage() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("2.5", OmniphonySettings.number(2.5f))
            assertEquals("-12.5", OmniphonySettings.number(-12.5f))
            assertEquals("0", OmniphonySettings.number(-0f))
            assertEquals("3", OmniphonySettings.number(3f))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun labelsTheDecodersChannelsForThePcmBridge() {
        // OPCM labels: L 0, R 1, C 2, LFE 3, Ls 4, Rs 5, Lb 14, Rb 15, Cb 16, in Media3's channel order
        assertEquals(listOf(0, 1), OmniphonyPcmSink.LABELS[1].toList())
        assertEquals(listOf(0, 1, 2, 3, 4, 5), OmniphonyPcmSink.LABELS[5].toList())
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 16), OmniphonyPcmSink.LABELS[6].toList())
        assertEquals(listOf(0, 1, 2, 3, 14, 15, 4, 5), OmniphonyPcmSink.LABELS[7].toList())
    }

    private companion object {
        const val DELTA = 0.001f
    }
}
