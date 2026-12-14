// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbAudioDescriptorsTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun descriptor(
        type: Int,
        vararg body: Int,
    ) = bytes(2 + body.size, type, *body)

    private fun concat(vararg parts: ByteArray) = parts.fold(ByteArray(0)) { all, part -> all + part }

    private val device = descriptor(0x01, 0x00, 0x02, 0xEF, 0x02, 0x01, 0x40, 0x34, 0x12, 0x78, 0x56, 0, 1, 1, 2, 3, 1)
    private val configuration = descriptor(0x02, 0, 0, 3, 1, 0, 0x80, 50)

    /** A typical UAC 2.0 dongle: clock 41, streaming input 1, feature unit 2 (master volume and mute), headphones 3. */
    private val uac2 =
        concat(
            device,
            configuration,
            descriptor(0x04, 0, 0, 0, 1, 1, 0x20, 0), // audio control, protocol 2.0
            descriptor(0x24, 0x01, 0x00, 0x02, 0x08, 0x40, 0x00, 0x00), // header 2.00
            descriptor(0x24, 0x0A, 41, 0x03, 0x07, 0x00, 0x00), // clock source 41
            descriptor(0x24, 0x02, 1, 0x01, 0x01, 0x00, 41, 2, 0x03, 0, 0, 0, 0x00, 0x00, 0), // input terminal 1
            // feature unit 2 from 1: master mute + volume (0b1111), channels 1 and 2 nothing
            descriptor(0x24, 0x06, 2, 1, 0x0F, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
            descriptor(0x24, 0x03, 3, 0x02, 0x03, 0x00, 2, 41, 0x00, 0x00, 0), // output terminal 3: headphones
            descriptor(0x04, 1, 0, 0, 1, 2, 0x20, 0), // streaming, alt 0
            descriptor(0x04, 1, 1, 2, 1, 2, 0x20, 0), // alt 1: 32-bit
            descriptor(0x24, 0x01, 1, 0x00, 0x01, 0x01, 0, 0, 0, 2, 0x03, 0, 0, 0, 0),
            descriptor(0x24, 0x02, 0x01, 4, 32),
            descriptor(0x05, 0x01, 0x05, 0x88, 0x01, 1), // OUT 0x01, iso async, 392 bytes, every microframe
            descriptor(0x25, 0x01, 0x00, 0x00, 0x00, 0x00),
            descriptor(0x05, 0x81, 0x11, 0x04, 0x00, 4), // feedback IN 0x81, 4 bytes, every 8 microframes
            descriptor(0x04, 1, 2, 2, 1, 2, 0x20, 0), // alt 2: 16-bit
            descriptor(0x24, 0x01, 1, 0x00, 0x01, 0x01, 0, 0, 0, 2, 0x03, 0, 0, 0, 0),
            descriptor(0x24, 0x02, 0x01, 2, 16),
            descriptor(0x05, 0x01, 0x05, 0xC4, 0x00, 1),
            descriptor(0x25, 0x01, 0x00, 0x00, 0x00, 0x00),
            descriptor(0x05, 0x81, 0x11, 0x04, 0x00, 4),
        )

    /** A UAC 2.0 DAC's playback settings, clock, volume and feedback are found */
    @Test
    fun uac2() {
        val description = checkNotNull(UsbAudioDescriptors.parse(uac2))
        assertEquals(2, description.uacVersion)
        assertEquals(0, description.controlInterface)
        assertEquals(mapOf(1 to 41), description.clockSources)
        assertEquals(UsbVolumeControl(2, listOf(0)), description.volumes[1])
        assertEquals(UsbVolumeControl(2, listOf(0)), description.mutes[1])
        assertEquals(2, description.playback.size)
        val best = description.playback.first()
        assertEquals(1, best.interfaceNumber)
        assertEquals(1, best.alternateSetting)
        assertEquals(2, best.channels)
        assertEquals(4, best.subslotBytes)
        assertEquals(32, best.bitResolution)
        assertEquals(0x01, best.endpoint)
        assertEquals(392, best.maxPacketBytes)
        assertEquals(1, best.syncType)
        assertEquals(0x81, best.feedbackEndpoint)
        assertEquals(4, best.feedbackMaxPacketBytes)
        assertEquals(4, best.feedbackInterval)
        assertEquals(16, description.playback[1].bitResolution)
        assertEquals(0x03, best.channelConfig) // FL FR, from its AS_GENERAL
    }

    /** A UAC 2.0 DAC with a 5.1 setting whose AS_GENERAL gives no positions: they come from its input terminal */
    @Test
    fun uac2Surround() {
        val surround =
            concat(
                device,
                configuration,
                descriptor(0x04, 0, 0, 0, 1, 1, 0x20, 0),
                descriptor(0x24, 0x01, 0x00, 0x02, 0x08, 0x40, 0x00, 0x00),
                descriptor(0x24, 0x0A, 41, 0x03, 0x07, 0x00, 0x00),
                // input terminal 1: 6 channels, FL FR FC LFE SL SR (0x60F)
                descriptor(0x24, 0x02, 1, 0x01, 0x01, 0x00, 41, 6, 0x0F, 0x06, 0, 0, 0x00, 0x00, 0),
                descriptor(0x24, 0x03, 3, 0x01, 0x03, 0x00, 1, 41, 0x00, 0x00, 0),
                descriptor(0x04, 1, 0, 0, 1, 2, 0x20, 0),
                descriptor(0x04, 1, 1, 1, 1, 2, 0x20, 0),
                descriptor(0x24, 0x01, 1, 0x00, 0x01, 0x01, 0, 0, 0, 6, 0, 0, 0, 0, 0),
                descriptor(0x24, 0x02, 0x01, 3, 24),
                descriptor(0x05, 0x01, 0x05, 0x00, 0x04, 1),
                descriptor(0x25, 0x01, 0x00, 0x00, 0x00, 0x00),
            )
        val alternate = checkNotNull(UsbAudioDescriptors.parse(surround)).playback.single()
        assertEquals(6, alternate.channels)
        assertEquals(0x60F, alternate.channelConfig)
    }

    /** A UAC 1.0 full-speed dongle: 44.1 and 48 kHz, 16-bit, an adaptive endpoint, volume per channel. */
    private val uac1 =
        concat(
            device,
            configuration,
            descriptor(0x04, 0, 0, 0, 1, 1, 0x00, 0),
            descriptor(0x24, 0x01, 0x00, 0x01, 0x27, 0x00, 1, 1),
            descriptor(0x24, 0x02, 1, 0x01, 0x01, 0x00, 2, 0x03, 0x00, 0, 0),
            // feature unit 2 from 1: control size 1; master mute (0x01), left and right volume (0x02)
            descriptor(0x24, 0x06, 2, 1, 1, 0x01, 0x02, 0x02, 0),
            descriptor(0x24, 0x03, 3, 0x01, 0x03, 0x00, 2, 0),
            descriptor(0x04, 1, 0, 0, 1, 2, 0x00, 0),
            descriptor(0x04, 1, 1, 1, 1, 2, 0x00, 0),
            descriptor(0x24, 0x01, 1, 1, 0x01, 0x00),
            descriptor(0x24, 0x02, 0x01, 2, 2, 16, 2, 0x44, 0xAC, 0x00, 0x80, 0xBB, 0x00),
            descriptor(0x05, 0x01, 0x09, 0xC8, 0x00, 1, 0, 0),
            descriptor(0x25, 0x01, 0x01, 0x00, 0x00, 0x00),
        )

    /** A UAC 1.0 DAC's rates and per-channel volume are found */
    @Test
    fun uac1() {
        val description = checkNotNull(UsbAudioDescriptors.parse(uac1))
        assertEquals(1, description.uacVersion)
        assertTrue(description.clockSources.isEmpty())
        assertEquals(UsbVolumeControl(2, listOf(1, 2)), description.volumes[1])
        assertEquals(UsbVolumeControl(2, listOf(0)), description.mutes[1])
        val alternate = description.playback.single()
        assertEquals(listOf(44_100, 48_000), alternate.sampleRates)
        assertEquals(2, alternate.subslotBytes)
        assertEquals(200, alternate.maxPacketBytes)
        assertEquals(2, alternate.syncType)
        assertNull(alternate.feedbackEndpoint)
        assertTrue(alternate.hasRateControl)
        assertEquals(0x03, alternate.channelConfig) // FL FR, from its input terminal
    }

    /** A device without audio playback is not taken for a DAC */
    @Test
    fun noPlayback() {
        assertNull(UsbAudioDescriptors.parse(concat(device, configuration, descriptor(0x04, 0, 0, 1, 3, 1, 1, 0))))
    }
}
