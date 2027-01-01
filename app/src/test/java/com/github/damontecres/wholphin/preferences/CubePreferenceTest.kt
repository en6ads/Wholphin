package com.github.damontecres.wholphin.preferences

import androidx.datastore.core.DataStoreFactory
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.ui.preferences.PreferenceGroup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import java.io.File

/** The Cube 3 settings left [ExperimentalPreference]: nobody may find one on that was off before. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CubePreferenceTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val switches =
        listOf(
            CubePreference.TrueHdMatPacking,
            CubePreference.SharpImageSubtitles,
            CubePreference.MeasureChromaHeight,
            CubePreference.MvcFramePacking,
        )

    /** As written by v1.1.2-fel.8 and earlier: without cube_settings_moved. */
    private fun older(
        experimental: Boolean,
        on: Boolean,
    ): AppPreferences {
        var prefs = AppPreferencesSerializer().defaultValue.updateExperimentalPreferences { clearCubeSettingsMoved() }
        prefs = ExperimentalPreference.Enable.setter(prefs, experimental)
        prefs = ExperimentalPreference.VideoTunneling.setter(prefs, on)
        prefs = CubePreference.MvcUiDepth.setter(prefs, 7)
        switches.forEach { prefs = it.setter(prefs, on) }
        return prefs
    }

    /** Opens [file] as the app does, and reads it. */
    private fun open(
        file: File,
        change: (AppPreferences) -> AppPreferences = { it },
    ): AppPreferences =
        runBlocking {
            val job = Job()
            val store =
                DataStoreFactory.create(
                    serializer = AppPreferencesSerializer(),
                    migrations = listOf(CubeSettingsMigration),
                    scope = CoroutineScope(coroutineContext + job),
                    produceFile = { file },
                )
            val first = store.data.first()
            store.updateData { change(it) }
            job.cancelAndJoin()
            first
        }

    private fun saved(prefs: AppPreferences): File =
        File(folder.newFolder(), "app_preferences.pb").also { file -> file.outputStream().use { prefs.writeTo(it) } }

    private fun AppPreferences.states() = switches.map { it.getter(this) }

    @Test
    fun `switched on with the experimental settings on stays on`() {
        val prefs = open(saved(older(experimental = true, on = true)))
        assertEquals(listOf(true, true, true, true), prefs.states())
        assertEquals(7L, CubePreference.MvcUiDepth.getter(prefs))
        assertTrue(prefs.experimentalPreferences.enabled)
    }

    @Test
    fun `switched on with the experimental settings off becomes off`() {
        val prefs = open(saved(older(experimental = false, on = true)))
        assertEquals(listOf(false, false, false, false), prefs.states())
        assertEquals(7L, CubePreference.MvcUiDepth.getter(prefs))
        assertTrue("other experimental settings keep their value", ExperimentalPreference.VideoTunneling.getter(prefs))
        assertFalse(prefs.experimentalPreferences.enabled)
    }

    @Test
    fun `off stays off`() {
        for (experimental in listOf(true, false)) {
            assertEquals(listOf(false, false, false, false), open(saved(older(experimental, on = false))).states())
        }
    }

    @Test
    fun `later choices do not depend on the experimental settings and survive a restart`() {
        val file = saved(older(experimental = false, on = true))
        open(file) { before -> switches.fold(before) { prefs, switch -> switch.setter(prefs, true) } }
        val prefs = open(file)
        assertEquals(listOf(true, true, true, true), prefs.states())
        assertFalse(prefs.experimentalPreferences.enabled)
    }

    @Test
    fun `a new installation starts with everything off`() {
        val file = File(folder.newFolder(), "app_preferences.pb")
        assertEquals(listOf(false, false, false, false), open(file).states())
        open(file) { CubePreference.SharpImageSubtitles.setter(it, true) }
        assertTrue(CubePreference.SharpImageSubtitles.getter(open(file)))
    }

    @Test
    fun `the submenu is for the Cube 3`() {
        assertFalse(CubePreference.available())
        ShadowBuild.setModel("AFTGAZL")
        assertTrue(CubePreference.available())
    }

    /** The settings the menu shows with [prefs], without the group titles. */
    private fun shown(
        groups: List<PreferenceGroup<AppPreferences>>,
        prefs: AppPreferences,
    ) = groups.flatMap { group ->
        group.preferences + group.conditionalPreferences.filter { it.condition(prefs) }.flatMap { it.preferences }
    }

    @Test
    fun `3D is a video setting, and its depth shows right below it while it is on`() {
        val off = AppPreferencesSerializer().defaultValue
        val on = CubePreference.MvcFramePacking.setter(off, true)
        val groups = cubePreferences(chromaHeight = true, mvc3d = true)
        assertEquals(listOf(R.string.audio, R.string.video), groups.map { it.title })
        assertEquals(switches, shown(groups, off))
        assertEquals(switches + CubePreference.MvcUiDepth, shown(groups, on))
    }

    @Test
    fun `without the helper there is no 3D setting, also if 3D was left on`() {
        val on = CubePreference.MvcFramePacking.setter(AppPreferencesSerializer().defaultValue, true)
        val expected = listOf(CubePreference.TrueHdMatPacking, CubePreference.SharpImageSubtitles)
        assertEquals(expected, shown(cubePreferences(chromaHeight = false, mvc3d = false), on))
    }

    @Test
    fun `each setting is in one menu only`() {
        fun all(groups: List<PreferenceGroup<AppPreferences>>) =
            groups.flatMap { group -> group.preferences + group.conditionalPreferences.flatMap { it.preferences } }
        val cube = all(cubePreferences(chromaHeight = true, mvc3d = true))
        assertEquals(switches + CubePreference.MvcUiDepth, cube)
        assertEquals(emptySet<Any>(), all(experimentalPreferences).toSet() intersect cube.toSet())
    }
}
