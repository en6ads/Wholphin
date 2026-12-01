package com.github.damontecres.wholphin.ui

import android.graphics.Rect
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.github.damontecres.wholphin.util.Mvc3d

/*
 * The UI of a 3D (frame packed, Blu-ray 3D) session, drawn once per eye as Kodi draws its GUI in frame packed
 * mode. The output is 1920x2205 (left eye lines 0-1079, 45 blank lines, right eye 1125-2204) while Android
 * composes its UI at 1920x1080, which the MVC 3D helper stretches over the whole frame (ui_3d). So a screen row
 * y of this content is drawn at y x 1080/2205 for the left eye and 1125/2205 of the screen lower for the right
 * eye, each copy shifted sideways by the depth in opposite directions (positive: in front of the screen).
 * Layout, focus and keys are unchanged; only the drawing differs. Only while Mvc3d.stereoUi is set.
 */

/** one eye's share of the stretched UI: 1080 of the 2205 frame lines */
private const val EYE_SCALE = 1080f / 2205f

/** where the right eye starts, as a share of the screen height (line 1125 of 2205) */
private const val RIGHT_EYE_TOP = 1125f / 2205f

/**
 * Draws this content once per eye while [stereo] is set (else unchanged); for content anywhere on the screen,
 * in any window, by its position on the screen. Each copy is clipped to its eye. With [clearEyes], each eye is
 * cleared first: the video shows through wherever the content draws nothing (what the video surface's hole
 * does in 2D; in 3D the surface is elsewhere, see [framePackedSurface]).
 */
fun Modifier.framePackedStereo(
    stereo: Mvc3d.StereoUi?,
    clearEyes: Boolean = false,
): Modifier =
    if (stereo == null) {
        this
    } else {
        composed {
            val view = LocalView.current
            var onScreen by remember { mutableStateOf(Offset.Zero) }
            this
                .onGloballyPositioned { onScreen = it.positionInWindow() + windowOnScreen(view) }
                .drawWithContent {
                    val metrics = view.resources.displayMetrics
                    val screenW = metrics.widthPixels.toFloat()
                    val screenH = metrics.heightPixels.toFloat()
                    // screen row (top + y) -> (top + y) x k, + the right eye's start: in this content's rows
                    val shift = onScreen.y * (EYE_SCALE - 1f)
                    for (eye in 0..1) {
                        withTransform({
                            translate(
                                left = if (eye == 0) stereo.depthPx else -stereo.depthPx,
                                top = shift + if (eye == 0) 0f else screenH * RIGHT_EYE_TOP,
                            )
                            scale(scaleX = 1f, scaleY = EYE_SCALE, pivot = Offset.Zero)
                            // the whole screen, in this content's coordinates: this eye
                            clipRect(-onScreen.x, -onScreen.y, screenW - onScreen.x, screenH - onScreen.y)
                        }) {
                            if (clearEyes) {
                                drawRect(
                                    color = Color.Transparent,
                                    topLeft = Offset(-onScreen.x, -onScreen.y),
                                    size = Size(screenW, screenH),
                                    blendMode = BlendMode.Clear,
                                )
                            }
                            this@drawWithContent.drawContent()
                        }
                    }
                }
        }
    }

/** the middle of the blank lines between the eyes (frame lines 1080-1124), as a share of the screen height */
private const val EYE_GAP_MIDDLE = 1102f / 2205f

/**
 * The video SurfaceView's place in a 3D session that draws the UI per eye. The picture goes to the video layers
 * directly, never through the surface, but Android 9 shows an opaque black layer behind an opaque SurfaceView
 * over the view's area: the surface is laid out 1 px in the blank lines between the eyes, where that layer
 * shows nowhere (ExoPlayer keeps the surface: a size change, no decoder restart). The surface must never be in
 * the per-eye copies: Android 9 cannot draw a SurfaceView twice a frame (its position updates run on two render
 * threads at once and crash in SurfaceView.setParentSpaceRectangle).
 */
fun Modifier.framePackedSurface(): Modifier =
    composed {
        val view = LocalView.current
        this.layout { measurable, constraints ->
            val placeable = measurable.measure(Constraints.fixed(1, 1))
            val row = (view.resources.displayMetrics.heightPixels * EYE_GAP_MIDDLE).toInt()
            layout(constraints.maxWidth, constraints.maxHeight) {
                placeable.place(0, row.coerceIn(0, (constraints.maxHeight - 1).coerceAtLeast(0)))
            }
        }
    }

private fun windowOnScreen(view: View): Offset {
    val location = IntArray(2)
    view.rootView.getLocationOnScreen(location)
    return Offset(location[0].toFloat(), location[1].toFloat())
}

/**
 * A dialog's properties while [stereo] is set: a window over the whole screen, so that both eyes' copies of the
 * content fit in it ([FramePackedDialogContent] places the content as the window would).
 */
internal fun DialogProperties.framePacked(stereo: Mvc3d.StereoUi?): DialogProperties =
    if (stereo == null || !usePlatformDefaultWidth) {
        this
    } else {
        DialogProperties(
            dismissOnBackPress = dismissOnBackPress,
            dismissOnClickOutside = dismissOnClickOutside,
            securePolicy = securePolicy,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = decorFitsSystemWindows,
        )
    }

/**
 * A dialog's content in a 3D session: the dialog's window covers the screen ([framePacked]); the content is
 * measured and placed as a wrap-content window would place it (its gravity and offsets, the platform's minimum
 * dialog width), then drawn once per eye.
 */
@Composable
internal fun FramePackedDialogContent(
    stereo: Mvc3d.StereoUi,
    platformDefaultWidth: Boolean,
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window
    val minWidth = remember(view, platformDefaultWidth) { if (platformDefaultWidth) dialogMinWidth(view) else 0 }
    Layout(
        content = content,
        modifier = Modifier.fillMaxSize().framePackedStereo(stereo),
    ) { measurables, constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val child = Constraints(minWidth = minWidth.coerceAtMost(w), maxWidth = w, maxHeight = h)
        val placeables = measurables.map { it.measure(child) }
        // the content sets its window's gravity (bottom, end, ...) while it composes, before this layout
        val attributes = window?.attributes
        val gravity = attributes?.gravity?.takeIf { it != Gravity.NO_GRAVITY } ?: Gravity.CENTER
        val direction = if (layoutDirection == LayoutDirection.Rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        layout(w, h) {
            val screen = Rect(0, 0, w, h)
            val out = Rect()
            placeables.forEach {
                Gravity.apply(gravity, it.width, it.height, screen, attributes?.x ?: 0, attributes?.y ?: 0, out, direction)
                it.place(out.left, out.top)
            }
        }
    }
}

/** The platform's minimum width of a wrap-content dialog (windowMinWidthMajor/Minor of the dialog's theme). */
private fun dialogMinWidth(view: View): Int {
    val metrics = view.resources.displayMetrics
    val landscape = metrics.widthPixels >= metrics.heightPixels
    val value = TypedValue()
    val attr = if (landscape) android.R.attr.windowMinWidthMajor else android.R.attr.windowMinWidthMinor
    if (!view.context.theme.resolveAttribute(attr, value, true)) return 0
    return when (value.type) {
        TypedValue.TYPE_DIMENSION -> value.getDimension(metrics).toInt()
        TypedValue.TYPE_FRACTION -> value.getFraction(metrics.widthPixels.toFloat(), metrics.widthPixels.toFloat()).toInt()
        else -> 0
    }
}
