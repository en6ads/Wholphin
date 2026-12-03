// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util.omniphony

import android.content.Context
import timber.log.Timber
import java.io.File
import java.nio.ByteBuffer

/**
 * Omniphony's engine (liborender) and its decoder bridges, through the JNI glue in native/omniphony. Only in builds
 * made after scripts/build-firetv-omniphony.sh (ARMv7, for the Fire TV Cube 3); elsewhere [isAvailable] is false and
 * nothing changes.
 */
object OmniphonyNative {
    @Volatile
    private var loaded: Boolean? = null

    /** The engine's version and build, once loaded. */
    var version: String? = null
        private set

    /** The folder the bridges are in: the app's native library folder (they are packaged extracted). */
    private var libraryDir: String? = null

    fun isAvailable(context: Context): Boolean =
        loaded ?: synchronized(this) {
            loaded ?: load(context).also { loaded = it }
        }

    private fun load(context: Context): Boolean {
        val dir = context.applicationInfo.nativeLibraryDir
        if (BRIDGES.any { !File(dir, it).isFile }) {
            Timber.i("Omniphony is not in this build")
            return false
        }
        return try {
            System.loadLibrary("wholphinomniphony")
            libraryDir = dir
            version = nativeVersion()
            Timber.i("Omniphony %s, bridges in %s", version, dir)
            true
        } catch (e: UnsatisfiedLinkError) {
            Timber.w(e, "Omniphony could not be loaded")
            false
        }
    }

    /** The bridge that decodes [codec] (truehd, eac3, dts), or the PCM bridge for audio decoded already. */
    fun bridgeFor(codec: String?): String =
        File(
            checkNotNull(libraryDir),
            when (codec) {
                null -> PCM_BRIDGE
                "dts" -> DTS_BRIDGE
                else -> DOLBY_BRIDGE
            },
        ).path

    private const val DOLBY_BRIDGE = "libharletty_dolby_bridge.so"
    private const val DTS_BRIDGE = "libharletty_dts_bridge.so"
    private const val PCM_BRIDGE = "libpcm_bridge.so"
    private val BRIDGES = listOf(DOLBY_BRIDGE, DTS_BRIDGE, PCM_BRIDGE)

    @JvmStatic
    external fun nativeVersion(): String

    /**
     * Opens a session: [codec] through [bridge] at [sampleRate], with the config at [config] and the speaker layout
     * at [layout] (cascade only). 0 when it does not start (a bridge that does not load, a bad config).
     */
    @JvmStatic
    external fun nativeCreate(
        bridge: String,
        codec: String,
        sampleRate: Int,
        config: String,
        layout: String?,
    ): Long

    /** 0 when applied, <0 when the engine refuses the key or value. */
    @JvmStatic
    external fun nativeSetOption(
        handle: Long,
        key: String,
        value: String,
    ): Int

    @JvmStatic
    external fun nativeChannelCount(handle: Long): Int

    @JvmStatic
    external fun nativeLatencySamples(handle: Long): Long

    @JvmStatic
    external fun nativeReset(handle: Long)

    @JvmStatic
    external fun nativeDestroy(handle: Long)

    @JvmStatic
    external fun nativeDescribe(handle: Long): String

    /**
     * Renders [length] bytes of [input] from [offset] into [output] (floats, the output's channels interleaved).
     * [result] gets the frames written and the pts of the packet the audio came from. Returns 0 (OK, maybe no frames
     * yet), >0 when [output] is too small (call again with the same input and a bigger one: the engine keeps the
     * audio), <0 on an error.
     */
    @JvmStatic
    @Suppress("LongParameterList") // One native call per packet
    external fun nativeProcess(
        handle: Long,
        input: ByteBuffer,
        offset: Int,
        length: Int,
        ptsUs: Long,
        output: ByteBuffer,
        result: LongArray,
    ): Int
}
