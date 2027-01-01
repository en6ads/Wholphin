// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util

import com.github.damontecres.wholphin.services.ChromaHeightService
import io.mockk.every
import io.mockk.mockk
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [30])
class ChromaHeightTest {
    /** Pictures of a film whose color sits at [lines], each of them off by up to [spread] and with more or less color. */
    private fun film(
        lines: Double,
        spread: Double,
        pictures: Int,
        random: Random = Random(1),
    ) = List(pictures) {
        val own = lines + random.nextDouble(-spread, spread)
        val strength = random.nextDouble(0.5, 2.0)
        FloatArray(ChromaHeight.HEIGHTS) { i -> (strength * (1 + (-1.5 + 0.25 * i - own).let { it * it })).toFloat() }
    }

    @Test
    fun findsTheHeightBetweenTheSteps() {
        for (lines in listOf(-0.4, 0.0, 0.1, 0.5, 0.62, 1.3)) {
            val height = checkNotNull(ChromaHeight.height(film(lines, 1e-9, 8)))
            assertEquals(lines, height.lines, 0.001)
            assertEquals(0.0, height.uncertainty, 0.001)
        }
    }

    @Test
    fun saysNothingWithoutBeingCertain() {
        assertNull(ChromaHeight.place(emptyList()))
        assertNull(ChromaHeight.place(film(0.5, 0.01, ChromaHeight.LEAST_PICTURES - 1)))
        assertEquals(ChromaHeight.Place.MIDDLE, ChromaHeight.place(film(0.5, 0.01, ChromaHeight.LEAST_PICTURES)))
        assertEquals(ChromaHeight.Place.UPPER_LINE, ChromaHeight.place(film(0.0, 0.01, ChromaHeight.LEAST_PICTURES)))
        assertNull("halfway", ChromaHeight.place(film(0.25, 0.01, 48)))
        assertNull("close to halfway", ChromaHeight.place(film(0.3, 0.01, 48)))
        assertNull("pictures that disagree", ChromaHeight.place(film(0.5, 1.4, ChromaHeight.LEAST_PICTURES)))
        assertNull("the lower line", ChromaHeight.place(film(1.0, 0.01, 48)))
        assertNull("above both lines", ChromaHeight.place(film(-0.6, 0.01, 48)))
        assertNull("no color to go by", ChromaHeight.place(List(48) { FloatArray(ChromaHeight.HEIGHTS) }))
    }

    @Test
    fun picturesThatDisagreeNeverTurnAFilmAround() {
        val random = Random(7)
        repeat(300) {
            val upper = film(0.0, 0.6, ChromaHeightService.MOST_PICTURES, random)
            val middle = film(0.5, 0.6, ChromaHeightService.MOST_PICTURES, random)
            for (n in ChromaHeight.LEAST_PICTURES..ChromaHeightService.MOST_PICTURES) {
                assertTrue(ChromaHeight.place(upper.take(n)) != ChromaHeight.Place.MIDDLE)
                assertTrue(ChromaHeight.place(middle.take(n)) != ChromaHeight.Place.UPPER_LINE)
            }
        }
    }

    @Test
    fun picturesAreSpreadOverTheFilm() {
        for (n in listOf(8, 16, 48, 96)) {
            val positions = List(n) { ChromaHeight.position(it) }.sorted()
            assertTrue(positions.first() >= 0.07 && positions.last() <= 0.9)
            assertTrue(positions.zipWithNext { a, b -> b - a }.max() < 2.7 * 0.83 / n)
        }
    }

    @Test
    fun aRecordSurvivesBeingStored() {
        val curves = film(0.4, 0.5, 5)
        var record = ChromaHeightService.Record()
        for (curve in curves) record = record.with(curve).with(null)
        val read = checkNotNull(ChromaHeightService.Record.parse(record.toString()))
        assertEquals(10, read.taken)
        assertEquals(false, read.done)
        assertEquals(5, read.curves.size)
        for (i in curves.indices) assertArrayEquals(curves[i], read.curves[i], 0f)
    }

    @Test
    fun aFinishedFilmKeepsOnlyTheResult() {
        var record = ChromaHeightService.Record()
        for (curve in film(0.5, 0.01, 48)) if (!record.done) record = record.with(curve)
        assertEquals(ChromaHeight.LEAST_PICTURES, record.taken)
        val read = checkNotNull(ChromaHeightService.Record.parse(record.toString()))
        assertEquals(ChromaHeight.Place.MIDDLE, read.place)
        assertTrue(read.done && read.curves.isEmpty())

        record = ChromaHeightService.Record()
        for (curve in film(0.25, 0.01, ChromaHeightService.MOST_PICTURES)) {
            assertEquals(false, record.done)
            record = record.with(curve)
        }
        val uncertain = checkNotNull(ChromaHeightService.Record.parse(record.toString()))
        assertTrue(uncertain.done && uncertain.curves.isEmpty())
        assertNull(uncertain.place)
    }

    @Test
    fun theSamePictureAgainMakesNothingCertain() {
        // A loop has a few pictures that come back exactly, a still is encoded a little differently every time.
        val loop = film(0.6, 0.01, 3)
        val still = film(0.6, 1e-9, 1).single()
        val random = Random(3)
        val videos =
            mapOf<String, (Int) -> FloatArray>(
                "loop" to { loop[it % 3] },
                "still" to { FloatArray(still.size) { i -> still[i] * (1 + random.nextDouble(-0.0004, 0.0004)).toFloat() } },
            )
        for ((name, picture) in videos) {
            var record = ChromaHeightService.Record()
            var n = 0
            // Also after the app was closed in between: every picture is compared with the stored ones.
            while (!record.done) record = checkNotNull(ChromaHeightService.Record.parse(record.with(picture(n++)).toString()))
            assertNull(name, record.place)
            assertEquals(name, ChromaHeightService.MOST_PICTURES, record.taken)
        }

        // Between other pictures a repeated one changes nothing.
        val pictures = film(0.5, 0.01, ChromaHeight.LEAST_PICTURES)
        var record = ChromaHeightService.Record()
        for (curve in pictures) {
            assertEquals(false, record.done)
            record = record.with(curve)
            if (!record.done) record = record.with(curve)
        }
        assertEquals(ChromaHeight.Place.MIDDLE, record.place)
        assertEquals(2 * ChromaHeight.LEAST_PICTURES - 1, record.taken)
    }

    @Test
    fun aBlackAndWhiteFilmIsGivenUpEarly() {
        fun afterMisses(start: ChromaHeightService.Record) =
            (1 until ChromaHeight.LEAST_PICTURES).fold(start) { record, _ -> record.with(null) }

        val nearly = afterMisses(ChromaHeightService.Record())
        assertEquals(false, nearly.done)
        val given = checkNotNull(ChromaHeightService.Record.parse(nearly.with(null).toString()))
        assertTrue(given.done)
        assertNull(given.place)

        // One picture with color is enough to go on, also after the app was closed in between.
        val some = afterMisses(ChromaHeightService.Record().with(film(0.5, 0.01, 1).single()))
        assertEquals(ChromaHeight.LEAST_PICTURES, some.taken)
        assertEquals(false, checkNotNull(ChromaHeightService.Record.parse(some.toString())).done)
    }

    @Test
    fun aFilmThatTakesTooMuchLoadingIsGivenUp() {
        val curves = film(0.5, 0.01, 4)
        val some = curves.take(3).fold(ChromaHeightService.Record()) { record, curve -> record.with(curve) }
        val nearly = checkNotNull(ChromaHeightService.Record.parse(some.loaded(ChromaHeightService.MOST_BYTES - 1).toString()))
        assertEquals(ChromaHeightService.MOST_BYTES - 1, nearly.bytes)
        assertEquals(false, nearly.done)
        assertEquals("kept with the next picture", nearly.bytes, nearly.with(null).with(curves.last()).bytes)
        val given = checkNotNull(ChromaHeightService.Record.parse(nearly.loaded(ChromaHeightService.MOST_BYTES).toString()))
        assertTrue(given.done && given.curves.isEmpty())
        assertNull(given.place)
    }

    @Test
    fun aRecordBelongsToOneFileOfOneServer() {
        val preferences = RuntimeEnvironment.getApplication().getSharedPreferences("test", 0)
        val store = ChromaHeightService.Store(preferences)
        val server = UUID(0, 1)
        val film = mockk<MediaSourceInfo>()

        fun film(
            id: String = "film",
            size: Long? = 1000,
            eTag: String? = "a",
        ) = film.also {
            every { it.id } returns id
            every { it.size } returns size
            every { it.eTag } returns eTag
        }

        fun place(server: UUID) = store.load(server, film)?.place

        store.save(server, film(), ChromaHeightService.Record(place = ChromaHeight.Place.MIDDLE))
        assertEquals(ChromaHeight.Place.MIDDLE, place(server))
        assertNull("the same path on another server", place(UUID(0, 2)))
        film(id = "other")
        assertNull(place(server))
        for (changed in listOf<() -> Unit>({ film(size = 1001) }, { film(eTag = "b") }, { film(eTag = null) }, { film(size = null) })) {
            changed()
            assertNull("the file was replaced", place(server))
        }

        // The new file takes the place of the old one, and it works without an ETag too
        store.save(server, film(eTag = null), ChromaHeightService.Record(place = ChromaHeight.Place.UPPER_LINE))
        assertEquals(ChromaHeight.Place.UPPER_LINE, place(server))
        film()
        assertNull(place(server))
        assertEquals(1, preferences.all.size)
    }

    @Test
    fun damagedAndOlderRecordsAreIgnored() {
        assertEquals(ChromaHeight.Place.MIDDLE, ChromaHeightService.Record.parse("3;8;MIDDLE;5;")?.place)
        for (text in listOf("", "3", "2;8;MIDDLE;", "2;8;MIDDLE;5;", "3;8;ELSEWHERE;5;", "3;x;;5;", "3;8;;x;", "3;8;;5;AAAA")) {
            assertNull(text, ChromaHeightService.Record.parse(text))
        }
    }
}
