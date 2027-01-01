package com.github.damontecres.wholphin.preferences

import android.os.Build
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.WholphinApplication
import com.github.damontecres.wholphin.ui.nav.Destination
import com.github.damontecres.wholphin.ui.preferences.PreferenceGroup
import com.github.damontecres.wholphin.ui.preferences.PreferenceScreenOption
import com.github.damontecres.wholphin.ui.preferences.PreferenceValidation
import com.github.damontecres.wholphin.util.ChromaHeightDecoder
import com.github.damontecres.wholphin.util.Mvc3d

object ExperimentalPreference {
    val Enable =
        AppSwitchPreference<AppPreferences>(
            title = R.string.experimental_settings,
            defaultValue = false,
            getter = { it.experimentalPreferences.enabled },
            setter = { prefs, value ->
                prefs.updateExperimentalPreferences { enabled = value }
            },
            summaryOn = R.string.enabled,
            summaryOff = R.string.disabled,
        )

    val ExperimentalSettings =
        AppDestinationPreference<AppPreferences>(
            title = R.string.experimental_settings,
            destination = Destination.Settings(PreferenceScreenOption.EXPERIMENTAL),
        )

    val VideoTunneling =
        AppSwitchPreference<AppPreferences>(
            title = R.string.video_tunneling,
            defaultValue = false,
            getter = { it.experimentalPreferences.videoTunnelingEnabled },
            setter = { prefs, value ->
                prefs.updateExperimentalPreferences { videoTunnelingEnabled = value }
            },
            summaryOn = R.string.enabled,
            summaryOff = R.string.disabled,
        )

    val PreferDolbyVisionOverHdr10Plus =
        AppSwitchPreference<AppPreferences>(
            title = R.string.prefer_dovi_over_hdr10_plus,
            defaultValue = false,
            getter = { it.experimentalPreferences.preferDolbyVisionOverHdr10Plus },
            setter = { prefs, value ->
                prefs.updateExperimentalPreferences { preferDolbyVisionOverHdr10Plus = value }
            },
            summary = R.string.prefer_dovi_over_hdr10_plus_summary,
        )

    val ConvertDolbyVisionProfile7 =
        AppSwitchPreference<AppPreferences>(
            title = R.string.convert_dovi_profile_7,
            defaultValue = false,
            getter = { it.experimentalPreferences.convertDolbyVisionProfile7 },
            setter = { prefs, value ->
                prefs.updateExperimentalPreferences { convertDolbyVisionProfile7 = value }
            },
            summary = R.string.convert_dovi_profile_7_summary,
        )

    /** Only listed when the Fire TV AV module's MVC 3D helper is there for this app ([Mvc3d.available]). */
    val MvcFramePacking =
        AppSwitchPreference<AppPreferences>(
            title = R.string.mvc_frame_packing,
            defaultValue = false,
            getter = { it.experimentalPreferences.mvcFramePacking },
            setter = { prefs, value ->
                prefs.updateExperimentalPreferences { mvcFramePacking = value }
            },
            summary = R.string.mvc_frame_packing_summary,
        )

    /**
     * How far in front of the screen the player controls, menus and subtitles appear in 3D sessions: each
     * eye's copy shifted by this many px (0: at the screen).
     */
    val MvcUiDepth =
        AppSliderPreference<AppPreferences>(
            title = R.string.mvc_ui_depth,
            defaultValue = 0,
            min = 0,
            max = 20,
            interval = 1,
            getter = { it.experimentalPreferences.mvcUiDepth.toLong() },
            setter = { prefs, value ->
                prefs.updateExperimentalPreferences { mvcUiDepth = value.toInt() }
            },
            // The value, short: the summary shares the slider's row and a long one leaves the slider no width
            summarizer = { value ->
                when (value) {
                    null -> null
                    0L -> WholphinApplication.instance.getString(R.string.mvc_ui_depth_at_screen)
                    else -> WholphinApplication.instance.getString(R.string.mvc_ui_depth_px, value.toInt())
                }
            },
        )

    val PreferAc3ForSurround =
        AppSwitchPreference<AppPreferences>(
            title = R.string.prefer_ac3_for_surround,
            defaultValue = false,
            getter = { it.experimentalPreferences.preferAc3Surround },
            setter = { prefs, value ->
                prefs.updateExperimentalPreferences {
                    preferAc3Surround = value
                }
            },
            summary = R.string.prefer_ac3_for_surround_summary,
            validator = { prefs, value ->
                prefs.playbackPreferences.overrides.let {
                    if (value && !it.ac3Supported) {
                        PreferenceValidation.Invalid("AC3 support is not enabled")
                    } else if (value && it.downmixStereo) {
                        PreferenceValidation.Invalid("Always downmixing to stereo")
                    } else {
                        PreferenceValidation.Valid
                    }
                }
            },
        )

    val DisableAudioOffload =
        AppSwitchPreference<AppPreferences>(
            title = R.string.disable_audio_offload,
            defaultValue = false,
            getter = { it.experimentalPreferences.disableAudioOffload },
            setter = { prefs, value ->
                prefs.updateExperimentalPreferences { disableAudioOffload = value }
            },
            summary = R.string.disable_audio_offload_summary,
        )

    val TrueHdMatPacking =
        AppSwitchPreference<AppPreferences>(
            title = R.string.truehd_mat_packing,
            defaultValue = false,
            getter = { it.experimentalPreferences.truehdMatPacking },
            setter = { prefs, value ->
                prefs.updateExperimentalPreferences { truehdMatPacking = value }
            },
            summary = R.string.truehd_mat_packing_summary,
        )

    val SharpImageSubtitles =
        AppSwitchPreference<AppPreferences>(
            title = R.string.sharp_image_subtitles,
            defaultValue = false,
            getter = { it.experimentalPreferences.sharpImageSubtitles },
            setter = { prefs, value ->
                prefs.updateExperimentalPreferences { sharpImageSubtitles = value }
            },
            summary = R.string.sharp_image_subtitles_summary,
        )

    val MeasureChromaHeight =
        AppSwitchPreference<AppPreferences>(
            title = R.string.measure_chroma_height,
            defaultValue = false,
            getter = { it.experimentalPreferences.measureChromaHeight },
            setter = { prefs, value ->
                prefs.updateExperimentalPreferences { measureChromaHeight = value }
            },
            summary = R.string.measure_chroma_height_summary,
        )
}

val experimentalPreferences =
    buildList {
        add(
            PreferenceGroup(
                title = R.string.experimental_settings,
                preferences =
                    buildList {
                        add(ExperimentalPreference.VideoTunneling)
                        add(ExperimentalPreference.PreferDolbyVisionOverHdr10Plus)
                        add(ExperimentalPreference.ConvertDolbyVisionProfile7)
                        if (Mvc3d.available()) {
                            add(ExperimentalPreference.MvcFramePacking)
                            add(ExperimentalPreference.MvcUiDepth)
                        }
                        add(ExperimentalPreference.PreferAc3ForSurround)
                        add(ExperimentalPreference.DisableAudioOffload)
                        // Only the Cube 3's audio sink has the app's MAT packer, and its subtitle layer is made for that chip
                        if (Build.MODEL == "AFTGAZL") {
                            add(ExperimentalPreference.TrueHdMatPacking)
                            add(ExperimentalPreference.SharpImageSubtitles)
                            if (ChromaHeightDecoder.available()) add(ExperimentalPreference.MeasureChromaHeight)
                        }
                    },
            ),
        )
    }

/**
 * Get a value from [ExperimentalPreference] or null if not enabled
 */
fun <T> ExperimentalPreferences.get(block: ExperimentalPreferences.() -> T): T? = if (enabled) block.invoke(this) else null

fun ExperimentalPreferences.enabled(block: ExperimentalPreferences.() -> Boolean): Boolean = enabled && block.invoke(this)
