// SPDX-License-Identifier: GPL-2.0-or-later
@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util

import android.os.Build
import android.system.Os
import android.system.OsConstants
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.ForwardingMediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import java.io.File
import java.io.FileDescriptor

/** One decoder owns the hint. The kernel also releases it if Android kills the process. */
internal class FireTvChroma(
    private val delegate: MediaCodecAdapter.Factory,
) : MediaCodecAdapter.Factory {
    override fun createAdapter(configuration: MediaCodecAdapter.Configuration): MediaCodecAdapter {
        val f = configuration.format
        if (!eligible(f) || configuration.crypto != null || configuration.codecInfo.secure ||
            !configuration.codecInfo.name.startsWith("OMX.amlogic.")
        ) {
            return delegate.createAdapter(configuration)
        }
        val hevc = f.sampleMimeType != MimeTypes.VIDEO_H264
        val loc = ChromaSps.read(f.initializationData, hevc)
        val dv = f.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
        val mode =
            when {
                dv && DolbyVisionProfile7Conversion.isProfile7(f) && FireTvFel.available() -> EL
                !dv -> BYPASS
                else -> 0
            }
        val adapter = delegate.createAdapter(configuration)
        if (loc != null) {
            val session = open(f, loc, mode) ?: return adapter
            return SessionAdapter(adapter, session)
        }

        // Some hev1 MP4s have an empty hvcC array. Look for a base SPS in the
        // first access unit before the FEL adapter splits it. Never scan every frame.
        return object : SessionAdapter(adapter, null) {
            private var pending = true

            override fun queueInputBuffer(
                index: Int,
                offset: Int,
                size: Int,
                presentationTimeUs: Long,
                flags: Int,
            ) {
                if (pending && size > 0) {
                    pending = false
                    val location = runCatching { ChromaSps.inBand(getInputBuffer(index), offset, size, hevc) }.getOrNull()
                    if (location != null) session = open(f, location, mode)
                }
                super.queueInputBuffer(index, offset, size, presentationTimeUs, flags)
            }
        }
    }

    private open class SessionAdapter(
        delegate: MediaCodecAdapter,
        protected var session: FileDescriptor?,
    ) : ForwardingMediaCodecAdapter(delegate) {
        override fun release() {
            try {
                super.release()
            } finally {
                runCatching { session?.let { Os.close(it) } }
                session = null
            }
        }
    }

    private fun open(
        f: Format,
        location: Int,
        mode: Int,
    ): FileDescriptor? {
        if (Build.VERSION.SDK_INT < 27) return null
        if (mode != BYPASS && location !in 2..5) return null
        val request =
            byteArrayOf(
                1,
                location.toByte(),
                mode.toByte(),
                0,
                f.width.toByte(),
                (f.width shr 8).toByte(),
                f.height.toByte(),
                (f.height shr 8).toByte(),
            )
        return runCatching {
            val flags = OsConstants.O_WRONLY or OsConstants.O_CLOEXEC or OsConstants.O_NOFOLLOW
            val file = Os.open(device.path, flags, 0)
            try {
                check(Os.write(file, request, 0, request.size) == request.size)
                file
            } catch (failure: Throwable) {
                Os.close(file)
                throw failure
            }
        }.getOrNull()
    }

    companion object {
        private const val BYPASS = 2
        private const val EL = 4
        private val device = File("/dev/ftav_chroma")

        fun eligible(f: Format): Boolean =
            Build.MODEL == "AFTGAZL" && f.drmInitData == null &&
                f.width in 3200..4096 && f.height in 240..2160 &&
                (
                    f.sampleMimeType == MimeTypes.VIDEO_H265 || f.sampleMimeType == MimeTypes.VIDEO_H264 ||
                        f.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
                ) &&
                !Mvc3d.isMvc(f) && device.canWrite() &&
                runCatching { OsConstants.S_ISCHR(Os.lstat(device.path).st_mode) }.getOrDefault(false)
    }
}
