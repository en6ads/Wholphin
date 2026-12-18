package com.github.damontecres.wholphin.ui.detail.music

import com.github.damontecres.wholphin.ui.DetailItemFields
import com.github.damontecres.wholphin.ui.HomeItemFields
import com.github.damontecres.wholphin.ui.ItemRowFields
import com.github.damontecres.wholphin.ui.SlimItemFields
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ItemFields
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * MusicService reads a song's channels, sample rate and bit depth from its streams. Without them it can't tell that a
 * song needs converting for "Always downmix to stereo" or "Use AC3 for surround sound audio".
 */
class MusicQueueRequestsTest {
    private val id = UUID.randomUUID()

    private fun hasStreams(fields: Collection<ItemFields>?) =
        fields.orEmpty().any { it == ItemFields.MEDIA_STREAMS || it == ItemFields.MEDIA_SOURCES }

    @Test
    fun everyQueueRequestAsksForTheSongsStreams() {
        val requests =
            mapOf(
                "album" to albumSongsRequest(id),
                "artist" to artistSongsRequest(id),
                "playlist" to playlistSongsRequest(id),
                "library (Play All and Shuffle)" to librarySongsRequest(id, id),
            )
        requests.forEach { (name, request) -> assertTrue(name, hasStreams(request.fields)) }
    }

    @Test
    fun songsQueuedFromCardsAndInstantMixHaveTheirStreams() {
        val fields =
            mapOf(
                "grids and rows" to SlimItemFields,
                "rows with images" to ItemRowFields,
                "home" to HomeItemFields,
                "details and instant mix" to DetailItemFields,
            )
        fields.forEach { (name, list) -> assertTrue(name, hasStreams(list)) }
    }

    @Test
    fun playAllCoversTheWholeLibrary() {
        val request = librarySongsRequest(id, id)
        assertEquals(id, request.parentId)
        assertEquals(id, request.userId)
        assertEquals(true, request.recursive)
        assertEquals(listOf(BaseItemKind.AUDIO), request.includeItemTypes)
    }
}
