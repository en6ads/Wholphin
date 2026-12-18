package com.github.damontecres.wholphin.util

import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import timber.log.Timber

/**
 * Leaves FLAC to Media3's FFmpeg extension, so that 24-bit FLAC keeps all its bits.
 *
 * Android 9's FLAC decoder (OMX.google.flac.decoder) writes 16-bit samples: it drops the lowest 8 bits of 24-bit FLAC.
 * Asked for float, Android converts those 16-bit samples, so the output looks like more than it is. FFmpeg's decoder
 * has all 24 bits in its float output.
 */
@OptIn(UnstableApi::class)
internal class LosslessFlacCodecSelector(
    private val delegate: MediaCodecSelector,
) : MediaCodecSelector {
    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean,
    ): List<MediaCodecInfo> =
        if (mimeType == MimeTypes.AUDIO_FLAC) {
            emptyList()
        } else {
            delegate.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
        }
}

/**
 * Whether the FFmpeg extension is in this build and decodes [mimeType]. Looked up by name: a build may have no FFmpeg
 * extension.
 */
internal fun ffmpegDecodes(mimeType: String): Boolean =
    try {
        Class
            .forName("androidx.media3.decoder.ffmpeg.FfmpegLibrary")
            .getMethod("supportsFormat", String::class.java)
            .invoke(null, mimeType) == true
    } catch (e: ReflectiveOperationException) {
        Timber.i("FFmpeg extension: not in this build (%s)", e.javaClass.simpleName)
        false
    } catch (e: LinkageError) {
        Timber.w(e, "FFmpeg extension: its library did not load")
        false
    }
