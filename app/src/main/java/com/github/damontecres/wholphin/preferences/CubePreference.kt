package com.github.damontecres.wholphin.preferences

import android.os.Build
import androidx.datastore.core.DataMigration
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.WholphinApplication
import com.github.damontecres.wholphin.ui.nav.Destination
import com.github.damontecres.wholphin.ui.preferences.ConditionalPreferences
import com.github.damontecres.wholphin.ui.preferences.PreferenceGroup
import com.github.damontecres.wholphin.ui.preferences.PreferenceScreenOption
import com.github.damontecres.wholphin.util.ChromaHeightDecoder
import com.github.damontecres.wholphin.util.Mvc3d

/**
 * Settings that only exist on the Fire TV Cube (3rd gen). They were part of [ExperimentalPreference] once and are
 * still stored in [ExperimentalPreferences], but do not depend on its main switch ([CubeSettingsMigration]).
 */
object CubePreference {
    /** Only the Cube 3's audio sink has the app's MAT packer, and its subtitle layer is made for that chip. */
    fun available(): Boolean = Build.MODEL == "AFTGAZL"

    val CubeSettings =
        AppDestinationPreference<AppPreferences>(
            title = R.string.fire_tv_cube,
            summary = R.string.fire_tv_cube_summary,
            destination = Destination.Settings(PreferenceScreenOption.FIRE_TV_CUBE),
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
}

val cubePreferences =
    buildList {
        add(
            PreferenceGroup(
                title = R.string.audio,
                preferences = listOf(CubePreference.TrueHdMatPacking),
            ),
        )
        add(
            PreferenceGroup(
                title = R.string.video,
                preferences =
                    buildList {
                        add(CubePreference.SharpImageSubtitles)
                        if (ChromaHeightDecoder.available()) add(CubePreference.MeasureChromaHeight)
                    },
            ),
        )
        if (Mvc3d.available()) {
            add(
                PreferenceGroup(
                    title = R.string.blu_ray_3d,
                    preferences = listOf(CubePreference.MvcFramePacking),
                    conditionalPreferences =
                        listOf(
                            ConditionalPreferences(
                                condition = { it.experimentalPreferences.mvcFramePacking },
                                preferences = listOf(CubePreference.MvcUiDepth),
                            ),
                        ),
                ),
            )
        }
    }

/**
 * Runs once, before anything reads the settings. [ExperimentalPreference.Enable] used to switch the
 * [CubePreference] settings off too. Who has it off keeps them off.
 */
object CubeSettingsMigration : DataMigration<AppPreferences> {
    override suspend fun shouldMigrate(currentData: AppPreferences): Boolean = !currentData.experimentalPreferences.cubeSettingsMoved

    override suspend fun migrate(currentData: AppPreferences): AppPreferences =
        currentData.updateExperimentalPreferences {
            if (!enabled) {
                truehdMatPacking = CubePreference.TrueHdMatPacking.defaultValue
                sharpImageSubtitles = CubePreference.SharpImageSubtitles.defaultValue
                measureChromaHeight = CubePreference.MeasureChromaHeight.defaultValue
                mvcFramePacking = CubePreference.MvcFramePacking.defaultValue
            }
            cubeSettingsMoved = true
        }

    override suspend fun cleanUp() {}
}
