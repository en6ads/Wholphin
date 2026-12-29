package com.github.damontecres.wholphin.ui.playback

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.github.damontecres.wholphin.preferences.PlayerBackend
import com.github.damontecres.wholphin.util.FireTvDvLevels
import io.mockk.every
import io.mockk.mockk
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.PlayMethod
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
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ReportOverlaysTest {
    @get:Rule(order = 0)
    val addActivity =
        object : TestWatcher() {
            override fun starting(description: Description?) {
                val context: Application = ApplicationProvider.getApplicationContext()
                shadowOf(context.packageManager).addOrUpdateActivity(
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    },
                )
            }
        }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    /** What the device got: 0 nothing, 1 menu, 2 subtitle, 3 both, -1 closed */
    private val sent = mutableListOf<Int>()
    private val levels =
        FireTvDvLevels {
            object : OutputStream() {
                override fun write(byte: Int) = Unit

                override fun write(bytes: ByteArray) {
                    sent += bytes[1].toInt()
                }

                override fun close() {
                    sent += -1
                }
            }
        }
    private var menu by mutableStateOf(false)
    private var subtitle by mutableStateOf(false)

    private fun after(
        milliseconds: Long,
        change: () -> Unit = {},
    ): List<Int> {
        compose.runOnUiThread(change)
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(milliseconds)
        compose.waitForIdle()
        return sent.toList().also { sent.clear() }
    }

    private fun start() {
        compose.mainClock.autoAdvance = false
        compose.setContent { ReportOverlays(menu, subtitle, levels) }
        assertEquals(listOf(0), after(100))
    }

    @Test
    fun appearsAtOnceAndGoesAfterTheFade() {
        start()
        assertEquals(listOf(1), after(50) { menu = true })
        assertEquals(emptyList<Int>(), after(400) { menu = false })
        assertEquals(listOf(0), after(200))
        assertEquals(listOf(2), after(50) { subtitle = true })
        assertEquals(listOf(0), after(700) { subtitle = false })
    }

    @Test
    fun keepsTheMenuWhileItFadesUnderASubtitle() {
        start()
        after(50) { menu = true }
        assertEquals(
            listOf(3),
            after(50) {
                menu = false
                subtitle = true
            },
        )
        assertEquals(listOf(2), after(600))
    }

    @Test
    fun shortGapBetweenSubtitlesIsNotReported() {
        start()
        after(50) { subtitle = true }
        after(300) { subtitle = false }
        assertEquals(emptyList<Int>(), after(2000) { subtitle = true })
    }

    @Test
    fun closesWhenThePlayerLeavesTheScreen() {
        start()
        after(50) { subtitle = true }
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertEquals(listOf(-1), after(1000))
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertEquals(listOf(2), after(1000))
    }

    private fun playback(
        index: Int,
        codec: String?,
        backend: PlayerBackend = PlayerBackend.EXO_PLAYER,
    ) = CurrentPlayback(
        item = mockk(relaxed = true),
        tracks = emptyList(),
        backend = backend,
        playMethod = PlayMethod.DIRECT_PLAY,
        playSessionId = null,
        liveStreamId = null,
        mediaSourceInfo =
            mockk(relaxed = true) {
                every { id } returns null
                every { mediaStreams } returns
                    listOf(
                        mockk<MediaStream> {
                            every { this@mockk.index } returns 3
                            every { this@mockk.codec } returns codec
                        },
                    )
            },
        subtitleIndex = index,
    )

    @Test
    fun subtitlesThisAppDrawsCountWhileOneIsThere() {
        for (codec in listOf("srt", "PGSSUB", "ass")) {
            assertTrue(subtitleOnScreen(playback(3, codec), cues = true, libass = false))
            assertFalse(subtitleOnScreen(playback(3, codec), cues = false, libass = false))
        }
        assertFalse(subtitleOnScreen(playback(3, "srt"), cues = false, libass = true))
        // Off: the page hides whatever cue is left
        assertFalse(subtitleOnScreen(playback(-1, "srt"), cues = true, libass = true))
        assertFalse(subtitleOnScreen(null, cues = true, libass = true))
    }

    @Test
    fun subtitlesLibassOrMpvDrawsCountWhileTheTrackIsSelected() {
        for (codec in listOf("ass", "SSA", null)) {
            assertTrue(subtitleOnScreen(playback(3, codec), cues = false, libass = true))
        }
        // A track added during playback
        assertTrue(subtitleOnScreen(playback(9, "srt"), cues = false, libass = true))
        assertTrue(subtitleOnScreen(playback(3, "srt", PlayerBackend.MPV), cues = false, libass = false))
        assertFalse(subtitleOnScreen(playback(-1, "ass", PlayerBackend.MPV), cues = false, libass = true))
    }
}
