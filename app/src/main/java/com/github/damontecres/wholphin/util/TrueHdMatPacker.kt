/*
 *  Copyright (C) 2024 Team Kodi
 *  Copyright (C) 2010-2018 Team Kodi
 *  Copyright (C) 2010-2021 Hendrik Leppkes
 *
 *  SPDX-License-Identifier: GPL-2.0-or-later
 *
 *  A Kotlin port of Kodi's TrueHD MAT packer (xbmc/cores/AudioEngine/Utils/PackerMAT.cpp, Kodi Piers,
 *  including the seamless-branch handling of xbmc/xbmc pull request 28541 by SamuriHL) and of the TrueHD
 *  case of CAEPackIEC61937 (xbmc/cores/AudioEngine/Utils/AEPackIEC61937.cpp, Copyright (C) 2010-2018
 *  Team Kodi).
 *  The seamless-branch handling (output-timing discontinuity detection and padding carry-forward) is
 *  derived from the TrueHD MAT packer in LAV Filters by Hendrik Leppkes (Nevcairiel),
 *  decoder/LAVAudio/BitstreamMAT.cpp.
 */

package com.github.damontecres.wholphin.util

/**
 * Packs TrueHD access units into MAT frames, each sent as one IEC 61937 burst of [BURST_SIZE] bytes:
 * 20 ms of an 8-channel 16-bit stream at 192 kHz (176.4 kHz for the 44.1 kHz family).
 *
 * Feed one access unit at a time to [pack]; take finished bursts with [nextBurst]. At the end of the stream,
 * [finish] queues the frame still being filled. Not thread-safe.
 */
internal class TrueHdMatPacker(
    private val log: (String) -> Unit = {},
) {
    private class State {
        var init = false // differentiates the first header
        var ratebits = 0 // 0: 48 kHz, 1: 96 kHz, 2: 192 kHz, 8: 44.1 kHz, 9: 88.2 kHz, 10: 176.4 kHz

        // Output timing from the major sync's restart header, or advanced by one frame per access unit.
        // It jumps at a seamless branch point.
        var outputTiming = 0 // uint16
        var outputTimingValid = false

        var prevFrametime = 0 // uint16, input timing of the previous access unit
        var prevFrametimeValid = false
        var matFramesize = 0L // bytes of the current access unit in MAT frames
        var prevMatFramesize = 0L
        var padding = 0L // padding bytes still to write

        // Frame-time to output-time offset, to size the padding carried forward at the next branch point
        var nOutputTimeOffset = 0
    }

    private enum class Type { PADDING, DATA }

    private var state = State()
    private var buffer = ByteArray(0)
    private var bufferCount = 0
    private val outputQueue = ArrayDeque<ByteArray>()

    // Source of the DATA being written, as (array, offset): Kodi passes a pointer
    private var source: ByteArray = buffer
    private var sourceOffset = 0

    /** Drops all state and queued bursts, as after a seek or flush. */
    fun reset() {
        state = State()
        buffer = ByteArray(0)
        bufferCount = 0
        outputQueue.clear()
    }

    /**
     * Ends the stream. A frame only fills as access units arrive, so the last ones would never play: pad the frame
     * being filled, with its middle and end markers, and queue it. Returns whether a burst was queued; none if no
     * frame was in progress. Whatever is packed next starts a new stream, at a major sync.
     */
    fun finish(): Boolean {
        val queued = bufferCount > 0
        if (queued) {
            fillDataBuffer(MAT_BUFFER_LIMIT - bufferCount, Type.PADDING)
            flushPacket()
        }
        state = State()
        buffer = ByteArray(0)
        bufferCount = 0
        return queued
    }

    /** Whether a finished burst is waiting in [nextBurst]. */
    fun hasBurst(): Boolean = outputQueue.isNotEmpty()

    /** The next finished IEC 61937 burst, [BURST_SIZE] bytes in the byte order AudioTrack expects, or null. */
    fun nextBurst(): ByteArray? = outputQueue.removeFirstOrNull()?.let(::toIec61937)

    /**
     * Packs one TrueHD access unit of [size] bytes at [offset] in [data].
     * Returns whether a finished burst is waiting, as CPackerMAT::PackTrueHD.
     */
    fun pack(
        data: ByteArray,
        offset: Int,
        size: Int,
    ): Boolean {
        // discard too small packets (cannot be valid)
        if (size < 10) return false

        val isMajorSync = readInt(data, offset + 4) == FORMAT_MAJOR_SYNC
        var info = MajorSyncInfo.INVALID
        if (isMajorSync) {
            info = parseMajorSync(data, offset, size)
            // Fall back to master's ratebits read when the full header parse fails
            state.ratebits = if (info.valid) info.ratebits else (data[offset + 8].toInt() and 0xff) shr 4
        } else if (!state.prevFrametimeValid) {
            // only start streaming on a major sync frame
            return false
        }

        val frameTime = readShort(data, offset + 2)
        var spaceSize = 0L
        val frameSamples = (40 shl (state.ratebits and 7)) and 0xffff
        val bytesPerSample = 64 shr (state.ratebits and 7)

        state.outputTiming = (state.outputTiming + frameSamples) and 0xffff

        if (info.outputTimingPresent) {
            if (state.outputTimingValid && info.outputTiming != state.outputTiming) {
                log(
                    "detected stream discontinuity (seamless branch), expected outputTiming=${state.outputTiming}, " +
                        "actual=${info.outputTiming}",
                )
                // Reset frame timing state and use default padding; prevMatFramesize is kept.
                state.prevFrametimeValid = false
                // Standard padding for one MAT slot: 2560 bytes at every rate
                spaceSize = (frameSamples * bytesPerSample).toLong()

                // Carry the padding forward from the output time offset. The output timing is always one
                // frame ahead for buffering reasons, so deduct one frame worth.
                var prevOutput = ((info.outputTiming - frameSamples) and 0xffff).toLong()
                if (prevOutput < frameTime) prevOutput += 0x10000L // the 16-bit counter wrapped
                val currentFrameOutputOffset = (prevOutput - frameTime).toInt()
                // The previous offset should never be smaller than the incoming one, or we lack the space
                if (state.nOutputTimeOffset >= currentFrameOutputOffset) {
                    state.padding += ((state.nOutputTimeOffset - currentFrameOutputOffset) * bytesPerSample).toLong()
                }
                log(
                    "carrying forward ${state.padding} padding (offset ${state.nOutputTimeOffset} - " +
                        "$currentFrameOutputOffset)",
                )
            }
            state.outputTiming = info.outputTiming
            state.outputTimingValid = true
        }

        // compute final padded size for the previous frame, if any
        if (state.prevFrametimeValid) {
            spaceSize = (((frameTime - state.prevFrametime) and 0xffff) * bytesPerSample).toLong()
        }
        // if for some reason the spaceSize fails, align the actual frame size
        if (spaceSize < state.prevMatFramesize) {
            spaceSize = align(state.prevMatFramesize, bytesPerSample.toLong())
        }
        state.padding += spaceSize - state.prevMatFramesize

        // Seek/corruption safety net: a wild frame-time jump would otherwise emit a huge number of MAT frames
        if (state.padding > MAT_BUFFER_SIZE * 5) {
            log("seek detected, re-initializing MAT packer state")
            state = State().apply { init = true }
            buffer = ByteArray(0)
            bufferCount = 0
            return false
        }

        // Record the offset of frame time to output time, used at the next discontinuity
        if (state.outputTimingValid) {
            var prevOutput = ((state.outputTiming - frameSamples) and 0xffff).toLong()
            if (prevOutput < frameTime) prevOutput += 0x10000L
            state.nOutputTimeOffset = (prevOutput - frameTime).toInt()
        }

        state.prevFrametime = frameTime
        state.prevFrametimeValid = true

        // Write the MAT header into the fresh buffer
        if (bufferCount == 0) {
            writeHeader()
            // initial header: the IEC burst header is not part of the first frame, but the MAT start code is
            if (!state.init) {
                state.init = true
                state.matFramesize = MAT_START_CODE.size.toLong()
            }
        }

        // write padding of the previous frame (if any)
        while (state.padding > 0) {
            writePadding()
            // Buffer is full, submit it
            if (bufferCount == MAT_BUFFER_SIZE) {
                flushPacket()
                writeHeader()
            }
        }

        // write actual audio data to the buffer
        source = data
        sourceOffset = offset
        var remaining = fillDataBuffer(size, Type.DATA)

        // not all data could be written, or the buffer is full
        if (remaining != 0 || bufferCount == MAT_BUFFER_SIZE) {
            flushPacket()
            if (remaining != 0) {
                writeHeader()
                source = data
                sourceOffset = offset + (size - remaining)
                remaining = fillDataBuffer(remaining, Type.DATA)
            }
        }

        // store the size of the current access unit, so we can add padding later
        state.prevMatFramesize = state.matFramesize
        state.matFramesize = 0
        return outputQueue.isNotEmpty()
    }

    private fun writeHeader() {
        buffer = ByteArray(MAT_BUFFER_SIZE)
        // reserve size for the IEC header and the MAT start code
        val size = (BURST_HEADER_SIZE + MAT_START_CODE.size).toLong()
        MAT_START_CODE.copyInto(buffer, BURST_HEADER_SIZE)
        bufferCount = size.toInt()

        // unless the start code falls into the padding, it's considered part of the current MAT frame
        state.matFramesize += size

        // The MAT metadata counts as padding, if we're scheduled to write any
        if (state.padding > 0) {
            if (state.padding > size) {
                state.padding -= size
                state.matFramesize = 0
            } else {
                state.matFramesize = size - state.padding
                state.padding = 0
            }
        }
    }

    private fun writePadding() {
        if (state.padding == 0L) return
        // padding writes no data, the buffer is already zeroed: only counts/skips bytes
        val remaining = fillDataBuffer(state.padding.toInt(), Type.PADDING)
        if (remaining >= 0) {
            // not all padding could be written to the buffer, write it later
            state.padding = remaining.toLong()
            state.matFramesize = 0
        } else {
            // more padding than requested was written, eg. a MAT middle/end marker
            state.padding = 0
            state.matFramesize = (-remaining).toLong()
        }
    }

    private fun appendData(
        size: Int,
        type: Type,
    ) {
        if (type == Type.DATA) {
            source.copyInto(buffer, bufferCount, sourceOffset, sourceOffset + size)
            sourceOffset += size
        }
        state.matFramesize += size
        bufferCount += size
    }

    private fun appendCode(code: ByteArray) {
        val savedSource = source
        val savedOffset = sourceOffset
        source = code
        sourceOffset = 0
        appendData(code.size, Type.DATA)
        source = savedSource
        sourceOffset = savedOffset
    }

    private fun fillDataBuffer(
        size: Int,
        type: Type,
    ): Int {
        if (bufferCount >= MAT_BUFFER_LIMIT) return size

        var remaining = size

        // Write the MAT middle marker, if needed. It always sits at the same spot; any audio data is split.
        // While writing padding, the marker counts as padding.
        if (bufferCount <= MAT_POS_MIDDLE && bufferCount + size > MAT_POS_MIDDLE) {
            val bytesBefore = MAT_POS_MIDDLE - bufferCount
            appendData(bytesBefore, type)
            remaining -= bytesBefore

            appendCode(MAT_MIDDLE_CODE)
            if (type == Type.PADDING) remaining -= MAT_MIDDLE_CODE.size

            // write remaining data after the MAT marker
            if (remaining > 0) remaining = fillDataBuffer(remaining, type)
            return remaining
        }

        // not enough room in the buffer to write all the data: write as much as we can and add the MAT footer
        if (bufferCount + size >= MAT_BUFFER_LIMIT) {
            val bytesBefore = MAT_BUFFER_LIMIT - bufferCount
            appendData(bytesBefore, type)
            remaining -= bytesBefore

            appendCode(MAT_END_CODE)
            // MAT markers don't displace padding, so reduce the amount of padding
            if (type == Type.PADDING) remaining -= MAT_END_CODE.size
            // any remaining data will be written in future calls
            return remaining
        }

        appendData(size, type)
        return 0
    }

    private fun flushPacket() {
        if (bufferCount == 0) return
        outputQueue.addLast(buffer)
        buffer = ByteArray(0)
        bufferCount = 0
    }

    private class MajorSyncInfo(
        val ratebits: Int,
        val outputTiming: Int,
        val outputTimingPresent: Boolean,
        val valid: Boolean,
    ) {
        companion object {
            val INVALID = MajorSyncInfo(0, 0, false, false)
        }
    }

    /** Kodi's CBitstreamReader: reads past the end return 0. */
    private class BitReader(
        private val data: ByteArray,
        private val start: Int,
        private val length: Int,
    ) {
        private var pos = 0L // bits from start

        fun skip(bits: Int) {
            pos += bits
        }

        fun read(bits: Int): Int {
            val byteOffset = (pos shr 3).toInt()
            val bitOffset = (pos and 7).toInt()
            pos += bits
            val bytes = (bitOffset + bits + 7) / 8
            if (byteOffset.toLong() + bytes > length) return 0
            var value = 0L
            for (i in 0 until bytes) value = (value shl 8) or (data[start + byteOffset + i].toLong() and 0xff)
            return ((value shr (bytes * 8 - bits - bitOffset)) and ((1L shl bits) - 1)).toInt()
        }
    }

    /** ParseTrueHDMajorSyncHeaders: the rate bits and, with a restart header, the output timing. */
    private fun parseMajorSync(
        p: ByteArray,
        offset: Int,
        size: Int,
    ): MajorSyncInfo {
        if (size < 32) return MajorSyncInfo.INVALID
        // parse major sync and look for a restart header
        var majorSyncSize = 28
        if (p[offset + 29].toInt() and 1 != 0) {
            val extensionSize = (p[offset + 30].toInt() and 0xff) shr 4
            majorSyncSize += 2 + extensionSize * 2
        }
        if (majorSyncSize > size) return MajorSyncInfo.INVALID

        val bs = BitReader(p, offset + 4, size - 4)
        bs.skip(32) // format_sync
        val ratebits = bs.read(4)
        // channel types and assignments, signature, flags, reserved, variable_rate, peak_data_rate
        bs.skip(1 + 1 + 2 + 2 + 2 + 5 + 2 + 13 + 16 + 16 + 16 + 1 + 15)
        val substreams = bs.read(4)
        bs.skip(4 + (majorSyncSize - 17) * 8)

        // substream directory
        for (i in 0 until substreams) {
            val extraSubstreamWord = bs.read(1)
            bs.skip(15) // restart_nonexistent, crc_present, reserved, substream_end_ptr
            if (extraSubstreamWord != 0) bs.skip(16) // drc_gain_update, drc_time_update, reserved
        }

        // substream segments: the first substream's restart header only, as Kodi and LAV Filters
        var outputTiming = 0
        var outputTimingPresent = false
        if (substreams > 0 && bs.read(1) != 0 && bs.read(1) != 0) { // block_header_exists, restart_header_exists
            bs.skip(14) // restart_sync_word
            outputTiming = bs.read(16)
            outputTimingPresent = true
        }
        return MajorSyncInfo(ratebits, outputTiming, outputTimingPresent, true)
    }

    companion object {
        const val BURST_SIZE = 61440
        private const val FORMAT_MAJOR_SYNC = 0xf8726fba.toInt()
        private const val BURST_HEADER_SIZE = 8
        private const val MAT_BUFFER_SIZE = 61440
        private const val MAT_BUFFER_LIMIT = MAT_BUFFER_SIZE - 24 // MAT end code size
        private const val MAT_POS_MIDDLE = 30708 + BURST_HEADER_SIZE // middle point + IEC header in front

        // IEC 61937 burst: Pa, Pb, Pc (data type 0x16, MAT), Pd (length) as little-endian 16-bit words
        private const val IEC61937_PREAMBLE1 = 0xF872
        private const val IEC61937_PREAMBLE2 = 0x4E1F
        private const val IEC61937_TYPE_TRUEHD = 0x16
        private const val IEC61937_TRUEHD_LENGTH = 61424

        private val MAT_START_CODE =
            bytes(
                0x07,
                0x9E,
                0x00,
                0x03,
                0x84,
                0x01,
                0x01,
                0x01,
                0x80,
                0x00,
                0x56,
                0xA5,
                0x3B,
                0xF4,
                0x81,
                0x83,
                0x49,
                0x80,
                0x77,
                0xE0,
            )
        private val MAT_MIDDLE_CODE = bytes(0xC3, 0xC1, 0x42, 0x49, 0x3B, 0xFA, 0x82, 0x83, 0x49, 0x80, 0x77, 0xE0)
        private val MAT_END_CODE =
            bytes(
                0xC3,
                0xC2,
                0xC0,
                0xC4,
                0x00,
                0x00,
                0x00,
                0x00,
                0x00,
                0x00,
                0x00,
                0x00,
                0x00,
                0x00,
                0x97,
                0x11,
                0x00,
                0x00,
                0x00,
                0x00,
                0x00,
                0x00,
                0x00,
                0x00,
            )

        private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

        private fun readInt(
            b: ByteArray,
            i: Int,
        ) = (b[i].toInt() and 0xff shl 24) or (b[i + 1].toInt() and 0xff shl 16) or
            (b[i + 2].toInt() and 0xff shl 8) or (b[i + 3].toInt() and 0xff)

        private fun readShort(
            b: ByteArray,
            i: Int,
        ) = (b[i].toInt() and 0xff shl 8) or (b[i + 1].toInt() and 0xff)

        private fun align(
            value: Long,
            alignment: Long,
        ) = (value + alignment - 1) and (alignment - 1).inv()

        /** CAEPackIEC61937::PackTrueHD on a little-endian device: burst header, then the MAT frame byte-swapped. */
        private fun toIec61937(frame: ByteArray): ByteArray {
            val out = ByteArray(BURST_SIZE)
            putWord(out, 0, IEC61937_PREAMBLE1)
            putWord(out, 2, IEC61937_PREAMBLE2)
            putWord(out, 4, IEC61937_TYPE_TRUEHD)
            putWord(out, 6, IEC61937_TRUEHD_LENGTH)
            var i = BURST_HEADER_SIZE
            while (i < BURST_SIZE) {
                out[i] = frame[i + 1]
                out[i + 1] = frame[i]
                i += 2
            }
            return out
        }

        private fun putWord(
            out: ByteArray,
            i: Int,
            value: Int,
        ) {
            out[i] = value.toByte()
            out[i + 1] = (value shr 8).toByte()
        }
    }
}
