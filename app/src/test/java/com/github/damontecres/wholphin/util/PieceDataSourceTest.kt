@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorsFactory
import com.github.damontecres.wholphin.util.PieceDataSource.Companion.PIECE
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [30])
class PieceDataSourceTest {
    /** What the server answers: status line, headers, and the bytes it sends. Without [length] they come in chunks. */
    private class Answer(
        val head: String,
        val bytes: LongRange,
        val length: Long? = bytes.last + 1 - bytes.first,
    )

    /** A file of [size] bytes, each telling its place in it. [answer] gets the wanted range. */
    private class Server(
        val size: Long,
        private val byte: (Long) -> Byte = { (it % 251).toByte() },
        private val answer: Server.(LongRange) -> Answer,
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        private val serving = Collections.synchronizedList(mutableListOf<Thread>())
        private val sent = AtomicLong()
        val connections get() = serving.size
        val ranges: MutableList<String> = Collections.synchronizedList(mutableListOf<String>())
        val uri: Uri = Uri.parse("http://127.0.0.1:${socket.localPort}/film")

        init {
            thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        val client = socket.accept()
                        serving += thread(isDaemon = true) { client.use { runCatching { serve(it) } } }
                    }
                }
            }
        }

        private fun serve(client: Socket) {
            val input = client.getInputStream().bufferedReader()
            val output = client.getOutputStream()
            while (true) {
                val request = generateSequence { input.readLine()?.ifEmpty { null } }.toList().ifEmpty { return }
                val range = request.firstOrNull { it.startsWith("Range: bytes=") }?.substringAfter('=').orEmpty()
                ranges += range
                val (first, last) = range.split('-').map { it.toLongOrNull() } + null
                val answer = answer((first ?: 0)..minOf(last ?: Long.MAX_VALUE, size - 1))
                var place = answer.bytes.first
                val body = answer.length?.let { "Content-Length: $it" } ?: "Transfer-Encoding: chunked"
                output.write("HTTP/1.1 ${answer.head}\r\n$body\r\n\r\n".toByteArray())
                while (place <= answer.bytes.last) {
                    val block = ByteArray(minOf(BLOCK, answer.bytes.last + 1 - place).toInt()) { byte(place + it) }
                    if (answer.length == null) output.write("${block.size.toString(16)}\r\n".toByteArray())
                    output.write(block)
                    if (answer.length == null) output.write("\r\n".toByteArray())
                    sent.addAndGet(block.size.toLong())
                    place += block.size
                }
                if (answer.length == null) output.write("0\r\n\r\n".toByteArray())
            }
        }

        /** Bytes sent once every connection has ended or waits for the next request. */
        fun sent(): Long {
            serving.toList().forEach { it.join(1000) }
            return sent.get()
        }

        override fun close() = socket.close()

        fun part(
            bytes: LongRange,
            named: LongRange = bytes,
            size: String = "${this.size}",
        ) = Answer("206 Partial Content\r\nContent-Range: bytes ${named.first}-${named.last}/$size", bytes)

        val whole get() = Answer("200 OK", 0 until size)

        private companion object {
            const val BLOCK = 16L shl 10
        }
    }

    private val client = OkHttpClient()
    private val servers = mutableListOf<Server>()

    private fun server(
        size: Long = FILM,
        answer: Server.(LongRange) -> Answer = { part(it) },
    ) = Server(size, answer = answer).also { servers += it }

    private fun film(answer: Server.(LongRange) -> Answer): Server {
        val film = checkNotNull(javaClass.getResourceAsStream("/key_frames.mkv")).readBytes()
        return Server(film.size.toLong(), { film[it.toInt()] }, answer).also { servers += it }
    }

    @After
    fun close() = servers.forEach { it.close() }

    /** Reads [length] bytes, or up to the end of the file. */
    private fun PieceDataSource.take(
        server: Server,
        from: Long,
        length: Int,
    ): ByteArray {
        open(DataSpec(server.uri, from, C.LENGTH_UNSET.toLong()))
        try {
            val bytes = ByteArray(length)
            var size = 0
            while (size < length) {
                val read = read(bytes, size, length - size)
                if (read < 0) return bytes.copyOf(size)
                check(read > 0)
                size += read
            }
            return bytes
        } finally {
            close()
        }
    }

    private fun expected(
        from: Long,
        length: Int,
    ) = ByteArray(length) { ((from + it) % 251).toByte() }

    @Test
    fun loadsOnlyThePiecesItNeeds() {
        val server = server()
        val source = PieceDataSource(client, Long.MAX_VALUE)
        assertArrayEquals(expected(0, 100_000), source.take(server, 0, 100_000))
        assertArrayEquals(expected(5_000_000, 600_000), source.take(server, 5_000_000, 600_000))
        val starts = listOf(0, 5_000_000, 5_000_000 + PIECE, 5_000_000 + 2 * PIECE)
        assertEquals(starts.map { "$it-${it + PIECE - 1}" }, server.ranges)
        assertEquals(4 * PIECE, source.loaded)
        assertEquals("nothing more was on its way", 4 * PIECE, server.sent())
        assertEquals("one connection for all", 1, server.connections)
    }

    @Test
    fun endsWithTheFile() {
        for (size in listOf(PIECE + 1000, 2 * PIECE)) {
            val server = server(size)
            val source = PieceDataSource(client, Long.MAX_VALUE)
            assertEquals(size - 10, source.open(DataSpec(server.uri, 10, C.LENGTH_UNSET.toLong())))
            source.close()
            assertArrayEquals(expected(10, (size - 10).toInt()), source.take(server, 10, FILM.toInt()))
        }
        val unknown = server(PIECE) { part(it, size = "*") }
        val source = PieceDataSource(client, Long.MAX_VALUE)
        assertEquals(C.LENGTH_UNSET.toLong(), source.open(DataSpec(unknown.uri, 10, C.LENGTH_UNSET.toLong())))
        source.close()
    }

    @Test
    fun refusesAnythingButTheWantedPiece() {
        val answers =
            mapOf<String, Server.(LongRange) -> Answer>(
                "the whole file" to { whole },
                "the whole file as a part" to { part(0 until size) },
                "the part one byte before" to { part(it.first - 1 until it.last) },
                "the part one byte after" to { part(it.first + 1..it.last + 1) },
                "a part without its place" to { Answer("206 Partial Content", it) },
                "a part that ends before it starts" to { part(it.first..it.first - 1) },
                "everything from the wanted byte" to { part(it.first until size) },
                "one byte too many" to { part(it.first..it.last + 1) },
                "a part that ends behind the file" to { part(it, size = "${it.last}") },
                "more than its place says" to { part(it.first until size, named = it) },
                "less than its place says" to { part(it.first..it.last - 1, named = it) },
                "the place without being a part" to { Answer(part(it).head.replace("206 Partial Content", "200 OK"), it) },
            )
        for ((name, answer) in answers) {
            val server = server(answer = answer)
            val source = PieceDataSource(client, Long.MAX_VALUE)
            val failure = assertThrows(name, IOException::class.java) { source.take(server, FILM / 2, 1000) }
            val reasons = generateSequence<Throwable>(failure) { it.cause }.map { it.message.orEmpty() }
            assertTrue("$name: $failure", reasons.any { it.startsWith("Wanted a piece from byte ${FILM / 2}") })
            assertEquals(name, 0, source.loaded)
            assertTrue("$name: ${server.sent()} bytes sent", server.sent() < FILM / 32)
        }
    }

    @Test
    fun readsNoMoreThanThePieceWhenTheLengthIsUnknown() {
        fun Server.chunks(
            bytes: LongRange,
            named: LongRange = bytes,
        ) = Answer(part(named).head, bytes, length = null)
        val good = server(FILM) { chunks(it) }
        assertArrayEquals(expected(1000, 600_000), PieceDataSource(client, Long.MAX_VALUE).take(good, 1000, 600_000))
        val size = 2 * PIECE + 1000
        val end = server(size) { chunks(it.first..it.last + 500, named = it) }
        assertArrayEquals(expected(0, size.toInt()), PieceDataSource(client, Long.MAX_VALUE).take(end, 0, FILM.toInt()))
        val endless = server { chunks(it.first until this.size, named = it) }
        val source = PieceDataSource(client, Long.MAX_VALUE)
        assertArrayEquals(expected(0, 600_000), source.take(endless, 0, 600_000))
        assertEquals(3 * PIECE, source.loaded)
        assertTrue("${endless.sent()} bytes sent", endless.sent() < FILM / 8)
    }

    @Test
    fun stopsAtTheLimitOverAllPieces() {
        val server = server()
        val source = PieceDataSource(client, 2 * PIECE + 1)
        repeat(2) { source.take(server, it * 1_000_000L, 1000) }
        assertThrows(IOException::class.java) { source.take(server, 3_000_000, PIECE.toInt() + 1) }
        assertEquals(3 * PIECE, source.loaded)
        assertThrows(IOException::class.java) { source.take(server, 4_000_000, 1) }
        assertEquals("nothing is asked for after that", 3, server.ranges.size)
    }

    /** The film reader gives up on a server without ranges instead of loading everything in front of each picture. */
    @Test
    fun theFilmReaderGivesUpWithoutRanges() {
        fun pictures(server: Server): Int =
            KeyFrameReader(PieceDataSource(client, Long.MAX_VALUE), server.uri, DefaultExtractorsFactory()).use { film ->
                film.open()
                (1..5).count { film.read(it * 1_000_000L + 700_000) != null }
            }
        assertEquals(5, pictures(film { part(it) }))
        val without = film { whole }
        assertThrows(IOException::class.java) { pictures(without) }
        assertEquals(1, without.ranges.size)
    }

    private companion object {
        const val FILM = 64L shl 20
    }
}
