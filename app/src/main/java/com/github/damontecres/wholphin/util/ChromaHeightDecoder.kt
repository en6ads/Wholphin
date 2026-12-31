// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util

/** Decodes one HEVC or AV1 key frame in software and measures it (native/chroma). The video hardware is not touched. */
internal object ChromaHeightDecoder {
    private val loaded = runCatching { System.loadLibrary("wholphinchroma") }.isSuccess

    fun available() = loaded

    /**
     * The curve of this picture, or null if it cannot tell: black, black and white, or without fine colored detail.
     * [header] holds what the decoder needs before the picture, see KeyFrameReader.header.
     */
    fun curve(
        av1: Boolean,
        header: ByteArray,
        frame: ByteArray,
    ): FloatArray? {
        val curve = FloatArray(ChromaHeight.HEIGHTS)
        return curve.takeIf { nativeCurve(av1, header, frame, it) >= LEAST_BLOCKS }
    }

    private const val LEAST_BLOCKS = 60

    @JvmStatic
    private external fun nativeCurve(
        av1: Boolean,
        header: ByteArray,
        frame: ByteArray,
        curve: FloatArray,
    ): Int
}
