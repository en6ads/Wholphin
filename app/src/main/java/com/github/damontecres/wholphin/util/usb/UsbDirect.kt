// SPDX-License-Identifier: GPL-2.0-or-later
@file:OptIn(UnstableApi::class)

package com.github.damontecres.wholphin.util.usb

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutputProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.concurrent.CopyOnWriteArraySet
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Direct USB output: while a video or music plays and its switch (Direct USB output, off by default) is on, the USB DAC
 * is taken from Android and the player plays to it through [UsbDirectOutputProvider], past Android's mixer, volume and
 * resampler, at the source's own rate.
 *
 * Android then no longer sees the DAC (its other sounds play on HDMI), and Android's volume does not apply. The DAC
 * keeps its own volume and mute, never set here. The audio reaches it as decoded, 16-bit and 24-bit bit-perfect, unless
 * the USB DAC volume control ([UsbDirectVolume]) is on and turned down. Bluetooth and the rest keep Android's audio.
 * The DAC goes back to Android when the player closes, or when the player's Direct USB entry is turned off ([handBack]).
 * A DAC plugged in while the player is open, the first time or again, is taken for it and the player's audio moves to
 * it; unplugged, the player pauses.
 */
@Singleton
class UsbDirect
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) {
        private val usbManager: UsbManager? = context.getSystemService(UsbManager::class.java)
        private val mainHandler = Handler(Looper.getMainLooper())
        private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        private val dacListeners = CopyOnWriteArraySet<() -> Unit>()

        @Volatile
        var dac: UsbDac? = null
            private set

        @Volatile
        private var output: UsbDirectAudioOutput? = null

        /** Called on the main thread when the DAC was unplugged while it played. */
        var onLost: (() -> Unit)? = null

        /**
         * Called on the main thread before the DAC is taken or handed back while the player is open (a DAC plugged in;
         * the player's Direct USB entry): the player pauses meanwhile.
         */
        var onSwitching: (() -> Unit)? = null

        /** Called on the main thread once that is done: whether the DAC is held (if not, Android's audio plays). */
        var onSwitched: ((Boolean) -> Unit)? = null

        /** One switch at a time from the player's menu. */
        private val switchLock = Mutex()

        /** Counts [close]s: a DAC still being taken when the player closed is handed back. */
        private var closes = 0

        /** A USB DAC that is plugged in, whether or not it is taken. */
        fun attachedDac(): UsbDevice? = usbManager?.deviceList?.values?.firstOrNull(UsbDac::isDac)

        /**
         * Takes the DAC for the player when [enabled] (Direct USB output's switch, in a build with the native USB
         * library) and one is plugged in, asking for permission to use it the first time; otherwise hands back one it
         * holds. Until one is held, a DAC plugged in while the player is open is taken then. Called before the player
         * is built; returns the DAC held, if any.
         */
        suspend fun take(enabled: Boolean): UsbDac? =
            withContext(Dispatchers.Main) {
                handedBackState.value = false
                if (!enabled || !UsbAudioNative.isAvailable) {
                    close()
                    return@withContext null
                }
                takeAttached().also { if (it == null) watchForPlugIn() else stopWatchingForPlugIn() }
            }

        @Suppress("ReturnCount")
        private suspend fun takeAttached(): UsbDac? {
            val device = attachedDac()
            dac?.let { held -> if (held.device.deviceName == device?.deviceName) return held else release() }
            device ?: return null
            val manager = usbManager ?: return null
            if (!manager.hasPermission(device) && !requestPermission(manager, device)) {
                Timber.i("USB DAC: no permission for %s, playing through Android", device.productName)
                return null
            }
            val connection = manager.openDevice(device) ?: return null
            // Android hears the DAC go away when it is claimed: that is not headphones being unplugged, so it counts
            // as held from now ([holding]).
            holding = true
            val taken = withContext(Dispatchers.IO) { UsbDac.take(device, connection) }
            if (taken == null) {
                holding = false
                return null
            }
            dac = taken
            registerDetach()
            dacListeners.forEach { it() }
            return taken
        }

        /** The player closed: the DAC goes back to Android, and one plugged in later is left to it. */
        fun close() {
            closes++
            handedBackState.value = false
            stopWatchingForPlugIn()
            release()
        }

        /**
         * The player's Direct USB entry turned off: the DAC goes back to Android while the player stays open, until
         * [takeBack] or the player closes. The player pauses, the direct stream stops, the DAC is released, and the
         * player plays on through Android's audio once Android lists a USB audio output again (at most
         * [ANDROID_OUTPUT_WAIT_MS] later), so that nothing plays on HDMI meanwhile.
         */
        suspend fun handBack() =
            switchLock.withLock {
                withContext(Dispatchers.Main) {
                    val held = dac ?: return@withContext
                    onSwitching?.invoke()
                    // Stopped before the DAC is released: a stream still running would claim its interface again
                    output?.detach()
                    close()
                    handedBackState.value = true
                    val closesBefore = closes
                    val started = SystemClock.elapsedRealtime()
                    val listed = awaitAndroidUsbOutput()
                    // The player closed meanwhile: nothing to play on
                    if (closes != closesBefore) return@withContext
                    Timber.i(
                        "USB DAC: handed %s back from the player's menu; Android %s after %d ms",
                        held.name,
                        if (listed) "lists a USB output" else "lists no USB output",
                        SystemClock.elapsedRealtime() - started,
                    )
                    onSwitched?.invoke(false)
                }
            }

        /** The player's Direct USB entry turned on again: the DAC is taken back, as one plugged in while it plays. */
        suspend fun takeBack() =
            switchLock.withLock {
                withContext(Dispatchers.Main) {
                    if (!handedBackState.value) return@withContext
                    onSwitching?.invoke()
                    val closesBefore = closes
                    val taken = takeAttached()
                    // The player closed meanwhile (Android may have asked for permission): the DAC goes back
                    if (closes != closesBefore) return@withContext release()
                    // Off no longer: the entry shows on once held, and goes while no DAC is (one plugged in is taken)
                    handedBackState.value = false
                    if (taken == null) {
                        Timber.i("USB DAC: turned back on in the player's menu; no DAC to take, playing through Android")
                        watchForPlugIn()
                    } else {
                        Timber.i("USB DAC: took %s back from the player's menu", taken.name)
                        stopWatchingForPlugIn()
                    }
                    onSwitched?.invoke(taken != null)
                }
            }

        /** Whether Android lists a USB audio output, waiting for one at most [ANDROID_OUTPUT_WAIT_MS]. */
        private suspend fun awaitAndroidUsbOutput(): Boolean {
            val audioManager = context.getSystemService(AudioManager::class.java) ?: return false
            val listed = CompletableDeferred<Unit>()
            val callback =
                object : AudioDeviceCallback() {
                    // Also called at once with the outputs there are
                    override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                        if (audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in USB_OUTPUTS }) {
                            listed.complete(Unit)
                        }
                    }
                }
            audioManager.registerAudioDeviceCallback(callback, mainHandler)
            return try {
                withTimeoutOrNull(ANDROID_OUTPUT_WAIT_MS) { listed.await() } != null
            } finally {
                audioManager.unregisterAudioDeviceCallback(callback)
            }
        }

        /** Hands the DAC back to Android. */
        fun release() {
            val held = dac ?: return
            dac = null
            holding = false
            output = null
            unregisterDetach()
            held.close()
            Timber.i("USB DAC: handed %s back to Android", held.name)
            dacListeners.forEach { it() }
        }

        /**
         * How audio with more channels than the DAC has speakers for is mixed down to stereo (Direct USB output's
         * Downmix, set as the DAC is taken).
         */
        var downmix: UsbDownmix = UsbDownmix.RFC_7845

        /**
         * Whether the DAC held plays PCM in [encoding] at [rate] with [channels]: each on a speaker of its own where
         * the DAC has the speakers, else folded to 5.1 or mixed down to stereo ([UsbDac.route]).
         */
        fun plays(
            encoding: Int,
            rate: Int,
            channels: Int,
        ): Boolean {
            val held = dac ?: return false
            return encoding in PCM_ENCODINGS && channels in 1..MAX_CHANNELS && held.routeFor(rate, channels, downmix) != null
        }

        fun openOutput(
            config: AudioOutputProvider.OutputConfig,
            channels: Int,
        ): UsbDirectAudioOutput? {
            val held = dac ?: return null
            val route = held.routeFor(config.sampleRate, channels, downmix) ?: return null
            val handle = held.start(route, config.sampleRate) ?: return null
            Timber.i(
                "USB DAC: playing %d ch %s at %d Hz to %s as %s",
                channels,
                encodingName(config.encoding),
                config.sampleRate,
                held.name,
                route,
            )
            return UsbDirectAudioOutput(handle, config, channels) { released ->
                if (output === released) output = null
            }.also {
                output = it
                watchForLoss(it)
            }
        }

        fun addDacListener(listener: () -> Unit) {
            dacListeners += listener
        }

        fun removeDacListener(listener: () -> Unit) {
            dacListeners -= listener
        }

        // Loss of the DAC.

        private var detachReceiver: BroadcastReceiver? = null

        private fun registerDetach() {
            val receiver =
                object : BroadcastReceiver() {
                    override fun onReceive(
                        context: Context,
                        intent: Intent,
                    ) {
                        val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                        if (device?.deviceName == dac?.device?.deviceName) {
                            Timber.i("USB DAC: unplugged")
                            lost()
                        }
                    }
                }
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED),
                ContextCompat.RECEIVER_EXPORTED,
            )
            detachReceiver = receiver
        }

        private fun unregisterDetach() {
            detachReceiver?.let { runCatching { context.unregisterReceiver(it) } }
            detachReceiver = null
        }

        /** The stream stops with ENODEV when the DAC goes, sometimes before Android's detach broadcast arrives. */
        private fun watchForLoss(output: UsbDirectAudioOutput) {
            mainHandler.postDelayed(
                object : Runnable {
                    override fun run() {
                        if (this@UsbDirect.output !== output) return
                        if (output.errorCode != 0) lost() else mainHandler.postDelayed(this, LOSS_POLL_MS)
                    }
                },
                LOSS_POLL_MS,
            )
        }

        private fun lost() {
            if (dac == null) return
            // Pause first, so nothing plays from the phone's speaker once Android's audio takes over.
            onLost?.invoke()
            release()
            watchForPlugIn()
        }

        // A DAC plugged in while the player is open without one: taken, the player told before and after.

        private var attachReceiver: BroadcastReceiver? = null

        private fun watchForPlugIn() {
            if (attachReceiver != null) return
            val receiver =
                object : BroadcastReceiver() {
                    override fun onReceive(
                        context: Context,
                        intent: Intent,
                    ) {
                        val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                        if (device == null || !UsbDac.isDac(device) || dac != null) return
                        Timber.i("USB DAC: %s plugged in", device.productName)
                        stopWatchingForPlugIn()
                        onSwitching?.invoke()
                        val closesBefore = closes
                        // Android asks for permission again each time a device is plugged in
                        mainScope.launch {
                            val taken = takeAttached()
                            if (closes != closesBefore) return@launch release()
                            if (taken == null) watchForPlugIn()
                            onSwitched?.invoke(taken != null)
                        }
                    }
                }
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED),
                ContextCompat.RECEIVER_EXPORTED,
            )
            attachReceiver = receiver
        }

        private fun stopWatchingForPlugIn() {
            attachReceiver?.let { runCatching { context.unregisterReceiver(it) } }
            attachReceiver = null
        }

        private suspend fun requestPermission(
            manager: UsbManager,
            device: UsbDevice,
        ): Boolean {
            val action = "${context.packageName}.USB_DAC_PERMISSION"
            val granted = CompletableDeferred<Boolean>()
            val receiver =
                object : BroadcastReceiver() {
                    override fun onReceive(
                        context: Context,
                        intent: Intent,
                    ) {
                        granted.complete(intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
                    }
                }
            ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
            return try {
                val intent = Intent(action).setPackage(context.packageName)
                // Mutable: the system adds the device and the answer to it
                val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val pending = PendingIntent.getBroadcast(context, 0, intent, flags)
                manager.requestPermission(device, pending)
                withTimeoutOrNull(PERMISSION_TIMEOUT_MS) { granted.await() } ?: false
            } finally {
                context.unregisterReceiver(receiver)
            }
        }

        companion object {
            private val heldState = MutableStateFlow(false)

            /** Whether a DAC is held, as it changes (the player's menu shows the USB DAC volume then). */
            val held: StateFlow<Boolean> = heldState.asStateFlow()

            /**
             * Whether a DAC is held, or being taken. Android no longer sees it then: what plays goes to the DAC, though
             * Android would say no USB audio device is connected.
             */
            var holding: Boolean
                get() = heldState.value
                private set(value) {
                    heldState.value = value
                }

            private const val MAX_CHANNELS = 8
            private val handedBackState = MutableStateFlow(false)

            /**
             * Whether the DAC was handed back to Android from the player's menu ([handBack]): its Direct USB entry shows
             * off then, until it is turned on again or the player closes.
             */
            val handedBack: StateFlow<Boolean> = handedBackState.asStateFlow()

            private const val LOSS_POLL_MS = 500L

            /** How long a hand-back waits for Android to list the DAC as an output again. */
            private const val ANDROID_OUTPUT_WAIT_MS = 5_000L

            // TYPE_USB_HEADSET is API 26, an int: Android before that never reports it
            @SuppressLint("InlinedApi")
            private val USB_OUTPUTS = setOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET)
            private const val PERMISSION_TIMEOUT_MS = 60_000L
            private val PCM_ENCODINGS =
                setOf(
                    C.ENCODING_PCM_16BIT,
                    C.ENCODING_PCM_24BIT,
                    C.ENCODING_PCM_32BIT,
                    C.ENCODING_PCM_FLOAT,
                )

            private fun encodingName(encoding: Int) =
                when (encoding) {
                    C.ENCODING_PCM_16BIT -> "16-bit"
                    C.ENCODING_PCM_24BIT -> "24-bit"
                    C.ENCODING_PCM_32BIT -> "32-bit"
                    C.ENCODING_PCM_FLOAT -> "float"
                    else -> "encoding $encoding"
                }
        }
    }
