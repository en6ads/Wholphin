// SPDX-License-Identifier: GPL-2.0-or-later
@file:OptIn(UnstableApi::class)

package com.github.damontecres.wholphin.util.omniphony

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import timber.log.Timber
import java.nio.ByteBuffer

class OmniphonyDecoderException(
    message: String,
    cause: Throwable? = null,
) : DecoderException(message, cause)

/**
 * Decodes TrueHD, E-AC-3 (Atmos or not) and DTS (DTS-HD, DTS:X, Auro-3D) with Omniphony's decoder bridges and renders
 * them binaurally for headphones, to stereo float PCM: objects and heights by position, not mixed down.
 */
@Suppress("UNCHECKED_CAST") // SimpleDecoder fills the buffer arrays itself (createInputBuffer, createOutputBuffer)
class OmniphonyDecoder(
    format: Format,
    private val codec: String,
    files: OmniphonyOutput.Files,
) : SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, OmniphonyDecoderException>(
        arrayOfNulls<DecoderInputBuffer>(BUFFERS) as Array<DecoderInputBuffer>,
        arrayOfNulls<SimpleDecoderOutputBuffer>(BUFFERS) as Array<SimpleDecoderOutputBuffer>,
    ) {
    val sampleRate = format.sampleRate.takeIf { it > 0 } ?: DEFAULT_SAMPLE_RATE
    val channelCount: Int
    private var handle: Long
    private val result = LongArray(2)
    private var outputBytes = INITIAL_OUTPUT_BYTES
    private var described = false

    init {
        setInitialInputBufferSize(format.maxInputSize.takeIf { it > 0 } ?: INITIAL_INPUT_BYTES)
        handle =
            OmniphonyNative.nativeCreate(
                OmniphonyNative.bridgeFor(codec),
                codec,
                sampleRate,
                files.config,
                files.layout,
            )
        if (handle == 0L) {
            throw OmniphonyDecoderException("Omniphony could not start a $codec session")
        }
        // As T5: TrueHD and E-AC-3 decode on a thread of their own, beside the render, on another core. The
        // audio then comes back from a later call, with the pts of the packet it came from.
        if (codec == "truehd" || codec == "eac3") {
            val status = OmniphonyNative.nativeSetOption(handle, "decode_thread", "on")
            if (status != 0) Timber.w("Omniphony: no decode thread (%d)", status)
        }
        channelCount = OmniphonyNative.nativeChannelCount(handle)
        Timber.i("Omniphony: %s %d Hz -> %d ch binaural, %s", codec, sampleRate, channelCount, files.config)
    }

    override fun getName() = "omniphony-${OmniphonyNative.version}"

    override fun createInputBuffer() = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT)

    override fun createOutputBuffer() = SimpleDecoderOutputBuffer { releaseOutputBuffer(it) }

    override fun createUnexpectedDecodeException(error: Throwable) = OmniphonyDecoderException("Unexpected decode error", error)

    override fun decode(
        inputBuffer: DecoderInputBuffer,
        outputBuffer: SimpleDecoderOutputBuffer,
        reset: Boolean,
    ): OmniphonyDecoderException? {
        if (reset) OmniphonyNative.nativeReset(handle)
        val input = inputBuffer.data ?: return null
        var output: ByteBuffer
        while (true) {
            output = outputBuffer.init(inputBuffer.timeUs, outputBytes)
            val status =
                OmniphonyNative.nativeProcess(
                    handle,
                    input,
                    input.position(),
                    input.remaining(),
                    inputBuffer.timeUs,
                    output,
                    result,
                )
            when {
                status > 0 -> outputBytes *= 2

                // too small: the engine keeps the audio for the retry
                status < 0 -> return OmniphonyDecoderException("Omniphony could not render a packet ($status)")

                else -> break
            }
        }

        val frames = result[0].toInt()
        if (frames == 0) {
            outputBuffer.shouldBeSkipped = true // nothing yet (start-up, or the decode thread's first packet)
            return null
        }
        output.position(0)
        output.limit(frames * channelCount * Float.SIZE_BYTES)
        // The audio carries its packet's time, less the engine's own delay; just after a reset that can read as no
        // delay at all, so anything over a second counts as none.
        val latency = OmniphonyNative.nativeLatencySamples(handle).takeIf { it <= sampleRate } ?: 0L
        outputBuffer.timeUs = result[1] - latency * MICROS_PER_SECOND / sampleRate
        if (!described) {
            described = true
            Timber.i("Omniphony: %s", OmniphonyNative.nativeDescribe(handle))
        }
        return null
    }

    override fun release() {
        super.release()
        if (handle != 0L) OmniphonyNative.nativeDestroy(handle)
        handle = 0L
    }

    companion object {
        private const val BUFFERS = 16
        private const val DEFAULT_SAMPLE_RATE = 48_000
        private const val INITIAL_INPUT_BYTES = 128 * 1024 // a TrueHD sample is 16 access units together
        private const val INITIAL_OUTPUT_BYTES = 64 * 1024
        private const val MICROS_PER_SECOND = 1_000_000L

        /**
         * Omniphony's codec name for a track the bridges decode, or null: the formats that can carry objects or
         * heights, as T5 routes them. AC-3 carries neither, so it is decoded as before and rendered as PCM
         * ([OmniphonyPcmSink]). Matroska names every DTS track A_DTS, so DTS-HD MA (DTS:X, Auro-3D) and
         * core alike go to the DTS bridge, which decodes both.
         */
        fun codecFor(mimeType: String?): String? =
            when (mimeType) {
                MimeTypes.AUDIO_TRUEHD -> "truehd"
                MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "eac3"
                MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD -> "dts"
                else -> null
            }
    }
}
