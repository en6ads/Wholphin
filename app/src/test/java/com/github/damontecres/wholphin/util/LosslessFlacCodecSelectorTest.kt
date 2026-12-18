package com.github.damontecres.wholphin.util

import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class LosslessFlacCodecSelectorTest {
    private val asked = mutableListOf<Triple<String, Boolean, Boolean>>()
    private val selector =
        LosslessFlacCodecSelector(
            MediaCodecSelector { mimeType, secure, tunneling ->
                asked += Triple(mimeType, secure, tunneling)
                emptyList()
            },
        )

    @Test
    fun androidsFlacDecoderIsNotOffered() {
        assertTrue(selector.getDecoderInfos(MimeTypes.AUDIO_FLAC, false, false).isEmpty())
        assertTrue(asked.isEmpty())
    }

    @Test
    fun everyOtherFormatIsLeftToAndroid() {
        val formats = listOf(MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_MPEG, MimeTypes.AUDIO_OPUS, MimeTypes.AUDIO_RAW)
        formats.forEach { selector.getDecoderInfos(it, true, false) }
        assertEquals(formats.map { Triple(it, true, false) }, asked)
    }
}
