package com.github.damontecres.wholphin.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class FireTvDvLevelsTest {
    private class Device(
        var broken: Boolean = false,
    ) : OutputStream() {
        val requests = mutableListOf<List<Int>>()
        var closed = 0

        override fun write(byte: Int) = throw AssertionError("Both bytes go in one call")

        override fun write(
            bytes: ByteArray,
            offset: Int,
            size: Int,
        ) {
            if (broken) throw IOException("broken")
            requests += bytes.slice(offset until offset + size).map { it.toInt() }
        }

        override fun close() {
            closed++
        }
    }

    @Test
    fun reportsEachChangeOnce() {
        val device = Device()
        val levels = FireTvDvLevels { device }
        // Nothing on screen is a report too. Without one the module can't tell.
        levels.report(menu = false, subtitle = false)
        levels.report(menu = false, subtitle = false)
        levels.report(menu = true, subtitle = false)
        levels.report(menu = true, subtitle = true)
        levels.report(menu = false, subtitle = true)
        levels.report(menu = false, subtitle = true)
        levels.report(menu = false, subtitle = false)
        assertEquals(listOf(0, 1, 3, 2, 0).map { listOf(1, it) }, device.requests)
        assertEquals(0, device.closed)
        levels.close()
        levels.close()
        assertEquals(1, device.closed)
    }

    @Test
    fun startsReportingWhenTheDeviceAppears() {
        var device: Device? = null
        val levels = FireTvDvLevels { device }
        levels.report(menu = true, subtitle = false)
        device = Device()
        levels.report(menu = true, subtitle = false)
        assertEquals(listOf(listOf(1, 1)), device.requests)
    }

    @Test
    fun failedReportClosesTheDeviceAndIsRepeatedOnTheNextOne() {
        val devices = listOf(Device(broken = true), Device())
        val left = devices.iterator()
        val levels = FireTvDvLevels { left.next() }
        levels.report(menu = false, subtitle = true)
        assertEquals(1, devices[0].closed)
        levels.report(menu = false, subtitle = true)
        assertEquals(listOf(listOf(1, 2)), devices[1].requests)
    }

    @Test
    fun reportsAgainAfterClose() {
        val devices = mutableListOf<Device>()
        val levels = FireTvDvLevels { Device().also { devices += it } }
        levels.report(menu = false, subtitle = false)
        levels.close()
        levels.report(menu = false, subtitle = false)
        assertEquals(2, devices.size)
        assertTrue(devices.all { it.requests == listOf(listOf(1, 0)) })
    }

    @Test
    fun otherDevicesHaveNoDevice() {
        FireTvDvLevels().use { it.report(menu = true, subtitle = true) }
    }
}
