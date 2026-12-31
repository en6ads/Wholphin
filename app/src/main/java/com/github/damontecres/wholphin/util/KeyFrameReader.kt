// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import java.io.Closeable
import java.io.EOFException
import java.io.IOException

/**
 * Reads single key frames of a video file, with a request of its own for each, and nothing between them.
 * Blocking, for one thread. Interrupting the thread stops it.
 */
@OptIn(UnstableApi::class)
internal class KeyFrameReader(
    private val dataSource: DataSource,
    private val uri: Uri,
    private val extractors: ExtractorsFactory,
    private val largestFrame: Int = 16 shl 20,
) : Closeable {
    private var extractor: Extractor? = null
    private var input: ExtractorInput? = null
    private var tracksEnded = false
    private var seekMap: SeekMap? = null
    private var video: VideoOutput? = null

    /** The first video track, or null if this is no file to jump around in. */
    fun open(): Format? {
        val candidates = extractors.createExtractors(uri, emptyMap())
        openAt(0)
        val found =
            candidates.firstOrNull {
                val start = checkNotNull(input)
                try {
                    it.sniff(start)
                } catch (_: EOFException) {
                    false
                } finally {
                    start.resetPeekPosition()
                }
            } ?: return null
        found.init(output)
        extractor = found
        readUntil { tracksEnded && seekMap != null && (video == null || video?.format != null) }
        return video?.format?.takeIf { seekMap?.isSeekable == true }
    }

    val durationUs get() = seekMap?.durationUs ?: C.TIME_UNSET

    /**
     * The key frame at [timeUs] or one shortly before it, as a complete access unit. In Matroska it is the first one of the
     * cluster that the index names, and a cluster lasts a few seconds.
     */
    fun read(timeUs: Long): ByteArray? {
        val target = checkNotNull(seekMap).getSeekPoints(timeUs).first
        val track = checkNotNull(video)
        track.start()
        openAt(target.position)
        checkNotNull(extractor).seek(target.position, target.timeUs)
        readUntil { track.frame != null }
        return track.frame
    }

    override fun close() {
        input = null
        dataSource.close()
        extractor?.release()
        extractor = null
    }

    private fun openAt(position: Long) {
        input = null
        dataSource.close()
        val length = dataSource.open(DataSpec(uri, position, C.LENGTH_UNSET.toLong()))
        input = DefaultExtractorInput(dataSource, position, if (length == C.LENGTH_UNSET.toLong()) length else position + length)
    }

    private fun readUntil(done: () -> Boolean) {
        val next = PositionHolder()
        while (!done()) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            when (checkNotNull(extractor).read(checkNotNull(input), next)) {
                Extractor.RESULT_SEEK -> openAt(next.position)
                Extractor.RESULT_END_OF_INPUT -> return
            }
        }
    }

    private val output =
        object : ExtractorOutput {
            override fun track(
                id: Int,
                type: Int,
            ): TrackOutput =
                if (type == C.TRACK_TYPE_VIDEO && video == null) {
                    VideoOutput().also { video = it }
                } else {
                    DiscardingTrackOutput()
                }

            override fun endTracks() {
                tracksEnded = true
            }

            override fun seekMap(map: SeekMap) {
                seekMap = map
            }
        }

    /** Keeps the first key frame after [start]. */
    private inner class VideoOutput : TrackOutput {
        var format: Format? = null
        var frame: ByteArray? = null
            private set
        private var wanted = false
        private var data = ByteArray(0)
        private var size = 0

        fun start() {
            frame = null
            size = 0
            wanted = true
        }

        override fun format(format: Format) {
            this.format = format
        }

        private fun room(length: Int) {
            if (length > largestFrame - size) throw IOException("Video frame too large")
            if (size + length > data.size) data = data.copyOf(minOf(largestFrame, maxOf(size + length, 2 * data.size)))
        }

        override fun sampleData(
            input: DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            sampleDataPart: Int,
        ): Int {
            room(length)
            val read = input.read(data, size, length)
            if (read == C.RESULT_END_OF_INPUT) {
                if (allowEndOfInput) return read
                throw EOFException()
            }
            if (wanted && sampleDataPart == TrackOutput.SAMPLE_DATA_PART_MAIN) size += read
            return read
        }

        override fun sampleData(
            data: ParsableByteArray,
            length: Int,
            sampleDataPart: Int,
        ) {
            if (wanted && sampleDataPart == TrackOutput.SAMPLE_DATA_PART_MAIN) {
                room(length)
                data.readBytes(this.data, size, length)
                size += length
            } else {
                data.skipBytes(length)
            }
        }

        // Matroska and MP4 write one frame at a time, so all that has come in belongs to this one (offset is 0).
        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?,
        ) {
            if (wanted && flags and C.BUFFER_FLAG_KEY_FRAME != 0 && offset == 0 && cryptoData == null) {
                frame = data.copyOf(this.size)
                wanted = false
            }
            this.size = 0
        }
    }

    companion object {
        fun canRead(format: Format) =
            format.sampleMimeType == MimeTypes.VIDEO_H265 || format.sampleMimeType == MimeTypes.VIDEO_AV1 ||
                format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION

        /** The parameter sets, or AV1's sequence header. For AV1, containers put four bytes of their own before it ("av1C"). */
        fun header(format: Format): ByteArray {
            val data = format.initializationData.fold(ByteArray(0)) { all, part -> all + part }
            if (format.sampleMimeType != MimeTypes.VIDEO_AV1) return data
            return data.copyOfRange(minOf(AV1_CONFIG_BYTES, data.size), data.size)
        }

        private const val AV1_CONFIG_BYTES = 4
    }
}
