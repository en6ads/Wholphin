@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util

import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.extractor.DtsUtil
import timber.log.Timber
import java.nio.ByteBuffer

/**
 * Counts bitstreamed DTS-HD at the stream's sample rate.
 *
 * Media3's DefaultAudioSink counts each DTS-HD access unit as its core's samples (512 at the core's 48 kHz) but turns
 * that count into time at the stream's rate. At 96 or 192 kHz an access unit then counts as 1/2 or 1/4 of its length:
 * the sink reports an UnexpectedDiscontinuityException several times a second, and the playback position it reports
 * is capped at the time it thinks it has written.
 *
 * This multiplies the access-unit count by the stream's rate over the core's rate, so the sink's frame totals are at
 * the stream's rate. Other formats, and DTS-HD at the core's rate, pass through unchanged.
 */
internal class DtsHdFrameCountAudioSink(
    sink: AudioSink,
) : ForwardingAudioSink(sink) {
    /** The stream's sample rate when it is DTS-HD, otherwise [Format.NO_VALUE]. */
    private var dtsHdSampleRate = Format.NO_VALUE

    /** Each access unit counts as this many; 0 until the first DTS-HD access unit has been read. */
    private var accessUnitScale = 1

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        val format = audioSinkConfig.format
        val isDtsHd = format.sampleMimeType == MimeTypes.AUDIO_DTS_HD
        dtsHdSampleRate = if (isDtsHd) format.sampleRate else Format.NO_VALUE
        accessUnitScale = if (isDtsHd) 0 else 1
        super.configure(audioSinkConfig)
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        if (accessUnitScale == 0) {
            accessUnitScale = accessUnitScale(dtsHdSampleRate, buffer)
            if (accessUnitScale > 1) {
                Timber.i("DTS-HD at %d Hz: each access unit counts as %d", dtsHdSampleRate, accessUnitScale)
            }
        }
        return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount * accessUnitScale.coerceAtLeast(1))
    }

    companion object {
        /** Enough of a DTS core header for its sample rate, in any of its four word layouts. */
        private const val CORE_HEADER_BYTES = 16

        /**
         * The stream's sample rate over the core's, when [buffer] starts with a DTS core and the core's rate divides
         * the stream's. 1 when there is no core, its header can't be parsed or the rates don't divide; 0 when [buffer]
         * is too short to tell.
         * [buffer]'s position is not changed.
         */
        @VisibleForTesting
        internal fun accessUnitScale(
            streamSampleRate: Int,
            buffer: ByteBuffer,
        ): Int {
            if (buffer.remaining() < CORE_HEADER_BYTES) return 0
            val header = ByteArray(CORE_HEADER_BYTES) { buffer.get(buffer.position() + it) }
            if (DtsUtil.getFrameType(ByteBuffer.wrap(header).int) != DtsUtil.FRAME_TYPE_CORE) return 1
            // Only the sample rate of the parsed format is used
            val coreSampleRate =
                try {
                    DtsUtil
                        .parseDtsFormat(header, null, null, 0, MimeTypes.AUDIO_DTS_HD, null)
                        .sampleRate
                } catch (ex: IndexOutOfBoundsException) {
                    // Media3 looks up the channel arrangement without checking that it's one it knows
                    Timber.w(ex, "DTS core header can't be parsed")
                    return 1
                }
            val divides = coreSampleRate > 0 && streamSampleRate > coreSampleRate && streamSampleRate % coreSampleRate == 0
            return if (divides) streamSampleRate / coreSampleRate else 1
        }
    }
}
