// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util.omniphony

import com.github.damontecres.wholphin.preferences.ExperimentalPreferences
import com.github.damontecres.wholphin.preferences.OmniphonyPreferences
import com.github.damontecres.wholphin.preferences.OmniphonyResponse
import com.github.damontecres.wholphin.preferences.OmniphonyRoom
import java.util.Locale
import kotlin.math.log10
import kotlin.math.min

/**
 * How Omniphony renders for headphones, from the spatial audio settings. The settings, their ranges and defaults and
 * the tuning written around them follow CoreELEC p3i T5's Kodi codec (pannal/xbmc, DVDAudioCodecOmniphony), so the
 * same choices sound the same on both: built-in HRTF, a medium room with 10% reverb, the virtual speakers 2 m away,
 * -3 dB. The modelled heads come from Omniphony's own HRIR sets.
 */
data class OmniphonySettings(
    /** Headphones (wired, USB or Bluetooth) get Omniphony's binaural render; off, everything plays as before. */
    val binauralOnHeadphones: Boolean = false,
    /** Atmos and DTS:X objects and Auro-3D heights are rendered by position; off, only the channel bed is. */
    val objects: Boolean = true,
    val response: Response = Response.BUILT_IN,
    /** With [Response.MODELLED_PINNA]: how strong the ear's echoes are, 0 (the simple head) to 100. */
    val pinnaStrengthPercent: Int = PERCENT_FULL,
    /** With [Response.MODELLED_PINNA]: how far the ear's notches move with elevation, % of the model's. */
    val pinnaShapePercent: Int = PERCENT_FULL,
    val room: Room = Room.MEDIUM,
    /** The late reverb's level, 0 (none) to 100; only with a [room]. */
    val reverbPercent: Int = 10,
    /** How far away the virtual speakers sound. */
    val speakerDistanceM: Float = 2f,
    /** The headphone level, matched to a stereo fold of the same film; see [masterGainDb]. */
    val levelDb: Float = -3f,
    /** Added to the LFE, which goes to both ears unspatialized. */
    val lfeBoostDb: Float = 0f,
    /** Objects panned onto 12 virtual speakers, then convolved: lighter on the CPU, the heights kept. */
    val cascade: Boolean = false,
) {
    /** The binaural response: Omniphony's built-in HRIR sets. */
    enum class Response(
        val source: String,
    ) {
        /** The measured KEMAR head (SADIE), as T5's Built-in HRTF. */
        BUILT_IN("saf"),
        MODELLED_EARS("prtf"),
        MODELLED_PINNA("pinna"),
        SIMPLE_HEAD("synthetic"),
    }

    /** Early reflections of a room around the listener (width, depth, height in metres), or none: T5's presets. */
    enum class Room(
        val width: Float,
        val depth: Float,
        val height: Float,
    ) {
        OFF(0f, 0f, 0f),
        SMALL(3f, 3.5f, 2.4f),
        MEDIUM(4f, 5f, 2.7f),
        LARGE(6f, 8f, 3.2f),
    }

    /**
     * The engine's gain for a stream of [channels] decoded channels (null: an object stream). As T5: the level is
     * matched to a normalised stereo fold of the same film, 9.5 dB quieter than an unnormalised one, so turning
     * the feature on does not turn the volume up; and a channel layout wider than 5.1, which sums more sources into
     * the ears, is brought down by the ratio of its channels to six.
     */
    fun masterGainDb(channels: Int?): Float {
        val summing = if (channels != null && channels > 2) min(0.0, 10 * log10(REFERENCE_CHANNELS / channels)) else 0.0
        return (levelDb - NORMALIZED_DOWNMIX_DB + summing).toFloat()
    }

    /** The config for one session, its engine gain from [masterGainDb] (null [channels]: an object stream). */
    fun yaml(channels: Int?): String =
        buildString {
            appendLine("# Written by Wholphin: Omniphony on headphones.")
            appendLine("render:")
            appendLine("  master_gain: ${number(masterGainDb(channels))}")
            // The LFE trim rides on the generic placement's per-channel gain; LFE2 mirrors it. No placement mode:
            // on headphones the engine then places every family's channels on the sphere.
            appendLine("  placement:")
            appendLine("    generic:")
            appendLine("      layout:")
            appendLine("        speakers:")
            for (name in listOf("LFE", "LFE2")) {
                appendLine(
                    "          - { name: $name, coord_mode: cartesian, x: 0, y: 1, z: 0, spatialize: false, " +
                        "gain_db: ${number(lfeBoostDb)} }",
                )
            }
            // A one-way gain reduction would quieten the rest of the film after one loud peak.
            appendLine("  auto_gain: false")
            appendLine("  render_backend: volumetric")
            appendLine("  binaural:")
            appendLine("    output_mode: binaural")
            if (cascade && channels == null) appendLine("    mode: cascaded")
            appendLine("    sphere_coordinates: true")
            appendLine("    hrir_source: ${hrirSource()}")
            appendLine("    unit_scale_m: ${number(speakerDistanceM)}")
            appendLine("    head_radius_m: 0.0875")
            appendLine("    air_absorption: true")
            appendLine("    diffuse_field_eq: true")
            appendLine("    reflections:")
            if (room == Room.OFF) {
                appendLine("      enabled: false")
            } else {
                appendLine("      enabled: true")
                appendLine("      room_width_m: ${number(room.width)}")
                appendLine("      room_depth_m: ${number(room.depth)}")
                appendLine("      room_height_m: ${number(room.height)}")
                appendLine("      level: 0.5")
            }
            // The tail follows the room away: without the room it sounds like an effect rather than a place.
            appendLine("    reverb:")
            if (reverbPercent <= 0 || room == Room.OFF) {
                appendLine("      enabled: false")
            } else {
                appendLine("      enabled: true")
                appendLine("      level: ${number(reverbPercent / PERCENT)}")
                appendLine("      rt60_s: 0.35")
                appendLine("      predelay_ms: 20")
            }
        }

    // Omniphony's pinna:<preset>:<shape>:<strength> selector; plain "pinna" for the model as published.
    private fun hrirSource(): String =
        when {
            response != Response.MODELLED_PINNA -> response.source
            pinnaStrengthPercent == PERCENT_FULL && pinnaShapePercent == PERCENT_FULL -> response.source
            else -> "\"${response.source}:pbnh:$pinnaShapePercent:$pinnaStrengthPercent\""
        }

    fun toPreferences(): OmniphonyPreferences =
        OmniphonyPreferences
            .newBuilder()
            .setBinauralOnHeadphones(binauralOnHeadphones)
            .setObjects(objects)
            .setResponse(OmniphonyResponse.forNumber(response.ordinal))
            .setPinnaStrengthPercent(pinnaStrengthPercent)
            .setPinnaShapePercent(pinnaShapePercent)
            .setRoom(OmniphonyRoom.forNumber(room.ordinal))
            .setReverbPercent(reverbPercent)
            .setSpeakerDistanceDm(Math.round(speakerDistanceM * TENTHS))
            .setLevelTenthDb(Math.round(levelDb * TENTHS))
            .setLfeBoostTenthDb(Math.round(lfeBoostDb * TENTHS))
            .setCascade(cascade)
            .build()

    companion object {
        val DEFAULT = OmniphonySettings()

        const val PINNA_STRENGTH_MAX = 100
        const val PINNA_SHAPE_MIN = 50
        const val PINNA_SHAPE_MAX = 150
        const val REVERB_MAX = 100
        const val DISTANCE_MIN_M = 1f
        const val DISTANCE_MAX_M = 6f
        const val LEVEL_MIN_DB = -20f
        const val LEVEL_MAX_DB = 10f
        const val LFE_MAX_DB = 10f

        /** A normalised 5.1-to-stereo fold against an unnormalised one, measured for T5. */
        const val NORMALIZED_DOWNMIX_DB = 9.5f
        private const val REFERENCE_CHANNELS = 6.0
        private const val PERCENT = 100f
        private const val PERCENT_FULL = 100
        private const val TENTHS = 10f

        /** The stored settings, clamped to their ranges; T5's defaults until the first change. */
        fun from(preferences: ExperimentalPreferences): OmniphonySettings =
            if (preferences.hasOmniphony()) from(preferences.omniphony) else DEFAULT

        fun from(p: OmniphonyPreferences) =
            OmniphonySettings(
                binauralOnHeadphones = p.binauralOnHeadphones,
                objects = p.objects,
                response = Response.entries.getOrElse(p.responseValue) { DEFAULT.response },
                pinnaStrengthPercent = p.pinnaStrengthPercent.coerceIn(0, PINNA_STRENGTH_MAX),
                pinnaShapePercent = p.pinnaShapePercent.coerceIn(PINNA_SHAPE_MIN, PINNA_SHAPE_MAX),
                room = Room.entries.getOrElse(p.roomValue) { DEFAULT.room },
                reverbPercent = p.reverbPercent.coerceIn(0, REVERB_MAX),
                speakerDistanceM = (p.speakerDistanceDm / TENTHS).coerceIn(DISTANCE_MIN_M, DISTANCE_MAX_M),
                levelDb = (p.levelTenthDb / TENTHS).coerceIn(LEVEL_MIN_DB, LEVEL_MAX_DB),
                lfeBoostDb = (p.lfeBoostTenthDb / TENTHS).coerceIn(0f, LFE_MAX_DB),
                cascade = p.cascade,
            )

        // YAML numbers: a dot whatever the device's language, and no trailing zeros.
        internal fun number(value: Float): String =
            String
                .format(Locale.ROOT, "%.4f", value)
                .trimEnd('0')
                .trimEnd('.')
                .let { if (it == "-0") "0" else it }
    }
}
