// SPDX-License-Identifier: GPL-2.0-or-later
@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer

open class FireTvVideoRenderer(
    builder: MediaCodecVideoRenderer.Builder,
    private val nativeFel: Boolean,
) : MediaCodecVideoRenderer(builder) {
    // A decoder lease describes exactly one SPS and must end before another starts.
    override fun canReuseCodec(
        codecInfo: MediaCodecInfo,
        oldFormat: Format,
        newFormat: Format,
        isStarted: Boolean,
    ): DecoderReuseEvaluation =
        if ((FireTvChroma.eligible(oldFormat) || FireTvChroma.eligible(newFormat)) &&
            (
                oldFormat.initializationData.isEmpty() || !oldFormat.initializationDataEquals(newFormat) ||
                    oldFormat.width != newFormat.width || oldFormat.height != newFormat.height ||
                    oldFormat.sampleMimeType != newFormat.sampleMimeType || oldFormat.codecs != newFormat.codecs
            )
        ) {
            DecoderReuseEvaluation(
                codecInfo.name,
                oldFormat,
                newFormat,
                DecoderReuseEvaluation.REUSE_RESULT_NO,
                DecoderReuseEvaluation.DISCARD_REASON_INITIALIZATION_DATA_CHANGED,
            )
        } else {
            super.canReuseCodec(codecInfo, oldFormat, newFormat, isStarted)
        }

    // Switching from a placeholder to the display can stall the Cube's DV decoder
    // before its first frame (#7). Let Media3 wait for the display surface instead.
    override fun shouldUsePlaceholderSurface(codecInfo: MediaCodecInfo): Boolean =
        if (nativeFel && codecInfo.name == "OMX.amlogic.dolby-vision.dvhe.decoder") {
            false
        } else {
            super.shouldUsePlaceholderSurface(codecInfo)
        }
}
