// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.model.api.HardwareAccelerationType
import org.jellyfin.sdk.model.api.TranscodeReason
import org.jellyfin.sdk.model.api.TranscodeReason.AUDIO_CODEC_NOT_SUPPORTED
import org.jellyfin.sdk.model.api.TranscodeReason.CONTAINER_BITRATE_EXCEEDS_LIMIT
import org.jellyfin.sdk.model.api.TranscodeReason.CONTAINER_NOT_SUPPORTED
import org.jellyfin.sdk.model.api.TranscodeReason.SUBTITLE_CODEC_NOT_SUPPORTED
import org.jellyfin.sdk.model.api.TranscodeReason.VIDEO_CODEC_NOT_SUPPORTED
import org.jellyfin.sdk.model.api.TranscodingInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class VideoCopyTest {
    private var asked = 0

    private fun url(
        vararg reasons: TranscodeReason,
        extra: String = "",
    ) = "http://localhost:8096/videos/1/master.m3u8?VideoCodec=hevc" +
        (if (reasons.isEmpty()) "" else "&TranscodeReasons=" + reasons.joinToString(",") { it.serialName }) + extra

    private fun info(
        copied: Boolean,
        vararg reasons: TranscodeReason,
    ) = TranscodingInfo(
        isAudioDirect = false,
        isVideoDirect = copied,
        hardwareAccelerationType = HardwareAccelerationType.NONE,
        transcodeReasons = reasons.toList(),
    )

    /** One answer after the other, then the last one again and again. */
    private suspend fun isCopied(
        url: String,
        vararg answers: () -> TranscodingInfo?,
    ): Boolean {
        asked = 0
        return VideoCopy.isCopied(url) { answers[minOf(asked++, answers.lastIndex)]() }
    }

    @Test
    fun copiedWhenOnlyTheAudioOrTheContainerChanges() =
        runTest {
            for (reasons in listOf(arrayOf(AUDIO_CODEC_NOT_SUPPORTED), arrayOf(CONTAINER_NOT_SUPPORTED), emptyArray())) {
                assertTrue(isCopied(url(*reasons), { info(true, *reasons) }))
                assertEquals(1, asked)
            }
            assertEquals(0, currentTime)
        }

    @Test
    fun notCopiedWhenTheServerSaysSo() =
        runTest {
            val cases =
                listOf(
                    arrayOf(CONTAINER_BITRATE_EXCEEDS_LIMIT),
                    arrayOf(VIDEO_CODEC_NOT_SUPPORTED, AUDIO_CODEC_NOT_SUPPORTED),
                    arrayOf(SUBTITLE_CODEC_NOT_SUPPORTED),
                    // The reasons alone don't tell
                    arrayOf(AUDIO_CODEC_NOT_SUPPORTED),
                )
            for (reasons in cases) {
                assertEquals(false, isCopied(url(*reasons), { info(false, *reasons) }))
                assertEquals(1, asked)
            }
            assertEquals(0, currentTime)
        }

    @Test
    fun theServerMayAddTheAudioCodecAndChangeTheOrder() =
        runTest {
            assertTrue(
                isCopied(
                    url(CONTAINER_NOT_SUPPORTED, TranscodeReason.AUDIO_CHANNELS_NOT_SUPPORTED),
                    { info(true, TranscodeReason.AUDIO_CHANNELS_NOT_SUPPORTED, AUDIO_CODEC_NOT_SUPPORTED, CONTAINER_NOT_SUPPORTED) },
                ),
            )
            assertEquals(1, asked)
        }

    @Test
    fun waitsPastTheAnswerAboutThePlaybackBefore() =
        runTest {
            val audio = url(AUDIO_CODEC_NOT_SUPPORTED)
            val bitrate = url(AUDIO_CODEC_NOT_SUPPORTED, CONTAINER_BITRATE_EXCEEDS_LIMIT)
            val copied = { info(true, AUDIO_CODEC_NOT_SUPPORTED) }
            val changed = { info(false, AUDIO_CODEC_NOT_SUPPORTED, CONTAINER_BITRATE_EXCEEDS_LIMIT) }
            // The user lowers the bitrate, and raises it again
            assertEquals(false, isCopied(bitrate, copied, copied, changed))
            assertEquals(3, asked)
            assertEquals(true, isCopied(audio, changed, { null }, copied))
            assertEquals(3, asked)
        }

    @Test
    fun asksAgainAfterAFailure() =
        runTest {
            assertTrue(isCopied(url(CONTAINER_NOT_SUPPORTED), { throw IOException() }, { info(true, CONTAINER_NOT_SUPPORTED) }))
            assertEquals(2, asked)
        }

    @Test
    fun stopsImmediatelyWhenTheServerRejectsTheSessionRequest() =
        runTest {
            for (status in listOf(400, 401, 403, 404, 429)) {
                assertEquals(false, isCopied(url(), { throw InvalidStatusException(status) }, { info(true) }))
                assertEquals(1, asked)
                assertEquals(0, currentTime)
            }
        }

    @Test
    fun retriesTransientHttpFailures() =
        runTest {
            for (status in listOf(408, 425, 503)) {
                assertTrue(isCopied(url(), { throw InvalidStatusException(status) }, { info(true) }))
                assertEquals(2, asked)
            }
        }

    @Test
    fun notCopiedWithoutAnAnswerInTime() =
        runTest {
            val audio = url(AUDIO_CODEC_NOT_SUPPORTED)
            val none: List<suspend () -> TranscodingInfo?> =
                listOf(
                    { null },
                    { throw IOException() },
                    { info(true, VIDEO_CODEC_NOT_SUPPORTED) },
                    { awaitCancellation() },
                )
            for (answer in none) {
                val start = currentTime
                assertEquals(false, VideoCopy.isCopied(audio, answer))
                assertEquals(VideoCopy.LIMIT_MS, currentTime - start)
            }
        }

    @Test
    fun notCopiedWhenTheRequestRulesItOut() =
        runTest {
            val always = { info(true, TranscodeReason.DIRECT_PLAY_ERROR) }
            assertEquals(false, isCopied(url(TranscodeReason.DIRECT_PLAY_ERROR, extra = "&allowVideoStreamCopy=false"), always))
            assertEquals(false, isCopied("not a url", always))
            assertEquals(0, asked)
        }

    @Test
    fun stopsWhenPlaybackStops() =
        runTest {
            val answer = TestScope(testScheduler).async { VideoCopy.isCopied(url()) { awaitCancellation() } }
            runCurrent()
            answer.cancel()
            runCurrent()
            assertTrue(answer.isCancelled)
            assertEquals(0, currentTime)
        }
}
