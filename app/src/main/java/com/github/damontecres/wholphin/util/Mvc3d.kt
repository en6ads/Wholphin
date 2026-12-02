// SPDX-License-Identifier: GPL-2.0-or-later
@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.PersistableBundle
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorInput
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingExtractorsFactory
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.TrackOutput
import com.github.damontecres.wholphin.preferences.ExperimentalPreferences
import com.github.damontecres.wholphin.preferences.enabled
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import java.nio.ByteBuffer
import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicReference

/**
 * Blu-ray 3D (H.264 MVC, MakeMKV Matroska: both views in each block, an mvcC mapping) played
 * frame packed (HDMI 1.4 3D, 1080p24) on the Fire TV Cube 3 through the hardware MVC decoder.
 *
 * ExoPlayer keeps everything but the video decoding: demuxing, audio (passthrough), its audio clock, seeking,
 * subtitles. The video renderer gets [Mvc3dCodecAdapter] instead of a MediaCodec: it hands the access units
 * (base and dependent view, Annex-B) and each picture's release time (the one a MediaCodec would get) to the
 * native MVC player (libwholphinmvc3d: libmvc3dplay's hardware path), so the pictures are shown at the times
 * ExoPlayer gives them, as for any 2D video (lip sync). The Fire TV AV module's MVC 3D helper (`/dev/mvc3dhw`)
 * switches HDMI to frame packing when the session starts and puts the display back when it ends.
 *
 * Any other stream (2D, Dolby Vision, FEL) never comes here and plays as before. Off unless the helper is there
 * and the experimental setting is on ([enabled]).
 */
object Mvc3d {
    /**
     * The device and build the helper is made for: the Fire TV Cube 3rd gen (gazelle) on Fire OS PS7718 (build
     * fingerprint .../PS7718.xxxx/...).
     */
    val supported: Boolean by lazy { Build.MODEL == "AFTGAZL" && Build.ID.orEmpty().startsWith("PS7718") }

    /** The native player is in this build, and this app may open the helper and the decoder input. */
    fun available(): Boolean = supported && Mvc3dNative.available()

    /** Whether MVC tracks are played in 3D: the helper available and the experimental setting on. */
    fun enabled(experimental: ExperimentalPreferences): Boolean = experimental.enabled { mvcFramePacking } && available()

    private val before2dHook = AtomicReference<(() -> Unit)?>(null)

    /**
     * [hook] runs once, on the playback thread, just before the next video decoder that plays 2D is made on a player
     * made with 3D on (a 2D track, or an MVC track whose 3D session did not start: its base view). Playback, audio
     * included, waits for it, as for a 3D session start: a Blu-ray 3D film that left the refresh rate switch to the
     * helper switches there, before its audio starts. null: none.
     */
    fun before2d(hook: (() -> Unit)?) {
        before2dHook.set(hook)
    }

    internal fun runBefore2d() {
        before2dHook.getAndSet(null)?.invoke()
    }

    /** How long a new session waits for the earlier one to put the display back (it takes about 4 s). */
    private const val EARLIER_SESSION_WAIT_MS = 10_000L

    /** Marks a video Format of a Matroska track with an mvcC mapping. */
    object MvcMarker : Metadata.Entry {
        override fun toString() = "MVC (mvcC)"
    }

    fun isMvc(format: Format): Boolean {
        if (format.sampleMimeType != MimeTypes.VIDEO_H264) return false
        val m = format.metadata ?: return false
        for (i in 0 until m.length()) if (m[i] === MvcMarker) return true
        return false
    }

    /**
     * Marks an MVC track whose base view is the right eye: Matroska StereoMode 14 ("both eyes laced in one block,
     * right eye first", what MakeMKV writes for a Blu-ray playlist with MVC_Base_view_R_flag).
     */
    object RightFirstMarker : Metadata.Entry {
        override fun toString() = "MVC right eye first (StereoMode 14)"
    }

    fun isRightFirst(format: Format): Boolean {
        val m = format.metadata ?: return false
        for (i in 0 until m.length()) if (m[i] === RightFirstMarker) return true
        return false
    }

    /**
     * A 3D session's eye order: [fileRightFirst], the film's own (its base view is the right eye); [flipped], the
     * viewer's flip from the playback menu (as Kodi's "Invert stereoscopic 3D mode (flip eyes)").
     */
    data class Eyes(
        val fileRightFirst: Boolean,
        val flipped: Boolean,
    ) {
        /** The base view goes to the right eye. */
        val rightFirst: Boolean get() = fileRightFirst != flipped
    }

    private val eyesState = MutableStateFlow<Eyes?>(null)

    /** While a 3D session runs, its eye order, else null. */
    val eyes: StateFlow<Eyes?> = eyesState.asStateFlow()

    /** Flips the eyes of the running 3D session, or back to the film's order: false if the helper refused it. */
    fun setFlipped(flipped: Boolean): Boolean {
        synchronized(sessionLock) {
            val s = lastSession ?: return false
            val e = eyesState.value ?: return false
            val n = e.copy(flipped = flipped)
            if (!s.setEyes(n.rightFirst)) {
                Timber.w("3D: the helper did not change the eye order")
                return false
            }
            eyesState.value = n
        }
        Timber.i("3D: eyes %s", if (flipped) "flipped" else "as the film")
        return true
    }

    /** The UI depth in 3D sessions ([StereoUi]), also for the running one at once. */
    fun setUiDepth(px: Int) {
        uiDepthPx = px
        synchronized(sessionLock) {
            stereoUiState.value?.let { stereoUiState.value = it.copy(depthPx = px.toFloat()) }
        }
    }

    /**
     * The UI of a 3D session that shows it over both eyes: drawn once per eye (ui/FramePackedStereo.kt), each copy
     * shifted sideways by [depthPx] in opposite directions (positive: in front of the screen).
     */
    data class StereoUi(
        val depthPx: Float,
    )

    private val stereoUiState = MutableStateFlow<StereoUi?>(null)

    /** While a 3D session shows the UI over both eyes (the MVC 3D helper's ui_3d), else null. */
    val stereoUi: StateFlow<StereoUi?> = stereoUiState.asStateFlow()

    /** The depth of the UI in 3D sessions, px per eye (the experimental setting), see [StereoUi]. */
    @Volatile
    var uiDepthPx = 0
        internal set

    @Volatile
    private var lastSession: NativeMvc3dLink? = null

    /** lastSession and stereoUi together (not this object's lock: startSession holds it while a close runs) */
    private val sessionLock = Any()

    /** A frame packed session (3-6 s: the HDMI mode switch), or null: play 2D. */
    @Synchronized
    internal fun startSession(
        width: Int,
        height: Int,
        compUs: Int,
        rightFirst: Boolean = false,
    ): Mvc3dLink? {
        // the earlier session puts the display back first (a codec re-init, the next title)
        lastSession?.let {
            if (!it.awaitClosed(EARLIER_SESSION_WAIT_MS)) Timber.w("3D: the earlier session is still closing")
        }
        Mvc3dDiagnostics.note("3D session start ${width}x$height")
        val s =
            NativeMvc3dLink.open(width, height, compUs) ?: run {
                Mvc3dDiagnostics.note("3D session did not start: 2D")
                return null
            }
        // the film's eye order, before its first picture (every session starts left first)
        if (rightFirst && !s.setEyes(true)) Timber.w("3D: the helper did not take the right eye first order")
        synchronized(sessionLock) {
            lastSession = s
            stereoUiState.value = if (s.ui3d) StereoUi(uiDepthPx.toFloat()) else null
            eyesState.value = Eyes(fileRightFirst = rightFirst, flipped = false)
        }
        Timber.i("3D: %s eye first", if (rightFirst) "right" else "left")
        Timber.i("3D: UI %s", if (s.ui3d) "drawn per eye, depth $uiDepthPx px" else "hidden by the helper")
        Mvc3dDiagnostics.note("3D session ready (UI ${if (s.ui3d) "per eye" else "hidden"})")
        return s
    }

    /** [session] has put the display back: the UI is 2D again, unless a later session has started. */
    internal fun sessionClosed(session: NativeMvc3dLink) {
        synchronized(sessionLock) {
            if (lastSession === session) {
                stereoUiState.value = null
                eyesState.value = null
            }
        }
    }
}

/** The native MVC player (libwholphinmvc3d), see native/mvc3d. */
internal object Mvc3dNative {
    private val loaded =
        Build.MODEL == "AFTGAZL" &&
            runCatching {
                System.loadLibrary("wholphinmvc3d")
                true
            }.getOrDefault(false)

    fun available(): Boolean = loaded && nativeAvailable()

    external fun nativeAvailable(): Boolean

    external fun nativeOpen(
        width: Int,
        height: Int,
        vsCompUs: Int,
    ): Long

    /** Whether the helper shows the UI over both eyes for this session ([Mvc3d.StereoUi]). */
    external fun nativeUi3d(handle: Long): Boolean

    /** The stream's base view to the right eye (true) or the left one; false if the helper refused it. */
    external fun nativeEyes(
        handle: Long,
        rightFirst: Boolean,
    ): Boolean

    external fun nativeConfig(
        handle: Long,
        buffer: ByteBuffer,
        offset: Int,
        size: Int,
    ): Boolean

    external fun nativeAu(
        handle: Long,
        buffer: ByteBuffer,
        offset: Int,
        size: Int,
        ptsUs: Long,
    ): Boolean

    external fun nativeRender(
        handle: Long,
        ptsUs: Long,
        releaseNs: Long,
    )

    external fun nativeDrop(
        handle: Long,
        ptsUs: Long,
    )

    external fun nativeFlush(handle: Long)

    external fun nativeClose(handle: Long): String
}

/**
 * Whether the last 8 bytes read, [history] (the latest in the low byte), end in "mvcC" as a BlockAddIDType value
 * (element 0x41E7, 4 bytes: 41 E7 84 'mvcC') or as the legacy CodecPrivate extension (a 4-byte big-endian size
 * under 64 KiB, then 'mvcC').
 */
internal fun isMvcCSignature(history: Long): Boolean =
    (history and 0xffffffffL) == MVCC_FOURCC &&
        (((history ushr 32) and 0xffffffL) == 0x41e784L || ((history ushr 48) and 0xffffL) == 0L)

private const val MVCC_FOURCC = 0x6d766343L

/**
 * The value of a Matroska StereoMode element (53 B8, a one byte size 81, the value 0-14) that the last bytes read,
 * [history] (the latest in the low byte), end with; else null.
 */
internal fun mkvStereoMode(history: Long): Int? {
    if ((history ushr 8) and 0xffffffL != 0x53b881L) return null
    val v = (history and 0xff).toInt()
    return if (v <= MKV_STEREO_RIGHT_FIRST) v else null
}

/** StereoMode 14: both eyes laced in one block, the right eye first (13: the left eye first). */
internal const val MKV_STEREO_RIGHT_FIRST = 14

private const val MKV_CLUSTER_ID = 0x1f43b675L

/**
 * The timestamp of a Matroska Cluster whose size vint starts at [p] (after the Cluster ID 1F 43 B6 75), from its
 * first child, a Timestamp element (E7, 1-8 bytes), in us at the usual 1 ms TimestampScale; null if [b] holds no
 * such header there.
 */
internal fun mkvClusterTimeUs(
    b: ByteArray,
    p: Int,
): Long? {
    if (p < 0 || p >= b.size) return null
    val first = b[p].toInt() and 0xff
    if (first == 0) return null
    val len = Integer.numberOfLeadingZeros(first) - 23
    if (len !in 1..8) return null
    var q = p + len
    if (q + 1 >= b.size || b[q].toInt() and 0xff != 0xe7) return null
    val tl = b[q + 1].toInt() and 0xff
    if (tl !in 0x81..0x88) return null
    q += 2
    if (q + (tl - 0x80) > b.size) return null
    var v = 0L
    for (k in 0 until tl - 0x80) v = (v shl 8) or (b[q + k].toLong() and 0xff)
    return v * 1000
}

/** Puts [Mvc3d.MvcMarker] on video tracks of streams that have an mvcC block addition mapping (or the legacy
 *  CodecPrivate extension): the bytes "mvcC" in the stream's first MB; [Mvc3d.RightFirstMarker] too when the
 *  stream's headers have StereoMode 14. */
class Mvc3dExtractorsFactory(
    delegate: ExtractorsFactory,
) : ForwardingExtractorsFactory(delegate) {
    override fun createExtractors(): Array<Extractor> = wrap(super.createExtractors())

    override fun createExtractors(
        uri: Uri,
        responseHeaders: Map<String, List<String>>,
    ): Array<Extractor> = wrap(super.createExtractors(uri, responseHeaders))

    private fun wrap(extractors: Array<Extractor>): Array<Extractor> = Array(extractors.size) { MvcSniffingExtractor(extractors[it]) }
}

private class MvcSniffingExtractor(
    delegate: Extractor,
) : ForwardingExtractor(delegate) {
    @Volatile var seen = false

    /** The eye order is known: a StereoMode after the mvcC mapping, the first Cluster, or the sniff limit. */
    private var eyesKnown = false

    /** The last StereoMode in the stream's headers (-1: none). */
    private var stereoMode = -1
    private var wrapped: ExtractorInput? = null
    private var wrapper: ExtractorInput? = null

    // Corrupt-data recovery, MVC (3D) streams only. A damaged stretch inside a cluster (MI Fallout 3D:
    // ~1.5 MB of garbage at 51:54.8, an element 0xDF "sized" 192 MB) sends media3's Matroska reader far past the
    // cluster, where it parses junk until something throws (there "CodecId is missing in TrackEntry") and the
    // player gives up (Wholphin then transcoded, 2D). Instead: go back to the end of the last good sample, scan
    // for the next Cluster header with a plausible timestamp, reset the parser there and keep going. Video
    // waits for the next key frame. The decoder and the 3D session never notice beyond a short skip.
    private var curInput: ExtractorInput? = null
    private var guard: GuardInput? = null
    private var lastGoodPos = -1L
    private var lastGoodUs = C.TIME_UNSET
    private var resyncPending = false
    private var dropVideoUntilKey = false
    private var recoveries = 0
    private var firstRecoveryMs = 0L

    override fun init(output: ExtractorOutput) {
        super.init(
            object : ForwardingExtractorOutput(output) {
                override fun track(
                    id: Int,
                    type: Int,
                ): TrackOutput {
                    val t = super.track(id, type)
                    val video = type == C.TRACK_TYPE_VIDEO
                    return object : ForwardingTrackOutput(t) {
                        override fun format(format: Format) {
                            if (video && seen && format.sampleMimeType == MimeTypes.VIDEO_H264 && !Mvc3d.isMvc(format)) {
                                val rightFirst = stereoMode == MKV_STEREO_RIGHT_FIRST
                                val eye = if (rightFirst) "right" else "left"
                                Timber.i("3D: MVC video track ${format.width}x${format.height}, $eye eye first")
                                val marks =
                                    if (rightFirst) arrayOf(Mvc3d.MvcMarker, Mvc3d.RightFirstMarker) else arrayOf(Mvc3d.MvcMarker)
                                val md =
                                    format.metadata?.copyWithAppendedEntries(*marks)
                                        ?: Metadata(*marks)
                                super.format(format.buildUpon().setMetadata(md).build())
                            } else {
                                super.format(format)
                            }
                        }

                        override fun sampleMetadata(
                            timeUs: Long,
                            flags: Int,
                            size: Int,
                            offset: Int,
                            cryptoData: TrackOutput.CryptoData?,
                        ) {
                            if (seen) {
                                if (lastGoodUs != C.TIME_UNSET && timeUs != C.TIME_UNSET &&
                                    (timeUs > lastGoodUs + MAX_JUMP_US || timeUs < lastGoodUs - MAX_JUMP_US)
                                ) {
                                    throw ParserException.createForMalformedContainer(
                                        "mvc3d: implausible sample time $timeUs after $lastGoodUs",
                                        null,
                                    )
                                }
                                if (video && dropVideoUntilKey) {
                                    if (flags and C.BUFFER_FLAG_KEY_FRAME == 0) return
                                    dropVideoUntilKey = false
                                    Timber.i("3D: recovered: video resumes at key frame ${timeUs / 1000} ms")
                                }
                                super.sampleMetadata(timeUs, flags, size, offset, cryptoData)
                                curInput?.let { lastGoodPos = it.position }
                                if (timeUs != C.TIME_UNSET && (lastGoodUs == C.TIME_UNSET || timeUs > lastGoodUs)) {
                                    lastGoodUs = timeUs
                                }
                                return
                            }
                            super.sampleMetadata(timeUs, flags, size, offset, cryptoData)
                        }
                    }
                }
            },
        )
    }

    override fun seek(
        position: Long,
        timeUs: Long,
    ) {
        lastGoodPos = -1L
        lastGoodUs = C.TIME_UNSET
        resyncPending = false
        dropVideoUntilKey = false
        super.seek(position, timeUs)
    }

    override fun read(
        input: ExtractorInput,
        seekPosition: PositionHolder,
    ): Int {
        if (!seen || !eyesKnown) {
            if (input.position > SNIFF_LIMIT) {
                if (!seen) return super.read(input, seekPosition)
                eyesKnown = true
            } else {
                if (wrapped !== input) {
                    wrapped = input
                    wrapper = SniffInput(input)
                }
                return super.read(wrapper!!, seekPosition)
            }
        }
        if (resyncPending) {
            resyncPending = false
            val tsUs =
                resyncToCluster(input) ?: throw ParserException.createForMalformedContainer(
                    "mvc3d: no cluster found after corrupt data",
                    null,
                )
            Timber.w("3D: recovered: resuming at cluster ${input.position} (${tsUs / 1000} ms)")
            super.seek(input.position, tsUs)
            dropVideoUntilKey = true
        }
        val g = guard?.takeIf { it.base === input } ?: GuardInput(input).also { guard = it }
        curInput = input
        try {
            return super.read(g, seekPosition)
        } catch (e: ParserException) {
            return recover(e, input, seekPosition)
        } catch (e: IllegalStateException) {
            return recover(
                ParserException.createForMalformedContainer("mvc3d: ${e.javaClass.simpleName}: ${e.message}", e),
                input,
                seekPosition,
            )
        } catch (e: IllegalArgumentException) {
            return recover(
                ParserException.createForMalformedContainer("mvc3d: ${e.javaClass.simpleName}: ${e.message}", e),
                input,
                seekPosition,
            )
        } catch (e: IndexOutOfBoundsException) {
            return recover(
                ParserException.createForMalformedContainer("mvc3d: ${e.javaClass.simpleName}: ${e.message}", e),
                input,
                seekPosition,
            )
        } finally {
            curInput = null
        }
    }

    private fun recover(
        e: ParserException,
        input: ExtractorInput,
        seekPosition: PositionHolder,
    ): Int {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - firstRecoveryMs > RECOVERY_WINDOW_MS) {
            firstRecoveryMs = now
            recoveries = 0
        }
        if (lastGoodPos < 0 || ++recoveries > MAX_RECOVERIES) {
            Timber.e(e, "3D: corrupt data, not recoverable here (lastGood=$lastGoodPos, tries=$recoveries)")
            throw e
        }
        Timber.w("3D: corrupt data at ${input.position} (${e.message}); rescanning from $lastGoodPos (${lastGoodUs / 1000} ms)")
        resyncPending = true
        seekPosition.position = lastGoodPos
        return Extractor.RESULT_SEEK
    }

    /**
     * Skips [input] to the next Cluster header (1F 43 B6 75, size, Timestamp E7) near [lastGoodUs]; its time in us.
     * Reads up to [MAX_SCAN] on the loading thread (the damaged stretch that made this was 1.5 MB).
     */
    private fun resyncToCluster(input: ExtractorInput): Long? {
        val buf = ByteArray(SCAN_CHUNK)
        var scanned = 0L
        while (scanned < MAX_SCAN) {
            input.resetPeekPosition()
            var n = 0
            while (n < buf.size) {
                val r = input.peek(buf, n, buf.size - n)
                if (r == C.RESULT_END_OF_INPUT) break
                n += r
            }
            input.resetPeekPosition()
            if (n < 24) return null
            for (i in 0..n - 24) {
                if (buf[i] != 0x1f.toByte() || buf[i + 1] != 0x43.toByte() ||
                    buf[i + 2] != 0xb6.toByte() || buf[i + 3] != 0x75.toByte()
                ) {
                    continue
                }
                val ts = mkvClusterTimeUs(buf, i + 4) ?: continue
                if (lastGoodUs != C.TIME_UNSET && (ts < lastGoodUs - 2_000_000L || ts > lastGoodUs + MAX_JUMP_US)) continue
                input.skipFully(i)
                return ts
            }
            val adv = n - 23
            input.skipFully(adv)
            scanned += adv
        }
        return null
    }

    /**
     * Refuses the huge skips a corrupt element size causes once samples flow: nothing in a MakeMKV 3D rip skips
     * [MAX_SKIP] there (large attachments after the first cluster would, and end playback with this error).
     */
    private inner class GuardInput(
        val base: ExtractorInput,
    ) : ForwardingExtractorInput(base) {
        private fun check(length: Int) {
            if (lastGoodPos >= 0 && (length < 0 || length > MAX_SKIP)) {
                throw ParserException.createForMalformedContainer("mvc3d: skip of $length bytes at $position", null)
            }
        }

        override fun skip(length: Int): Int {
            check(length)
            return super.skip(length)
        }

        override fun skipFully(length: Int) {
            check(length)
            super.skipFully(length)
        }

        override fun skipFully(
            length: Int,
            allowEndOfInput: Boolean,
        ): Boolean {
            check(length)
            return super.skipFully(length, allowEndOfInput)
        }
    }

    private inner class SniffInput(
        input: ExtractorInput,
    ) : ForwardingExtractorInput(input) {
        /** The last 8 bytes read (in stream order) */
        private var hist = 0L

        /**
         * "mvcC" where a stream with an MVC track has it ([isMvcCSignature]), not just anywhere; then its eye order,
         * the StereoMode of the headers (before or after the mapping), up to the first Cluster.
         */
        private fun scan(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
            if (seen && eyesKnown) return
            var h = hist
            for (i in off until off + len) {
                h = (h shl 8) or (b[i].toLong() and 0xff)
                if (!seen && isMvcCSignature(h)) seen = true
                mkvStereoMode(h)?.let {
                    stereoMode = it
                    if (seen) eyesKnown = true
                }
                if ((h and 0xffffffffL) == MKV_CLUSTER_ID) eyesKnown = true
                if (seen && eyesKnown) break
            }
            hist = h
        }

        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            val n = super.read(buffer, offset, length)
            if (n > 0) scan(buffer, offset, n)
            return n
        }

        override fun readFully(
            target: ByteArray,
            offset: Int,
            length: Int,
            allowEndOfInput: Boolean,
        ): Boolean {
            val r = super.readFully(target, offset, length, allowEndOfInput)
            if (r) scan(target, offset, length)
            return r
        }

        override fun readFully(
            target: ByteArray,
            offset: Int,
            length: Int,
        ) {
            super.readFully(target, offset, length)
            scan(target, offset, length)
        }
    }

    companion object {
        const val SNIFF_LIMIT = 1L shl 20
        const val MAX_JUMP_US = 120_000_000L
        const val MAX_SKIP = 64 shl 20
        const val SCAN_CHUNK = 256 shl 10
        const val MAX_SCAN = 256L shl 20
        const val MAX_RECOVERIES = 8
        const val RECOVERY_WINDOW_MS = 60_000L
    }
}

/**
 * The video renderer with Blu-ray 3D on. MVC tracks are never tunneled: [Mvc3dCodecAdapter] needs the renderer's
 * release times. Every other track keeps the tunneling setting.
 */
class Mvc3dVideoRenderer(
    builder: MediaCodecVideoRenderer.Builder,
) : MediaCodecVideoRenderer(builder) {
    override fun supportsFormat(
        mediaCodecSelector: MediaCodecSelector,
        format: Format,
    ): Int {
        val c = super.supportsFormat(mediaCodecSelector, format)
        if (!Mvc3d.isMvc(format)) return c
        return RendererCapabilities.create(
            RendererCapabilities.getFormatSupport(c),
            RendererCapabilities.getAdaptiveSupport(c),
            RendererCapabilities.TUNNELING_NOT_SUPPORTED,
            RendererCapabilities.getHardwareAccelerationSupport(c),
            RendererCapabilities.getDecoderSupport(c),
            RendererCapabilities.getAudioOffloadSupport(c),
        )
    }
}

/** MVC tracks to [Mvc3dCodecAdapter] when the 3D session starts; everything else (and a failed start) to [delegate]. */
class Mvc3dCodecAdapterFactory(
    private val context: Context,
    private val delegate: MediaCodecAdapter.Factory,
) : MediaCodecAdapter.Factory {
    override fun createAdapter(configuration: MediaCodecAdapter.Configuration): MediaCodecAdapter {
        val f = configuration.format
        if (!Mvc3d.isMvc(f) || f.drmInitData != null || configuration.surface == null || !Mvc3d.available()) {
            return create2d(configuration)
        }
        val w = if (f.width > 0) f.width else 1920
        val h = if (f.height > 0) f.height else 1080
        Timber.i("3D: MVC track ${w}x$h: starting the 3D session")
        // ExoPlayer snaps release times to Android's vsync (59.94 Hz here, the 24 Hz frame packed mode is set
        // behind its back) and releases 80% of one early: the native player smooths the times and adds that back
        val refresh =
            runCatching {
                (context.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager)
                    .getDisplay(android.view.Display.DEFAULT_DISPLAY)
                    .refreshRate
            }.getOrNull()?.takeIf { it > 10f } ?: 59.94f
        val compUs = (0.8 * 1_000_000.0 / refresh).toInt()
        Mvc3dDiagnostics.watchHdmi(context)
        val session = Mvc3d.startSession(w, h, compUs, Mvc3d.isRightFirst(f))
        if (session == null) {
            Timber.w("3D: session did not start: 2D (base view)")
            return create2d(configuration)
        }
        val csd =
            buildList {
                for (k in listOf("csd-0", "csd-1")) configuration.mediaFormat.getByteBuffer(k)?.let { add(it) }
            }
        val maxIn =
            if (configuration.mediaFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                configuration.mediaFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
            } else {
                0
            }
        return Mvc3dCodecAdapter(session, w, h, maxOf(maxIn * 2, 6 shl 20), csd)
    }

    private fun create2d(configuration: MediaCodecAdapter.Configuration): MediaCodecAdapter {
        Mvc3d.runBefore2d()
        return delegate.createAdapter(configuration)
    }
}

/** A 3D session as [Mvc3dCodecAdapter] uses it: its input and the renderer's decisions, by message. */
internal interface Mvc3dLink {
    /** False once the session broke: the adapter then fails like a decoder. */
    val alive: Boolean

    /** One message ([M_CONFIG], [M_AU], ...); false once the session is gone. */
    fun send(
        type: Int,
        a: Long,
        b: Long,
        data: ByteBuffer? = null,
    ): Boolean

    /** Ends the session (the display goes back; not waited for here). */
    fun close()

    companion object {
        /** Codec configuration (Annex-B SPS / PPS / subset SPS), [data]. */
        const val M_CONFIG = 1

        /** An access unit, [data], pts a (us). */
        const val M_AU = 2

        /** A seek. */
        const val M_FLUSH = 3
        const val M_EOS = 6

        /** Show the picture of pts a at CLOCK_MONOTONIC ns b (0: now). */
        const val M_RENDER = 8

        /** The picture of pts a is not shown. */
        const val M_DROP = 9
    }
}

/** A session of the native player; its buffers must be direct. */
internal class NativeMvc3dLink private constructor(
    private var handle: Long,
    /** The helper shows the UI over both eyes for this session: the player draws it once per eye. */
    val ui3d: Boolean,
) : Mvc3dLink {
    @Volatile
    override var alive = true
        private set

    private var closer: Thread? = null

    @Synchronized
    override fun send(
        type: Int,
        a: Long,
        b: Long,
        data: ByteBuffer?,
    ): Boolean {
        val h = handle
        if (h == 0L || !alive) return false
        when (type) {
            Mvc3dLink.M_CONFIG -> {
                val d = data?.let(::direct) ?: return true
                if (!Mvc3dNative.nativeConfig(h, d, d.position(), d.remaining())) alive = false
            }

            Mvc3dLink.M_AU -> {
                val d = data?.let(::direct) ?: return true
                if (!Mvc3dNative.nativeAu(h, d, d.position(), d.remaining(), a)) {
                    Timber.w("3D: the session refused an access unit")
                    alive = false
                }
            }

            Mvc3dLink.M_FLUSH -> {
                Mvc3dNative.nativeFlush(h)
            }

            Mvc3dLink.M_RENDER -> {
                Mvc3dNative.nativeRender(h, a, b)
            }

            Mvc3dLink.M_DROP -> {
                Mvc3dNative.nativeDrop(h, a)
            }

            Mvc3dLink.M_EOS -> {
                Timber.i("3D: end of stream")
            }
        }
        return alive
    }

    /** The native player stops in the background: the helper takes ~3 s to put the display back. */
    @Synchronized
    override fun close() {
        val h = handle
        if (h == 0L) return
        handle = 0L
        alive = false
        closer =
            Thread({
                val stats = Mvc3dNative.nativeClose(h)
                Timber.i("3D: session closed: %s", stats)
                Mvc3dDiagnostics.note("3D session closed, display back: $stats")
                Mvc3d.sessionClosed(this)
            }, "mvc3d-close").also {
                it.start()
            }
    }

    /** The stream's base view to the right eye (true) or the left one; false if the session refused it. */
    @Synchronized
    fun setEyes(rightFirst: Boolean): Boolean {
        val h = handle
        return h != 0L && alive && Mvc3dNative.nativeEyes(h, rightFirst)
    }

    /** Whether the session's close has finished (the display is back) within [ms]. */
    fun awaitClosed(ms: Long): Boolean {
        val t = synchronized(this) { closer } ?: return handle == 0L
        return try {
            t.join(ms)
            !t.isAlive
        } catch (_: InterruptedException) {
            false
        }
    }

    companion object {
        /** A frame packed session (blocks 3-6 s), or null. */
        fun open(
            width: Int,
            height: Int,
            vsCompUs: Int,
        ): NativeMvc3dLink? {
            val h = Mvc3dNative.nativeOpen(width, height, vsCompUs)
            if (h == 0L) {
                Timber.w("3D: the MVC 3D helper did not start a frame packed session")
                return null
            }
            Timber.i("3D: session ready")
            return NativeMvc3dLink(h, Mvc3dNative.nativeUi3d(h))
        }

        /** The native player reads direct buffers only: a heap buffer is copied. */
        private fun direct(b: ByteBuffer): ByteBuffer =
            if (b.isDirect) {
                b
            } else {
                ByteBuffer.allocateDirect(b.remaining()).put(b.duplicate()).also { it.flip() }
            }
    }
}

/**
 * A MediaCodecAdapter without a MediaCodec: input to the 3D session, an "output buffer" per access unit in presentation
 * order (a small reorder window), the renderer's release of it (time, or drop) to the session. The renderer's lead is
 * kept to [MAX_LEAD] access units.
 */
internal class Mvc3dCodecAdapter(
    private val session: Mvc3dLink,
    private val width: Int,
    private val height: Int,
    inputCapacity: Int,
    private val csd: List<ByteBuffer>,
) : MediaCodecAdapter {
    private val inputs = Array(N_INPUT) { ByteBuffer.allocateDirect(inputCapacity) }
    private val freeInputs = ArrayDeque<Int>().apply { for (i in 0 until N_INPUT) add(i) }
    private val reorder = PriorityQueue<Long>()
    private val outputs = HashMap<Int, Long>()
    private var nextOutput = 0
    private var inFlight = 0
    private var formatReported = false
    private var eosQueued = false
    private var eosOut = false
    private var lastPts = 0L
    private var configSent = false
    private var broken = false

    private fun check() {
        if (broken || !session.alive) {
            broken = true
            throw IllegalStateException("Blu-ray 3D: the 3D session ended")
        }
    }

    private fun sendConfig() {
        if (configSent || csd.isEmpty()) return
        val total = csd.sumOf { it.remaining() }
        val b = ByteBuffer.allocateDirect(total)
        for (c in csd) b.put(c.duplicate())
        b.flip()
        if (!session.send(Mvc3dLink.M_CONFIG, 0, 0, b)) broken = true
        configSent = true
    }

    @Synchronized
    override fun dequeueInputBufferIndex(): Int {
        check()
        if (eosQueued || freeInputs.isEmpty() || inFlight >= MAX_LEAD) return MediaCodec.INFO_TRY_AGAIN_LATER
        return freeInputs.removeFirst()
    }

    @Synchronized
    override fun dequeueOutputBufferIndex(bufferInfo: MediaCodec.BufferInfo): Int {
        check()
        if (!formatReported) {
            formatReported = true
            return MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
        }
        if (reorder.size > REORDER || (eosQueued && reorder.isNotEmpty())) {
            val pts = reorder.poll()!!
            val idx = nextOutput++
            outputs[idx] = pts
            bufferInfo.set(0, 1, pts, 0)
            return idx
        }
        if (eosQueued && !eosOut) {
            eosOut = true
            val idx = nextOutput++
            bufferInfo.set(0, 0, lastPts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            return idx
        }
        return MediaCodec.INFO_TRY_AGAIN_LATER
    }

    override fun getOutputFormat(): MediaFormat = MediaFormat.createVideoFormat(MimeTypes.VIDEO_RAW, width, height)

    override fun getInputBuffer(index: Int): ByteBuffer? = inputs.getOrNull(index)

    override fun getOutputBuffer(index: Int): ByteBuffer? = null

    @Synchronized
    override fun queueInputBuffer(
        index: Int,
        offset: Int,
        size: Int,
        presentationTimeUs: Long,
        flags: Int,
    ) {
        check()
        val b = inputs[index]
        try {
            if (flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                eosQueued = true
                session.send(Mvc3dLink.M_EOS, 0, 0)
                return
            }
            val data = b.duplicate()
            data.limit(offset + size).position(offset)
            if (flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                if (!session.send(Mvc3dLink.M_CONFIG, 0, 0, data)) broken = true
                configSent = true
                return
            }
            if (size <= 0) return
            sendConfig()
            if (!session.send(Mvc3dLink.M_AU, presentationTimeUs, 0, data)) {
                broken = true
                return
            }
            reorder.add(presentationTimeUs)
            if (presentationTimeUs > lastPts) lastPts = presentationTimeUs
            inFlight++
        } finally {
            b.clear()
            freeInputs.addLast(index)
        }
    }

    override fun queueSecureInputBuffer(
        index: Int,
        offset: Int,
        info: androidx.media3.decoder.CryptoInfo,
        presentationTimeUs: Long,
        flags: Int,
    ): Unit = throw IllegalStateException("Blu-ray 3D: encrypted streams are not supported")

    @Synchronized
    private fun release(
        index: Int,
        render: Boolean,
        atNs: Long,
    ) {
        val pts = outputs.remove(index) ?: return
        inFlight--
        if (!session.send(if (render) Mvc3dLink.M_RENDER else Mvc3dLink.M_DROP, pts, atNs)) broken = true
    }

    override fun releaseOutputBuffer(
        index: Int,
        render: Boolean,
    ) = release(index, render, 0)

    override fun releaseOutputBuffer(
        index: Int,
        renderTimeStampNs: Long,
    ) = release(index, true, renderTimeStampNs)

    @Synchronized
    override fun flush() {
        reorder.clear()
        outputs.clear()
        inFlight = 0
        eosQueued = false
        eosOut = false
        freeInputs.clear()
        for (i in 0 until N_INPUT) {
            inputs[i].clear()
            freeInputs.add(i)
        }
        formatReported = true
        if (!session.send(Mvc3dLink.M_FLUSH, 0, 0)) broken = true
        // the decoder is opened again: the stream config before the next access unit
        configSent = false
    }

    override fun release() {
        Timber.i("3D: codec released")
        session.close()
    }

    override fun setOnFrameRenderedListener(
        listener: MediaCodecAdapter.OnFrameRenderedListener,
        handler: Handler,
    ) {
    }

    override fun setOutputSurface(surface: Surface) {}

    override fun detachOutputSurface() {}

    override fun setParameters(params: Bundle) {}

    override fun setVideoScalingMode(scalingMode: Int) {}

    override fun needsReconfiguration(): Boolean = false

    override fun getMetrics(): PersistableBundle = PersistableBundle()

    override fun subscribeToVendorParameters(names: MutableList<String>) {}

    override fun unsubscribeFromVendorParameters(names: MutableList<String>) {}

    companion object {
        const val N_INPUT = 3
        const val REORDER = 6
        const val MAX_LEAD = 30
    }
}
