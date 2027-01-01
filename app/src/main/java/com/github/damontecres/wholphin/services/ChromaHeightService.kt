// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.services

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.datastore.core.DataStore
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.preferences.AppPreferences
import com.github.damontecres.wholphin.preferences.enabled
import com.github.damontecres.wholphin.services.hilt.AuthOkHttpClient
import com.github.damontecres.wholphin.services.hilt.IoCoroutineScope
import com.github.damontecres.wholphin.util.ChromaHeight
import com.github.damontecres.wholphin.util.ChromaHeightDecoder
import com.github.damontecres.wholphin.util.ChromaSps
import com.github.damontecres.wholphin.util.FireTvChroma
import com.github.damontecres.wholphin.util.KeyFrameReader
import com.github.damontecres.wholphin.util.PageJob
import com.github.damontecres.wholphin.util.PieceDataSource
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runInterruptible
import okhttp3.OkHttpClient
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.videoApi
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaStreamType
import timber.log.Timber
import java.nio.ByteBuffer
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Measures how high the color of a 4K film sits while the film's page is open, and remembers it (see [ChromaHeight]).
 * Playing waits for nothing: until a film is measured, what its header says counts.
 */
@OptIn(UnstableApi::class)
@Singleton
class ChromaHeightService
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        @param:AuthOkHttpClient private val authOkHttpClient: OkHttpClient,
        private val api: ApiClient,
        private val serverRepository: ServerRepository,
        @IoCoroutineScope scope: CoroutineScope,
        private val preferences: DataStore<AppPreferences>,
    ) {
        private val store by lazy { Store(context.getSharedPreferences("chroma_height", Context.MODE_PRIVATE)) }
        private val server get() = serverRepository.currentServer?.id
        private val page = PageJob(scope)

        /** What was measured for this file, if the option is on. */
        fun place(
            source: MediaSourceInfo,
            preferences: AppPreferences,
        ): ChromaHeight.Place? = if (enabled(preferences)) server?.let { store.load(it, source) }?.place else null

        fun open(itemId: UUID) = page.open(itemId)

        /** Network and processor belong to the player then. */
        fun close(itemId: UUID) = page.close(itemId)

        /** Starts or goes on with the film of the open page. */
        fun measure(
            itemId: UUID,
            source: MediaSourceInfo,
        ) = page.start(itemId) { measureNow(itemId, source) }

        private fun enabled(preferences: AppPreferences) =
            preferences.experimentalPreferences.enabled { measureChromaHeight } && FireTvChroma.available()

        private suspend fun measureNow(
            itemId: UUID,
            source: MediaSourceInfo,
        ) {
            if (!suitable(source) || !enabled(preferences.data.first()) || !ChromaHeightDecoder.available()) return
            val server = server ?: return
            var record = store.load(server, source) ?: Record()
            if (record.done) return
            val before = record.bytes
            val pieces = PieceDataSource(authOkHttpClient, MOST_BYTES - before)
            val url =
                api.videoApi.getVideoStreamUrl(
                    itemId = itemId,
                    mediaSourceId = source.id,
                    static = true,
                    tag = source.eTag,
                )
            try {
                runInterruptible {
                    KeyFrameReader(
                        pieces,
                        url.toUri(),
                        DefaultExtractorsFactory(),
                    ).use { file ->
                        val format = file.open()
                        val header = format?.let(KeyFrameReader::header)
                        val declared = header?.let { ChromaSps.read(listOf(it), format.sampleMimeType) }
                        if (header == null || !KeyFrameReader.canRead(format) || file.durationUs == C.TIME_UNSET ||
                            ChromaHeight.location(declared, ChromaHeight.Place.MIDDLE) ==
                            ChromaHeight.location(declared, ChromaHeight.Place.UPPER_LINE)
                        ) {
                            store.save(server, source, Record(taken = MOST_PICTURES))
                            return@use
                        }
                        val av1 = format.sampleMimeType == MimeTypes.VIDEO_AV1
                        while (!record.done) {
                            val frame = file.read((ChromaHeight.position(record.taken) * file.durationUs).toLong())
                            val curve = frame?.let { ChromaHeightDecoder.curve(av1, header, it) }
                            record = record.with(curve).loaded(before + pieces.loaded)
                            store.save(server, source, record)
                            Timber.d("Color position: picture %d, %d bytes, usable: %s", record.taken, frame?.size, curve != null)
                        }
                        Timber.i(
                            "Color position: %s after %d pictures and %d bytes, %s, header %s",
                            record.place ?: "not certain",
                            record.taken,
                            record.bytes,
                            ChromaHeight.height(record.curves),
                            declared,
                        )
                    }
                }
            } catch (ex: Exception) {
                // Reading that is interrupted fails in many ways. What was measured so far is kept.
                if (pieces.loaded > 0) store.save(server, source, record.loaded(before + pieces.loaded))
                Timber.i("Color position: stopped after %d pictures and %d bytes", record.taken, before + pieces.loaded)
                currentCoroutineContext().ensureActive()
                Timber.w(ex, "Color position: could not read the film")
            }
        }

        private fun suitable(source: MediaSourceInfo): Boolean {
            val video = source.mediaStreams?.firstOrNull { it.type == MediaStreamType.VIDEO } ?: return false
            return source.id != null && !source.isRemote && source.supportsDirectPlay && !source.isInfiniteStream &&
                video.codec?.lowercase() in setOf("hevc", "av1") && (video.width ?: 0) in 3200..4096
        }

        /**
         * One record for each film of a server. Two servers can use the same id, because it is made from the path. The
         * record belongs to the file it was made from: another size or ETag (Jellyfin makes it from the file's date) is
         * another file.
         */
        internal class Store(
            private val preferences: SharedPreferences,
        ) {
            fun load(
                server: UUID,
                source: MediaSourceInfo,
            ): Record? {
                val file = file(source)
                return preferences
                    .getString(key(server, source), null)
                    ?.takeIf { it.startsWith(file) }
                    ?.let { Record.parse(it.substring(file.length)) }
            }

            fun save(
                server: UUID,
                source: MediaSourceInfo,
                record: Record,
            ) = preferences.edit { putString(key(server, source), file(source) + record) }

            private fun key(
                server: UUID,
                source: MediaSourceInfo,
            ) = "$server:${source.id}"

            private fun file(source: MediaSourceInfo) = "${source.size}:${source.eTag.orEmpty()}|"
        }

        /**
         * What is known about a file: the number of pictures looked at, the curves of those that could tell, and how much
         * was loaded for it. Once the film is done only the result is stored.
         */
        internal class Record(
            val taken: Int = 0,
            val curves: List<FloatArray> = emptyList(),
            val place: ChromaHeight.Place? = null,
            val bytes: Long = 0,
        ) {
            /** A black and white film has nothing to go by. It shows in the first pictures: not one of them can tell. */
            val done
                get() =
                    place != null || taken >= MOST_PICTURES || bytes >= MOST_BYTES ||
                        (curves.isEmpty() && taken >= ChromaHeight.LEAST_PICTURES)

            fun with(curve: FloatArray?): Record {
                if (curve == null || ChromaHeight.isRepeated(curve, curves)) return Record(taken + 1, curves, place, bytes)
                val all = curves + curve
                return Record(taken + 1, all, ChromaHeight.place(all), bytes)
            }

            fun loaded(bytes: Long) = Record(taken, curves, place, bytes)

            override fun toString(): String {
                val stored = if (done) emptyList() else curves
                val all = ByteBuffer.allocate(stored.size * CURVE_BYTES)
                stored.forEach { curve -> curve.forEach(all::putFloat) }
                val data = Base64.encodeToString(all.array(), Base64.NO_WRAP)
                return listOf(VERSION, taken, place?.name.orEmpty(), bytes, data).joinToString(";")
            }

            companion object {
                private const val CURVE_BYTES = ChromaHeight.HEIGHTS * Float.SIZE_BYTES

                fun parse(text: String): Record? =
                    runCatching {
                        val (version, taken, place, loaded, data) = text.split(';')
                        check(version.toInt() == VERSION)
                        val bytes = ByteBuffer.wrap(Base64.decode(data, Base64.NO_WRAP))
                        check(bytes.remaining() % CURVE_BYTES == 0)
                        val curves = List(bytes.remaining() / CURVE_BYTES) { FloatArray(ChromaHeight.HEIGHTS) { bytes.getFloat() } }
                        Record(taken.toInt(), curves, if (place.isEmpty()) null else ChromaHeight.Place.valueOf(place), loaded.toLong())
                    }.getOrNull()
            }
        }

        companion object {
            /** Counts up when the measuring changes, so that everything is measured again. */
            private const val VERSION = 3

            /** Of the films that are not certain after 32 pictures, half are after 48 and three quarters after 96. */
            const val MOST_PICTURES = 96

            /** For one film, over all visits. 96 pictures of a UHD disc take 40 to 130 MB. */
            const val MOST_BYTES = 256L shl 20
        }
    }
