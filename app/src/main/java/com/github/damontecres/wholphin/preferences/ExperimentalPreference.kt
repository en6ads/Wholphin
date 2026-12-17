package com.github.damontecres.wholphin.preferences

import android.os.Build
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.WholphinApplication
import com.github.damontecres.wholphin.ui.nav.Destination
import com.github.damontecres.wholphin.ui.preferences.ConditionalPreferences
import com.github.damontecres.wholphin.ui.preferences.PreferenceGroup
import com.github.damontecres.wholphin.ui.preferences.PreferenceScreenOption
import com.github.damontecres.wholphin.ui.preferences.PreferenceValidation
import com.github.damontecres.wholphin.util.Mvc3d
import com.github.damontecres.wholphin.util.usb.UsbAudioNative
import com.github.damontecres.wholphin.util.usb.UsbDirectVolume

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

    /** Direct USB output (UsbDirect): off by default. */
    val DirectUsbOutput =
        AppSwitchPreference<AppPreferences>(
            title = R.string.usb_direct,
            defaultValue = false,
            getter = { it.experimentalPreferences.usbDirect },
            setter = { prefs, value ->
                prefs.updateExperimentalPreferences { usbDirect = value }
            },
            summary = R.string.usb_direct_summary,
        )

    /**
     * Direct USB output's digital volume (UsbDirectVolume), for a DAC without its own: off by default. Listed under
     * Direct USB output's switch, while it is on.
     */
    val DirectUsbVolumeControl =
        AppSwitchPreference<AppPreferences>(
            title = R.string.usb_direct_volume_control,
            defaultValue = false,
            getter = { it.experimentalPreferences.usbDirectVolumeControl },
            setter = { prefs, value ->
                prefs.updateExperimentalPreferences { usbDirectVolumeControl = value }
            },
            summary = R.string.usb_direct_volume_control_summary,
        )

    /**
     * How Direct USB output mixes down audio with more channels than the DAC has speakers for (UsbDownmixes): RFC 7845
     * by default. Listed under Direct USB output's switch, while it is on.
     */
    val DirectUsbDownmix =
        AppChoicePreference<AppPreferences, UsbDirectDownmix>(
            title = R.string.usb_direct_downmix,
            defaultValue = UsbDirectDownmix.USB_DOWNMIX_RFC_7845,
            displayValues = R.array.usb_direct_downmix_options,
            subtitles = R.array.usb_direct_downmix_options_subtitles,
            indexToValue = { UsbDirectDownmix.forNumber(it) ?: UsbDirectDownmix.USB_DOWNMIX_RFC_7845 },
            valueToIndex = { if (it != UsbDirectDownmix.UNRECOGNIZED) it.number else 0 },
            getter = { it.experimentalPreferences.usbDirectDownmix },
            setter = { prefs, value ->
                prefs.updateExperimentalPreferences { usbDirectDownmix = value }
            },
            summary = R.string.usb_direct_downmix_summary,
        )

    /** That volume, in the player's menu while a DAC is held: dB down from full. */
    val DirectUsbVolume =
        AppSliderPreference<AppPreferences>(
            title = R.string.usb_direct_volume,
            defaultValue = 0,
            min = UsbDirectVolume.MIN_DB.toLong(),
            max = 0,
            interval = 1,
            getter = { it.experimentalPreferences.usbDirectVolumeDb.toLong() },
            setter = { prefs, value ->
                prefs.updateExperimentalPreferences { usbDirectVolumeDb = value.toInt() }
            },
            summarizer = { value -> value?.let { UsbDirectVolume.label(WholphinApplication.instance, it.toInt()) } },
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
                        // Only the Cube 3's audio sink has the app's MAT packer
                        if (Build.MODEL == "AFTGAZL") add(ExperimentalPreference.TrueHdMatPacking)
                        // Last, so that its own setting follows it
                        if (UsbAudioNative.isAvailable) add(ExperimentalPreference.DirectUsbOutput)
                    },
                // Shown after those: Direct USB output's own settings, set in under it (experimentalSubSettings),
                // only while it is on
                conditionalPreferences =
                    buildList {
                        if (UsbAudioNative.isAvailable) {
                            val usbDirect =
                                listOf(ExperimentalPreference.DirectUsbVolumeControl, ExperimentalPreference.DirectUsbDownmix)
                            add(ConditionalPreferences(::usbDirectOn, usbDirect))
                        }
                    },
            ),
        )
    }

/** Settings set in under the switch they belong to: Direct USB output's. */
val experimentalSubSettings: Set<AppPreference<AppPreferences, out Any?>> =
    setOf(ExperimentalPreference.DirectUsbVolumeControl, ExperimentalPreference.DirectUsbDownmix)

private fun usbDirectOn(prefs: AppPreferences) = prefs.experimentalPreferences.usbDirect

/**
 * Get a value from [ExperimentalPreference] or null if not enabled
 */
fun <T> ExperimentalPreferences.get(block: ExperimentalPreferences.() -> T): T? = if (enabled) block.invoke(this) else null

fun ExperimentalPreferences.enabled(block: ExperimentalPreferences.() -> Boolean): Boolean = enabled && block.invoke(this)
