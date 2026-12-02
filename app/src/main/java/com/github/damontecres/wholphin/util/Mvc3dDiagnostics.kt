// SPDX-License-Identifier: GPL-2.0-or-later
@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.media3.exoplayer.audio.AudioSink
import timber.log.Timber
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Blu-ray 3D diagnostics: what the player, its audio output and HDMI did around the 3D sessions (the HDMI switch to
 * frame packing re-plugs HDMI audio), kept in memory and written to a report when 3D playback fails - e.g. a start
 * that sticks because the audio never begins - so the cause can still be found after the system and kernel logs
 * have rolled over. Reports: `<external files>/mvc3d-diag/` (`/sdcard/Android/data/<package>/files/mvc3d-diag/`),
 * the last [MAX_REPORTS]. Only for MVC playback: HDMI from a 3D session start, a player once it plays an MVC
 * track, each until the next title starts ([detach]).
 */
internal object Mvc3dDiagnostics {
    private const val MAX_EVENTS = 400
    private const val MAX_REPORTS = 10
    private const val LOGCAT_LINES = "4000"

    private val events = ArrayDeque<String>()
    private var hdmiReceiver: BroadcastReceiver? = null

    /** One line of the record (and of the log). */
    @Synchronized
    fun note(what: String) {
        if (events.size == MAX_EVENTS) events.removeFirst()
        events.addLast("${stamp(Date())} $what")
        Timber.i("3D diag: %s", what)
    }

    /** Records [player]'s audio and playback events, and HDMI audio plugs, from now on (once per player). */
    fun attach(
        context: Context,
        player: ExoPlayer,
    ) {
        player.removeAnalyticsListener(Listener)
        player.addAnalyticsListener(Listener)
        watchHdmi(context)
    }

    /**
     * Stops recording [player]'s events (on its application thread) and HDMI audio plugs: a new title starts, which
     * attaches them again if it plays an MVC track. The record is kept for a later report.
     */
    fun detach(
        context: Context,
        player: Player?,
    ) {
        (player as? ExoPlayer)?.removeAnalyticsListener(Listener)
        unwatchHdmi(context)
    }

    /** Writes a report (in the background): [reason], the record, the HDMI audio devices, this app's recent log. */
    fun report(
        context: Context,
        reason: String,
    ) {
        note("REPORT: $reason")
        val record = synchronized(this) { events.toList() }
        val app = context.applicationContext
        Thread({ write(app, reason, record) }, "mvc3d-diag").start()
    }

    private fun write(
        context: Context,
        reason: String,
        record: List<String>,
    ) {
        try {
            val dir = (context.getExternalFilesDir("mvc3d-diag") ?: File(context.filesDir, "mvc3d-diag")).apply { mkdirs() }
            val name = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val file = File(dir, "$name.txt")
            file.bufferedWriter().use { w ->
                w.appendLine("Blu-ray 3D diagnostics report ${stamp(Date())}: $reason")
                w.appendLine()
                w.appendLine("== record (oldest first)")
                record.forEach { w.appendLine(it) }
                w.appendLine()
                w.appendLine("== HDMI audio outputs now")
                hdmiDevices(context).forEach { w.appendLine(it) }
                w.appendLine()
                w.appendLine("== this app's log (last $LOGCAT_LINES lines)")
                w.flush()
                // an app reads its own log lines without any permission
                val p = ProcessBuilder("logcat", "-d", "-v", "time", "-t", LOGCAT_LINES).redirectErrorStream(true).start()
                p.inputStream.bufferedReader().use { r -> r.lineSequence().forEach { w.appendLine(it) } }
                p.waitFor()
            }
            dir
                .listFiles { f -> f.name.endsWith(".txt") }
                ?.sortedByDescending { it.name }
                ?.drop(MAX_REPORTS)
                ?.forEach { it.delete() }
            Timber.i("3D diag: report written to %s", file)
        } catch (e: Exception) {
            Timber.w(e, "3D diag: report not written")
        }
    }

    private fun hdmiDevices(context: Context): List<String> {
        val am = context.getSystemService(AudioManager::class.java) ?: return listOf("(no AudioManager)")
        return am
            .getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter {
                it.type == AudioDeviceInfo.TYPE_HDMI || it.type == AudioDeviceInfo.TYPE_HDMI_ARC ||
                    it.type == AudioDeviceInfo.TYPE_LINE_DIGITAL
            }.map {
                "type ${it.type} '${it.productName}': channels ${it.channelCounts.contentToString()}, " +
                    "encodings ${it.encodings.contentToString()}, rates ${it.sampleRates.contentToString()}"
            }.ifEmpty { listOf("(none)") }
    }

    /** Records HDMI audio plugs from now on (the switch to frame packing re-plugs HDMI audio). */
    @Synchronized
    fun watchHdmi(context: Context) {
        if (hdmiReceiver != null) return
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context?,
                    intent: Intent?,
                ) {
                    if (intent?.action == AudioManager.ACTION_HDMI_AUDIO_PLUG && !isInitialStickyBroadcast) {
                        note("HDMI audio ${plug(intent)}")
                    }
                }
            }
        hdmiReceiver = receiver
        val sticky =
            ContextCompat.registerReceiver(
                context.applicationContext,
                receiver,
                IntentFilter(AudioManager.ACTION_HDMI_AUDIO_PLUG),
                ContextCompat.RECEIVER_EXPORTED,
            )
        if (sticky != null) note("HDMI audio (current) ${plug(sticky)}")
    }

    @Synchronized
    private fun unwatchHdmi(context: Context) {
        val receiver = hdmiReceiver ?: return
        hdmiReceiver = null
        runCatching { context.applicationContext.unregisterReceiver(receiver) }
    }

    private fun plug(intent: Intent): String =
        "state ${intent.getIntExtra(AudioManager.EXTRA_AUDIO_PLUG_STATE, -1)}, " +
            "encodings ${intent.getIntArrayExtra(AudioManager.EXTRA_ENCODINGS)?.contentToString()}, " +
            "max channels ${intent.getIntExtra(AudioManager.EXTRA_MAX_CHANNEL_COUNT, -1)}"

    private fun stamp(d: Date) = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(d)

    private fun at(t: EventTime) = "[pos ${t.currentPlaybackPositionMs} ms]"

    private object Listener : AnalyticsListener {
        override fun onPlaybackStateChanged(
            eventTime: EventTime,
            state: Int,
        ) = note("player state $state ${at(eventTime)}")

        override fun onIsPlayingChanged(
            eventTime: EventTime,
            isPlaying: Boolean,
        ) = note("playing $isPlaying ${at(eventTime)}")

        override fun onRenderedFirstFrame(
            eventTime: EventTime,
            output: Any,
            renderTimeMs: Long,
        ) = note("first video frame ${at(eventTime)}")

        override fun onAudioInputFormatChanged(
            eventTime: EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) = note(
            "audio input ${format.sampleMimeType} ${format.channelCount} ch ${format.sampleRate} Hz " +
                "(track ${format.id}, ${format.language}) ${at(eventTime)}",
        )

        override fun onAudioTrackInitialized(
            eventTime: EventTime,
            audioTrackConfig: AudioSink.AudioTrackConfig,
        ) = note("audio output opened: ${config(audioTrackConfig)} ${at(eventTime)}")

        override fun onAudioTrackReleased(
            eventTime: EventTime,
            audioTrackConfig: AudioSink.AudioTrackConfig,
        ) = note("audio output released: ${config(audioTrackConfig)} ${at(eventTime)}")

        override fun onAudioPositionAdvancing(
            eventTime: EventTime,
            playoutStartSystemTimeMs: Long,
        ) = note("audio playing out ${at(eventTime)}")

        override fun onAudioUnderrun(
            eventTime: EventTime,
            bufferSize: Int,
            bufferSizeMs: Long,
            elapsedSinceLastFeedMs: Long,
        ) = note("audio underrun (buffer $bufferSizeMs ms, last feed $elapsedSinceLastFeedMs ms ago) ${at(eventTime)}")

        override fun onAudioSinkError(
            eventTime: EventTime,
            audioSinkError: Exception,
        ) = note("audio sink error: $audioSinkError ${at(eventTime)}")

        override fun onPlayerError(
            eventTime: EventTime,
            error: PlaybackException,
        ) = note("player error ${error.errorCodeName}: ${error.cause ?: error.message} ${at(eventTime)}")

        private fun config(c: AudioSink.AudioTrackConfig) =
            "encoding ${c.encoding}, ${c.sampleRate} Hz, channel mask 0x${Integer.toHexString(c.channelConfig)}, " +
                "buffer ${c.bufferSize} B${if (c.offload) ", offload" else ""}${if (c.tunneling) ", tunneling" else ""}"
    }
}
