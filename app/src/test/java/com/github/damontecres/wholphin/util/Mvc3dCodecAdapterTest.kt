@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util

import android.media.MediaCodec
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer

/**
 * The adapter stands in for a MediaCodec: access units go to the 3D session, "output buffers" come out in
 * presentation order through a small reorder window, and the renderer's release of each one (time or drop) goes
 * back to the session.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [30])
class Mvc3dCodecAdapterTest {
    private val session =
        mockk<Mvc3dLink>(relaxed = true) {
            every { alive } returns true
            every { send(any(), any(), any(), any()) } returns true
        }
    private val csd = ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1, 0x67, 0x64))
    private val adapter = Mvc3dCodecAdapter(session, 1920, 1080, 1 shl 16, listOf(csd))
    private val info = MediaCodec.BufferInfo()

    @Test
    fun outputsComeInPresentationOrderAfterTheReorderWindow() {
        assertEquals(MediaCodec.INFO_OUTPUT_FORMAT_CHANGED, adapter.dequeueOutputBufferIndex(info))
        for (pts in longArrayOf(0, 3000, 1000, 2000, 6000, 4000)) queue(pts)
        assertEquals(MediaCodec.INFO_TRY_AGAIN_LATER, adapter.dequeueOutputBufferIndex(info))
        queue(5000)
        val out = mutableListOf<Long>()
        assertOutput(out)
        queue(0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        repeat(6) { assertOutput(out) }
        assertEquals(listOf(0L, 1000L, 2000L, 3000L, 4000L, 5000L, 6000L), out)
        adapter.dequeueOutputBufferIndex(info)
        assertEquals(MediaCodec.BUFFER_FLAG_END_OF_STREAM, info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        verify { session.send(Mvc3dLink.M_EOS, 0, 0, null) }
    }

    @Test
    fun theLeadIsLimitedUntilPicturesAreReleased() {
        adapter.dequeueOutputBufferIndex(info)
        repeat(Mvc3dCodecAdapter.MAX_LEAD) { queue(it * 1000L) }
        assertEquals(MediaCodec.INFO_TRY_AGAIN_LATER, adapter.dequeueInputBufferIndex())
        val idx = adapter.dequeueOutputBufferIndex(info)
        adapter.releaseOutputBuffer(idx, false)
        assertEquals(true, adapter.dequeueInputBufferIndex() >= 0)
    }

    @Test
    fun releasesTellTheSessionWhenToShowOrDrop() {
        adapter.dequeueOutputBufferIndex(info)
        repeat(8) { queue(it * 1000L) }
        val first = adapter.dequeueOutputBufferIndex(info)
        val second = adapter.dequeueOutputBufferIndex(info)
        adapter.releaseOutputBuffer(first, 123_456_789L)
        adapter.releaseOutputBuffer(second, false)
        verifyOrder {
            session.send(Mvc3dLink.M_RENDER, 0, 123_456_789L, null)
            session.send(Mvc3dLink.M_DROP, 1000, 0, null)
        }
    }

    @Test
    fun theStreamConfigGoesFirstAndAgainAfterAFlush() {
        queue(0)
        adapter.flush()
        queue(1000)
        verifyOrder {
            session.send(Mvc3dLink.M_CONFIG, 0, 0, any())
            session.send(Mvc3dLink.M_AU, 0, 0, any())
            session.send(Mvc3dLink.M_FLUSH, 0, 0, null)
            session.send(Mvc3dLink.M_CONFIG, 0, 0, any())
            session.send(Mvc3dLink.M_AU, 1000, 0, any())
        }
    }

    @Test
    fun codecConfigInputIsNotAPicture() {
        adapter.dequeueOutputBufferIndex(info)
        queue(0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
        verify(exactly = 0) { session.send(Mvc3dLink.M_AU, any(), any(), any()) }
        queue(0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        // straight to the end of stream: no picture was queued
        adapter.dequeueOutputBufferIndex(info)
        assertEquals(MediaCodec.BUFFER_FLAG_END_OF_STREAM, info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM)
    }

    @Test
    fun aDeadSessionIsADecoderError() {
        every { session.alive } returns false
        assertThrows(IllegalStateException::class.java) { adapter.dequeueInputBufferIndex() }
    }

    private fun queue(
        pts: Long,
        flags: Int = 0,
    ) {
        val i = adapter.dequeueInputBufferIndex()
        val b = adapter.getInputBuffer(i)!!
        b.put(byteArrayOf(0, 0, 0, 1, 0x65))
        adapter.queueInputBuffer(i, 0, if (flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) 0 else 5, pts, flags)
    }

    private fun assertOutput(out: MutableList<Long>) {
        val idx = adapter.dequeueOutputBufferIndex(info)
        assertEquals(true, idx >= 0)
        out += info.presentationTimeUs
    }
}
