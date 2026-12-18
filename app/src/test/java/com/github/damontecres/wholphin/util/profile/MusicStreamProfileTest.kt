package com.github.damontecres.wholphin.util.profile

import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicStreamProfileTest {
    // As Jellyfin's universal audio request reads each entry: the container, then its codecs
    private fun profiles(ac3Supported: Boolean = true) =
        MusicStreamProfile.directPlayContainers(ac3Supported).associate { entry ->
            val parts = entry.split('|')
            parts.first() to parts.drop(1).toSet()
        }

    private val profiles = profiles()

    private fun playsAsIs(
        jellyfinContainer: String,
        codec: String,
        ac3Supported: Boolean = true,
    ) = jellyfinContainer.split(',').any { container -> profiles(ac3Supported)[container]?.contains(codec) == true }

    @Test
    fun everyEntryNamesItsCodecs() {
        for (ac3Supported in listOf(true, false)) {
            val entries = MusicStreamProfile.directPlayContainers(ac3Supported)
            val profiles = profiles(ac3Supported)
            assertEquals(entries.size, profiles.size)
            profiles.forEach { (container, codecs) -> assertTrue(container, codecs.isNotEmpty()) }
        }
    }

    @Test
    fun withoutAc3SupportDolbyDigitalIsConverted() {
        assertTrue(playsAsIs("ac3", "ac3"))
        assertTrue(playsAsIs("mkv", "eac3"))
        assertFalse(playsAsIs("ac3", "ac3", ac3Supported = false))
        assertFalse(playsAsIs("eac3", "eac3", ac3Supported = false))
        assertFalse(playsAsIs("mkv", "ac3", ac3Supported = false))
        assertFalse(playsAsIs("mkv", "eac3", ac3Supported = false))
        // Everything else is unchanged
        assertTrue(playsAsIs("mkv", "truehd", ac3Supported = false))
        assertTrue(playsAsIs("flac", "flac", ac3Supported = false))
    }

    @Test
    fun downmixLimitsChannelsToStereo() {
        assertEquals(2, MusicStreamProfile.maxAudioChannels(downmixStereo = true))
        assertEquals(null, MusicStreamProfile.maxAudioChannels(downmixStereo = false))
    }

    @Test
    fun onlySongsOverTheLimitAreConverted() {
        assertTrue(MusicStreamProfile.exceedsChannelLimit(2, 8))
        assertTrue(MusicStreamProfile.exceedsChannelLimit(2, 6))
        assertFalse(MusicStreamProfile.exceedsChannelLimit(2, 2))
        assertFalse(MusicStreamProfile.exceedsChannelLimit(2, 1))
        // No limit, or the channel count is unknown
        assertFalse(MusicStreamProfile.exceedsChannelLimit(null, 8))
        assertFalse(MusicStreamProfile.exceedsChannelLimit(2, null))
    }

    @Test
    fun matroskaMusicPlaysAsIs() {
        // Jellyfin calls .mka files "mkv"
        assertTrue(playsAsIs("mkv", "truehd"))
        assertTrue(playsAsIs("mkv", "dts"))
        assertTrue(playsAsIs("mkv", "flac"))
        assertFalse(profiles.containsKey("mka"))
    }

    @Test
    fun appleLosslessAndAacInM4aPlayAsIs() {
        assertTrue(playsAsIs("mov,mp4,m4a,3gp,3g2,mj2", "alac"))
        assertTrue(playsAsIs("mov,mp4,m4a,3gp,3g2,mj2", "aac"))
    }

    @Test
    fun flacMp3WavAndOggPlayAsIs() {
        assertTrue(playsAsIs("flac", "flac"))
        assertTrue(playsAsIs("mp3", "mp3"))
        assertTrue(playsAsIs("wav", "pcm_s24le"))
        assertTrue(playsAsIs("ogg", "opus"))
    }

    @Test
    fun filesThePlayerCannotOpenAreConverted() {
        assertFalse(playsAsIs("ape", "ape"))
        assertFalse(playsAsIs("wv", "wavpack"))
        assertFalse(playsAsIs("asf", "wmalossless"))
        assertFalse(playsAsIs("mov,mp4,m4a,3gp,3g2,mj2", "wavpack"))
    }

    @Test
    fun maxBitrateFitsTheRequest() {
        assertEquals(100_000_000, MusicStreamProfile.maxStreamingBitrate(100_000_000L))
        assertEquals(Int.MAX_VALUE, MusicStreamProfile.maxStreamingBitrate(Long.MAX_VALUE))
        assertEquals(1, MusicStreamProfile.maxStreamingBitrate(0L))
    }

    private fun song(
        codec: String,
        channels: Int,
        sampleRate: Int? = 48_000,
        bitDepth: Int? = 24,
    ) = listOf(
        // Cover art is a stream too
        stream(MediaStreamType.EMBEDDED_IMAGE, "mjpeg", null, null, null),
        stream(MediaStreamType.AUDIO, codec, channels, sampleRate, bitDepth),
    )

    private fun stream(
        type: MediaStreamType,
        codec: String,
        channels: Int?,
        sampleRate: Int?,
        bitDepth: Int?,
    ) = MediaStream(
        type = type,
        codec = codec,
        channels = channels,
        sampleRate = sampleRate,
        bitDepth = bitDepth,
        index = 0,
        isDefault = true,
        isForced = false,
        isHearingImpaired = false,
        isInterlaced = false,
        isExternal = false,
        isTextSubtitleStream = false,
        supportsExternalStream = false,
        isOriginal = false,
    )

    private fun settings(
        preferAc3Surround: Boolean = false,
        downmixStereo: Boolean = false,
        maxBitrate: Int = 100 * MBPS,
    ) = MusicStreamSettings(
        preferAc3Surround = preferAc3Surround,
        directPlayContainers = MusicStreamProfile.directPlayContainers(ac3Supported = true),
        maxAudioChannels = MusicStreamProfile.maxAudioChannels(downmixStereo),
        maxStreamingBitrate = maxBitrate,
    )

    @Test
    fun byDefaultSongsPlayAsIsOrBecomeFlac() {
        for (song in listOf(song("truehd", 8), song("dts", 6, 192_000), song("wavpack", 2), song("ape", 2, 44_100, 16), null)) {
            val request = MusicStreamProfile.request(song, settings())
            assertEquals(MusicStreamProfile.directPlayContainers(ac3Supported = true), request.container)
            assertEquals("flac", request.transcodingContainer)
            assertEquals("flac", request.audioCodec)
            assertEquals(null, request.maxAudioChannels)
            assertEquals(100 * MBPS, request.maxStreamingBitrate)
        }
    }

    @Test
    fun downmixConvertsSurroundToStereo() {
        for (codec in listOf("truehd", "flac", "alac")) {
            val request = MusicStreamProfile.request(song(codec, 8), settings(downmixStereo = true))
            // Plain: Jellyfin doesn't apply the channel limit to a "container|codec" entry
            assertEquals(listOf("flac"), request.container)
            assertEquals("flac", request.audioCodec)
            assertEquals(2, request.maxAudioChannels)
        }
        // Stereo plays as it is
        val stereo = MusicStreamProfile.request(song("flac", 2), settings(downmixStereo = true))
        assertEquals(MusicStreamProfile.directPlayContainers(ac3Supported = true), stereo.container)
    }

    @Test
    fun ac3ConvertsOnlySurroundThatIsNotAc3() {
        val surround = MusicStreamProfile.request(song("truehd", 8), settings(preferAc3Surround = true))
        assertEquals(listOf("mka"), surround.container)
        assertEquals("mka", surround.transcodingContainer)
        assertEquals("ac3", surround.audioCodec)
        assertEquals(6, surround.maxAudioChannels)
        for (song in listOf(song("flac", 2), song("ac3", 6))) {
            val request = MusicStreamProfile.request(song, settings(preferAc3Surround = true))
            assertEquals(MusicStreamProfile.directPlayContainers(ac3Supported = true), request.container)
            assertEquals("flac", request.audioCodec)
        }
    }

    @Test
    fun everyRequestHasTheMaximumBitrate() {
        for (limit in listOf(500 * 1024, 8 * MBPS)) {
            for (ac3 in listOf(true, false)) {
                for (downmix in listOf(true, false)) {
                    val request = MusicStreamProfile.request(song("truehd", 8), settings(ac3, downmix, limit))
                    assertEquals(limit, request.maxStreamingBitrate)
                }
            }
        }
    }

    @Test
    fun flacOnlyWhenItFitsTheMaximumBitrate() {
        fun codec(
            song: List<MediaStream>?,
            maxBitrate: Int,
            downmixStereo: Boolean = false,
        ) = MusicStreamProfile.request(song, settings(downmixStereo = downmixStereo, maxBitrate = maxBitrate)).let {
            it.transcodingContainer to it.audioCodec
        }
        val flac = "flac" to "flac"
        val aac = "ts" to "aac"
        // CD: 1.4 Mbps uncompressed
        assertEquals(flac, codec(song("ape", 2, 44_100, 16), 2 * MBPS))
        assertEquals(aac, codec(song("ape", 2, 44_100, 16), 1 * MBPS))
        // 24-bit 48 kHz stereo: 2.3 Mbps
        assertEquals(flac, codec(song("wavpack", 2), 3 * MBPS))
        assertEquals(aac, codec(song("wavpack", 2), 2 * MBPS))
        // 7.1: 9.2 Mbps, or 2.3 Mbps as stereo
        assertEquals(flac, codec(song("truehd", 8), 10 * MBPS))
        assertEquals(aac, codec(song("truehd", 8), 8 * MBPS))
        assertEquals(flac, codec(song("truehd", 8), 8 * MBPS, downmixStereo = true))
        // Nothing known about the song
        assertEquals(flac, codec(null, 100 * MBPS))
        assertEquals(aac, codec(null, 8 * MBPS))
    }

    @Test
    fun flacsBitrateIsTheSongsUncompressed() {
        assertEquals(1_411_200L, MusicStreamProfile.maxFlacBitrate(44_100, 16, 2, null))
        assertEquals(2_304_000L, MusicStreamProfile.maxFlacBitrate(48_000, 24, 2, null))
        assertEquals(27_648_000L, MusicStreamProfile.maxFlacBitrate(192_000, 24, 6, null))
        // 32-bit becomes 24-bit; a lossy song has no bit depth
        assertEquals(2_304_000L, MusicStreamProfile.maxFlacBitrate(48_000, 32, 2, null))
        assertEquals(6_912_000L, MusicStreamProfile.maxFlacBitrate(48_000, null, 6, null))
        // 16-bit mixed down to stereo
        assertEquals(2_304_000L, MusicStreamProfile.maxFlacBitrate(48_000, 16, 6, 2))
    }

    private companion object {
        const val MBPS = 1024 * 1024
    }
}
