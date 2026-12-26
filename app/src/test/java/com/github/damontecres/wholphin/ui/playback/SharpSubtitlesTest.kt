@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.ui.playback

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.annotation.OptIn
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import com.github.damontecres.wholphin.preferences.AppPreferencesSerializer
import com.github.damontecres.wholphin.preferences.ExperimentalPreference
import com.github.damontecres.wholphin.preferences.enabled
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [30])
class SharpSubtitlesTest {
    private fun bitmap(
        width: Int,
        height: Int,
    ) = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)

    /** As media3's PGS reader builds them, for a picture of 1920 x 1080 */
    private fun pgs(
        x: Int,
        y: Int,
        image: Bitmap,
        planeWidth: Int = 1920,
        planeHeight: Int = 1080,
    ) = Cue
        .Builder()
        .setBitmap(image)
        .setPosition(x.toFloat() / planeWidth)
        .setPositionAnchor(Cue.ANCHOR_TYPE_START)
        .setLine(y.toFloat() / planeHeight, Cue.LINE_TYPE_FRACTION)
        .setLineAnchor(Cue.ANCHOR_TYPE_START)
        .setSize(image.width.toFloat() / planeWidth)
        .setBitmapHeight(image.height.toFloat() / planeHeight)
        .build()

    @Test
    fun `off until the switch and the settings around it are on`() {
        val default = AppPreferencesSerializer().defaultValue
        assertFalse(default.experimentalPreferences.enabled { sharpImageSubtitles })
        val on = ExperimentalPreference.SharpImageSubtitles.setter(default, true)
        assertTrue(ExperimentalPreference.SharpImageSubtitles.getter(on))
        assertFalse(on.experimentalPreferences.enabled { sharpImageSubtitles })
        val both = ExperimentalPreference.Enable.setter(on, true)
        assertTrue(both.experimentalPreferences.enabled { sharpImageSubtitles })
    }

    @Test
    fun `every pixel of a 1080p subtitle becomes exactly two by two`() {
        for ((x, y, w, h) in listOf(
            listOf(0, 0, 1920, 1080),
            listOf(613, 941, 695, 53),
            listOf(1, 1079, 7, 1),
            listOf(333, 77, 1201, 131),
        )) {
            val image = bitmap(w, h)
            assertEquals(
                RectF(2f * x, 2f * y, 2f * (x + w), 2f * (y + h)),
                placeOf(pgs(x, y, image), image, SubtitleArea.WIDTH, SubtitleArea.HEIGHT),
            )
        }
    }

    @Test
    fun `a subtitle made for 4K keeps its size`() {
        val image = bitmap(1400, 120)
        assertEquals(
            RectF(1220f, 1900f, 2620f, 2020f),
            placeOf(pgs(1220, 1900, image, 3840, 2160), image, SubtitleArea.WIDTH, SubtitleArea.HEIGHT),
        )
    }

    @Test
    fun `without a height the shape of the image counts`() {
        val image = bitmap(400, 100)
        val cue =
            pgs(100, 200, image)
                .buildUpon()
                .setBitmapHeight(Cue.DIMEN_UNSET)
                .build()
        assertEquals(RectF(200f, 400f, 1000f, 600f), placeOf(cue, image, 3840, 2160))
    }

    @Test
    fun `anchors in the middle and at the end count`() {
        val image = bitmap(400, 100)
        val cue =
            pgs(960, 540, image)
                .buildUpon()
                .setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
                .setLineAnchor(Cue.ANCHOR_TYPE_END)
                .build()
        assertEquals(RectF(1520f, 880f, 2320f, 1080f), placeOf(cue, image, 3840, 2160))
    }

    /** Subtitles at x, y in 1920 x 1080 */
    private fun area(
        now: SubtitleArea,
        vararg subtitles: Pair<IntRange, IntRange>,
    ) = SubtitleArea.of(
        subtitles.map { (x, y) -> pgs(x.first, y.first, bitmap(x.last - x.first, y.last - y.first)) },
        now,
    )

    private val usual = SubtitleArea.USUAL

    @Test
    fun `a usual subtitle gets every pixel of the screen without a move`() {
        assertEquals(SubtitleArea(960, 1080, 1920), usual)
        assertEquals(usual, area(usual, 482..1438 to 940..1040))
        assertEquals(usual, area(usual, 700..1200 to 542..1080))
        assertEquals(SubtitleArea(100, 300, 2240), SubtitleArea.of(emptyList(), SubtitleArea(100, 300, 2240)))
    }

    @Test
    fun `a wide subtitle gets a wider area, and the next narrow one a narrow area`() {
        assertEquals(SubtitleArea(800, 1080, 2240), area(usual, 450..1470 to 940..1040))
        assertEquals(SubtitleArea(0, 1080, 3840), area(usual, 0..1920 to 940..1040))
        assertEquals(usual, area(SubtitleArea(800, 1080, 2240), 482..1438 to 940..1040))
    }

    @Test
    fun `the area follows a subtitle that is not in the middle`() {
        assertEquals(SubtitleArea(960, 0, 1920), area(usual, 700..1200 to 40..120))
        assertEquals(SubtitleArea(2 * 100 - 4, 1080, 1920), area(usual, 100..600 to 940..1040))
        assertEquals(SubtitleArea(1920, 1080, 1920), area(usual, 1300..1900 to 940..1040))
        assertEquals(SubtitleArea(960, 2 * 500 - 4, 1920), area(area(usual, 700..1200 to 40..120)!!, 700..1200 to 500..600))
    }

    @Test
    fun `subtitles at the top and at the bottom do not fit`() {
        assertEquals(null, area(usual, 700..1200 to 40..120, 700..1200 to 940..1040))
        assertEquals(null, area(usual, 0..1920 to 0..1080))
    }

    @Test
    fun `every subtitle lies in its area`() {
        var now = usual
        for (x in 0..1900 step 95) {
            for (w in 20..(1920 - x) step 190) {
                for (y in 0..1040 step 130) {
                    val new = area(now, x..(x + w) to y..(y + 40))!!
                    assertTrue(new.left >= 0 && new.left + new.width <= 3840 && new.top >= 0 && new.top + 1080 <= 2160)
                    assertTrue(new.left <= 2 * x && new.left + new.width >= 2 * (x + w))
                    assertTrue(new.top <= 2 * y && new.top + 1080 >= 2 * (y + 40))
                    assertTrue(new.left % 2 == 0 && new.top % 2 == 0 && new.width % 2 == 0)
                    now = new
                }
            }
        }
    }
}
