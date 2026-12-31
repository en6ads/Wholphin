// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.services

import android.content.Context
import android.util.Base64
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.datastore.core.DataStore
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.extractor.DefaultExtractorsFactory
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
        @IoCoroutineScope scope: CoroutineScope,
        private val preferences: DataStore<AppPreferences>,
    ) {
        private val store by lazy { context.getSharedPreferences("chroma_height", Context.MODE_PRIVATE) }
        private val page = PageJob(scope)

        /** What was measured for this file, if the option is on. */
        fun place(
            source: MediaSourceInfo,
            preferences: AppPreferences,
        ): ChromaHeight.Place? = if (enabled(preferences)) load(source)?.place else null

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
            var record = load(source) ?: Record()
            if (record.done) return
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
                        OkHttpDataSource.Factory(authOkHttpClient).createDataSource(),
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
                            save(source, Record(taken = MOST_PICTURES))
                            return@use
                        }
                        val av1 = format.sampleMimeType == MimeTypes.VIDEO_AV1
                        while (!record.done) {
                            val frame = file.read((ChromaHeight.position(record.taken) * file.durationUs).toLong())
                            val curve = frame?.let { ChromaHeightDecoder.curve(av1, header, it) }
                            record = record.with(curve)
                            save(source, record)
                            Timber.d("Color position: picture %d, %d bytes, usable: %s", record.taken, frame?.size, curve != null)
                        }
                        Timber.i(
                            "Color position: %s after %d pictures, %s, header %s",
                            record.place ?: "not certain",
                            record.taken,
                            ChromaHeight.height(record.curves),
                            declared,
                        )
                    }
                }
            } catch (ex: Exception) {
                // Reading that is interrupted fails in many ways. What was measured so far is kept.
                Timber.i("Color position: stopped after %d pictures", record.taken)
                currentCoroutineContext().ensureActive()
                Timber.w(ex, "Color position: could not read the film")
            }
        }

        private fun suitable(source: MediaSourceInfo): Boolean {
            val video = source.mediaStreams?.firstOrNull { it.type == MediaStreamType.VIDEO } ?: return false
            return source.id != null && !source.isRemote && source.supportsDirectPlay && !source.isInfiniteStream &&
                video.codec?.lowercase() in setOf("hevc", "av1") && (video.width ?: 0) in 3200..4096
        }

        private fun key(source: MediaSourceInfo) = "${source.id}:${source.size}"

        private fun load(source: MediaSourceInfo) = store.getString(key(source), null)?.let(Record::parse)

        private fun save(
            source: MediaSourceInfo,
            record: Record,
        ) = store.edit { putString(key(source), record.toString()) }

        /**
         * What is known about a file: the number of pictures looked at, and the curves of those that could tell. Once
         * the film is done only the result is stored.
         */
        internal class Record(
            val taken: Int = 0,
            val curves: List<FloatArray> = emptyList(),
            val place: ChromaHeight.Place? = null,
        ) {
            /** A black and white film has nothing to go by. It shows in the first pictures: not one of them can tell. */
            val done get() = place != null || taken >= MOST_PICTURES || (curves.isEmpty() && taken >= ChromaHeight.LEAST_PICTURES)

            fun with(curve: FloatArray?): Record {
                if (curve == null || ChromaHeight.isRepeated(curve, curves)) return Record(taken + 1, curves, place)
                val all = curves + curve
                return Record(taken + 1, all, ChromaHeight.place(all))
            }

            override fun toString(): String {
                val stored = if (done) emptyList() else curves
                val bytes = ByteBuffer.allocate(stored.size * CURVE_BYTES)
                stored.forEach { curve -> curve.forEach(bytes::putFloat) }
                return listOf(VERSION, taken, place?.name.orEmpty(), Base64.encodeToString(bytes.array(), Base64.NO_WRAP)).joinToString(";")
            }

            companion object {
                private const val CURVE_BYTES = ChromaHeight.HEIGHTS * Float.SIZE_BYTES

                fun parse(text: String): Record? =
                    runCatching {
                        val (version, taken, place, data) = text.split(';')
                        check(version.toInt() == VERSION)
                        val bytes = ByteBuffer.wrap(Base64.decode(data, Base64.NO_WRAP))
                        check(bytes.remaining() % CURVE_BYTES == 0)
                        val curves = List(bytes.remaining() / CURVE_BYTES) { FloatArray(ChromaHeight.HEIGHTS) { bytes.getFloat() } }
                        Record(taken.toInt(), curves, if (place.isEmpty()) null else ChromaHeight.Place.valueOf(place))
                    }.getOrNull()
            }
        }

        companion object {
            /** Counts up when the measuring changes, so that everything is measured again. */
            private const val VERSION = 2

            /** Of the films that are not certain after 32 pictures, half are after 48 and three quarters after 96. */
            const val MOST_PICTURES = 96
        }
    }
