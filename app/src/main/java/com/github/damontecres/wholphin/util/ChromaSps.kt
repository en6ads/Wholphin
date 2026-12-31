// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util

import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.ObuParser
import java.nio.ByteBuffer

/** Only progressive 4:2:0 streams. Read the header before decode, never infer it from HDR or gamut. */
@OptIn(UnstableApi::class)
internal object ChromaSps {
    const val UNSPECIFIED = 255

    fun inBand(
        input: ByteBuffer?,
        offset: Int,
        size: Int,
        mimeType: String?,
    ): Int? {
        val buffer = input?.duplicate() ?: return null
        if (offset < 0 || size <= 0 || offset > buffer.capacity() - size) return null
        buffer.clear()
        buffer.position(offset)
        val prefix = ByteArray(minOf(size, 65536))
        buffer.get(prefix)
        return read(listOf(prefix), mimeType)
    }

    /** The chroma location type as AVC and HEVC number it, or null for a stream to leave alone. */
    fun read(
        data: List<ByteArray>,
        mimeType: String?,
    ): Int? =
        when (mimeType) {
            MimeTypes.VIDEO_AV1 -> av1(data)
            MimeTypes.VIDEO_MPEG2 -> mpeg2(data)
            else -> read(data, mimeType != MimeTypes.VIDEO_H264)
        }

    // The sequence header in the stream: Media3 drops the container's copy before it creates the decoder.
    // AV1 has no interlaced coding.
    private fun av1(data: List<ByteArray>): Int? =
        runCatching {
            data
                .flatMap { ObuParser.split(ByteBuffer.wrap(it)) }
                .firstOrNull { it.type == ObuParser.OBU_SEQUENCE_HEADER }
                ?.let { ObuParser.SequenceHeader.parse(it) }
                ?.takeIf { it.subsamplingX && it.subsamplingY && !it.twelveBit }
                ?.let {
                    when (it.chromaSamplePosition) {
                        0 -> UNSPECIFIED
                        1 -> 0
                        2 -> 2
                        else -> null
                    }
                }
        }.getOrNull()

    // The sequence extension follows the first sequence header. MPEG-2 has a single place for color, the one of type 0.
    private fun mpeg2(data: List<ByteArray>): Int? {
        for (b in data) {
            for (i in 0..b.size - 6) {
                if (b[i].toInt() == 0 && b[i + 1].toInt() == 0 && b[i + 2].toInt() == 1 && b[i + 3].toInt() and 255 == 0xB5 &&
                    b[i + 4].toInt() and 0xF0 == 0x10
                ) {
                    return if (b[i + 5].toInt() and 0x0E == 0x0A) 0 else null // progressive_sequence and 4:2:0
                }
            }
        }
        return null
    }

    fun read(
        data: List<ByteArray>,
        hevc: Boolean,
    ): Int? =
        runCatching {
            var result: Int? = null
            for (bytes in data) {
                require(bytes.size <= 1024 * 1024)
                var start = -1
                for (i in 2..bytes.size) {
                    if (i < bytes.size && (bytes[i].toInt() != 1 || bytes[i - 1].toInt() != 0 || bytes[i - 2].toInt() != 0)) continue
                    if (start in 0 until i) {
                        val header = bytes[start].toInt() and 255
                        val sps = if (hevc) header == 66 && (bytes[start + 1].toInt() and 255) in 1..7 else header and 159 == 7
                        if (sps) {
                            val end = if (i == bytes.size) i else i - 2
                            val b = Bits(bytes, start + if (hevc) 2 else 1, end)
                            if (hevc) b.hevc() else b.avc()
                            val loc = b.vui(hevc)
                            require(result == null || result == loc)
                            result = loc
                        }
                    }
                    start = i + 1
                }
            }
            result
        }.getOrNull()

    private class Bits(
        private val src: ByteArray,
        private var pos: Int,
        private val end: Int,
    ) {
        private var left = 0
        private var value = 0
        private var zeros = 0

        fun bit(): Boolean {
            if (left == 0) {
                if (zeros >= 2 && pos < end && src[pos].toInt() == 3) {
                    zeros = 0
                    pos++
                }
                require(pos < end)
                value = src[pos++].toInt() and 255
                zeros = if (value == 0) zeros + 1 else 0
                left = 8
            }
            return value and (1 shl --left) != 0
        }

        // Values wider than 32 bits are skipped fields, never parsed as numbers.
        fun n(count: Int): Int {
            var v = 0
            repeat(count) { v = (v shl 1) or if (bit()) 1 else 0 }
            return v
        }

        fun ue(max: Int = 65535): Int {
            var length = 0
            while (!bit()) require(++length <= 16)
            return ((1 shl length) - 1 + n(length)).also { require(it <= max) }
        }

        fun hevc() {
            n(4)
            val sub = n(3)
            require(sub <= 6)
            bit()
            n(8 + 32) // profile and compatibility
            bit() // general_progressive_source_flag
            val interlaced = bit()
            require(!interlaced)
            n(46 + 8) // constraints and level
            val flags = IntArray(sub) { n(2) }
            if (sub > 0) n(2 * (8 - sub))
            for (flag in flags) {
                if (flag and 2 != 0) n(88)
                if (flag and 1 != 0) n(8)
            }
            ue(15)
            require(ue() == 1)
            ue()
            ue()
            if (bit()) repeat(4) { ue() }
            ue(8)
            ue(8)
            val pocBits = ue(12) + 4
            repeat(if (bit()) sub + 1 else 1) { repeat(3) { ue() } }
            repeat(6) { ue() }
            if (bit() && bit()) {
                for (size in 0..3) {
                    repeat(if (size == 3) 2 else 6) {
                        if (!bit()) {
                            ue()
                        } else {
                            if (size > 1) ue()
                            repeat(if (size == 0) 16 else 64) { ue() }
                        }
                    }
                }
            }
            n(2)
            if (bit()) {
                n(8)
                ue()
                ue()
                bit()
            }
            // Short-term reference picture sets can refer to the previous set.
            var deltas = 0
            repeat(ue(64)) { index ->
                if (index != 0 && bit()) {
                    bit()
                    ue()
                    var count = 0
                    repeat(deltas + 1) { if (bit() || bit()) count++ }
                    deltas = count
                } else {
                    deltas = ue(16) + ue(16)
                    repeat(deltas) {
                        ue()
                        bit()
                    }
                }
            }
            if (bit()) repeat(ue(32)) { n(pocBits + 1) }
            n(2)
        }

        fun avc() {
            val profile = n(8)
            n(16)
            ue(31)
            when (profile) {
                66, 77, 88 -> {
                    Unit
                }

                100, 110, 122, 244 -> {
                    require(ue() == 1)
                    ue()
                    ue()
                    bit()
                    if (bit()) {
                        repeat(8) { index ->
                            if (bit()) {
                                var next = 8
                                repeat(if (index < 6) 16 else 64) {
                                    if (next != 0) {
                                        val code = ue()
                                        val delta = if (code and 1 == 0) -code / 2 else (code + 1) / 2
                                        next = (next + delta) and 255
                                    }
                                }
                            }
                        }
                    }
                }

                else -> {
                    error("Unsupported AVC profile")
                }
            }
            ue()
            when (ue(2)) {
                0 -> {
                    ue()
                }

                1 -> {
                    bit()
                    ue()
                    ue()
                    repeat(ue(255)) { ue() }
                }
            }
            ue()
            bit()
            ue()
            ue()
            require(bit()) // frame_mbs_only_flag
            bit()
            if (bit()) repeat(4) { ue() }
        }

        fun vui(hevc: Boolean): Int {
            if (!bit()) return UNSPECIFIED
            if (bit() && n(8) == 255) n(32)
            if (bit()) bit()
            if (bit()) {
                n(4)
                if (bit()) n(24)
            }
            val loc = if (bit()) ue(5).also { require(ue(5) == it) } else UNSPECIFIED
            if (hevc) {
                bit()
                require(!bit()) // field_seq_flag
            }
            return loc
        }
    }
}
