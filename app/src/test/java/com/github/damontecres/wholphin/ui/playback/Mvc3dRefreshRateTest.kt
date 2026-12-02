package com.github.damontecres.wholphin.ui.playback

import com.github.damontecres.wholphin.preferences.PlayerBackend
import org.jellyfin.sdk.model.api.PlayMethod
import org.jellyfin.sdk.model.api.Video3dFormat
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The refresh rate switch before playback is left to the MVC 3D helper only when ExoPlayer direct plays a Blu-ray 3D
 * film with 3D on; MPV, transcodes, remuxes and 2D films switch as usual.
 */
class Mvc3dRefreshRateTest {
    private fun defers(
        format: Video3dFormat? = Video3dFormat.MVC,
        backend: PlayerBackend = PlayerBackend.EXO_PLAYER,
        method: PlayMethod = PlayMethod.DIRECT_PLAY,
        enabled: Boolean = true,
    ) = mvc3dDefersRefreshRate(format, backend, method) { enabled }

    @Test
    fun exoPlayerDirectPlayOfAnMvcFilmDefers() {
        assertTrue(defers())
    }

    @Test
    fun mpvSwitchesBeforePlayback() {
        assertFalse(defers(backend = PlayerBackend.MPV))
    }

    @Test
    fun transcodesAndRemuxesSwitchBeforePlayback() {
        assertFalse(defers(method = PlayMethod.TRANSCODE))
        assertFalse(defers(method = PlayMethod.DIRECT_STREAM))
    }

    @Test
    fun filmsWithout3dOr3dOffSwitchBeforePlayback() {
        assertFalse(defers(format = null))
        assertFalse(defers(format = Video3dFormat.HALF_SIDE_BY_SIDE))
        assertFalse(defers(enabled = false))
    }
}
