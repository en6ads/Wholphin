// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.preferences

import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.WholphinApplication
import com.github.damontecres.wholphin.ui.preferences.ConditionalPreferences
import com.github.damontecres.wholphin.ui.preferences.PreferenceGroup
import com.github.damontecres.wholphin.util.omniphony.OmniphonySettings
import com.github.damontecres.wholphin.util.omniphony.OmniphonySettings.Response
import com.github.damontecres.wholphin.util.omniphony.OmniphonySettings.Room
import kotlin.math.roundToLong

/**
 * Spatial audio settings: Omniphony on headphones, with CoreELEC p3i T5's settings (same ranges, steps and defaults)
 * and Omniphony's modelled heads. In the experimental settings right under Omniphony's switch while it is on
 * ([omniphonyExperimentalPreferences]), and in the player's menu.
 */
object OmniphonyPreference {
    // The sliders step in whole numbers: distances in tenths of a metre, levels in tenths of a dB.
    private const val TENTHS = 10f
    private const val HALF_STEP = 5
    private const val PERCENT_STEP = 5

    private fun AppPreferences.omniphony() = OmniphonySettings.from(experimentalPreferences)

    private fun AppPreferences.updateOmniphony(change: OmniphonySettings.() -> OmniphonySettings): AppPreferences {
        val next = omniphony().change().toPreferences()
        return updateExperimentalPreferences { omniphony = next }
    }

    private fun tenths(value: Float) = (value * TENTHS).roundToLong()

    private fun string(
        id: Int,
        vararg args: Any,
    ) = WholphinApplication.instance.getString(id, *args)

    private fun decibels(tenths: Long?) = tenths?.let { string(R.string.omniphony_db, OmniphonySettings.number(it / TENTHS)) }

    private val DEFAULT = OmniphonySettings.DEFAULT

    /**
     * The switch for all of it, in the experimental settings: Omniphony, its settings and the player menu's, and direct
     * USB output to a USB DAC plugged in (UsbDirect). Off, the app is as without them; turned on, spatial audio is on.
     */
    val Enabled =
        AppSwitchPreference<AppPreferences>(
            title = R.string.omniphony_switch,
            defaultValue = false,
            getter = { it.experimentalPreferences.omniphonyEnabled },
            setter = ::enable,
            summary = R.string.omniphony_switch_summary,
        )

    internal fun enable(
        prefs: AppPreferences,
        on: Boolean,
    ): AppPreferences =
        (if (on) prefs.updateOmniphony { copy(binauralOnHeadphones = true) } else prefs)
            .updateExperimentalPreferences { omniphonyEnabled = on }

    val BinauralOnHeadphones =
        AppSwitchPreference<AppPreferences>(
            title = R.string.omniphony_binaural,
            defaultValue = DEFAULT.binauralOnHeadphones,
            getter = { it.omniphony().binauralOnHeadphones },
            setter = { prefs, value -> prefs.updateOmniphony { copy(binauralOnHeadphones = value) } },
            summary = R.string.omniphony_binaural_summary,
        )

    val Objects =
        AppSwitchPreference<AppPreferences>(
            title = R.string.omniphony_objects,
            defaultValue = DEFAULT.objects,
            getter = { it.omniphony().objects },
            setter = { prefs, value -> prefs.updateOmniphony { copy(objects = value) } },
            summary = R.string.omniphony_objects_summary,
        )

    val HeadResponse =
        AppChoicePreference<AppPreferences, Response>(
            title = R.string.omniphony_response,
            defaultValue = DEFAULT.response,
            displayValues = R.array.omniphony_response_options,
            subtitles = R.array.omniphony_response_subtitles,
            indexToValue = { Response.entries.getOrElse(it) { DEFAULT.response } },
            valueToIndex = { it.ordinal },
            getter = { it.omniphony().response },
            setter = { prefs, value -> prefs.updateOmniphony { copy(response = value) } },
        )

    val PinnaStrength =
        AppSliderPreference<AppPreferences>(
            title = R.string.omniphony_pinna_strength,
            defaultValue = DEFAULT.pinnaStrengthPercent.toLong(),
            min = 0,
            max = OmniphonySettings.PINNA_STRENGTH_MAX.toLong(),
            interval = PERCENT_STEP,
            getter = { it.omniphony().pinnaStrengthPercent.toLong() },
            setter = { prefs, value -> prefs.updateOmniphony { copy(pinnaStrengthPercent = value.toInt()) } },
            summarizer = { value -> value?.let { string(R.string.omniphony_percent, it.toInt()) } },
        )

    val PinnaShape =
        AppSliderPreference<AppPreferences>(
            title = R.string.omniphony_pinna_shape,
            defaultValue = DEFAULT.pinnaShapePercent.toLong(),
            min = OmniphonySettings.PINNA_SHAPE_MIN.toLong(),
            max = OmniphonySettings.PINNA_SHAPE_MAX.toLong(),
            interval = PERCENT_STEP,
            getter = { it.omniphony().pinnaShapePercent.toLong() },
            setter = { prefs, value -> prefs.updateOmniphony { copy(pinnaShapePercent = value.toInt()) } },
            summarizer = { value -> value?.let { string(R.string.omniphony_percent, it.toInt()) } },
        )

    val RoomSize =
        AppChoicePreference<AppPreferences, Room>(
            title = R.string.omniphony_room,
            defaultValue = DEFAULT.room,
            displayValues = R.array.omniphony_room_options,
            indexToValue = { Room.entries.getOrElse(it) { DEFAULT.room } },
            valueToIndex = { it.ordinal },
            getter = { it.omniphony().room },
            setter = { prefs, value -> prefs.updateOmniphony { copy(room = value) } },
            summary = R.string.omniphony_room_summary,
        )

    val Reverb =
        AppSliderPreference<AppPreferences>(
            title = R.string.omniphony_reverb,
            defaultValue = DEFAULT.reverbPercent.toLong(),
            min = 0,
            max = OmniphonySettings.REVERB_MAX.toLong(),
            interval = PERCENT_STEP,
            getter = { it.omniphony().reverbPercent.toLong() },
            setter = { prefs, value -> prefs.updateOmniphony { copy(reverbPercent = value.toInt()) } },
            summarizer = { value -> value?.let { string(R.string.omniphony_percent, it.toInt()) } },
        )

    val SpeakerDistance =
        AppSliderPreference<AppPreferences>(
            title = R.string.omniphony_distance,
            defaultValue = tenths(DEFAULT.speakerDistanceM),
            min = tenths(OmniphonySettings.DISTANCE_MIN_M),
            max = tenths(OmniphonySettings.DISTANCE_MAX_M),
            interval = HALF_STEP,
            getter = { tenths(it.omniphony().speakerDistanceM) },
            setter = { prefs, value -> prefs.updateOmniphony { copy(speakerDistanceM = value / TENTHS) } },
            summarizer = { value ->
                value?.let { string(R.string.omniphony_metres, OmniphonySettings.number(it / TENTHS)) }
            },
        )

    val Level =
        AppSliderPreference<AppPreferences>(
            title = R.string.omniphony_level,
            defaultValue = tenths(DEFAULT.levelDb),
            min = tenths(OmniphonySettings.LEVEL_MIN_DB),
            max = tenths(OmniphonySettings.LEVEL_MAX_DB),
            interval = HALF_STEP,
            getter = { tenths(it.omniphony().levelDb) },
            setter = { prefs, value -> prefs.updateOmniphony { copy(levelDb = value / TENTHS) } },
            summarizer = { decibels(it) },
        )

    val LfeBoost =
        AppSliderPreference<AppPreferences>(
            title = R.string.omniphony_lfe,
            defaultValue = tenths(DEFAULT.lfeBoostDb),
            min = 0,
            max = tenths(OmniphonySettings.LFE_MAX_DB),
            interval = HALF_STEP,
            getter = { tenths(it.omniphony().lfeBoostDb) },
            setter = { prefs, value -> prefs.updateOmniphony { copy(lfeBoostDb = value / TENTHS) } },
            summarizer = { decibels(it) },
        )

    val Reset =
        AppClickablePreference<AppPreferences>(
            title = R.string.reset,
            summary = R.string.omniphony_reset_summary,
        )

    /** [Reset]: every setting here back to its default, with spatial audio left on. */
    fun reset(prefs: AppPreferences): AppPreferences = prefs.updateOmniphony { DEFAULT.copy(binauralOnHeadphones = binauralOnHeadphones) }
}

private fun AppPreferences.omniphonyOn(condition: OmniphonySettings.() -> Boolean = { true }) =
    OmniphonySettings.from(experimentalPreferences).let { it.binauralOnHeadphones && it.condition() }

// T5's order, each setting shown only where it applies; the pinna sliders follow the head model they shape.
val omniphonyPreferences =
    listOf(
        PreferenceGroup(
            title = R.string.spatial_audio,
            preferences = listOf(OmniphonyPreference.BinauralOnHeadphones),
            conditionalPreferences =
                listOf(
                    ConditionalPreferences(
                        { it.omniphonyOn() },
                        listOf(OmniphonyPreference.Objects),
                    ),
                    ConditionalPreferences(
                        { it.omniphonyOn() },
                        listOf(OmniphonyPreference.HeadResponse),
                    ),
                    ConditionalPreferences(
                        { it.omniphonyOn { response == Response.MODELLED_PINNA } },
                        listOf(OmniphonyPreference.PinnaStrength, OmniphonyPreference.PinnaShape),
                    ),
                    ConditionalPreferences(
                        { it.omniphonyOn() },
                        listOf(OmniphonyPreference.RoomSize),
                    ),
                    ConditionalPreferences(
                        { it.omniphonyOn { room != Room.OFF } },
                        listOf(OmniphonyPreference.Reverb),
                    ),
                    ConditionalPreferences(
                        { it.omniphonyOn() },
                        listOf(
                            OmniphonyPreference.SpeakerDistance,
                            OmniphonyPreference.Level,
                            OmniphonyPreference.LfeBoost,
                            OmniphonyPreference.Reset,
                        ),
                    ),
                ),
        ),
    )

/** The experimental settings' [omniphonyPreferences]: right under Omniphony's switch, while it is on. */
val omniphonyExperimentalPreferences: List<ConditionalPreferences<AppPreferences>> =
    omniphonyPreferences.flatMap { group ->
        listOf(ConditionalPreferences(::omniphonySwitchedOn, group.preferences)) +
            group.conditionalPreferences.map { shown ->
                ConditionalPreferences({ omniphonySwitchedOn(it) && shown.condition(it) }, shown.preferences)
            }
    }

/** The settings of [omniphonyExperimentalPreferences], set in under Omniphony's switch as its own. */
val omniphonySubSettings: Set<AppPreference<AppPreferences, out Any?>> =
    omniphonyExperimentalPreferences.flatMap { it.preferences }.toSet()

private fun omniphonySwitchedOn(prefs: AppPreferences) = prefs.experimentalPreferences.omniphonyEnabled
