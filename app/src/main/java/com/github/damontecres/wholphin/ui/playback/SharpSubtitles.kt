@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.ui.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.opengl.EGL14
import android.opengl.EGLContext
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.C
import androidx.media3.common.text.Cue
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import com.github.damontecres.wholphin.preferences.AppPreferences
import com.github.damontecres.wholphin.preferences.enabled
import com.github.damontecres.wholphin.util.profile.Codec
import org.jellyfin.sdk.model.api.MediaStream
import timber.log.Timber
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Image subtitles in 4K. They are made for 1080p, and so is the layer that the app is drawn on: on a 4K output the
 * device enlarges it in the simplest way, which leaves steps in the letters. This view has a layer of its own, between
 * the video and the app, and enlarges the subtitles with a filter that follows the outlines.
 *
 * The Fire TV Cube 3 takes no more than 1920 x 1080 pixels for a layer over the video, and enlarges them to the size it
 * covers. So the layer covers only the part of the screen where the subtitle is, see [SubtitleArea].
 */
internal class SharpSubtitleView(
    context: Context,
    private val createRenderer: (Surface) -> SubtitleRenderer = ::SharpSubtitleRenderer,
    private val onReady: (Boolean) -> Unit,
) : ViewGroup(context),
    SurfaceHolder.Callback {
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("SharpSubtitles").apply { start() }
    private val handler = Handler(thread.looper)
    private val layer = SurfaceView(context)

    private var cues: List<Cue> = emptyList()
    private var opacity = 1f
    private var area = SubtitleArea.USUAL
    private var moved = false

    /** When the layer is surely in its place, in [SystemClock.uptimeMillis] */
    private var settled = 0L

    /** Counts the surfaces, so that late news about an old one is not taken for news about the present one */
    private var surfaces = 0

    // Only on the thread
    private var renderer: SubtitleRenderer? = null

    init {
        layer.setZOrderMediaOverlay(true)
        layer.holder.setFormat(PixelFormat.TRANSLUCENT)
        layer.holder.setFixedSize(SubtitleArea.PIXELS_WIDE, SubtitleArea.PIXELS_HIGH)
        layer.holder.addCallback(this)
        addView(layer)
    }

    /** [cues] that do not fit on the layer (see [SubtitleArea.of]) are not shown */
    fun show(
        cues: List<Cue>,
        opacity: Float,
    ) {
        if (cues == this.cues && opacity == this.opacity) return
        this.cues = cues
        this.opacity = opacity
        val area = SubtitleArea.of(cues, this.area) ?: return
        if (area != this.area) {
            // The old subtitle must not be seen in the new place, nor the new one in the old place
            this.area = area
            moved = true
            forgetDraws()
            val surface = surfaces
            handler.post { drawOrStop(emptyList(), 1f, area, surface) }
            requestLayout()
        } else {
            draw()
        }
    }

    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val place = placeOf(area)
        layer.measure(
            MeasureSpec.makeMeasureSpec(place.width(), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(place.height(), MeasureSpec.EXACTLY),
        )
    }

    override fun onLayout(
        changed: Boolean,
        l: Int,
        t: Int,
        r: Int,
        b: Int,
    ) {
        val place = placeOf(area)
        layer.layout(place.left, place.top, place.right, place.bottom)
        if (moved) {
            moved = false
            settled = SystemClock.uptimeMillis() + MOVE_TIME
            draw()
        }
    }

    private fun placeOf(area: SubtitleArea) =
        Rect(
            measuredWidth * area.left / SubtitleArea.WIDTH,
            measuredHeight * area.top / SubtitleArea.HEIGHT,
            measuredWidth * (area.left + area.width) / SubtitleArea.WIDTH,
            measuredHeight * (area.top + SubtitleArea.PIXELS_HIGH) / SubtitleArea.HEIGHT,
        )

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(
        holder: SurfaceHolder,
        format: Int,
        width: Int,
        height: Int,
    ) {
        val surface = holder.surface
        val number = leaveSurface()
        handler.post {
            stop()
            val started = attempt("start") { renderer = createRenderer(surface) }
            tell(started, number)
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        leaveSurface()
        // The surface must not be used any more once this returns
        val done = CountDownLatch(1)
        val posted =
            handler.post {
                stop()
                done.countDown()
            }
        if (posted) done.await(1, TimeUnit.SECONDS)
    }

    fun release() {
        leaveSurface()
        // In this order, so that surfaceDestroyed still waits until the surface is let go
        handler.post {
            stop()
            thread.quitSafely()
        }
    }

    /** Draws what is to be seen now, as soon as the layer is in its place, instead of anything that still waits */
    private fun draw() {
        forgetDraws()
        // Else onLayout does it
        if (moved) return
        val cues = cues
        val opacity = opacity
        val area = area
        val surface = surfaces
        // Not in the past: that would go before what waits already
        val time = maxOf(settled, SystemClock.uptimeMillis())
        handler.postAtTime({ drawOrStop(cues, opacity, area, surface) }, DRAW, time)
    }

    private fun forgetDraws() = handler.removeCallbacksAndMessages(DRAW)

    /** The usual view shows the subtitles until the next surface is ready. Returns the number of that one. */
    private fun leaveSurface(): Int {
        forgetDraws()
        onReady(false)
        return ++surfaces
    }

    private fun drawOrStop(
        cues: List<Cue>,
        opacity: Float,
        area: SubtitleArea,
        surface: Int,
    ) {
        if (!attempt("draw") { renderer?.draw(cues, opacity, area) }) {
            stop()
            tell(false, surface)
        }
    }

    private fun stop() {
        renderer?.let { attempt("stop") { it.release() } }
        renderer = null
    }

    /** Whether subtitles can be drawn on [surface]. If so, the present one is. */
    private fun tell(
        ready: Boolean,
        surface: Int,
    ) {
        main.post {
            if (surface == surfaces) {
                onReady(ready)
                if (ready) draw()
            }
        }
    }

    private fun attempt(
        what: String,
        block: () -> Unit,
    ): Boolean =
        try {
            block()
            true
        } catch (e: Exception) {
            Timber.w(e, "Sharp subtitles: could not %s", what)
            false
        }

    private companion object {
        /** Milliseconds until the layer is surely in its new place, also at 24 pictures per second */
        const val MOVE_TIME = 60L

        /** Marks the draws among what waits on the thread */
        val DRAW = Any()
    }
}

/**
 * The part of the 4K screen that the subtitle layer covers, half as high as the screen. Up to half the width of the
 * screen (that is enough for about 9 of 10 subtitles), every pixel of the layer is one of the screen. For wider
 * subtitles the device enlarges it a little sideways.
 */
data class SubtitleArea(
    val left: Int,
    val top: Int,
    val width: Int,
) {
    companion object {
        const val WIDTH = 3840
        const val HEIGHT = 2160
        const val PIXELS_WIDE = 1920
        const val PIXELS_HIGH = 1080

        /** In the middle at the bottom */
        val USUAL = SubtitleArea((WIDTH - PIXELS_WIDE) / 2, HEIGHT - PIXELS_HIGH, PIXELS_WIDE)

        private const val STEP = 320

        /** For the soft edge */
        private const val MARGIN = 4

        /**
         * The best area for [cues]: [now] if it is as good as any, so that the layer moves as little as possible, else
         * in the middle or at the bottom or top where that is enough. Null if the subtitles are too far apart.
         */
        fun of(
            cues: List<Cue>,
            now: SubtitleArea,
        ): SubtitleArea? {
            val places = cues.mapNotNull { cue -> cue.bitmap?.let { placeOf(cue, it, WIDTH, HEIGHT) } }
            if (places.isEmpty()) return now
            val left = (places.minOf { it.left }.toInt() - MARGIN).coerceIn(0, WIDTH)
            val right = (places.maxOf { it.right }.toInt() + MARGIN).coerceIn(0, WIDTH)
            val top = (places.minOf { it.top }.toInt() - MARGIN).coerceIn(0, HEIGHT)
            val bottom = (places.maxOf { it.bottom }.toInt() + MARGIN).coerceIn(0, HEIGHT)
            val width = (PIXELS_WIDE..WIDTH step STEP).first { it >= right - left }

            fun start(
                from: Int,
                to: Int,
                size: Int,
                screen: Int,
                vararg better: Int,
            ) = (better.toList() + (from / 2 * 2).coerceAtMost(screen - size))
                .firstOrNull { from >= it && to <= it + size }

            val x =
                if (now.width == width) {
                    start(left, right, width, WIDTH, now.left, (WIDTH - width) / 2)
                } else {
                    start(left, right, width, WIDTH, (WIDTH - width) / 2)
                }
            val y = start(top, bottom, PIXELS_HIGH, HEIGHT, now.top, HEIGHT - PIXELS_HIGH, 0)
            return if (x != null && y != null) SubtitleArea(x, y, width) else null
        }
    }
}

/** Whether the user wants [stream], the chosen subtitles, on a [SharpSubtitleView]. It was made and tested for PGS only. */
internal fun sharpSubtitlesWanted(
    preferences: AppPreferences,
    stream: MediaStream?,
): Boolean =
    preferences.experimentalPreferences.enabled { sharpImageSubtitles } &&
        stream?.codec?.lowercase() in setOf(Codec.Subtitle.PGS, Codec.Subtitle.PGSSUB)

/**
 * Whether this is a device where [SharpSubtitleView] was tested, and it sends 4K now. That can change when a film starts.
 * Looks at the display only if that is [wanted].
 */
@Composable
internal fun sharpSubtitlesPossible(wanted: Boolean): State<Boolean> {
    val context = LocalContext.current
    return produceState(false, context, wanted) {
        value = false
        if (!wanted || Build.MODEL != "AFTGAZL") return@produceState
        val displays = context.getSystemService(DisplayManager::class.java)
        val listener =
            object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) = onDisplayChanged(displayId)

                override fun onDisplayRemoved(displayId: Int) = Unit

                override fun onDisplayChanged(displayId: Int) {
                    val mode = displays.getDisplay(Display.DEFAULT_DISPLAY)?.mode
                    value = mode != null && mode.physicalWidth >= SubtitleArea.WIDTH
                }
            }
        listener.onDisplayChanged(Display.DEFAULT_DISPLAY)
        displays.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        awaitDispose { displays.unregisterDisplayListener(listener) }
    }
}

/** Where a subtitle goes in a picture of [width] x [height], as media3's own view places it */
internal fun placeOf(
    cue: Cue,
    bitmap: Bitmap,
    width: Int,
    height: Int,
): RectF {
    val w = Math.round(width * cue.size).toFloat()
    val h =
        if (cue.bitmapHeight != Cue.DIMEN_UNSET) {
            Math.round(height * cue.bitmapHeight).toFloat()
        } else {
            Math.round(w * bitmap.height / bitmap.width).toFloat()
        }

    fun start(
        at: Float,
        anchor: Int,
        size: Float,
    ) = Math
        .round(
            when (anchor) {
                Cue.ANCHOR_TYPE_END -> at - size
                Cue.ANCHOR_TYPE_MIDDLE -> at - size / 2
                else -> at
            },
        ).toFloat()

    val left = start(width * cue.position, cue.positionAnchor, w)
    val top = start(height * cue.line, cue.lineAnchor, h)
    return RectF(left, top, left + w, top + h)
}

/** Draws image subtitles on a surface. Everything on one thread. */
internal interface SubtitleRenderer {
    /** [area]: what the layer covers */
    fun draw(
        cues: List<Cue>,
        opacity: Float,
        area: SubtitleArea,
    )

    fun release()
}

/** With OpenGL */
internal class SharpSubtitleRenderer(
    surface: Surface,
) : SubtitleRenderer {
    private val display = GlUtil.getDefaultEglDisplay()
    private var context: EGLContext? = null
    private var target: EGLSurface? = null
    private lateinit var program: GlProgram

    init {
        try {
            val context =
                GlUtil.createEglContext(EGL14.EGL_NO_CONTEXT, display, 3, GlUtil.EGL_CONFIG_ATTRIBUTES_RGBA_8888)
            this.context = context
            val target = GlUtil.createEglSurface(display, surface, C.COLOR_TRANSFER_SDR, false)
            this.target = target
            GlUtil.focusEglSurface(display, context, target, SubtitleArea.PIXELS_WIDE, SubtitleArea.PIXELS_HIGH)
            program = GlProgram(VERTEX, FRAGMENT)
            program.setBufferAttribute("corner", floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f), 2)
        } catch (e: Exception) {
            // Nobody else can let go of what was made until here
            try {
                release()
            } catch (other: Exception) {
                e.addSuppressed(other)
            }
            throw e
        }
    }

    override fun draw(
        cues: List<Cue>,
        opacity: Float,
        area: SubtitleArea,
    ) {
        val started = System.nanoTime()
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        val images = cues.mapNotNull { cue -> cue.bitmap?.let { cue to it } }
        images.forEach { (cue, bitmap) ->
            val place = placeOf(cue, bitmap, SubtitleArea.WIDTH, SubtitleArea.HEIGHT)
            val shrink = SubtitleArea.PIXELS_WIDE.toFloat() / area.width
            place.offset(-area.left.toFloat(), -area.top.toFloat())
            draw(bitmap, RectF(place.left * shrink, place.top, place.right * shrink, place.bottom), opacity)
        }
        GlUtil.checkGlError()
        EGL14.eglSwapBuffers(display, target)
        GlUtil.checkEglException("swap")
        if (images.isNotEmpty()) {
            val size = images[0].second.let { "${it.width}x${it.height}" }
            Timber.v(
                "Sharp subtitles: %d images, the first %s, on %s, in %.1f ms",
                images.size,
                size,
                area,
                (System.nanoTime() - started) / 1e6,
            )
        }
    }

    /** [place]: in pixels of the layer */
    private fun draw(
        bitmap: Bitmap,
        place: RectF,
        opacity: Float,
    ) {
        if (place.width() < 1 || place.height() < 1) return
        val texture = GlUtil.createTexture(bitmap)
        try {
            val scaleX = place.width() / bitmap.width
            val scaleY = place.height() / bitmap.height
            val left = place.left - EDGE * scaleX
            val top = place.top - EDGE * scaleY
            val right = place.right + EDGE * scaleX
            val bottom = place.bottom + EDGE * scaleY
            program.use()
            program.setSamplerTexIdUniform("image", texture, 0)
            program.setFloatsUniform("area", floatArrayOf(x(left), y(bottom), x(right), y(top)))
            program.setFloatsUniform("origin", floatArrayOf(place.left, SubtitleArea.PIXELS_HIGH - place.top))
            program.setFloatsUniform("perPixel", floatArrayOf(1 / scaleX, 1 / scaleY))
            // Twice the size needs 2.8; an image that is hardly enlarged stays as it is
            program.setFloatUniform("steepness", if (scaleY < 1.5f) 0f else minOf(1.4f * scaleY, 6f))
            program.setFloatUniform("opacity", opacity)
            program.bindAttributesAndUniforms()
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        } finally {
            GlUtil.deleteTexture(texture)
        }
    }

    private fun x(pixel: Float) = pixel / SubtitleArea.PIXELS_WIDE * 2 - 1

    private fun y(pixel: Float) = 1 - pixel / SubtitleArea.PIXELS_HIGH * 2

    override fun release() {
        // Each step also if the one before fails. The program goes with the context.
        try {
            target?.let { GlUtil.destroyEglSurface(display, it) }
        } finally {
            context?.let { GlUtil.destroyEglContext(display, it) }
        }
    }

    private companion object {
        /** Pixels of the image that its soft edge may reach beyond it */
        const val EDGE = 1

        const val VERTEX = """#version 300 es
uniform vec4 area;
in vec2 corner;
void main() {
    gl_Position = vec4(mix(area.xy, area.zw, corner), 0.0, 1.0);
}
"""

        /**
         * A soft enlargement from the 4 x 4 pixels around, made steeper again between the darkest and the brightest of the
         * nearest 3 x 3. That gives round outlines without steps. Where neighbours differ little, as in a soft shadow, a
         * plain enlargement takes over.
         */
        const val FRAGMENT = """#version 300 es
precision highp float;
precision highp int;
uniform highp sampler2D image;
uniform vec2 origin;
uniform vec2 perPixel;
uniform float steepness;
uniform float opacity;
out vec4 color;

vec4 pixel(ivec2 at) {
    bool outside = any(lessThan(at, ivec2(0))) || any(greaterThanEqual(at, textureSize(image, 0)));
    return outside ? vec4(0.0) : texelFetch(image, at, 0);
}

vec4 soft(float x) {
    float y = 1.0 - x;
    return vec4(y * y * y, 4.0 - 6.0 * x * x + 3.0 * x * x * x, 4.0 - 6.0 * y * y + 3.0 * y * y * y, x * x * x) / 6.0;
}

vec4 plain(float x) {
    float x2 = x * x;
    float x3 = x2 * x;
    return vec4(-x + 2.0 * x2 - x3, 2.0 - 5.0 * x2 + 3.0 * x3, x + 4.0 * x2 - 3.0 * x3, x3 - x2) / 2.0;
}

void main() {
    vec2 at = vec2(gl_FragCoord.x - origin.x, origin.y - gl_FragCoord.y) * perPixel - 0.5;
    ivec2 first = ivec2(floor(at));
    vec2 part = fract(at);
    vec4 softX = soft(part.x), softY = soft(part.y), plainX = plain(part.x), plainY = plain(part.y);
    vec4 smoothed = vec4(0.0), enlarged = vec4(0.0), low = vec4(1.0), high = vec4(0.0);
    for (int j = 0; j < 4; j++) {
        for (int i = 0; i < 4; i++) {
            vec4 p = pixel(first + ivec2(i, j) - 1);
            smoothed += softX[i] * softY[j] * p;
            enlarged += plainX[i] * plainY[j] * p;
            vec2 away = abs(vec2(i, j) - 1.0 - part);
            if (max(away.x, away.y) < 1.5) {
                low = min(low, p);
                high = max(high, p);
            }
        }
    }
    vec4 range = max(high - low, 0.0001);
    vec4 steep = low + range * clamp(((smoothed - low) / range - 0.5) * steepness + 0.5, 0.0, 1.0);
    vec4 result = mix(clamp(enlarged, low, high), steep, steepness > 0.0 ? smoothstep(0.15, 0.5, high - low) : vec4(0.0));
    color = vec4(min(result.rgb, result.aaa), result.a) * opacity;
}
"""
    }
}
