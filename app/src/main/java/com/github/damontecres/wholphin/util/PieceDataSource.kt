// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.net.HttpURLConnection

/**
 * Loads a file over HTTP in small pieces, one request for each, and at most about [limit] bytes in all.
 *
 * With an open end the server keeps sending until the connection is closed: into the buffers of the network while a
 * picture is decoded, and OkHttp itself reads on for 0.1 s after closing. On a Cube that came to 6 to 12 times as much.
 *
 * A server or proxy that ignores the wanted range sends the file from its beginning. Media3 then loads and drops everything
 * before that range, which can be most of a film. Here such an answer fails before any of it is read, and so does one
 * that is longer than the piece or doesn't fit its own headers.
 */
@OptIn(UnstableApi::class)
internal class PieceDataSource(
    client: OkHttpClient,
    private val limit: Long,
) : DataSource {
    private val source = OkHttpDataSource.Factory(client.newBuilder().addInterceptor(::refuseOther).build()).createDataSource()
    private var wanted: DataSpec? = null
    private var position = 0L
    private var pieceEnd = 0L
    private var fileEnd = C.LENGTH_UNSET.toLong()

    /** The request of an answer that doesn't tell its length. */
    private var unbounded: Call? = null

    /** Bytes so far, over all pieces. A piece counts as a whole, also when the rest of it is not needed. */
    var loaded = 0L
        private set

    override fun open(dataSpec: DataSpec): Long {
        wanted = dataSpec
        position = dataSpec.position
        fileEnd = C.LENGTH_UNSET.toLong()
        openPiece()
        return if (fileEnd == C.LENGTH_UNSET.toLong()) fileEnd else fileEnd - position
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (length == 0) return 0
        if (position == fileEnd) return C.RESULT_END_OF_INPUT
        if (position == pieceEnd) {
            closePiece()
            openPiece()
        }
        val inPiece = minOf(length.toLong(), pieceEnd - position).toInt()
        return source.read(buffer, offset, inPiece).also { if (it > 0) position += it }
    }

    override fun close() {
        wanted = null
        closePiece()
    }

    override fun getUri(): Uri? = source.uri

    override fun addTransferListener(transferListener: TransferListener) = source.addTransferListener(transferListener)

    private fun openPiece() {
        if (loaded >= limit) throw IOException("More than $limit bytes")
        val piece = checkNotNull(wanted).buildUpon().setPosition(position).setLength(PIECE)
        source.open(piece.build())
        val (_, last, size) = checkNotNull(part(source.responseHeaders["Content-Range"]?.firstOrNull()))
        pieceEnd = last + 1
        fileEnd = size ?: C.LENGTH_UNSET.toLong()
        loaded += pieceEnd - position
    }

    private fun closePiece() {
        // OkHttp would read on for 0.1 s to find its end
        unbounded?.cancel()
        unbounded = null
        source.close()
    }

    private fun refuseOther(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        if (!response.isSuccessful) return response
        val sent = response.header("Content-Range")
        val length = response.body.contentLength()
        if (response.code == HttpURLConnection.HTTP_PARTIAL && isPiece(part(sent), length)) {
            if (length == LENGTH_UNKNOWN) unbounded = chain.call()
            return response
        }
        chain.call().cancel()
        response.close()
        throw IOException("Wanted a piece from byte $position, got ${response.code} with $sent and $length bytes")
    }

    private fun isPiece(
        sent: Triple<Long, Long, Long?>?,
        length: Long,
    ): Boolean {
        val (first, last, size) = sent ?: return false
        return first == position && last in first until minOf(first + PIECE, size ?: Long.MAX_VALUE) &&
            (length == LENGTH_UNKNOWN || length == last + 1 - first)
    }

    internal companion object {
        const val PIECE = 256L shl 10
        private const val LENGTH_UNKNOWN = -1L
        private val CONTENT_RANGE = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+|[*])", RegexOption.IGNORE_CASE)

        /** First byte, last byte and the size of the file, if the server knows it. */
        private fun part(contentRange: String?): Triple<Long, Long, Long?>? {
            val (first, last, size) = CONTENT_RANGE.matchEntire(contentRange.orEmpty())?.destructured ?: return null
            return runCatching { Triple(first.toLong(), last.toLong(), size.toLongOrNull()) }.getOrNull()
        }
    }
}
