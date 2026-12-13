package com.github.damontecres.wholphin.util

import com.github.damontecres.wholphin.util.TrueHdTestStreams.accessUnit
import com.github.damontecres.wholphin.util.TrueHdTestStreams.steadyStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class TrueHdMatPackerTest {
    @Test
    fun burstsCarryTheIecHeaderAndTheMatCodesAtTheirFixedPlaces() {
        val packer = TrueHdMatPacker()
        val first = accessUnit(frameTime = 0, size = 2560, majorSync = true, outputTiming = 40)
        packer.pack(first, 0, first.size)
        var frameTime = 0
        while (!packer.hasBurst()) {
            frameTime += 40
            val au = accessUnit(frameTime, 2560)
            packer.pack(au, 0, au.size)
        }
        val burst = checkNotNull(packer.nextBurst())

        assertEquals(TrueHdMatPacker.BURST_SIZE, burst.size)
        assertArrayEquals(bytes(0x72, 0xF8, 0x1F, 0x4E, 0x16, 0x00, 0xF0, 0xEF), burst.copyOfRange(0, 8))
        assertArrayEquals(swapped(MAT_START_CODE), burst.copyOfRange(8, 28))
        // The first access unit follows the start code
        assertArrayEquals(swapped(first.copyOfRange(0, 64)), burst.copyOfRange(28, 92))
        assertArrayEquals(swapped(MAT_MIDDLE_CODE), burst.copyOfRange(30716, 30728))
        assertArrayEquals(swapped(MAT_END_CODE), burst.copyOfRange(61416, 61440))
        assertNull(packer.nextBurst())
    }

    @Test
    fun packsTwentyFourAccessUnitsPerBurstAt48kHz() {
        assertEquals(100, burstsFor(steadyStream(accessUnits = 2400, frameSamples = 40, ratebits = 0)), 1)
    }

    @Test
    fun packsTwentyFourAccessUnitsPerBurstAt96kHz() {
        assertEquals(100, burstsFor(steadyStream(accessUnits = 2400, frameSamples = 80, ratebits = 1)), 1)
    }

    @Test
    fun carriesPaddingForwardAtASeamlessBranch() {
        val log = mutableListOf<String>()
        // As M3GAN 2.0's Unrated Cut at 3:22: input timing +19787, output timing +18000
        val bursts = burstsFor(branchStream(withOutputTiming = true), log)

        assertTrue(log.toString(), log.any { "seamless branch" in it })
        assertFalse(log.toString(), log.any { "seek detected" in it })
        assertEquals(50, bursts, 1)
    }

    @Test
    fun resetsOnATimingJumpWithoutOutputTiming() {
        val log = mutableListOf<String>()
        val bursts = burstsFor(branchStream(withOutputTiming = false), log)

        assertTrue(log.toString(), log.any { "seek detected" in it })
        // Access units up to the next major sync are dropped
        assertTrue(bursts < 50)
    }

    @Test
    fun startsOnlyAtAMajorSync() {
        val packer = TrueHdMatPacker()
        repeat(100) {
            val au = accessUnit(it * 40, 2560)
            assertFalse(packer.pack(au, 0, au.size))
        }
        assertNull(packer.nextBurst())
    }

    @Test
    fun resetDropsQueuedBursts() {
        val packer = TrueHdMatPacker()
        for (au in steadyStream(accessUnits = 48, frameSamples = 40, ratebits = 0)) packer.pack(au, 0, au.size)
        assertTrue(packer.hasBurst())

        packer.reset()

        assertFalse(packer.hasBurst())
        assertNull(packer.nextBurst())
    }

    @Test
    fun finishQueuesTheFrameBeingFilledWithItsMarkers() {
        // 2000-byte access units leave padding in their slots, as real streams do: 24 fill a frame
        val stream = steadyStream(accessUnits = 30, size = 2000)
        val packer = TrueHdMatPacker()
        val bursts = mutableListOf<ByteArray>()
        for (au in stream) {
            packer.pack(au, 0, au.size)
            while (true) bursts += packer.nextBurst() ?: break
        }
        assertEquals(1, bursts.size)

        assertTrue(packer.finish())
        val tail = checkNotNull(packer.nextBurst())

        assertNull(packer.nextBurst())
        assertArrayEquals(bytes(0x72, 0xF8, 0x1F, 0x4E, 0x16, 0x00, 0xF0, 0xEF), tail.copyOfRange(0, 8))
        assertArrayEquals(swapped(MAT_START_CODE), tail.copyOfRange(8, 28))
        assertArrayEquals(swapped(MAT_MIDDLE_CODE), tail.copyOfRange(30716, 30728))
        assertArrayEquals(swapped(MAT_END_CODE), tail.copyOfRange(61416, 61440))
        assertAccessUnitsOnce(stream, bursts + tail)
        // Nothing is left to finish
        assertFalse(packer.finish())
        assertNull(packer.nextBurst())
    }

    @Test
    fun finishPlaysEveryAccessUnitOnceWithoutAnExtraBurst() {
        assertFalse(TrueHdMatPacker().finish())
        for (accessUnits in 1..60) {
            // Padded: frames hold exactly 24 access units, so the stream ends on a frame boundary at 24 and 48
            val padded = steadyStream(accessUnits, size = 2000)
            val bursts = finishedBursts(padded)
            assertEquals("$accessUnits padded access units", (accessUnits + 23) / 24, bursts.size)
            assertAccessUnitsOnce(padded, bursts)
            // Unpadded: access units straddle frames
            val unpadded = steadyStream(accessUnits)
            assertAccessUnitsOnce(unpadded, finishedBursts(unpadded))
        }
    }

    @Test
    fun afterFinishTheNextStreamStartsAtAMajorSync() {
        val packer = TrueHdMatPacker()
        for (au in steadyStream(accessUnits = 30, size = 2000)) packer.pack(au, 0, au.size)
        packer.finish()
        while (packer.nextBurst() != null) continue

        val notMajor = accessUnit(frameTime = 1240, size = 2000)
        assertFalse(packer.pack(notMajor, 0, notMajor.size))
        assertFalse(packer.finish())
        assertEquals(2, finishedBursts(steadyStream(accessUnits = 30, size = 2000), packer).size)
    }

    /**
     * Byte-for-byte against Kodi's own CPackerMAT (Piers, with xbmc/xbmc#28541): TRUEHD_MAT_REFERENCE_DIR holds
     * raw TrueHD streams (name.thd) and the bursts Kodi's packer made from them (name.kodi.iec). Skipped without it.
     */
    @Test
    fun matchesKodisPacker() {
        val dir = System.getenv("TRUEHD_MAT_REFERENCE_DIR")
        assumeTrue("TRUEHD_MAT_REFERENCE_DIR not set", dir != null)
        val streams = File(dir!!).listFiles { f -> f.name.endsWith(".thd") }.orEmpty().sortedBy { it.name }
        assertTrue("no .thd files in $dir", streams.isNotEmpty())
        for (stream in streams) {
            val reference = File(stream.path.removeSuffix(".thd") + ".kodi.iec")
            val data = stream.readBytes()
            val packer = TrueHdMatPacker()
            var bursts = 0L
            reference.inputStream().buffered(1 shl 20).use { expected ->
                val want = ByteArray(TrueHdMatPacker.BURST_SIZE)
                var pos = 0
                while (pos + 4 <= data.size) {
                    val length = ((data[pos].toInt() and 0x0f) shl 8 or (data[pos + 1].toInt() and 0xff)) * 2
                    if (length < 4 || pos + length > data.size) break
                    packer.pack(data, pos, length)
                    while (true) {
                        val burst = packer.nextBurst() ?: break
                        assertEquals("${stream.name}: Kodi has fewer bursts", want.size, expected.readNBytes(want, 0, want.size))
                        if (!burst.contentEquals(want)) {
                            val at = burst.indices.first { burst[it] != want[it] }
                            throw AssertionError("${stream.name}: burst $bursts differs at byte $at")
                        }
                        bursts++
                    }
                    pos += length
                }
                assertEquals("${stream.name}: Kodi has more bursts after $bursts", -1, expected.read())
            }
            println("${stream.name}: $bursts bursts identical to Kodi's")
        }
    }

    private fun burstsFor(
        stream: List<ByteArray>,
        log: MutableList<String> = mutableListOf(),
    ): Int {
        val packer = TrueHdMatPacker { log += it }
        var bursts = 0
        for (au in stream) {
            packer.pack(au, 0, au.size)
            while (packer.nextBurst() != null) bursts++
        }
        return bursts
    }

    /** All the bursts of [stream], the one [TrueHdMatPacker.finish] queues included. */
    private fun finishedBursts(
        stream: List<ByteArray>,
        packer: TrueHdMatPacker = TrueHdMatPacker(),
    ): List<ByteArray> {
        val bursts = mutableListOf<ByteArray>()
        for (au in stream) {
            packer.pack(au, 0, au.size)
            while (true) bursts += packer.nextBurst() ?: break
        }
        packer.finish()
        while (true) bursts += packer.nextBurst() ?: break
        return bursts
    }

    /**
     * Every access unit of [stream] is in [bursts] exactly once, in order, with only padding between them: the
     * bursts' payloads, without the IEC header and the MAT codes, are the access units and zeros.
     */
    private fun assertAccessUnitsOnce(
        stream: List<ByteArray>,
        bursts: List<ByteArray>,
    ) {
        val payload = java.io.ByteArrayOutputStream()
        for (burst in bursts) {
            val frame = swapped(burst)
            payload.write(frame, 28, 30716 - 28)
            payload.write(frame, 30728, 61416 - 30728)
        }
        val p = payload.toByteArray()
        var pos = 0
        for ((i, au) in stream.withIndex()) {
            while (pos < p.size && p[pos] == 0.toByte()) pos++
            assertTrue(
                "access unit $i of ${stream.size} not next at $pos",
                pos + au.size <= p.size && p.copyOfRange(pos, pos + au.size).contentEquals(au),
            )
            pos += au.size
        }
        assertTrue("data after the last access unit", (pos until p.size).all { p[it] == 0.toByte() })
    }

    /** 1200 access units at 48 kHz with a branch at access unit 600, a major sync. */
    private fun branchStream(withOutputTiming: Boolean): List<ByteArray> {
        var frameTime = 0
        var output = 40
        return List(1200) {
            if (it > 0) {
                frameTime += if (it == 600) 19787 else 40
                output += if (it == 600) 18040 else 40
            }
            val major = it % 8 == 0
            accessUnit(
                frameTime = frameTime and 0xffff,
                size = 2560,
                majorSync = major,
                outputTiming = if (major && withOutputTiming) output and 0xffff else null,
            )
        }
    }

    private fun assertEquals(
        expected: Int,
        actual: Int,
        tolerance: Int,
    ) = assertTrue("expected $expected ± $tolerance, was $actual", actual in expected - tolerance..expected + tolerance)

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun swapped(b: ByteArray) = ByteArray(b.size) { b[it xor 1] }

    private companion object {
        val MAT_START_CODE =
            byteArrayOf(
                0x07,
                0x9E.toByte(),
                0x00,
                0x03,
                0x84.toByte(),
                0x01,
                0x01,
                0x01,
                0x80.toByte(),
                0x00,
                0x56,
                0xA5.toByte(),
                0x3B,
                0xF4.toByte(),
                0x81.toByte(),
                0x83.toByte(),
                0x49,
                0x80.toByte(),
                0x77,
                0xE0.toByte(),
            )
        val MAT_MIDDLE_CODE =
            byteArrayOf(
                0xC3.toByte(),
                0xC1.toByte(),
                0x42,
                0x49,
                0x3B,
                0xFA.toByte(),
                0x82.toByte(),
                0x83.toByte(),
                0x49,
                0x80.toByte(),
                0x77,
                0xE0.toByte(),
            )
        val MAT_END_CODE =
            byteArrayOf(
                0xC3.toByte(),
                0xC2.toByte(),
                0xC0.toByte(),
                0xC4.toByte(),
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0x97.toByte(),
                0x11,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
            )
    }
}
