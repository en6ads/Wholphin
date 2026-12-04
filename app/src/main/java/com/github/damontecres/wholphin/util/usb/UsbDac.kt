// SPDX-License-Identifier: GPL-2.0-or-later
@file:Suppress("MagicNumber", "TooManyFunctions") // USB Audio Class requests, one per control

package com.github.damontecres.wholphin.util.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import timber.log.Timber
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * A USB DAC taken from Android: its control and playback interfaces are claimed (which detaches Android's driver, so
 * Android stops using it) until [close]. Streams start on it with [start]; its hardware volume, if it has one, is set
 * with [setVolumeDb].
 */
class UsbDac private constructor(
    val device: UsbDevice,
    private val connection: UsbDeviceConnection,
    val description: UsbAudioDescription,
) {
    val name: String = device.productName?.takeIf { it.isNotBlank() } ?: device.deviceName

    val highSpeed: Boolean =
        UsbAudioNative.nativeSpeed(connection.fileDescriptor).let { speed ->
            if (speed > 0) speed >= SPEED_HIGH else description.uacVersion == 2
        }

    private val claimed = mutableListOf<UsbInterface>()
    private val clockRanges = mutableMapOf<Int, List<RateRange>>()
    private var current: Pair<UsbAudioAlternate, Int>? = null

    private data class RateRange(
        val min: Int,
        val max: Int,
        val step: Int,
    ) {
        operator fun contains(rate: Int) = rate in min..max && (step <= 0 || (rate - min) % step == 0)
    }

    /** The hardware volume range in dB, when the DAC has a volume control on its playback path. */
    val volumeRangeDb: ClosedFloatingPointRange<Float>? by lazy {
        playbackTerminal()?.let { description.volumes[it] }?.let(::readVolumeRange)
    }

    /** The sample rates the DAC plays in stereo, among the usual ones. */
    val sampleRates: List<Int> by lazy { CANDIDATE_RATES.filter { alternateFor(it) != null } }

    /** The alternate setting to play [rate] on: stereo, room for the rate, the most bits. */
    fun alternateFor(rate: Int): UsbAudioAlternate? =
        description.playback
            .filter { it.channels == 2 && rateSupported(it, rate) && fits(it, rate) }
            .maxWithOrNull(compareBy<UsbAudioAlternate>({ it.bitResolution }, { it.subslotBytes }))

    private fun rateSupported(
        alternate: UsbAudioAlternate,
        rate: Int,
    ): Boolean {
        if (description.uacVersion == 1) {
            return rate in alternate.sampleRates || alternate.continuousRates?.contains(rate) == true
        }
        val clock = description.clockSources[alternate.terminalLink]
        val ranges = clock?.let { clockRanges.getOrPut(it) { readClockRanges(it) } }.orEmpty()
        // A clock that does not answer: assume the two rates every DAC plays.
        return if (ranges.isEmpty()) rate == 44_100 || rate == 48_000 else ranges.any { rate in it }
    }

    /** Whether a packet of [alternate] holds a service interval's worth of [rate], with a frame to spare. */
    private fun fits(
        alternate: UsbAudioAlternate,
        rate: Int,
    ): Boolean {
        val intervalFrames = 1 shl (alternate.interval.coerceAtLeast(1) - 1)
        val seconds = intervalFrames * (if (highSpeed) MICROFRAME_SECONDS else FRAME_SECONDS)
        val frames = ceil(rate * seconds).toInt() + 1
        return frames * alternate.subslotBytes * alternate.channels <= alternate.maxPacketBytes
    }

    /**
     * Sets the playback interface to [alternate] at [rate] and starts streaming silence; the returned handle takes the
     * audio (see [UsbAudioNative]). Null when the DAC refused.
     */
    fun start(
        alternate: UsbAudioAlternate,
        rate: Int,
    ): Long? {
        if (current != alternate to rate) {
            val idle = findInterface(alternate.interfaceNumber, 0) ?: return null
            val active = findInterface(alternate.interfaceNumber, alternate.alternateSetting) ?: return null
            connection.setInterface(idle)
            setRate(alternate, rate)
            if (!connection.setInterface(active)) {
                Timber.w("USB DAC: %s refused alternate setting %d", name, alternate.alternateSetting)
                return null
            }
            current = alternate to rate
        }
        val handle =
            UsbAudioNative.nativeOpen(
                connection.fileDescriptor,
                alternate.endpoint,
                alternate.interval,
                alternate.maxPacketBytes,
                alternate.feedbackEndpoint ?: 0,
                alternate.feedbackMaxPacketBytes,
                alternate.feedbackInterval,
                highSpeed,
                rate,
                alternate.subslotBytes,
            )
        return handle.takeIf { it != 0L }
    }

    /** Sets the hardware volume, in dB within [volumeRangeDb], and unmutes; false without a volume control. */
    fun setVolumeDb(db: Float): Boolean {
        val terminal = playbackTerminal() ?: return false
        val control = description.volumes[terminal] ?: return false
        val value = (db * DB_UNIT).roundToInt().coerceIn(Short.MIN_VALUE + 1, Short.MAX_VALUE.toInt())
        val bytes = byteArrayOf(value.toByte(), (value shr 8).toByte())
        val ok = control.channels.all { channel -> setCur(VOLUME_CONTROL, channel, control.unitId, bytes) }
        description.mutes[terminal]?.let { mute ->
            for (channel in mute.channels) setCur(MUTE_CONTROL, channel, mute.unitId, byteArrayOf(0))
        }
        return ok
    }

    /** Hands the DAC back to Android. */
    fun close() {
        current?.first?.let { alternate -> findInterface(alternate.interfaceNumber, 0)?.let(connection::setInterface) }
        current = null
        // The playback interfaces first, the control interface last: once that is released Android's driver sets the
        // DAC up again, with playback only on the interfaces that are free by then.
        for (intf in claimed.asReversed()) connection.releaseInterface(intf)
        claimed.clear()
        connection.close()
    }

    private fun claim(): Boolean {
        val control = findInterface(description.controlInterface, 0) ?: return false
        val playback =
            description.playback
                .map { it.interfaceNumber }
                .distinct()
                .mapNotNull { findInterface(it, 0) }
        for (intf in listOf(control) + playback) {
            if (!connection.claimInterface(intf, true)) {
                Timber.w("USB DAC: could not claim interface %d of %s", intf.id, name)
                return false
            }
            claimed += intf
        }
        return true
    }

    private fun playbackTerminal(): Int? = description.playback.firstOrNull { it.channels == 2 }?.terminalLink

    private fun findInterface(
        number: Int,
        alternate: Int,
    ): UsbInterface? =
        (0 until device.interfaceCount)
            .map(device::getInterface)
            .firstOrNull { it.id == number && it.alternateSetting == alternate }

    /** A class request to the control interface's [entity] (a unit, terminal or clock); the bytes transferred. */
    @Suppress("LongParameterList") // the fields of the request
    private fun request(direction: Int, request: Int, selector: Int, channel: Int, entity: Int, data: ByteArray): Int {
        val type = direction or UsbConstants.USB_TYPE_CLASS or RECIPIENT_INTERFACE
        val index = (entity shl 8) or description.controlInterface
        val value = (selector shl 8) or channel
        return connection.controlTransfer(type, request, value, index, data, data.size, TIMEOUT_MS)
    }

    private fun setRate(
        alternate: UsbAudioAlternate,
        rate: Int,
    ) {
        val ok =
            if (description.uacVersion == 2) {
                val clock = description.clockSources[alternate.terminalLink] ?: return
                val bytes = ByteArray(4) { (rate shr (8 * it)).toByte() }
                request(UsbConstants.USB_DIR_OUT, REQUEST_CUR, SAMPLING_FREQ_CONTROL, 0, clock, bytes) == bytes.size
            } else {
                if (!alternate.hasRateControl && alternate.sampleRates.size <= 1) return
                // UAC 1.0 asks the endpoint for the rate.
                val bytes = ByteArray(3) { (rate shr (8 * it)).toByte() }
                val type = UsbConstants.USB_TYPE_CLASS or RECIPIENT_ENDPOINT
                val value = SAMPLING_FREQ_CONTROL shl 8
                connection.controlTransfer(type, REQUEST_CUR, value, alternate.endpoint, bytes, bytes.size, TIMEOUT_MS) ==
                    bytes.size
            }
        Timber.i("USB DAC: %s at %d Hz%s", name, rate, if (ok) "" else " (the rate request failed)")
    }

    private fun readClockRanges(clock: Int): List<RateRange> {
        val buffer = ByteArray(RANGE_BUFFER_BYTES)
        val read = request(UsbConstants.USB_DIR_IN, REQUEST_RANGE, SAMPLING_FREQ_CONTROL, 0, clock, buffer)
        if (read < 2) return emptyList()
        val count = u16(buffer, 0)
        return (0 until count)
            .mapNotNull { i ->
                val at = 2 + 12 * i
                if (at + 12 > read) null else RateRange(s32(buffer, at), s32(buffer, at + 4), s32(buffer, at + 8))
            }.also { Timber.i("USB DAC: %s clock %d rates %s", name, clock, it) }
    }

    private fun readVolumeRange(control: UsbVolumeControl): ClosedFloatingPointRange<Float>? {
        val channel = control.channels.first()
        val (min, max) =
            if (description.uacVersion == 2) {
                // The first subrange: minimum, maximum and resolution, in 1/256 dB.
                val buffer = ByteArray(8)
                if (request(UsbConstants.USB_DIR_IN, REQUEST_RANGE, VOLUME_CONTROL, channel, control.unitId, buffer) < 8) {
                    return null
                }
                s16(buffer, 2) to s16(buffer, 4)
            } else {
                val min = getUac1(UAC1_GET_MIN, channel, control.unitId) ?: return null
                val max = getUac1(UAC1_GET_MAX, channel, control.unitId) ?: return null
                min to max
            }
        if (min >= max) return null
        return (min / DB_UNIT)..(max / DB_UNIT)
    }

    private fun getUac1(
        code: Int,
        channel: Int,
        unit: Int,
    ): Int? {
        val buffer = ByteArray(2)
        val read = request(UsbConstants.USB_DIR_IN, code, VOLUME_CONTROL, channel, unit, buffer)
        return if (read == 2) s16(buffer, 0) else null
    }

    private fun setCur(
        control: Int,
        channel: Int,
        unit: Int,
        bytes: ByteArray,
    ): Boolean = request(UsbConstants.USB_DIR_OUT, REQUEST_CUR, control, channel, unit, bytes) == bytes.size

    companion object {
        private const val SPEED_HIGH = 3
        private const val MICROFRAME_SECONDS = 0.000125
        private const val FRAME_SECONDS = 0.001
        private const val DB_UNIT = 256f
        private const val TIMEOUT_MS = 1000
        private const val RANGE_BUFFER_BYTES = 2 + 12 * 32

        private const val RECIPIENT_INTERFACE = 0x01
        private const val RECIPIENT_ENDPOINT = 0x02
        private const val REQUEST_CUR = 0x01
        private const val REQUEST_RANGE = 0x02
        private const val UAC1_GET_MIN = 0x82
        private const val UAC1_GET_MAX = 0x83
        private const val SAMPLING_FREQ_CONTROL = 0x01
        private const val MUTE_CONTROL = 0x01
        private const val VOLUME_CONTROL = 0x02
        private const val SUBCLASS_STREAMING = 2

        private val CANDIDATE_RATES = listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000, 352_800, 384_000)

        /** Whether [device] has an audio interface that plays (an isochronous OUT endpoint on an audio streaming one). */
        fun isDac(device: UsbDevice): Boolean =
            (0 until device.interfaceCount).map(device::getInterface).any { intf ->
                intf.interfaceClass == UsbConstants.USB_CLASS_AUDIO && intf.interfaceSubclass == SUBCLASS_STREAMING &&
                    (0 until intf.endpointCount).map(intf::getEndpoint).any {
                        it.type == UsbConstants.USB_ENDPOINT_XFER_ISOC && it.direction == UsbConstants.USB_DIR_OUT
                    }
            }

        /** Takes [device] from Android over [connection]; null (with the connection closed) when it cannot. */
        fun take(
            device: UsbDevice,
            connection: UsbDeviceConnection,
        ): UsbDac? {
            val description = connection.rawDescriptors?.let(UsbAudioDescriptors::parse)
            if (description == null) {
                Timber.w("USB DAC: no playback interface in %s's descriptors", device.productName)
                connection.close()
                return null
            }
            val dac = UsbDac(device, connection, description)
            // Requests to the control interface (rates, volume) need it claimed: Android's driver lets go of it then.
            if (!dac.claim()) {
                dac.close()
                return null
            }
            val alternates =
                description.playback.joinToString {
                    "alt ${it.alternateSetting} ${it.channels} ch ${it.bitResolution} bit"
                }
            Timber.i(
                "USB DAC: took %s (UAC %d, %s speed): %s; rates %s; volume %s dB",
                dac.name,
                description.uacVersion,
                if (dac.highSpeed) "high" else "full",
                alternates,
                dac.sampleRates,
                dac.volumeRangeDb ?: "none",
            )
            return dac
        }

        private fun u16(
            b: ByteArray,
            i: Int,
        ) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)

        private fun s16(
            b: ByteArray,
            i: Int,
        ) = u16(b, i).toShort().toInt()

        private fun s32(
            b: ByteArray,
            i: Int,
        ) = u16(b, i) or (u16(b, i + 2) shl 16)
    }
}
