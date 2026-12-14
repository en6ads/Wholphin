// SPDX-License-Identifier: GPL-2.0-or-later
@file:Suppress("MagicNumber", "TooManyFunctions") // byte offsets and bit fields of the USB Audio Class format

package com.github.damontecres.wholphin.util.usb

/**
 * What a USB Audio Class (1.0 or 2.0) device's descriptors say about playing to it: its playback interface's
 * alternate settings and the controls on the way to its output.
 */
data class UsbAudioDescription(
    /** 1 for USB Audio Class 1.0, 2 for 2.0. */
    val uacVersion: Int,
    val controlInterface: Int,
    val playback: List<UsbAudioAlternate>,
    /** UAC 2.0: the clock source each input terminal is clocked by (its ID, through any clock selector's first pin). */
    val clockSources: Map<Int, Int>,
    /** Volume controls by input terminal, on the path from it to an output terminal. */
    val volumes: Map<Int, UsbVolumeControl>,
    /** Mute controls by input terminal, likewise. */
    val mutes: Map<Int, UsbVolumeControl>,
)

/** One alternate setting of a playback (isochronous OUT) streaming interface. */
data class UsbAudioAlternate(
    val interfaceNumber: Int,
    val alternateSetting: Int,
    val terminalLink: Int,
    val channels: Int,
    val subslotBytes: Int,
    val bitResolution: Int,
    /** UAC 1.0 lists its rates; UAC 2.0 asks the clock source, so this is empty there. */
    val sampleRates: List<Int>,
    val continuousRates: IntRange?,
    val endpoint: Int,
    val maxPacketBytes: Int,
    val interval: Int,
    /** USB synchronization type: 1 asynchronous, 2 adaptive, 3 synchronous. */
    val syncType: Int,
    val feedbackEndpoint: Int?,
    val feedbackMaxPacketBytes: Int,
    val feedbackInterval: Int,
    /** UAC 1.0: whether the endpoint takes a sampling frequency request. */
    val hasRateControl: Boolean,
    /**
     * The speaker position of each channel, as USB Audio's channel config bits (bit 0 front left, 1 front right, 2
     * centre, 3 LFE, 4 and 5 back left and right, 9 and 10 side left and right, and so on): the channels come in the
     * order of the bits set. 0 when the DAC gives none.
     */
    val channelConfig: Int = 0,
)

/** A feature unit's control, on the master channel (0) or on each of [channels]. */
data class UsbVolumeControl(
    val unitId: Int,
    val channels: List<Int>,
)

object UsbAudioDescriptors {
    private const val TYPE_INTERFACE = 4
    private const val TYPE_ENDPOINT = 5
    private const val TYPE_CS_INTERFACE = 0x24
    private const val TYPE_CS_ENDPOINT = 0x25
    private const val CLASS_AUDIO = 1
    private const val SUBCLASS_CONTROL = 1
    private const val SUBCLASS_STREAMING = 2

    // Audio control descriptor subtypes.
    private const val AC_HEADER = 1
    private const val AC_INPUT_TERMINAL = 2
    private const val AC_OUTPUT_TERMINAL = 3
    private const val AC_MIXER_UNIT = 4
    private const val AC_SELECTOR_UNIT = 5
    private const val AC_FEATURE_UNIT = 6
    private const val AC2_CLOCK_SOURCE = 0x0A
    private const val AC2_CLOCK_SELECTOR = 0x0B

    // Audio streaming descriptor subtypes.
    private const val AS_GENERAL = 1
    private const val AS_FORMAT_TYPE = 2
    private const val FORMAT_TYPE_I = 1
    private const val USB_STREAMING_TERMINAL = 0x0101

    private class Unit(
        val id: Int,
        val sources: List<Int>,
    )

    private class Feature(
        val id: Int,
        val source: Int,
        val controls: List<Int>,
    )

    private class Alternate(
        val number: Int,
        val alternate: Int,
    ) {
        var terminalLink = -1
        var pcm = false
        var channels = 0
        var subslot = 0
        var bits = 0
        val rates = mutableListOf<Int>()
        var continuous: IntRange? = null
        var endpoint: Int? = null
        var maxPacket = 0
        var interval = 1
        var syncType = 0
        var feedback: Int? = null
        var feedbackMaxPacket = 0
        var feedbackInterval = 1
        var rateControl = false
        var channelConfig = 0
    }

    /** Parses [raw], the device's raw descriptors (UsbDeviceConnection.getRawDescriptors); null without audio out. */
    @Suppress("CyclomaticComplexMethod", "LongMethod", "NestedBlockDepth")
    fun parse(raw: ByteArray): UsbAudioDescription? {
        var uac = 1
        var controlInterface = -1
        var interfaceClass = 0
        var interfaceSubclass = 0
        var current: Alternate? = null
        val alternates = mutableListOf<Alternate>()
        val inputTerminals = mutableMapOf<Int, Int>() // id -> clock source (UAC 2.0) or -1
        val terminalChannels = mutableMapOf<Int, Pair<Int, Int>>() // input terminal id -> channels, channel config
        val streamingInputs = mutableSetOf<Int>()
        val outputTerminals = mutableListOf<Unit>()
        val units = mutableMapOf<Int, Unit>()
        val features = mutableMapOf<Int, Feature>()
        val clockSources = mutableSetOf<Int>()
        val clockSelectors = mutableMapOf<Int, List<Int>>()

        var at = 0
        while (at + 2 <= raw.size) {
            val length = raw.u8(at)
            if (length < 2 || at + length > raw.size) break
            val d = raw.copyOfRange(at, at + length)
            at += length
            when (d.u8(1)) {
                TYPE_INTERFACE -> {
                    if (length >= 9) {
                        interfaceClass = d.u8(5)
                        interfaceSubclass = d.u8(6)
                        current = null
                        if (interfaceClass == CLASS_AUDIO && interfaceSubclass == SUBCLASS_CONTROL) {
                            controlInterface = d.u8(2)
                            if (d.u8(7) == 0x20) uac = 2
                        }
                        if (interfaceClass == CLASS_AUDIO && interfaceSubclass == SUBCLASS_STREAMING && d.u8(3) > 0) {
                            current = Alternate(d.u8(2), d.u8(3)).also(alternates::add)
                        }
                    }
                }

                TYPE_CS_INTERFACE -> {
                    if (interfaceClass == CLASS_AUDIO && length >= 3) {
                        if (interfaceSubclass == SUBCLASS_CONTROL) {
                            when (d.u8(2)) {
                                AC_HEADER -> {
                                    if (length >= 5 && d.u16(3) >= 0x0200) uac = 2
                                }

                                AC_INPUT_TERMINAL -> {
                                    if (length >= 8) {
                                        inputTerminals[d.u8(3)] = if (uac == 2 && length >= 8) d.u8(7) else -1
                                        if (d.u16(4) == USB_STREAMING_TERMINAL) streamingInputs += d.u8(3)
                                    }
                                    // Its channel cluster: UAC 1.0's is the stream's; UAC 2.0's AS_GENERAL has its own
                                    if (uac == 2 && length >= 13) {
                                        terminalChannels[d.u8(3)] = d.u8(8) to channelConfig(d.u32(9))
                                    } else if (uac == 1 && length >= 10) {
                                        terminalChannels[d.u8(3)] = d.u8(7) to d.u16(8)
                                    }
                                }

                                AC_OUTPUT_TERMINAL -> {
                                    if (length >= 8 && d.u16(4) != USB_STREAMING_TERMINAL) {
                                        outputTerminals += Unit(d.u8(3), listOf(d.u8(7)))
                                    }
                                }

                                AC_MIXER_UNIT, AC_SELECTOR_UNIT -> {
                                    if (length >= 5) {
                                        val pins = d.u8(4)
                                        units[d.u8(3)] = Unit(d.u8(3), (0 until pins).mapNotNull { d.u8OrNull(5 + it) })
                                    }
                                }

                                AC_FEATURE_UNIT -> {
                                    parseFeature(d, uac)?.let { features[it.id] = it }
                                }

                                AC2_CLOCK_SOURCE -> {
                                    if (uac == 2 && length >= 4) clockSources += d.u8(3)
                                }

                                AC2_CLOCK_SELECTOR -> {
                                    if (uac == 2 && length >= 5) {
                                        clockSelectors[d.u8(3)] = (0 until d.u8(4)).mapNotNull { d.u8OrNull(5 + it) }
                                    }
                                }
                            }
                        } else if (interfaceSubclass == SUBCLASS_STREAMING) {
                            current?.let { parseStreaming(d, uac, it) }
                        }
                    }
                }

                TYPE_ENDPOINT -> {
                    current?.let { alt ->
                        if (length >= 7 && d.u8(3) and 0x03 == 1) {
                            val address = d.u8(2)
                            val usage = (d.u8(3) shr 4) and 0x03
                            val maxPacket = d.u16(4).let { (it and 0x7FF) * (1 + ((it shr 11) and 0x03)) }
                            if (address and 0x80 == 0) {
                                alt.endpoint = address
                                alt.maxPacket = maxPacket
                                alt.interval = d.u8(6)
                                alt.syncType = (d.u8(3) shr 2) and 0x03
                            } else if (usage == 1 || (usage == 0 && alt.syncType == 1)) {
                                alt.feedback = address
                                alt.feedbackMaxPacket = maxPacket
                                alt.feedbackInterval = d.u8(6)
                            }
                        }
                    }
                }

                TYPE_CS_ENDPOINT -> {
                    current?.let { alt ->
                        if (length >= 4 && d.u8(2) == 1 && uac == 1) alt.rateControl = d.u8(3) and 0x01 != 0
                    }
                }
            }
        }
        if (controlInterface < 0) return null

        val playback =
            alternates.mapNotNull { alt ->
                val endpoint = alt.endpoint ?: return@mapNotNull null
                if (!alt.pcm || alt.channels < 1 || alt.subslot !in 2..4) return@mapNotNull null
                UsbAudioAlternate(
                    interfaceNumber = alt.number,
                    alternateSetting = alt.alternate,
                    terminalLink = alt.terminalLink,
                    channels = alt.channels,
                    subslotBytes = alt.subslot,
                    bitResolution = alt.bits,
                    sampleRates = alt.rates.toList(),
                    continuousRates = alt.continuous,
                    endpoint = endpoint,
                    maxPacketBytes = alt.maxPacket,
                    interval = alt.interval,
                    syncType = alt.syncType,
                    feedbackEndpoint = alt.feedback,
                    feedbackMaxPacketBytes = alt.feedbackMaxPacket,
                    feedbackInterval = alt.feedbackInterval,
                    hasRateControl = alt.rateControl,
                    channelConfig =
                        alt.channelConfig.takeIf { it != 0 }
                            ?: terminalChannels[alt.terminalLink]?.takeIf { it.first == alt.channels }?.second
                            ?: 0,
                )
            }
        if (playback.isEmpty()) return null

        fun resolveClock(
            id: Int,
            depth: Int = 0,
        ): Int? =
            when {
                depth > 8 -> null
                id in clockSources -> id
                else -> clockSelectors[id]?.firstOrNull()?.let { resolveClock(it, depth + 1) }
            }
        val clocks =
            inputTerminals
                .mapNotNull { (terminal, clock) ->
                    if (clock < 0) null else resolveClock(clock)?.let { terminal to it }
                }.toMap()

        // The feature units on the way from each streaming input terminal to an output terminal.
        val volumes = mutableMapOf<Int, UsbVolumeControl>()
        val mutes = mutableMapOf<Int, UsbVolumeControl>()
        for (terminal in streamingInputs) {
            for (output in outputTerminals) {
                val path = pathTo(output.sources.first(), terminal, units, features) ?: continue
                for (feature in path) {
                    if (terminal !in volumes) control(feature, uac, VOLUME)?.let { volumes[terminal] = it }
                    if (terminal !in mutes) control(feature, uac, MUTE)?.let { mutes[terminal] = it }
                }
            }
        }
        return UsbAudioDescription(uac, controlInterface, playback, clocks, volumes, mutes)
    }

    private const val MUTE = 1
    private const val VOLUME = 2

    /** The feature units between [from] (walking towards the inputs) and [terminal], or null if it is not reached. */
    private fun pathTo(
        from: Int,
        terminal: Int,
        units: Map<Int, Unit>,
        features: Map<Int, Feature>,
        depth: Int = 0,
    ): List<Feature>? {
        if (from == terminal) return emptyList()
        if (depth > 16) return null
        features[from]?.let { feature ->
            return pathTo(feature.source, terminal, units, features, depth + 1)?.let { listOf(feature) + it }
        }
        units[from]?.let { unit ->
            for (source in unit.sources) {
                pathTo(source, terminal, units, features, depth + 1)?.let { return it }
            }
        }
        return null
    }

    /** Whether [feature] has the [control] (MUTE or VOLUME), host-programmable, on the master or on channels 1 and 2. */
    private fun control(
        feature: Feature,
        uac: Int,
        control: Int,
    ): UsbVolumeControl? {
        fun has(channel: Int): Boolean {
            val bits = feature.controls.getOrNull(channel) ?: return false
            return if (uac == 2) {
                (bits shr (2 * (control - 1))) and 0x03 == 0x03
            } else {
                bits and (1 shl (control - 1)) != 0
            }
        }
        return when {
            has(0) -> UsbVolumeControl(feature.id, listOf(0))
            has(1) && has(2) -> UsbVolumeControl(feature.id, listOf(1, 2))
            else -> null
        }
    }

    private fun parseFeature(
        d: ByteArray,
        uac: Int,
    ): Feature? {
        if (d.size < 6) return null
        val id = d.u8(3)
        val source = d.u8(4)
        return if (uac == 2) {
            val count = (d.size - 6) / 4
            Feature(id, source, (0 until count).map { d.u32(5 + 4 * it) })
        } else {
            val size = d.u8(5)
            if (size < 1) return null
            val count = (d.size - 7) / size
            Feature(id, source, (0 until count).map { channel -> d.uN(6 + size * channel, minOf(size, 4)) })
        }
    }

    private fun parseStreaming(
        d: ByteArray,
        uac: Int,
        alt: Alternate,
    ) {
        when (d.u8(2)) {
            AS_GENERAL -> parseGeneral(d, uac, alt)
            AS_FORMAT_TYPE -> if (d.u8(3) == FORMAT_TYPE_I) parseFormat(d, uac, alt)
        }
    }

    private fun parseGeneral(
        d: ByteArray,
        uac: Int,
        alt: Alternate,
    ) {
        if (uac == 2 && d.size >= 11) {
            alt.terminalLink = d.u8(3)
            alt.pcm = d.u8(5) == FORMAT_TYPE_I && d.u32(6) and 0x01 != 0
            alt.channels = d.u8(10)
            if (d.size >= 15) alt.channelConfig = channelConfig(d.u32(11))
        } else if (uac == 1 && d.size >= 7) {
            alt.terminalLink = d.u8(3)
            alt.pcm = d.u16(5) == 0x0001
        }
    }

    private fun parseFormat(
        d: ByteArray,
        uac: Int,
        alt: Alternate,
    ) {
        if (uac == 2 && d.size >= 6) {
            alt.subslot = d.u8(4)
            alt.bits = d.u8(5)
            return
        }
        if (uac != 1 || d.size < 8) return
        alt.channels = d.u8(4)
        alt.subslot = d.u8(5)
        alt.bits = d.u8(6)
        val count = d.u8(7)
        if (count == 0 && d.size >= 14) {
            alt.continuous = d.u24(8)..d.u24(11)
        } else {
            for (i in 0 until count) if (8 + 3 * i + 3 <= d.size) alt.rates += d.u24(8 + 3 * i)
        }
    }

    /** UAC 2.0's channel config, without its raw data bit (31: channels without positions, as 0 says). */
    private fun channelConfig(bits: Int) = if (bits < 0) 0 else bits

    private fun ByteArray.u8(i: Int) = this[i].toInt() and 0xFF

    private fun ByteArray.u8OrNull(i: Int) = if (i < size) u8(i) else null

    private fun ByteArray.u16(i: Int) = u8(i) or (u8(i + 1) shl 8)

    private fun ByteArray.u24(i: Int) = u16(i) or (u8(i + 2) shl 16)

    private fun ByteArray.u32(i: Int) = u24(i) or (u8(i + 3) shl 24)

    private fun ByteArray.uN(
        i: Int,
        n: Int,
    ) = (0 until n).fold(0) { v, k -> v or ((u8OrNull(i + k) ?: 0) shl (8 * k)) }
}
