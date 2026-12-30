package com.github.damontecres.wholphin.ui.playback

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.hardware.display.DisplayManager
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.github.damontecres.wholphin.preferences.AppPreferencesSerializer
import com.github.damontecres.wholphin.preferences.ExperimentalPreference
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.jellyfin.sdk.model.api.MediaStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

/** When the subtitle layer is not used, and that it does nothing then */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [30], qualifiers = "w3840dp-h2160dp-mdpi")
class SharpSubtitlesOffTest {
    // From https://github.com/robolectric/robolectric/pull/4736#issuecomment-1831034882
    @get:Rule(order = 1)
    val addActivityToRobolectricRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app: Application = ApplicationProvider.getApplicationContext()
                shadowOf(app.packageManager).addOrUpdateActivity(
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = app.packageName
                    },
                )
            }
        }

    @get:Rule(order = 2)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val displays = mockk<DisplayManager>(relaxed = true)

    private var wanted by mutableStateOf(false)
    private var possible = false

    private fun start(model: String) {
        ShadowBuild.setModel(model)
        val display = compose.activity.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        every { displays.getDisplay(any()) } returns display
        compose.setContent {
            val activity = LocalContext.current
            val context =
                object : ContextWrapper(activity) {
                    override fun getSystemService(name: String): Any? =
                        if (name == Context.DISPLAY_SERVICE) displays else super.getSystemService(name)
                }
            CompositionLocalProvider(LocalContext provides context) {
                possible = sharpSubtitlesPossible(wanted).value
            }
        }
        compose.waitForIdle()
    }

    private fun want(value: Boolean) {
        wanted = value
        compose.waitForIdle()
    }

    @Test
    fun `it looks at the display only while it is wanted`() {
        start("AFTGAZL")
        assertFalse(possible)
        verify(exactly = 0) { displays.registerDisplayListener(any(), any()) }
        verify(exactly = 0) { displays.getDisplay(any()) }
        want(true)
        assertTrue(possible)
        verify(exactly = 1) { displays.registerDisplayListener(any(), any()) }
        want(false)
        assertFalse(possible)
        verify(exactly = 1) { displays.unregisterDisplayListener(any()) }
        verify(exactly = 1) { displays.registerDisplayListener(any(), any()) }
    }

    @Test
    fun `it does nothing on other devices`() {
        start("AFTKRT")
        want(true)
        assertFalse(possible)
        verify(exactly = 0) { displays.registerDisplayListener(any(), any()) }
    }

    @Test
    fun `only PGS subtitles are wanted, and only with the switch on`() {
        val off = AppPreferencesSerializer().defaultValue
        val on = ExperimentalPreference.SharpImageSubtitles.setter(ExperimentalPreference.Enable.setter(off, true), true)

        fun stream(name: String?) = mockk<MediaStream> { every { codec } returns name }
        val formats = listOf("PGSSUB", "pgssub", "pgs", "DVDSUB", "dvbsub", "subrip", "ass", null)
        assertEquals(listOf("PGSSUB", "pgssub", "pgs"), formats.filter { sharpSubtitlesWanted(on, stream(it)) })
        assertFalse(sharpSubtitlesWanted(on, null))
        assertFalse(sharpSubtitlesWanted(off, stream("PGSSUB")))
    }
}
