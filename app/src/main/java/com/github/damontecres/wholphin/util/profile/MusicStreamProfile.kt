package com.github.damontecres.wholphin.util.profile

/**
 * What the music player asks of Jellyfin's universal audio request.
 *
 * Jellyfin sends a song as it is only when the file's container is in [directPlayContainers] together with the song's
 * codec; otherwise it converts the song, to [TRANSCODING_CODEC] in [TRANSCODING_CONTAINER]. Each entry is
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
     * checked here, and such a song is requested with only [TRANSCODING_CONTAINER], a plain entry the limit does
     * apply to.
     */
    fun exceedsChannelLimit(
        maxAudioChannels: Int?,
        channels: Int?,
    ): Boolean = maxAudioChannels != null && channels != null && channels > maxAudioChannels

    /** A song that cannot be sent as it is gets converted to FLAC: lossless, at the source's rate, depth and channels */
    const val TRANSCODING_CONTAINER = "flac"
    const val TRANSCODING_CODEC = Codec.Audio.FLAC

    /** The playback setting's maximum bitrate, for the request (an Int); without it Jellyfin limits music to 8 Mbps */
    fun maxStreamingBitrate(maxBitrate: Long): Int = maxBitrate.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()

    private fun entry(
        container: String,
        vararg codecs: String,
    ) = (listOf(container) + codecs).joinToString("|")
}
