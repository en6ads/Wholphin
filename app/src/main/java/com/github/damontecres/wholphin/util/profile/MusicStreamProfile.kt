package com.github.damontecres.wholphin.util.profile

import com.github.damontecres.wholphin.ui.gt
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType

/** The settings a song's request depends on */
data class MusicStreamSettings(
    val preferAc3Surround: Boolean,
    val directPlayContainers: List<String>,
    /** See [MusicStreamProfile.maxAudioChannels] */
    val maxAudioChannels: Int?,
    val maxStreamingBitrate: Int,
)

/** One song's universal audio request: Jellyfin's parameters, by their names */
data class MusicStreamRequest(
    val container: List<String>,
    val transcodingContainer: String,
    val audioCodec: String,
    val maxAudioChannels: Int?,
    val maxStreamingBitrate: Int,
)

/**
 * What the music player asks of Jellyfin's universal audio request.
 *
 * Jellyfin sends a song as it is only when the file's container is in [directPlayContainers] together with the song's
 * codec; otherwise it converts the song: to FLAC, or to AAC when FLAC could exceed the maximum bitrate. Each entry is
 * "container|codec|codec". The containers are Jellyfin's names for the files, not their extensions: .mka is "mkv",
 * .m4a is "mov,mp4,m4a,3gp,3g2,mj2" (any one of them matches), .ogg and .opus are "ogg". Only files the player can open
 * (Media3's DefaultExtractorsFactory) are listed: WavPack, Monkey's Audio and WMA are converted.
 *
 * Like the video profile, it follows the playback overrides: without "Device supports AC3/Dolby Digital", AC-3 and
 * E-AC-3 songs are converted; with "Always downmix to stereo", songs with more than 2 channels are converted to stereo.
 * Stereo songs still play as they are.
 */
object MusicStreamProfile {
    private val dolbyDigitalCodecs = setOf(Codec.Audio.AC3, Codec.Audio.EAC3)

    fun directPlayContainers(ac3Supported: Boolean): List<String> {
        fun playable(vararg codecs: String) = codecs.filter { ac3Supported || it !in dolbyDigitalCodecs }.toTypedArray()
        return listOfNotNull(
            entry("flac", Codec.Audio.FLAC),
            entry(Codec.Container.MP3, Codec.Audio.MP3),
            // Bare AAC (ADTS), AC-3 and E-AC-3 streams
            entry(Codec.Audio.AAC, Codec.Audio.AAC),
            entry(Codec.Audio.AC3, Codec.Audio.AC3).takeIf { ac3Supported },
            entry(Codec.Audio.EAC3, Codec.Audio.EAC3).takeIf { ac3Supported },
            // .m4a, .mp4 and .mov
            entry("m4a", Codec.Audio.AAC, Codec.Audio.ALAC),
            // .mka and .mkv
            entry(Codec.Container.MKV, *playable(*supportedAudioCodecs)),
            entry(Codec.Container.WEBM, Codec.Audio.OPUS, Codec.Audio.VORBIS),
            entry(Codec.Audio.OGG, Codec.Audio.OPUS, Codec.Audio.VORBIS, Codec.Audio.FLAC),
            entry(
                Codec.Audio.WAV,
                Codec.Audio.PCM_S16LE,
                Codec.Audio.PCM_S24LE,
                Codec.Audio.PCM_S32LE,
                Codec.Audio.PCM_F32LE,
                Codec.Audio.PCM_ALAW,
                Codec.Audio.PCM_MULAW,
            ),
        )
    }

    /** The most channels a song may have to play as it is, and the most a conversion keeps; null for no limit */
    fun maxAudioChannels(downmixStereo: Boolean): Int? = if (downmixStereo) 2 else null

    /**
     * Whether a song has more channels than [maxAudioChannels] allows, so it must be converted.
     *
     * Jellyfin's universal audio request applies maxAudioChannels through a codec profile whose containers are the
     * entries exactly as sent ("mkv|truehd|…"), which never equal a file's container ("mkv"). So the limit is
     * checked here, and such a song is requested with only "flac", a plain entry the limit does apply to.
     */
    fun exceedsChannelLimit(
        maxAudioChannels: Int?,
        channels: Int?,
    ): Boolean = maxAudioChannels != null && channels != null && channels > maxAudioChannels

    /** The request for a song with these [streams], as its item lists them */
    fun request(
        streams: List<MediaStream>?,
        settings: MusicStreamSettings,
    ): MusicStreamRequest {
        val audioStreams = streams.orEmpty().filter { it.type == MediaStreamType.AUDIO }
        if (settings.preferAc3Surround && audioStreams.any { it.channels.gt(2) && it.codec != Codec.Audio.AC3 }) {
            return MusicStreamRequest(
                container = listOf(AC3_CONTAINER),
                transcodingContainer = AC3_CONTAINER,
                audioCodec = Codec.Audio.AC3,
                maxAudioChannels = AC3_CHANNELS,
                maxStreamingBitrate = settings.maxStreamingBitrate,
            )
        }
        val needsDownmix = audioStreams.any { exceedsChannelLimit(settings.maxAudioChannels, it.channels) }
        val song = audioStreams.firstOrNull()
        val flacFits =
            maxFlacBitrate(song?.sampleRate, song?.bitDepth, song?.channels, settings.maxAudioChannels) <=
                settings.maxStreamingBitrate
        return MusicStreamRequest(
            container = if (needsDownmix) listOf(Codec.Audio.FLAC) else settings.directPlayContainers,
            transcodingContainer = if (flacFits) Codec.Audio.FLAC else Codec.Container.TS,
            audioCodec = if (flacFits) Codec.Audio.FLAC else Codec.Audio.AAC,
            maxAudioChannels = settings.maxAudioChannels,
            maxStreamingBitrate = settings.maxStreamingBitrate,
        )
    }

    /**
     * The most a song can take as FLAC, in bits per second: its size uncompressed. Jellyfin doesn't limit FLAC's bitrate,
     * so a song is converted to FLAC only when this is within the maximum bitrate, and otherwise to AAC, which it does
     * limit. Anything not known about the song counts as the most it could be.
     */
    fun maxFlacBitrate(
        sampleRate: Int?,
        bitDepth: Int?,
        channels: Int?,
        maxAudioChannels: Int?,
    ): Long {
        val sentChannels = minOf(channels ?: FLAC_MAX_CHANNELS, maxAudioChannels ?: FLAC_MAX_CHANNELS, FLAC_MAX_CHANNELS)
        // FFmpeg makes 16 or 24-bit FLAC; a mix of 16-bit channels may come out as 24-bit
        val mixed = channels != sentChannels
        val sentDepth = if (bitDepth != null && bitDepth <= 16 && !mixed) 16 else 24
        return (sampleRate ?: MAX_SAMPLE_RATE).toLong() * sentDepth * sentChannels
    }

    private const val AC3_CONTAINER = "mka"
    private const val AC3_CHANNELS = 6
    private const val FLAC_MAX_CHANNELS = 8
    private const val MAX_SAMPLE_RATE = 192_000

    /** The playback setting's maximum bitrate, for the request (an Int); without it Jellyfin limits music to 8 Mbps */
    fun maxStreamingBitrate(maxBitrate: Long): Int = maxBitrate.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()

    private fun entry(
        container: String,
        vararg codecs: String,
    ) = (listOf(container) + codecs).joinToString("|")
}
