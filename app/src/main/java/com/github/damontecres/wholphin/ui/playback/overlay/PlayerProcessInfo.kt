package com.github.damontecres.wholphin.ui.playback.overlay

import android.app.ActivityManager
import android.hardware.display.DisplayManager
import android.os.Process
import android.os.SystemClock
import android.view.Display
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.ExoPlayer
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.ui.formatBitrate
import com.github.damontecres.wholphin.ui.playback.AnalyticsState
import com.github.damontecres.wholphin.ui.playback.CurrentPlayback
import com.github.damontecres.wholphin.util.NativeP7Track
import com.github.damontecres.wholphin.util.TrackType
import kotlinx.coroutines.delay
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.PlayMethod
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

private data class PlaybackReadings(
    val display: String?,
    val cpu: String?,
    val heap: String,
    val memory: String,
    val buffer: String,
    val position: String,
    val dropped: Int?,
)

private fun decimal(
    value: Number,
    digits: Int = 1,
) = String.format(Locale.US, "%.${digits}f", value.toDouble())

@Composable
private fun playbackReadings(player: ExoPlayer): PlaybackReadings? {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val readings by produceState<PlaybackReadings?>(null, player, lifecycle) {
        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        val manager = context.getSystemService(ActivityManager::class.java)
        val mem = ActivityManager.MemoryInfo()
        val runtime = Runtime.getRuntime()
        val mib = 1024L * 1024
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var wall = SystemClock.elapsedRealtime()
            var cpu = Process.getElapsedCpuTime()
            while (true) {
                val now = SystemClock.elapsedRealtime()
                val used = Process.getElapsedCpuTime()
                val load =
                    if (now - wall >= 500) {
                        decimal(100.0 * (used - cpu) / (now - wall) / runtime.availableProcessors()) + "%"
                    } else {
                        null
                    }
                wall = now
                cpu = used
                manager.getMemoryInfo(mem)
                val position = Util.getStringForTime(player.currentPosition)
                val duration = player.duration.takeIf { it >= 0 }?.let { Util.getStringForTime(it) }
                val counters = player.videoDecoderCounters
                counters?.ensureUpdated()
                value =
                    PlaybackReadings(
                        display?.mode?.let { "${it.physicalWidth}×${it.physicalHeight} · ${decimal(it.refreshRate, 3)} Hz" },
                        load,
                        "${(runtime.totalMemory() - runtime.freeMemory()) / mib} / ${runtime.maxMemory() / mib} MiB",
                        "${mem.availMem / mib} MiB free of ${mem.totalMem / mib}",
                        "${decimal(player.totalBufferedDuration / 1000.0)} s",
                        listOfNotNull(position, duration).joinToString(" / "),
                        counters?.droppedBufferCount,
                    )
                delay(1000)
            }
        }
    }
    return readings
}

@Composable
fun PlayerProcessInfo(
    player: ExoPlayer,
    playback: CurrentPlayback?,
    analytics: AnalyticsState,
    nativeP7: NativeP7Track?,
    modifier: Modifier = Modifier,
) {
    val live = playbackReadings(player)
    val video = player.videoFormat
    val audio = player.audioFormat
    val streams = playback?.mediaSourceInfo?.mediaStreams
    val source = streams?.firstOrNull { it.type == MediaStreamType.VIDEO }
    val sourceAudio = streams?.firstOrNull { it.type == MediaStreamType.AUDIO && it.index == playback?.audioIndex }
    val directAudio = sourceAudio?.takeIf { playback?.playMethod == PlayMethod.DIRECT_PLAY }
    val videoCodec = video?.let(::videoCodecLabel)
    val track = playback?.tracks?.firstOrNull { it.selected && it.type == TrackType.VIDEO }
    val activeTrack = nativeP7?.takeIf { track?.format?.id == it.format.id && track?.format?.codecs == it.format.codecs }
    val hdr = remember(video?.colorInfo) { staticLuminance(video?.colorInfo?.hdrStaticInfo) }
    Row(
        modifier.fillMaxWidth().background(Color.Black.copy(alpha = .78f)).padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Heading("VIDEO", R.drawable.ppi_camcorder)
            Field("Display", live?.display)
            Field(
                "Video",
                video?.takeIf { it.width > 0 && it.height > 0 }?.let {
                    listOfNotNull(
                        "${it.width}×${it.height}",
                        (
                            it.frameRate.takeIf { rate -> rate > 0 } ?: source?.realFrameRate
                                ?: source?.averageFrameRate
                        )?.let { rate -> "${decimal(rate, 3)} fps" },
                    ).joinToString(" · ")
                },
            )
            Field(
                "Aspect",
                video?.takeIf { it.width > 0 && it.height > 0 }?.let {
                    decimal(it.width * it.pixelWidthHeightRatio / it.height, 2) +
                        ":1"
                },
            )
            Field("Codec", videoCodec)
            Field("Decoder", playback?.videoDecoder?.let { decoderLabel(it, videoCodec) })
            Heading("PROCESSING", R.drawable.ppi_arrow_progress)
            Field("Playback", playback?.playMethod?.serialName)
            Field("Native pipeline", activeTrack?.let { "Profile 7 ${it.layer}" }, colorLayer = true)
            Field("Source video", source?.bitRate?.takeIf { it > 0 }?.let(::formatBitrate))
            Field("Position", live?.position)
        }
        Column(Modifier.weight(1f)) {
            Heading("SYSTEM", R.drawable.ppi_memory)
            Field("App CPU", live?.cpu ?: "…")
            Field("App heap", live?.heap)
            Field("System RAM", live?.memory)
            Field("Buffered", live?.buffer)
            Field("Frames dropped", live?.dropped?.toString())
            Field("Last transfer rate", analytics.bitrate)
            Heading("AUDIO", R.drawable.ppi_volume)
            Field("Stream", audio?.let { audioStreamLabel(it, directAudio) })
            Field("Language", audio?.language ?: sourceAudio?.language)
            Field("Audio sink", analytics.audioEncoding?.let(::audioSinkLabel))
        }
        Column(Modifier.weight(1f)) {
            Heading("SOURCE METADATA", R.drawable.ppi_layer_group)
            Field("Dynamic range", source?.videoDoViTitle ?: source?.videoRangeType?.serialName, colorLayer = true)
            Field(
                "DV profile / level",
                source?.dvProfile?.takeIf { it > 0 }?.let { profile ->
                    val compatibility = source.dvBlSignalCompatibilityId
                    val profileLabel = if (compatibility == null) profile.toString() else "$profile.$compatibility"
                    "$profileLabel / ${source.dvLevel ?: "?"}"
                },
            )
            Field("Bit depth", source?.bitDepth?.let { "$it-bit" })
            Field("Transfer", source?.colorTransfer)
            Field("Primaries", source?.colorPrimaries)
            Field("Mastering", hdr?.first)
            Field("MaxCLL / FALL", hdr?.second)
            Field("Audio format", sourceAudio?.displayTitle)
            if (activeTrack != null) {
                key(activeTrack) { DolbyVisionLevels(activeTrack) }
            }
        }
    }
}

@Composable
private fun DolbyVisionLevels(track: NativeP7Track) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val levels by produceState<IntArray?>(null, track, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                value = track.sampleLevels()
                delay(1000)
            }
        }
    }
    // The native snapshot is taken at decoder input, ahead of the displayed frame.
    levels?.let { s ->
        Heading("· DECODER INPUT", R.drawable.ppi_dv_logo, dolbyVisionWordmark = true)
        Field("Metadata", if (s[0] == 40) "CM 4.0" else "CM 2.9")
        Field("Source PQ", "${s[1]} / ${s[2]}")
        if (s[3] >= 0) Field("L1 min/max/avg PQ", "${s[3]} / ${s[4]} / ${s[5]}")
        if (s[6] >= 0) Field("L5 L/R/T/B", "${s[6]} / ${s[7]} / ${s[8]} / ${s[9]} px")
        if (s[10] >= 0) {
            Field("L6 mastering", "${decimal(s[10] / 10000.0, 4)} / ${s[11]} nits")
            Field("L6 CLL / FALL", "${s[12]} / ${s[13]} nits")
        }
    }
}

// CTA-861.3 Static Metadata Descriptor Type 1, as carried by MediaFormat.KEY_HDR_STATIC_INFO.
private fun staticLuminance(bytes: ByteArray?): Pair<String?, String?>? {
    if (bytes == null || bytes.size != 25 || bytes[0].toInt() != 0) return null
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    fun field(index: Int) = buffer.getShort(index).toInt() and 0xffff
    val max = field(17)
    val min = field(19)
    val cll = field(21)
    val fall = field(23)
    return Pair(
        if (max > 0) "${decimal(min / 10000.0, 4)} / $max nits" else null,
        if (cll > 0 || fall > 0) "$cll / $fall nits" else null,
    )
}

private val layerName = Regex("""\b(?:FEL|MEL)\b""")

private fun videoCodecLabel(format: Format): String? {
    val codec =
        format.codecs
            ?.substringBefore(',')
            ?.trim()
            ?.lowercase(Locale.ROOT)
    return when (codec?.substringBefore('.')) {
        "dvhe", "dvh1" -> {
            "HEVC"
        }

        "dvav", "dva1" -> {
            "H.264"
        }

        "dav1" -> {
            "AV1"
        }

        else -> {
            when (val mime = format.sampleMimeType ?: MimeTypes.getVideoMediaMimeType(format.codecs)) {
                MimeTypes.VIDEO_H265 -> "HEVC"
                MimeTypes.VIDEO_H264 -> "H.264"
                MimeTypes.VIDEO_H263 -> "H.263"
                MimeTypes.VIDEO_H266 -> "VVC"
                MimeTypes.VIDEO_AV1 -> "AV1"
                MimeTypes.VIDEO_VP9 -> "VP9"
                MimeTypes.VIDEO_VP8 -> "VP8"
                MimeTypes.VIDEO_MPEG2 -> "MPEG-2"
                MimeTypes.VIDEO_MP4V -> "MPEG-4 Visual"
                MimeTypes.VIDEO_VC1 -> "VC-1"
                MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision"
                else -> codec ?: mime?.substringAfter('/')
            }
        }
    }
}

private fun decoderLabel(
    name: String,
    codec: String?,
): String {
    val id = name.lowercase(Locale.ROOT)
    val format = if ("dolby-vision" in id || "dvhe" in id) "Dolby Vision" else codec
    return when {
        id.startsWith("omx.amlogic.") || id.startsWith("c2.amlogic.") -> {
            listOfNotNull("Amlogic", format, "(HW)").joinToString(" ")
        }

        id.startsWith("omx.google.") || id.startsWith("c2.android.") ||
            id.startsWith("c2.google.") -> {
            listOfNotNull("Android", format, "(SW)").joinToString(" ")
        }

        id.startsWith("ffmpeg") -> {
            listOfNotNull("FFmpeg", format, "(SW)").joinToString(" ")
        }

        else -> {
            name
        }
    }
}

private fun audioStreamLabel(
    format: Format,
    source: MediaStream?,
): String {
    val mime = format.sampleMimeType ?: MimeTypes.getAudioMediaMimeType(format.codecs)
    val codec =
        when (mime) {
            MimeTypes.AUDIO_TRUEHD -> "Dolby TrueHD"
            MimeTypes.AUDIO_AC3 -> "Dolby Digital"
            MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Digital Plus"
            MimeTypes.AUDIO_AC4 -> "Dolby AC-4"
            MimeTypes.AUDIO_DTS -> "DTS"
            MimeTypes.AUDIO_DTS_HD -> source?.profile?.takeIf { it.startsWith("DTS", ignoreCase = true) } ?: "DTS-HD"
            MimeTypes.AUDIO_DTS_X -> "DTS:X"
            MimeTypes.AUDIO_DTS_EXPRESS -> "DTS Express"
            MimeTypes.AUDIO_AAC -> "AAC"
            MimeTypes.AUDIO_MPEG -> "MP3"
            MimeTypes.AUDIO_MPEG_L1 -> "MP1"
            MimeTypes.AUDIO_MPEG_L2 -> "MP2"
            MimeTypes.AUDIO_RAW -> "PCM"
            MimeTypes.AUDIO_OPUS -> "Opus"
            MimeTypes.AUDIO_VORBIS -> "Vorbis"
            else -> mime?.substringAfter('/')?.uppercase(Locale.ROOT) ?: format.codecs
        }
    // Prefer the actual source layout on direct play. For a count alone use Tiny PPI's conventions.
    val count = format.channelCount
    val layout = source?.takeIf { it.channels == count }?.channelLayout?.takeIf { it.isNotBlank() }
    val channels =
        when (layout?.lowercase(Locale.ROOT)) {
            "mono" -> {
                "1.0"
            }

            "stereo" -> {
                "2.0"
            }

            "quad" -> {
                "4.0"
            }

            else -> {
                layout ?: when (count) {
                    1, 2, 4, 5 -> "$count.0"
                    6, 7, 8, 10 -> "${count - 1}.1"
                    else -> count.takeIf { it > 0 }?.let { "$it ch" }
                }
            }
        }
    val stream = listOfNotNull(codec, channels).joinToString(" ").ifBlank { null }
    val rate = format.sampleRate.takeIf { it > 0 }?.let { "${decimal(it / 1000.0)} kHz" }
    return listOfNotNull(stream, rate).joinToString(" · ")
}

private fun audioSinkLabel(encoding: Int): String {
    if (Util.isEncodingLinearPcm(encoding)) return "PCM"
    val codec =
        when (encoding) {
            C.ENCODING_DOLBY_TRUEHD -> "Dolby TrueHD"
            C.ENCODING_AC3 -> "Dolby Digital"
            C.ENCODING_E_AC3 -> "Dolby Digital Plus"
            C.ENCODING_E_AC3_JOC -> "Dolby Digital Plus (Atmos)"
            C.ENCODING_AC4 -> "Dolby AC-4"
            C.ENCODING_DTS -> "DTS"
            C.ENCODING_DTS_HD -> "DTS-HD"
            else -> Util.getEncodingString(encoding).removePrefix("ENCODING_").uppercase(Locale.ROOT)
        }
    return "Passthrough · $codec"
}

@Composable
private fun Heading(
    title: String,
    @DrawableRes icon: Int,
    dolbyVisionWordmark: Boolean = false,
) {
    Row(
        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(14.dp), tint = Color.LightGray)
        if (dolbyVisionWordmark) {
            Icon(
                painterResource(R.drawable.ppi_dv_name),
                contentDescription = "Dolby Vision",
                modifier = Modifier.height(13.dp).width(71.dp),
                tint = Color.White,
            )
        }
        Text(title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Field(
    label: String,
    value: String?,
    colorLayer: Boolean = false,
) {
    if (value.isNullOrBlank()) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, Modifier.weight(.9f), color = Color.LightGray, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1)
        Text(
            remember(value, colorLayer) {
                buildAnnotatedString {
                    append(value)
                    if (colorLayer) {
                        for (match in layerName.findAll(value)) {
                            val tint = if (match.value == "FEL") Color(0xFF81C784) else Color(0xFFFFB74D)
                            addStyle(SpanStyle(color = tint), match.range.first, match.range.last + 1)
                        }
                    }
                }
            },
            Modifier.weight(1.45f),
            color = Color.White,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
