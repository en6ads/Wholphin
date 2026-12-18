package com.github.damontecres.wholphin.util.profile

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
    fun theConversionEntryIsPlain() {
        // Jellyfin only applies the channel limit to plain container entries
        assertFalse(MusicStreamProfile.TRANSCODING_CONTAINER.contains('|'))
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
    fun conversionIsLossless() {
        assertEquals("flac", MusicStreamProfile.TRANSCODING_CONTAINER)
        assertEquals("flac", MusicStreamProfile.TRANSCODING_CODEC)
    }

    @Test
    fun maxBitrateFitsTheRequest() {
        assertEquals(100_000_000, MusicStreamProfile.maxStreamingBitrate(100_000_000L))
        assertEquals(Int.MAX_VALUE, MusicStreamProfile.maxStreamingBitrate(Long.MAX_VALUE))
        assertEquals(1, MusicStreamProfile.maxStreamingBitrate(0L))
    }
}
