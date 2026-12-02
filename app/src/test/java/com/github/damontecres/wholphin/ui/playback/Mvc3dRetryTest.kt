@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.ui.playback

import androidx.annotation.OptIn
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.StuckPlayerException
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * A Blu-ray 3D title's DirectPlay retries: damaged media is skipped a little further on each time, a network error or
 * a stuck player resumes where it stopped, anything else falls back as before.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [30])
class Mvc3dRetryTest {
    private fun error(
        code: Int,
        cause: Throwable? = null,
    ) = PlaybackException("test", cause, code)

    @Test
    fun networkErrorsRetryWhereTheyStopped() {
        for (code in listOf(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        )) {
            assertEquals(Mvc3dRetry.HERE, mvc3dRetry(error(code, IOException("network"))))
        }
    }

    @Test
    fun aStuckPlayerRetriesWhereItStopped() {
        val stuck = StuckPlayerException(StuckPlayerException.STUCK_BUFFERING_NO_PROGRESS, 10_000)
        assertEquals(Mvc3dRetry.HERE, mvc3dRetry(error(PlaybackException.ERROR_CODE_TIMEOUT, stuck)))
    }

    @Test
    fun damagedMediaRetriesFurtherOn() {
        val malformed = ParserException.createForMalformedContainer("mvc3d: skip of 201326592 bytes", null)
        assertEquals(
            Mvc3dRetry.FURTHER_ON,
            mvc3dRetry(error(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED, malformed)),
        )
        assertEquals(
            Mvc3dRetry.FURTHER_ON,
            mvc3dRetry(error(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, IOException("416"))),
        )
        // a parser error under another code is damaged media too
        assertEquals(
            Mvc3dRetry.FURTHER_ON,
            mvc3dRetry(error(PlaybackException.ERROR_CODE_UNSPECIFIED, malformed)),
        )
    }

    @Test
    fun otherErrorsAreNotRetried() {
        assertEquals(Mvc3dRetry.NONE, mvc3dRetry(error(PlaybackException.ERROR_CODE_DECODING_FAILED)))
        assertEquals(Mvc3dRetry.NONE, mvc3dRetry(error(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED)))
    }
}
