// SPDX-License-Identifier: GPL-2.0-or-later

package com.github.damontecres.wholphin.util

import android.os.Build
import android.system.Os
import android.system.OsConstants
import timber.log.Timber
import java.io.Closeable
import java.io.File
import java.io.OutputStream

/**
 * Tells Fire TV AV whether a menu or a subtitle is over the film, so it can set the Dolby Vision level 5 (where
 * the black bars are) to zero meanwhile. Some displays blank the bars, with anything on them. See
 * docs/DV-LEVELS-INTERFACE.md in Fire TV AV.
 *
 * The device exists only while "Restore DV levels" is loaded there. The kernel closes it if Android ends the app.
 */
internal class FireTvDvLevels(
    private val open: () -> OutputStream? = ::openDevice,
) : Closeable {
    private var device: OutputStream? = null
    private var reported = 0

    fun report(
        menu: Boolean,
        subtitle: Boolean,
    ) {
        val shown = (if (menu) MENU else 0) or (if (subtitle) SUBTITLE else 0)
        if (device != null && shown == reported) return
        // Tried again at every change: the option can be turned on during a film.
        val out = device ?: open()?.also { device = it } ?: return
        try {
            out.write(byteArrayOf(VERSION, shown.toByte()))
            reported = shown
        } catch (ex: Exception) {
            Timber.w(ex, "Could not report menus and subtitles")
            close()
        }
    }

    override fun close() {
        runCatching { device?.close() }
        device = null
    }

    companion object {
        private const val VERSION: Byte = 1
        private const val MENU = 1
        private const val SUBTITLE = 2
        private val file = File("/dev/ftav_dvlevels")

        private fun openDevice(): OutputStream? {
            if (Build.MODEL != "AFTGAZL" || Build.VERSION.SDK_INT < 27 || !file.canWrite()) return null
            return runCatching {
                check(OsConstants.S_ISCHR(Os.lstat(file.path).st_mode))
                val flags = OsConstants.O_WRONLY or OsConstants.O_CLOEXEC or OsConstants.O_NOFOLLOW
                val descriptor = Os.open(file.path, flags, 0)
                object : OutputStream() {
                    override fun write(byte: Int) = write(byteArrayOf(byte.toByte()))

                    override fun write(
                        bytes: ByteArray,
                        offset: Int,
                        size: Int,
                    ) = check(Os.write(descriptor, bytes, offset, size) == size)

                    override fun close() = Os.close(descriptor)
                }
            }.getOrNull()
        }
    }
}
