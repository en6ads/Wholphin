package com.github.damontecres.wholphin.ui.playback

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleStartEffect
import com.github.damontecres.wholphin.preferences.PlayerBackend
import com.github.damontecres.wholphin.util.FireTvDvLevels
import com.github.damontecres.wholphin.util.profile.Codec
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

/** The controls fade out this long at most. */
private val FADE_OUT = 500.milliseconds

/** Reports to Fire TV AV what is over the film while the player is on screen. */
@Composable
internal fun ReportOverlays(
    menu: Boolean,
    subtitle: Boolean,
    levels: FireTvDvLevels = remember { FireTvDvLevels() },
) {
    var started by remember { mutableStateOf(false) }
    // What was reported last, or null
    var last by remember { mutableStateOf<Pair<Boolean, Boolean>?>(null) }
    LifecycleStartEffect(levels) {
        started = true
        onStopOrDispose {
            started = false
            last = null
            levels.close()
        }
    }
    LaunchedEffect(started, menu, subtitle) {
        if (!started) return@LaunchedEffect
        // What appears counts at once, what goes away only when it has faded out.
        val now = Pair(menu || last?.first == true, subtitle || last?.second == true)
        last = now
        levels.report(menu = now.first, subtitle = now.second)
        if (now != Pair(menu, subtitle)) {
            delay(FADE_OUT)
            last = Pair(menu, subtitle)
            levels.report(menu = menu, subtitle = subtitle)
        }
    }
}

/**
 * Whether a subtitle may be on screen. [cues] says so only for the subtitles this app draws. libass and mpv draw
 * their own and don't tell, so those count for as long as such a track is selected.
 */
internal fun subtitleOnScreen(
    playback: CurrentPlayback?,
    cues: Boolean,
    libass: Boolean,
): Boolean {
    if (playback == null || !playback.subtitleIndexEnabled) return false
    if (cues || playback.backend == PlayerBackend.MPV) return true
    if (!libass) return false
    val codec =
        playback.mediaSourceInfo.mediaStreams
            ?.firstOrNull { it.index == playback.subtitleIndex }
            ?.codec
            ?.lowercase()
    return codec == null || codec == Codec.Subtitle.ASS || codec == Codec.Subtitle.SSA
}
