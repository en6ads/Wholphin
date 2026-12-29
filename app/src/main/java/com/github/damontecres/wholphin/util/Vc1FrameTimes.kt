@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.ParsableNalUnitBitArray
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingExtractorsFactory
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.TrackOutput
import timber.log.Timber

/**
 * Gives VC-1 pictures from Matroska files their display times.
 *
 * Matroska stores VC-1 the way AVI did (V_MS/VFW/FOURCC), with each picture's decode time. media3 hands those on as
 * presentation times. With B pictures, every reference picture then comes out of the decoder with a time before the B
 * pictures shown ahead of it, a frame or more late, and the player drops it.
 *
 * A reference picture is shown when the next reference picture is decoded, and a B picture when it is decoded itself.
 * So a reference picture's time is held back until the next reference picture arrives. pannal's CoreELEC build for
 * Amlogic devices (`vc1_repair_timestamps`) uses the same rule, and checked it against the times on Blu-ray discs.
 *
 * A file can have display times already, and only a B picture tells: right after its reference picture, it has an earlier
 * time than that one if the times are display times, and a later one if they are decode times. Until then all times stay
 * as they are. If the first B picture comes late, the picture before the change stays on screen for one frame more.
 *
 * media3 does not report a frame rate for Matroska either. Without one, Amlogic's decoder measures it from the first
 * pictures it shows, and gets it wrong if the film starts with skipped pictures. It uses that rate to work out a time it
 * has lost, so a picture then comes out far too late every now and then, and the ones after it are dropped. The film's
 * own header has the frame rate.
 */
class Vc1FrameTimesExtractorsFactory(
    delegate: ExtractorsFactory,
) : ForwardingExtractorsFactory(delegate) {
    override fun createExtractors(): Array<Extractor> = wrap(super.createExtractors())

    override fun createExtractors(
        uri: Uri,
        responseHeaders: Map<String, List<String>>,
    ): Array<Extractor> = wrap(super.createExtractors(uri, responseHeaders))

    private fun wrap(extractors: Array<Extractor>): Array<Extractor> = Array(extractors.size) { Vc1FrameTimesExtractor(extractors[it]) }
}

private class Vc1FrameTimesExtractor(
    delegate: Extractor,
) : ForwardingExtractor(delegate) {
    private val tracks = mutableMapOf<Int, Vc1FrameTimesTrackOutput>()

    override fun init(output: ExtractorOutput) {
        super.init(
            object : ForwardingExtractorOutput(output) {
                override fun track(
                    id: Int,
                    type: Int,
                ): TrackOutput {
                    val track = super.track(id, type)
                    return if (type == C.TRACK_TYPE_VIDEO) Vc1FrameTimesTrackOutput(track).also { tracks[id] = it } else track
                }
            },
        )
    }

    override fun read(
        input: ExtractorInput,
        seekPosition: PositionHolder,
    ): Int {
        val result = super.read(input, seekPosition)
        if (result == Extractor.RESULT_END_OF_INPUT) tracks.values.forEach { it.endOfInput() }
        return result
    }

    override fun seek(
        position: Long,
        timeUs: Long,
    ) {
        tracks.values.forEach { it.seek() }
        super.seek(position, timeUs)
    }
}

/** Replaces the times of a VC-1 track from Matroska and adds its frame rate; every other track passes unchanged. */
internal class Vc1FrameTimesTrackOutput(
    output: TrackOutput,
) : ForwardingTrackOutput(output) {
    private enum class State {
        /** Not VC-1 from Matroska, or a file which has display times already. */
        OFF,

        /** Holding the last pictures, with their own times, until a B picture tells which times the file has. */
        CHECKING,

        ON,
    }

    private class Sample(
        val timeUs: Long,
        val flags: Int,
        val size: Int,
        /** Where its data ends, in [written] bytes. */
        val end: Long,
        val cryptoData: TrackOutput.CryptoData?,
        val reference: Boolean,
    )

    private var state = State.OFF
    private var interlaced = false

    /** The samples not passed on yet, in decode order. When [State.ON], only the first one is a reference picture. */
    private val held = ArrayDeque<Sample>()
    private var written = 0L

    /** The first bytes of the sample which is being written. */
    private val head = ByteArray(HEAD_SIZE)
    private var headSize = 0

    private var frameUs = DEFAULT_FRAME_US
    private var lastTimeUs = C.TIME_UNSET
    private var lastReference = false

    override fun format(format: Format) {
        releaseAll()
        val header =
            if (format.sampleMimeType == MimeTypes.VIDEO_VC1 && format.containerMimeType == MimeTypes.VIDEO_MATROSKA) {
                format.initializationData.firstOrNull()
            } else {
                null
            }
        val interlace = header?.let { vc1Interlace(it, it.size) }
        state = if (interlace == null) State.OFF else State.CHECKING
        interlaced = interlace ?: false
        val headerRate = if (format.frameRate == Format.NO_VALUE.toFloat()) header?.let { vc1FrameRate(it) } else null
        val output = if (headerRate == null) format else format.buildUpon().setFrameRate(headerRate).build()
        if (output.frameRate > 1f) frameUs = (C.MICROS_PER_SECOND / output.frameRate).toLong()
        super.format(output)
    }

    // The overloads without a sample data part would otherwise go straight to the output.
    override fun sampleData(
        input: DataReader,
        length: Int,
        allowEndOfInput: Boolean,
    ): Int = sampleData(input, length, allowEndOfInput, TrackOutput.SAMPLE_DATA_PART_MAIN)

    override fun sampleData(
        data: ParsableByteArray,
        length: Int,
    ) = sampleData(data, length, TrackOutput.SAMPLE_DATA_PART_MAIN)

    override fun sampleData(
        input: DataReader,
        length: Int,
        allowEndOfInput: Boolean,
        sampleDataPart: Int,
    ): Int {
        val source =
            if (state == State.OFF || headSize == HEAD_SIZE) {
                input
            } else {
                DataReader { buffer, offset, readLength ->
                    input.read(buffer, offset, readLength).also { if (it > 0) keepHead(buffer, offset, it) }
                }
            }
        val read = super.sampleData(source, length, allowEndOfInput, sampleDataPart)
        if (read > 0) written += read
        return read
    }

    override fun sampleData(
        data: ParsableByteArray,
        length: Int,
        sampleDataPart: Int,
    ) {
        if (state != State.OFF) keepHead(data.data, data.position, length)
        super.sampleData(data, length, sampleDataPart)
        written += length
    }

    private fun keepHead(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ) {
        val count = minOf(length, HEAD_SIZE - headSize)
        buffer.copyInto(head, headSize, offset, offset + count)
        headSize += count
    }

    override fun sampleMetadata(
        timeUs: Long,
        flags: Int,
        size: Int,
        offset: Int,
        cryptoData: TrackOutput.CryptoData?,
    ) {
        if (state == State.OFF) {
            super.sampleMetadata(timeUs, flags, size, offset, cryptoData)
            return
        }
        // A sequence header in front of a key frame replaces the one in the track's header.
        vc1Interlace(head, headSize)?.let { interlaced = it }
        val reference = isVc1ReferencePicture(head, headSize, interlaced)
        headSize = 0
        val step = if (lastTimeUs == C.TIME_UNSET) 0L else timeUs - lastTimeUs
        lastTimeUs = timeUs
        if (step in 1..MAX_FRAME_US) frameUs = step
        val decides = !reference && lastReference && step != 0L
        lastReference = reference
        val sample = Sample(timeUs, flags, size, written - offset, cryptoData, reference)

        if (state == State.CHECKING) {
            held += sample
            if (decides && step < 0) {
                Timber.i("VC-1: the file has display times, left as they are")
                state = State.OFF
                releaseAll()
            } else if (decides) {
                Timber.i("VC-1: the file has decode times, reference pictures get their display times")
                state = State.ON
                val checked = held.toList()
                held.clear()
                checked.forEach { add(it) }
            } else if (held.size == MAX_CHECKED) {
                held.removeFirst().let { pass(it, it.timeUs) }
            }
            return
        }
        add(sample)
    }

    private fun add(sample: Sample) {
        if (sample.reference) release(sample.timeUs)
        held += sample
        // Nothing to wait for: no reference picture came before this one, or a damaged stream has none after it.
        if (!held.first().reference || held.size == MAX_HELD) release(C.TIME_UNSET)
    }

    /** Passes on the held samples. [nextReferenceUs] is when the next reference picture is decoded, if there is one. */
    private fun release(nextReferenceUs: Long) {
        val last = held.lastOrNull() ?: return
        // Missing data between the two would leave the picture before it on screen: show this one at its usual time.
        val follows = nextReferenceUs != C.TIME_UNSET && nextReferenceUs - last.timeUs in 1..MAX_FRAME_US
        val referenceUs = if (follows) nextReferenceUs else last.timeUs + frameUs
        held.forEach { pass(it, if (it.reference) referenceUs else it.timeUs) }
        held.clear()
    }

    private fun releaseAll() {
        held.forEach { pass(it, it.timeUs) }
        held.clear()
    }

    private fun pass(
        sample: Sample,
        timeUs: Long,
    ) = super.sampleMetadata(timeUs, sample.flags, sample.size, (written - sample.end).toInt(), sample.cryptoData)

    fun endOfInput() {
        if (state == State.CHECKING) releaseAll() else release(C.TIME_UNSET)
    }

    fun seek() {
        held.clear()
        headSize = 0
        lastTimeUs = C.TIME_UNSET
    }

    private companion object {
        /** Room for the headers in front of a key frame. */
        const val HEAD_SIZE = 128

        /** The most pictures held while there is no B picture to tell, about a second. */
        const val MAX_CHECKED = 24

        /** VC-1 allows 7 B pictures between reference pictures. */
        const val MAX_HELD = 16

        const val DEFAULT_FRAME_US = 41_708L

        /** A longer step between two pictures means missing data. */
        const val MAX_FRAME_US = 250_000L
    }
}

private const val SEQUENCE_HEADER = 0x0F
private const val FRAME = 0x0D
private const val ZERO: Byte = 0
private const val ONE: Byte = 1
private const val ADVANCED_PROFILE = 3

/** From PROFILE to PSF, the fields every sequence header has. */
private const val SEQUENCE_BITS = 46

/** The position after the start code 00 00 01 [type], or -1. */
private fun findVc1Unit(
    data: ByteArray,
    size: Int,
    type: Int,
): Int {
    for (i in 0..size - 4) {
        if (data[i] == 0.toByte() && data[i + 1] == 0.toByte() && data[i + 2] == 1.toByte() && data[i + 3] == type.toByte()) {
            return i + 4
        }
    }
    return -1
}

/** Whether the first [size] bytes of [data] have an Advanced Profile sequence header which allows interlaced pictures. */
internal fun vc1Interlace(
    data: ByteArray,
    size: Int,
): Boolean? {
    val start = findVc1Unit(data, size, SEQUENCE_HEADER)
    // PROFILE is 3. INTERLACE is bit 41, after PROFILE(2) LEVEL(3) COLORDIFF_FORMAT(2) FRMRTQ_POSTPROC(3)
    // BITRTQ_POSTPROC(5) POSTPROCFLAG(1) MAX_CODED_WIDTH(12) MAX_CODED_HEIGHT(12) PULLDOWN(1).
    if (start < 0 || start + 6 > size || data[start].toInt() and 0xC0 != 0xC0) return null
    // An emulation prevention byte could only come before that bit in a picture up to 32 pixels wide or 2 high.
    return data[start + 5].toInt() and 0x40 != 0
}

/** The frame rate in the Advanced Profile sequence header in [data], if it has one. */
internal fun vc1FrameRate(data: ByteArray): Float? {
    val start = findVc1Unit(data, data.size, SEQUENCE_HEADER)
    if (start < 0) return null
    val end = (start..data.size - 3).firstOrNull { data[it] == ZERO && data[it + 1] == ZERO && data[it + 2] == ONE } ?: data.size
    val bits = ParsableNalUnitBitArray(data, start, end)
    if (!bits.canReadBits(SEQUENCE_BITS + 1) || bits.readBits(2) != ADVANCED_PROFILE) return null
    bits.skipBits(SEQUENCE_BITS - 2)
    // DISPLAY_EXT, then DISP_HORIZ_SIZE(14) DISP_VERT_SIZE(14) ASPECT_RATIO_FLAG(1)
    if (!bits.readBit() || !bits.canReadBits(29)) return null
    bits.skipBits(28)
    if (bits.readBit()) {
        // ASPECT_RATIO 15 has its own ASPECT_HORIZ_SIZE(8) and ASPECT_VERT_SIZE(8)
        if (!bits.canReadBits(4)) return null
        if (bits.readBits(4) == 15) {
            if (!bits.canReadBits(16)) return null
            bits.skipBits(16)
        }
    }
    // FRAMERATE_FLAG FRAMERATEIND
    if (!bits.canReadBits(14) || !bits.readBit()) return null
    val rate =
        if (bits.readBit()) {
            // FRAMERATEEXP(16), in steps of 1/32
            if (!bits.canReadBits(16)) return null
            (bits.readBits(16) + 1) / 32f
        } else {
            // FRAMERATENR(8) FRAMERATEDR(4)
            val numerator =
                when (bits.readBits(8)) {
                    1 -> 24_000
                    2 -> 25_000
                    3 -> 30_000
                    4 -> 50_000
                    5 -> 60_000
                    6 -> 48_000
                    7 -> 72_000
                    else -> return null
                }
            when (bits.readBits(4)) {
                1 -> numerator / 1000f
                2 -> numerator / 1001f
                else -> return null
            }
        }
    return rate.takeIf { it in 1f..120f }
}

/**
 * Whether other pictures are predicted from the picture which starts in the first [size] bytes of [data]: I, P and
 * skipped pictures are reference pictures, B and BI are not. A picture without a readable header counts as one.
 */
internal fun isVc1ReferencePicture(
    data: ByteArray,
    size: Int,
    interlaced: Boolean,
): Boolean {
    val framed = size >= 3 && data[0] == 0.toByte() && data[1] == 0.toByte() && data[2] == 1.toByte()
    val start = if (framed) findVc1Unit(data, size, FRAME) else 0
    if (start < 0 || start >= size) return true
    var bits = data[start].toInt() and 0xFF
    if (interlaced) {
        // FCM: 0 is a progressive picture, 10 an interlaced frame, 11 two fields.
        bits =
            when {
                bits and 0x80 == 0 -> bits shl 1

                bits and 0x40 == 0 -> bits shl 2

                // FPTYPE has the types of both fields: 0 to 3 are I and P, 4 to 7 are B and BI.
                else -> return bits and 0x20 == 0
            }
    }
    // PTYPE: 0 is P, 10 is B, 110 is I, 1110 is BI, 1111 is skipped.
    return bits and 0xC0 != 0x80 && bits and 0xF0 != 0xE0
}
