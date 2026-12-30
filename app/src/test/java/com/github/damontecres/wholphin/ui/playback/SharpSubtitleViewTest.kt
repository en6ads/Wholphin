@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.ui.playback

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import android.view.View.MeasureSpec
import androidx.annotation.OptIn
import androidx.media3.common.text.Cue
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.Collections

/** When [SharpSubtitleView] draws what, with a renderer that only takes notes */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [30])
class SharpSubtitleViewTest {
    private val drawn: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val ready = mutableListOf<Boolean>()
    private var failStart = false
    private var failDraw = false
    private var released = 0
    private var gone = false

    private val holder =
        mockk<SurfaceHolder> {
            every { surface } returns mockk<Surface>()
        }

    private val view =
        SharpSubtitleView(
            ApplicationProvider.getApplicationContext(),
            {
                if (failStart) throw GlUtil.GlException("no surface")
                object : SubtitleRenderer {
                    override fun draw(
                        cues: List<Cue>,
                        opacity: Float,
                        area: SubtitleArea,
                    ) {
                        if (failDraw) throw GlUtil.GlException("no draw")
                        drawn += if (cues.isEmpty()) "clear" else names.getValue(cues.single())
                    }

                    override fun release() {
                        released++
                    }
                }
            },
        ) { ready += it }

    private val thread = ShadowLooper.getAllLoopers().last { it.thread.name == "SharpSubtitles" }

    private fun cue(top: Int) =
        Cue
            .Builder()
            .setBitmap(Bitmap.createBitmap(500, 60, Bitmap.Config.ARGB_8888))
            .setPosition(710f / 1920)
            .setPositionAnchor(Cue.ANCHOR_TYPE_START)
            .setLine(top / 1080f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_START)
            .setSize(500f / 1920)
            .setBitmapHeight(60f / 1080)
            .build()

    private val bottom = cue(960)
    private val a = cue(40)
    private val b = cue(100)
    private val names = mapOf(bottom to "bottom", a to "A", b to "B")

    private fun show(vararg cues: Cue) = view.show(cues.toList(), 1f)

    private fun layout() {
        view.measure(
            MeasureSpec.makeMeasureSpec(1920, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 1920, 1080)
    }

    /** Lets [milliseconds] pass for everybody */
    private fun pass(milliseconds: Long = 0) {
        finishThread()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(milliseconds))
        finishThread()
        shadowOf(Looper.getMainLooper()).idle()
        finishThread()
    }

    private fun finishThread() {
        if (gone) thread.thread.join() else shadowOf(thread).idle()
    }

    private fun release() {
        gone = true
        view.release()
        pass()
    }

    private fun newSurface() = view.surfaceChanged(holder, PixelFormat.TRANSLUCENT, 1920, 1080)

    /** On a layer at the bottom, with a subtitle there */
    private fun start() {
        layout()
        newSurface()
        show(bottom)
        pass(1000)
        assertEquals("bottom", drawn.last())
        assertTrue(ready.last())
        drawn.clear()
    }

    @After
    fun end() = release()

    @Test
    fun `a subtitle that ends while the layer moves does not come back`() {
        start()
        show(a)
        layout()
        pass(30)
        show()
        pass(1000)
        assertFalse("A" in drawn)
        assertEquals("clear", drawn.last())
    }

    @Test
    fun `the next subtitle replaces one that still waits for the layer`() {
        start()
        show(a)
        layout()
        pass(30)
        show(b)
        pass(1000)
        assertEquals(listOf("clear", "B"), drawn)
    }

    @Test
    fun `no subtitle is drawn before the layer is in its place`() {
        start()
        show(a)
        pass(1000)
        assertEquals(listOf("clear"), drawn)
        layout()
        pass(20)
        show(b)
        pass(20)
        assertEquals(listOf("clear"), drawn)
        pass(20)
        assertEquals(listOf("clear", "B"), drawn)
        show(a)
        pass()
        assertEquals(listOf("clear", "B", "A"), drawn)
    }

    @Test
    fun `a waiting subtitle is forgotten when the layer moves again`() {
        start()
        show(a)
        layout()
        pass(30)
        show(bottom)
        pass(1000)
        assertEquals(listOf("clear", "clear"), drawn)
        layout()
        pass(1000)
        assertEquals(listOf("clear", "clear", "bottom"), drawn)
    }

    @Test
    fun `a subtitle that waits for the old surface is not drawn on the new one`() {
        start()
        show(a)
        layout()
        newSurface()
        // The main thread is busy and does not know the new renderer yet
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        shadowOf(thread).idle()
        assertEquals(listOf("clear"), drawn)
        pass(1000)
        assertEquals(listOf("clear", "A"), drawn)
    }

    @Test
    fun `nothing is drawn after the surface is gone`() {
        start()
        show(a)
        layout()
        view.surfaceDestroyed(holder)
        assertEquals(1, released)
        assertFalse(ready.last())
        newSurface()
        show()
        pass(1000)
        assertFalse("A" in drawn)
        assertTrue(ready.last())
    }

    @Test
    fun `nothing is drawn after the view is released`() {
        start()
        show(a)
        layout()
        release()
        pass(1000)
        assertFalse("A" in drawn)
        assertEquals(1, released)
        assertFalse(ready.last())
    }

    @Test
    fun `a new surface gets the subtitle of that moment`() {
        start()
        newSurface()
        assertFalse(ready.last())
        pass(1000)
        assertEquals(listOf("bottom"), drawn)
        assertTrue(ready.last())
        assertEquals(1, released)
    }

    @Test
    fun `without a new renderer the usual view shows the subtitles`() {
        start()
        failStart = true
        newSurface()
        pass(1000)
        assertFalse(ready.last())
        failStart = false
        newSurface()
        pass(1000)
        assertTrue(ready.last())
        assertEquals("bottom", drawn.last())
    }

    @Test
    fun `after an error the usual view shows the subtitles`() {
        for (move in listOf(false, true)) {
            failDraw = false
            newSurface()
            show(bottom)
            layout()
            pass(1000)
            assertTrue(ready.last())
            failDraw = true
            if (move) show(a) else show()
            pass(1000)
            assertFalse(ready.last())
        }
    }

    @Test
    fun `late news about an old surface does not count`() {
        start()
        newSurface()
        // The new renderer is there, but the main thread does not know it yet
        shadowOf(thread).idle()
        view.surfaceDestroyed(holder)
        pass(1000)
        assertFalse(ready.last())
    }

    @Test
    fun `what was made is let go if the start fails`() {
        val display = mockk<EGLDisplay>()
        val context = mockk<EGLContext>()
        val target = mockk<EGLSurface>()
        for (step in 1..3) {
            mockkStatic(GlUtil::class)
            try {
                val error = GlUtil.GlException("step $step")
                every { GlUtil.getDefaultEglDisplay() } returns display
                every { GlUtil.createEglContext(any(), any(), any(), any()) } answers { if (step == 1) throw error else context }
                every { GlUtil.createEglSurface(any(), any(), any(), any()) } answers { if (step == 2) throw error else target }
                every { GlUtil.focusEglSurface(any(), any(), any(), any(), any()) } throws error
                every { GlUtil.destroyEglSurface(any(), any()) } throws GlUtil.GlException("another one")
                every { GlUtil.destroyEglContext(any(), any()) } returns Unit
                assertEquals(error, assertThrows(GlUtil.GlException::class.java) { SharpSubtitleRenderer(mockk()) })
                verify(exactly = if (step > 1) 1 else 0) { GlUtil.destroyEglContext(display, context) }
                verify(exactly = if (step > 2) 1 else 0) { GlUtil.destroyEglSurface(display, target) }
            } finally {
                unmockkStatic(GlUtil::class)
            }
        }
    }
}
