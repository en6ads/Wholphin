@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.services

import android.content.Context
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.SynchronousMediaCodecAdapter
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.FlacStreamMetadata
import androidx.media3.session.MediaSession
import com.github.damontecres.wholphin.BuildConfig
import com.github.damontecres.wholphin.mpv.MpvPlayer
import com.github.damontecres.wholphin.preferences.AppPreferences
import com.github.damontecres.wholphin.preferences.AssPlaybackMode
import com.github.damontecres.wholphin.preferences.MediaExtensionStatus
import com.github.damontecres.wholphin.preferences.PlayerBackend
import com.github.damontecres.wholphin.preferences.UsbDirectDownmix
import com.github.damontecres.wholphin.preferences.get
import com.github.damontecres.wholphin.services.hilt.AuthOkHttpClient
import com.github.damontecres.wholphin.util.BitstreamFilter
import com.github.damontecres.wholphin.util.BitstreamFilteringCodecAdapterFactory
import com.github.damontecres.wholphin.util.CubeAudioOutputProvider
import com.github.damontecres.wholphin.util.CubeAudioTrackBufferSizeProvider
import com.github.damontecres.wholphin.util.DolbyVisionProfile7Conversion
import com.github.damontecres.wholphin.util.DolbyVisionProfile7ExtractorsFactory
import com.github.damontecres.wholphin.util.DolbyVisionProfile7Filter
import com.github.damontecres.wholphin.util.FireTvFel
import com.github.damontecres.wholphin.util.FireTvFelAnalyticsListener
import com.github.damontecres.wholphin.util.FireTvFelCodecAdapterFactory
import com.github.damontecres.wholphin.util.HdmiReconnectAudioSink
import com.github.damontecres.wholphin.util.Hdr10PlusMaskingFilter
import com.github.damontecres.wholphin.util.Mvc3d
import com.github.damontecres.wholphin.util.Mvc3dCodecAdapterFactory
import com.github.damontecres.wholphin.util.Mvc3dExtractorsFactory
import com.github.damontecres.wholphin.util.Mvc3dVideoRenderer
import com.github.damontecres.wholphin.util.NativeP7Track
import com.github.damontecres.wholphin.util.TrueHdIecOutputProvider
import com.github.damontecres.wholphin.util.TrueHdIecTrackFormat
import com.github.damontecres.wholphin.util.WholphinDispatchers
import com.github.damontecres.wholphin.util.usb.UsbAudioNative
import com.github.damontecres.wholphin.util.usb.UsbDirect
import com.github.damontecres.wholphin.util.usb.UsbDirectOutputProvider
import com.github.damontecres.wholphin.util.usb.UsbDirectVolume
import com.github.damontecres.wholphin.util.usb.UsbDownmix
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.factory.AssRenderersFactory
import io.github.peerless2012.ass.media.kt.withAssMkvSupport
import io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory
import io.github.peerless2012.ass.media.type.AssRenderType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import timber.log.Timber
import java.lang.reflect.Constructor
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Constructs a [Player] instance for video playback
 */
@Singleton
class PlayerFactory
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        @param:AuthOkHttpClient private val authOkHttpClient: OkHttpClient,
        private val deviceProfileService: DeviceProfileService,
        private val usbDirect: UsbDirect,
    ) {
        @Volatile
        var currentPlayer: Player? = null
            private set

        /** Whether the player played when a USB DAC was plugged in, to play on once it is taken. */
        private var playingWhenDacSwitched = false

        /** The music player ([createAudioPlayer]), and whether it was built for direct USB output. */
        private var audioPlayer: Player? = null
        private var audioPlayerUsbDirect = false

        /** The player a USB DAC plays for: the video's while it is open, else the music's (a video stops music). */
        private fun dacPlayer(): Player? = currentPlayer?.takeUnless { it.isReleased } ?: audioPlayer

        init {
            // The USB DAC unplugged while it played: pause, rather than go on from the TV
            usbDirect.onLost = { dacPlayer()?.pause() }
            // A DAC plugged in while the player plays, or the player's Direct USB entry turned on or off: paused while
            // the DAC is taken (Android asks for permission) or handed back. The output in use then fails at its next
            // write and the next one plays to the DAC, or to Android's audio (UsbDirectOutputProvider).
            usbDirect.onSwitching = {
                playingWhenDacSwitched = dacPlayer()?.playWhenReady == true
                dacPlayer()?.pause()
            }
            usbDirect.onSwitched = { if (playingWhenDacSwitched) dacPlayer()?.play() }
        }

        /** Playback ended: a USB DAC held for direct output goes back to Android. */
        fun releaseUsbDac() = usbDirect.close()

        /**
         * The player's Direct USB entry: off, the USB DAC goes back to Android while the video plays on through Android's
         * audio; on again, it is taken back. For this playback only: the next player takes the DAC as its setting says.
         */
        suspend fun switchUsbDac(on: Boolean) = if (on) usbDirect.takeBack() else usbDirect.handBack()

        /** Direct USB output's switch, in a build with the native USB library. */
        fun usbDirectOn(appPreferences: AppPreferences): Boolean =
            appPreferences.experimentalPreferences.get { this.usbDirect } == true && UsbAudioNative.isAvailable

        /**
         * Takes the USB DAC for a player built for direct USB output: one plugged in, now or while it plays, is taken
         * from Android for it (UsbDirect). Sets its downmix and volume control too.
         */
        private suspend fun takeUsbDac(
            appPreferences: AppPreferences,
            usbDirectOn: Boolean,
        ) {
            usbDirect.downmix = usbDownmix(appPreferences.experimentalPreferences.usbDirectDownmix)
            usbDirect.take(usbDirectOn)
            // Its volume control, off by default: the audio then goes to the DAC as decoded
            UsbDirectVolume.configure(
                enabled = usbDirectOn && appPreferences.experimentalPreferences.get { usbDirectVolumeControl } == true,
                db = appPreferences.experimentalPreferences.usbDirectVolumeDb,
            )
        }

        /**
         * Music starts: the USB DAC is taken for it as for a video, when the music player was built with Direct USB
         * output's switch on. It is built the first time music plays: the switch turned on after that applies to music
         * from the app's next start.
         */
        suspend fun takeUsbDacForMusic(appPreferences: AppPreferences) {
            if (audioPlayerUsbDirect) takeUsbDac(appPreferences, usbDirectOn(appPreferences))
        }

        /** Music stopped: a USB DAC held for it goes back to Android. */
        fun releaseUsbDacForMusic() {
            if (audioPlayerUsbDirect) usbDirect.close()
        }

        suspend fun createVideoPlayer(
            backend: PlayerBackend,
            appPreferences: AppPreferences,
            nativeP7Track: MutableStateFlow<NativeP7Track?> = MutableStateFlow(null),
        ): PlayerCreation {
            val prefs = appPreferences.playbackPreferences
            withContext(WholphinDispatchers.Main) {
                if (currentPlayer?.isReleased == false) {
                    Timber.w("Player was not released before trying to create a new one!")
                    currentPlayer?.release()
                }
            }
            var assHandler: AssHandler? = null
            val newPlayer =
                when (backend) {
                    PlayerBackend.PREFER_MPV,
                    PlayerBackend.MPV,
                    -> {
                        usbDirect.take(enabled = false) // mpv plays through Android's audio
                        val enableHardwareDecoding = prefs.mpvOptions.enableHardwareDecoding
                        val useGpuNext = prefs.mpvOptions.useGpuNext
                        MpvPlayer(context, enableHardwareDecoding, useGpuNext)
                    }

                    PlayerBackend.EXO_PLAYER,
                    PlayerBackend.UNRECOGNIZED,
                    -> {
                        val extensions = prefs.overrides.mediaExtensionsEnabled
                        val useLibAss =
                            prefs.overrides.assPlaybackMode == AssPlaybackMode.ASS_LIBASS
                        val decodeAv1 = prefs.overrides.decodeAv1
                        val preferDolbyVision =
                            appPreferences.experimentalPreferences
                                .get { preferDolbyVisionOverHdr10Plus } ?: false
                        val convertDolbyVisionProfile7 =
                            DolbyVisionProfile7Conversion.isWanted(
                                appPreferences.experimentalPreferences,
                                deviceProfileService.mediaCodecCapabilitiesTest,
                            )
                        val mvc3d = Mvc3d.enabled(appPreferences.experimentalPreferences)
                        val trueHdMatPacking =
                            appPreferences.experimentalPreferences.get { truehdMatPacking } ?: false
                        if (mvc3d) Mvc3d.uiDepthPx = appPreferences.experimentalPreferences.mvcUiDepth
                        // Direct USB output, with its own switch (off by default)
                        val usbDirectOn = usbDirectOn(appPreferences)
                        takeUsbDac(appPreferences, usbDirectOn)
                        Timber.v(
                            "extensions=%s, assPlaybackMode=%s, convertDolbyVisionProfile7=%s, mvc3d=%s, " +
                                "trueHdMatPacking=%s, usbDirect=%s",
                            extensions,
                            prefs.overrides.assPlaybackMode,
                            convertDolbyVisionProfile7,
                            mvc3d,
                            trueHdMatPacking,
                            usbDirectOn,
                        )
                        val rendererMode =
                            when (extensions) {
                                MediaExtensionStatus.MES_FALLBACK -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
                                MediaExtensionStatus.MES_PREFERRED -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                                MediaExtensionStatus.MES_DISABLED -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
                                else -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
                            }
                        val dataSourceFactory = DefaultDataSource.Factory(context)
                        val extractorsFactory = createExtractorsFactory()

                        // Applied outermost so that a profile 7 track is advertised as 8.1 whichever
                        // extractor, media3's own or libass's Matroska replacement, produced it
                        fun ExtractorsFactory.forDolbyVision(): ExtractorsFactory =
                            (if (convertDolbyVisionProfile7) DolbyVisionProfile7ExtractorsFactory(this) else this)
                                // Blu-ray 3D: marks MVC tracks, outermost too (only with the setting on)
                                .let { if (mvc3d) Mvc3dExtractorsFactory(it) else it }
                        var renderersFactory: RenderersFactory =
                            WholphinRenderersFactory(
                                context,
                                decodeAv1,
                                preferDolbyVision,
                                convertDolbyVisionProfile7,
                                nativeP7Track,
                                mvc3d,
                                trueHdMatPacking,
                                usbDirect.takeIf { usbDirectOn },
                            ).setEnableDecoderFallback(true)
                                .setExtensionRendererMode(rendererMode)

                        val mediaSourceFactory =
                            if (useLibAss) {
                                val renderType =
                                    if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                                        AssRenderType.OVERLAY_CANVAS
                                    } else {
                                        AssRenderType.OVERLAY_OPEN_GL
                                    }
                                assHandler = AssHandler(renderType)
                                val assSubtitleParserFactory = AssSubtitleParserFactory(assHandler)
                                renderersFactory = AssRenderersFactory(assHandler, renderersFactory)
                                DefaultMediaSourceFactory(
                                    dataSourceFactory,
                                    extractorsFactory
                                        .withAssMkvSupport(
                                            assSubtitleParserFactory,
                                            assHandler,
                                        ).forDolbyVision(),
                                ).setSubtitleParserFactory(assSubtitleParserFactory)
                            } else {
                                DefaultMediaSourceFactory(
                                    dataSourceFactory,
                                    extractorsFactory.forDolbyVision(),
                                )
                            }
                        val disableAudioOffload =
                            appPreferences.experimentalPreferences.get { disableAudioOffload } ?: false
                        val tunneling =
                            appPreferences.experimentalPreferences.get { videoTunnelingEnabled }
                        val trackSelector =
                            createTrackSelector(
                                // Native FEL requires app-controlled video scheduling.
                                tunneling = if (FireTvFel.available()) false else tunneling,
                                disableAudioOffload = disableAudioOffload,
                            )

                        ExoPlayer
                            .Builder(context)
                            .setMediaSourceFactory(mediaSourceFactory)
                            .setRenderersFactory(renderersFactory)
                            .setTrackSelector(trackSelector)
                            .build()
                            .apply {
                                if (BuildConfig.DEBUG && FireTvFel.available()) {
                                    addAnalyticsListener(FireTvFelAnalyticsListener())
                                }
                                assHandler?.init(this)
                                withContext(WholphinDispatchers.Main) {
                                    setAudioAttributes(
                                        AudioAttributes
                                            .Builder()
                                            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                                            .setUsage(C.USAGE_MEDIA)
                                            .build(),
                                        true,
                                    )
                                }
                            }
                    }

                    PlayerBackend.EXTERNAL_PLAYER -> {
                        throw IllegalArgumentException("Cannot create a player for external playback")
                    }
                }
            currentPlayer = newPlayer
            return PlayerCreation(newPlayer, assHandler)
        }

        /**
         * The music player. With [usbDirect] (Direct USB output's switch, [usbDirectOn]) it plays to a USB DAC that
         * [takeUsbDacForMusic] takes, as a video's player does.
         */
        fun createAudioPlayer(
            disableAudioOffload: Boolean,
            extensions: MediaExtensionStatus = MediaExtensionStatus.MES_FALLBACK,
            usbDirect: Boolean = false,
        ): ExoPlayer {
            val rendererMode =
                when (extensions) {
                    MediaExtensionStatus.MES_FALLBACK -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
                    MediaExtensionStatus.MES_PREFERRED -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                    MediaExtensionStatus.MES_DISABLED -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
                    else -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
                }
            val extractorsFactory = createExtractorsFactory()
            val renderersFactory: RenderersFactory =
                WholphinRenderersFactory(context, false, usbDirect = this.usbDirect.takeIf { usbDirect })
                    .setEnableDecoderFallback(true)
                    .setExtensionRendererMode(rendererMode)
            val mediaSourceFactory =
                DefaultMediaSourceFactory(
                    OkHttpDataSource.Factory(authOkHttpClient),
                    extractorsFactory,
                )
            val trackSelector = createTrackSelector(disableAudioOffload = disableAudioOffload)
            return ExoPlayer
                .Builder(context)
                .setMediaSourceFactory(mediaSourceFactory)
                .setRenderersFactory(renderersFactory)
                .setTrackSelector(trackSelector)
                .build()
                .also {
                    it.setAudioAttributes(
                        AudioAttributes
                            .Builder()
                            .setUsage(C.USAGE_MEDIA)
                            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                            .build(),
                        true,
                    )
                    audioPlayer = it
                    audioPlayerUsbDirect = usbDirect
                }
        }

        private fun createExtractorsFactory() =
            DefaultExtractorsFactory()
                .setConstantBitrateSeekingEnabled(true)
                .setConstantBitrateSeekingAlwaysEnabled(true)

        private fun createTrackSelector(
            tunneling: Boolean? = null,
            disableAudioOffload: Boolean = false,
        ) = DefaultTrackSelector(context).apply {
            val offloadMode =
                if (disableAudioOffload) {
                    AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
                } else {
                    AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
                }
            setParameters(
                buildUponParameters()
                    .apply {
                        tunneling?.let { setTunnelingEnabled(tunneling) }
                    }.setAudioOffloadPreferences(
                        AudioOffloadPreferences
                            .Builder()
                            .setAudioOffloadMode(offloadMode)
                            .build(),
                    ),
            )
        }

        fun createMediaSession(player: Player) =
            MediaSession
                .Builder(context, player)
                .setCallback(TrustAllControllersCallback)
                .build()
    }

/**
 * Since media3 1.11, untrusted controllers (e.g. Google Home's Cast bridge, `com.google.android.apps.mediashell`)
 * only get read-only player commands by default, so play/pause from them is silently dropped.
 * Restore the pre-1.11 behavior of granting all player commands to every controller.
 */
@OptIn(UnstableApi::class)
object TrustAllControllersCallback : MediaSession.Callback {
    override fun onConnectAsync(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): ListenableFuture<MediaSession.ConnectionResult> =
        Futures.immediateFuture(
            MediaSession.ConnectionResult
                .AcceptedResultBuilder(session, controller)
                .setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS)
                .build(),
        )
}

val Player.isReleased: Boolean
    get() {
        return when (this) {
            is ExoPlayer -> isReleased
            is MpvPlayer -> isReleased
            else -> throw IllegalStateException("Unknown Player type: ${this::class.qualifiedName}")
        }
    }

data class PlayerCreation(
    val player: Player,
    val assHandler: AssHandler? = null,
)

// Code is adapted from https://github.com/androidx/media/blob/release/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/DefaultRenderersFactory.java#L436
class WholphinRenderersFactory(
    context: Context,
    private val av1Enabled: Boolean,
    private val preferDolbyVisionOverHdr10Plus: Boolean = false,
    private val convertDolbyVisionProfile7: Boolean = false,
    private val nativeP7Track: MutableStateFlow<NativeP7Track?> = MutableStateFlow(null),
    private val mvc3d: Boolean = false,
    private val trueHdMatPacking: Boolean = false,
    /**
     * Direct USB output: plays to the USB DAC it holds or takes while the player plays, past Android's audio (null:
     * Android's audio, as before).
     */
    private val usbDirect: UsbDirect? = null,
) : DefaultRenderersFactory(context) {
    override fun getCodecAdapterFactory(): MediaCodecAdapter.Factory {
        val delegate = super.getCodecAdapterFactory()
        if (Build.MODEL != "AFTGAZL") return delegate
        return MediaCodecAdapter.Factory { config ->
            if (config.codecInfo.name == "OMX.google.flac.decoder") {
                // Matroska carries FLAC STREAMINFO but MediaCodec otherwise allocates only 32 KiB.
                val header = config.format.initializationData.firstOrNull()
                if (header != null && header.size >= 42 &&
                    header.decodeToString(0, 4) == "fLaC" && (header[4].toInt() and 0x7f) == 0
                ) {
                    val streamInfo = FlacStreamMetadata(header, 8)
                    val maxFrame = streamInfo.maxFrameSize
                    val key = MediaFormat.KEY_MAX_INPUT_SIZE
                    if (maxFrame > 0 && (!config.mediaFormat.containsKey(key) || maxFrame > config.mediaFormat.getInteger(key))) {
                        config.mediaFormat.setInteger(key, maxFrame)
                    }
                }
            }
            delegate.createAdapter(config)
        }
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioOutputPlaybackParams: Boolean,
    ): AudioSink? {
        val isCube3 = Build.MODEL == "AFTGAZL"
        if (!isCube3 && usbDirect == null) {
            return super.buildAudioSink(context, enableFloatOutput, enableAudioOutputPlaybackParams)
        }
        if (!isCube3) {
            // Float output: 24-bit and 32-bit sources reach the DAC as decoded, not cut to 16 bits
            return DefaultAudioSink
                .Builder(context)
                .setEnableFloatOutput(true)
                .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                .setAudioOutputProvider(
                    UsbDirectOutputProvider(checkNotNull(usbDirect), AudioTrackAudioOutputProvider.Builder(context).build()),
                ).build()
        }
        val trueHdIecTrackFormat = TrueHdIecTrackFormat()
        val outputProvider =
            AudioTrackAudioOutputProvider
                .Builder(context)
                .setAudioTrackBufferSizeProvider(CubeAudioTrackBufferSizeProvider())
                .setAudioTrackBuilderModifier(trueHdIecTrackFormat.builderModifier)
                .build()
        // TrueHD packed into MAT by the app (Kodi's packer) instead of by Fire OS's Dolby encoder
        val cubeOutputProvider =
            CubeAudioOutputProvider(
                if (trueHdMatPacking) TrueHdIecOutputProvider(outputProvider, trueHdIecTrackFormat) else outputProvider,
            )
        val sink =
            DefaultAudioSink
                .Builder(context)
                .setEnableFloatOutput(true)
                .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                .setAudioOutputProvider(usbDirect?.let { UsbDirectOutputProvider(it, cubeOutputProvider) } ?: cubeOutputProvider)
                .build()
        return HdmiReconnectAudioSink(sink, context, cubeOutputProvider)
    }

    @Suppress("LongParameterList") // Defined by DefaultRenderersFactory
    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        // Direct USB output: FLAC is decoded by FFmpeg, as the source has it (24-bit stays 24-bit), not by Android's
        // decoder. Only when the FFmpeg extension is in the build and turned on: else Android's decoder, as before.
        val flacByFfmpeg =
            usbDirect != null && extensionRendererMode != EXTENSION_RENDERER_MODE_OFF && ffmpegDecodes(MimeTypes.AUDIO_FLAC)
        val selector =
            if (flacByFfmpeg) {
                MediaCodecSelector { mimeType, secure, tunneling ->
                    if (mimeType == MimeTypes.AUDIO_FLAC) {
                        emptyList()
                    } else {
                        mediaCodecSelector.getDecoderInfos(mimeType, secure, tunneling)
                    }
                }
            } else {
                mediaCodecSelector
            }
        super.buildAudioRenderers(
            context,
            extensionRendererMode,
            selector,
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            out,
        )
    }

    @OptIn(ExperimentalApi::class)
    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        // The conversion goes first: it may shorten the access unit, and the masking then only
        // has to walk what is left of it
        val bitstreamFilters =
            buildList<BitstreamFilter> {
                if (convertDolbyVisionProfile7) add(DolbyVisionProfile7Filter())
                if (preferDolbyVisionOverHdr10Plus) add(Hdr10PlusMaskingFilter())
            }
        // FEL pairing is committed only after the BL has actually entered MediaCodec.
        val baseVideoFactory =
            if (FireTvFel.available()) SynchronousMediaCodecAdapter.Factory() else codecAdapterFactory
        val videoCodecAdapterFactory =
            if (bitstreamFilters.isNotEmpty()) {
                BitstreamFilteringCodecAdapterFactory(baseVideoFactory, bitstreamFilters)
            } else {
                baseVideoFactory
            }
        var videoRendererBuilder =
            MediaCodecVideoRenderer
                .Builder(context)
                .setCodecAdapterFactory(
                    FireTvFelCodecAdapterFactory(videoCodecAdapterFactory, nativeP7Track).let {
                        if (mvc3d) Mvc3dCodecAdapterFactory(context, it) else it
                    },
                ).setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
                .setEnableDecoderFallback(enableDecoderFallback)
                .setEventHandler(eventHandler)
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY)
                .experimentalSetParseAv1SampleDependencies(false)
                .experimentalSetLateThresholdToDropDecoderInputUs(C.TIME_UNSET)
        if (Build.VERSION.SDK_INT >= 34) {
            videoRendererBuilder =
                videoRendererBuilder.experimentalSetEnableMediaCodecBufferDecodeOnlyFlag(
                    false,
                )
        }
        out.add(if (mvc3d) Mvc3dVideoRenderer(videoRendererBuilder) else videoRendererBuilder.build())

        if (extensionRendererMode == EXTENSION_RENDERER_MODE_OFF) {
            return
        }
        var extensionRendererIndex = out.size
        if (extensionRendererMode == EXTENSION_RENDERER_MODE_PREFER) {
            extensionRendererIndex--
        }

        if (av1Enabled) {
            try {
                val clazz = Class.forName("androidx.media3.decoder.av1.Libdav1dVideoRenderer")
                val constructor: Constructor<*> =
                    clazz.getConstructor(
                        Long::class.javaPrimitiveType,
                        Handler::class.java,
                        VideoRendererEventListener::class.java,
                        Int::class.javaPrimitiveType,
                    )
                val renderer =
                    constructor.newInstance(
                        allowedVideoJoiningTimeMs,
                        eventHandler,
                        eventListener,
                        MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY,
                    ) as Renderer
                out.add(extensionRendererIndex++, renderer)
                Timber.i("Loaded Libdav1dVideoRenderer.")
            } catch (e: Exception) {
                // The extension is present, but instantiation failed.
                throw java.lang.IllegalStateException("Error instantiating AV1 extension", e)
            }
        }
    }
}

/**
 * Whether the FFmpeg extension is in this build and decodes [mimeType]. Looked up by name: a build may have no FFmpeg
 * extension.
 */
private fun ffmpegDecodes(mimeType: String): Boolean =
    try {
        Class
            .forName("androidx.media3.decoder.ffmpeg.FfmpegLibrary")
            .getMethod("supportsFormat", String::class.java)
            .invoke(null, mimeType) == true
    } catch (e: ReflectiveOperationException) {
        Timber.i("FFmpeg extension: not in this build (%s)", e.javaClass.simpleName)
        false
    } catch (e: LinkageError) {
        Timber.w(e, "FFmpeg extension: its library did not load")
        false
    }

/** Direct USB output's Downmix setting as UsbDirect takes it: RFC 7845 for the default and for a value it does not know. */
private fun usbDownmix(setting: UsbDirectDownmix): UsbDownmix =
    when (setting) {
        UsbDirectDownmix.USB_DOWNMIX_ITU -> UsbDownmix.ITU
        UsbDirectDownmix.USB_DOWNMIX_DAVE750 -> UsbDownmix.DAVE750
        UsbDirectDownmix.USB_DOWNMIX_NIGHT_MODE -> UsbDownmix.NIGHT_MODE
        UsbDirectDownmix.USB_DOWNMIX_AC4 -> UsbDownmix.AC4
        UsbDirectDownmix.USB_DOWNMIX_RFC_7845, UsbDirectDownmix.UNRECOGNIZED -> UsbDownmix.RFC_7845
    }
