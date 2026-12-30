// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util

import java.nio.ByteBuffer

/** Only progressive 4:2:0 SPSs. Read the VUI before decode, never infer it from HDR or gamut. */
internal object ChromaSps {
    const val UNSPECIFIED = 255

    fun inBand(
        input: ByteBuffer?,
        offset: Int,
        size: Int,
        hevc: Boolean,
    ): Int? {
        val buffer = input?.duplicate() ?: return null
        if (offset < 0 || size <= 0 || offset > buffer.capacity() - size) return null
        buffer.clear()
        buffer.position(offset)
        val prefix = ByteArray(minOf(size, 65536))
        buffer.get(prefix)
        return read(listOf(prefix), hevc)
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
