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
        val loc = ChromaSps.read(f.initializationData, f.sampleMimeType)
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

        // Some hev1 MP4s have an empty hvcC array, and AV1 and MPEG-2 have their header in the stream.
        // Look for it in the first access unit before the FEL adapter splits it. Never scan every frame.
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
                    val location = runCatching { ChromaSps.inBand(getInputBuffer(index), offset, size, f.sampleMimeType) }.getOrNull()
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
        if (!allowed(f.width, f.height, location, mode)) return null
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
                inScope(f.sampleMimeType, f.width, f.height) &&
                !Mvc3d.isMvc(f) && device.canWrite() &&
                runCatching { OsConstants.S_ISCHR(Os.lstat(device.path).st_mode) }.getOrDefault(false)

        /** 1080p with its cropped and narrower sizes, but not 720p. */
        private fun isHd(
            width: Int,
            height: Int,
        ) = width in 1..1920 && height in 1..1088 && (width > 1280 || height > 720)

        // At 1080p the deinterlacer moves the color of uncompressed frames half a line up. The module checks each frame
        // and leaves compressed ones (10-bit HEVC) to the deinterlacer, which is right for them. VP9 is always right,
        // and the VC-1 decoder stops after a few frames without the deinterlacer.
        fun inScope(
            mimeType: String?,
            width: Int,
            height: Int,
        ): Boolean =
            height >= 240 &&
                if (isHd(width, height)) {
                    mimeType == MimeTypes.VIDEO_H264 || mimeType == MimeTypes.VIDEO_H265 ||
                        mimeType == MimeTypes.VIDEO_AV1 || mimeType == MimeTypes.VIDEO_MPEG2
                } else {
                    width in 3200..4096 && height <= 2160 &&
                        (
                            mimeType == MimeTypes.VIDEO_H265 || mimeType == MimeTypes.VIDEO_H264 ||
                                mimeType == MimeTypes.VIDEO_AV1 || mimeType == MimeTypes.VIDEO_DOLBY_VISION
                        )
                }

        // Without the deinterlacer 1080p color is centered between two lines, which is wrong for types 2 to 5.
        fun allowed(
            width: Int,
            height: Int,
            location: Int,
            mode: Int,
        ): Boolean = if (isHd(width, height)) mode == BYPASS && location !in 2..5 else mode == BYPASS || location in 2..5
    }
}
