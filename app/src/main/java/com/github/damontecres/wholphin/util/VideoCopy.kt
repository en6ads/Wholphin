// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jellyfin.sdk.model.api.TranscodeReason
import org.jellyfin.sdk.model.api.TranscodingInfo
import timber.log.Timber
import kotlin.coroutines.cancellation.CancellationException

/**
 * Jellyfin calls it a transcode as soon as it changes anything, even if it only converts the audio or the container and
 * copies the video. Which of the two it does is settled when it starts, before it sends the first segment.
 */
internal object VideoCopy {
    const val LIMIT_MS = 1_000L
    private const val RETRY_MS = 100L

    /** The server's own answer, or false if there is none in time. Ask once the player has the first segment. */
    suspend fun isCopied(
        transcodingUrl: String,
        transcodingInfo: suspend () -> TranscodingInfo?,
    ): Boolean {
        val url = transcodingUrl.toHttpUrlOrNull() ?: return false
        if (url.queryParameter("allowVideoStreamCopy") == "false") return false
        val reasons = url.transcodeReasons()
        return withTimeoutOrNull(LIMIT_MS) {
            var info = ask(transcodingInfo)
            while (info == null || !info.isFor(reasons)) {
                delay(RETRY_MS)
                info = ask(transcodingInfo)
            }
            info.isVideoDirect
        } ?: false
    }

    private suspend fun ask(transcodingInfo: suspend () -> TranscodingInfo?): TranscodingInfo? =
        try {
            transcodingInfo()
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            Timber.w(ex, "Could not ask the server if it copies the video")
            null
        }

    /**
     * The server keeps one answer per device. For a moment that can still be the one about the playback before, for
     * example after a change of the bitrate. This playback's has the reasons from its URL. The only one the server adds
     * when it starts is the audio codec.
     */
    private fun TranscodingInfo.isFor(reasons: Set<String>): Boolean {
        val told = transcodeReasons.map { it.serialName }.toSet()
        return told == reasons || told == reasons + TranscodeReason.AUDIO_CODEC_NOT_SUPPORTED.serialName
    }

    private fun HttpUrl.transcodeReasons(): Set<String> =
        queryParameter("TranscodeReasons")
            .orEmpty()
            .split(',')
            .filter { it.isNotBlank() }
            .toSet()
}
