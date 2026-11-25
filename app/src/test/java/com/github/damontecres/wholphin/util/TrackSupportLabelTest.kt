package com.github.damontecres.wholphin.util

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Test

class TrackSupportLabelTest {
    private val p7 =
        Format
            .Builder()
            .setId("1")
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvhe.07.06")
            .build()
    private val track = TrackSupport(p7.id, TrackType.VIDEO, TrackSupportReason.EXCEEDS_CAPABILITIES, true, emptyList(), p7.codecs, p7)

    @Test
    fun showsTheLayerReportedByTheActiveSession() {
        for (layer in listOf("FEL", "MEL")) {
            assertEquals("Native P7 $layer", track.debugSupportLabel(NativeP7Track(p7, layer)))
        }
    }

    @Test
    fun preservesTheRendererVerdictWithoutAMatchingActiveTrack() {
        val active = NativeP7Track(p7, "FEL")
        assertEquals("EXCEEDS_CAPABILITIES", track.debugSupportLabel(null))
        assertEquals("EXCEEDS_CAPABILITIES", track.copy(selected = false).debugSupportLabel(active))
        assertEquals("EXCEEDS_CAPABILITIES", track.copy(format = p7.buildUpon().setId("2").build()).debugSupportLabel(active))
        assertEquals("UNSUPPORTED_DRM", track.copy(supported = TrackSupportReason.UNSUPPORTED_DRM).debugSupportLabel(active))
        val p8 = p7.buildUpon().setCodecs("dvhe.08.06").build()
        assertEquals("HANDLED", track.copy(format = p8, supported = TrackSupportReason.HANDLED).debugSupportLabel(active))
    }
}
