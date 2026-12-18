package com.github.damontecres.wholphin.ui.detail.music

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.damontecres.wholphin.ui.DetailItemFields
import com.github.damontecres.wholphin.ui.SlimItemFields
import com.github.damontecres.wholphin.util.ApiRequestPager
import com.github.damontecres.wholphin.util.GetItemsRequestHandler
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ItemSortBy
import org.jellyfin.sdk.model.api.request.GetItemsRequest
import java.util.UUID

/*
 * The requests that build a music queue. Each must ask for its songs' streams (MEDIA_SOURCES or MEDIA_STREAMS):
 * MusicService reads the channels, sample rate and bit depth from them to choose what to ask of the server.
 */

internal fun albumSongsRequest(albumId: UUID) =
    GetItemsRequest(
        parentId = albumId,
        includeItemTypes = listOf(BaseItemKind.AUDIO),
        fields = DetailItemFields,
        sortBy =
            listOf(
                ItemSortBy.PARENT_INDEX_NUMBER,
                ItemSortBy.INDEX_NUMBER,
                ItemSortBy.SORT_NAME,
            ),
    )

internal fun artistSongsRequest(artistId: UUID) =
    GetItemsRequest(
        artistIds = listOf(artistId),
        recursive = true,
        includeItemTypes = listOf(BaseItemKind.AUDIO),
        fields = DetailItemFields,
        // TODO better sort
        sortBy =
            listOf(
                ItemSortBy.PARENT_INDEX_NUMBER,
                ItemSortBy.INDEX_NUMBER,
                ItemSortBy.SORT_NAME,
            ),
    )

internal fun playlistSongsRequest(playlistId: UUID) =
    GetItemsRequest(
        parentId = playlistId,
        recursive = true,
        includeItemTypes = listOf(BaseItemKind.AUDIO),
        fields = DetailItemFields,
        sortBy =
            listOf(
                ItemSortBy.DEFAULT,
            ),
    )

/** A whole music library, for Play All and Shuffle: [SlimItemFields], as it may be thousands of songs */
internal fun librarySongsRequest(
    libraryId: UUID,
    userId: UUID?,
) = GetItemsRequest(
    userId = userId,
    parentId = libraryId,
    includeItemTypes = listOf(BaseItemKind.AUDIO),
    recursive = true,
    fields = SlimItemFields,
)

suspend fun ViewModel.getPagerForAlbum(
    api: ApiClient,
    albumId: UUID,
): ApiRequestPager<GetItemsRequest> = songPager(api, albumSongsRequest(albumId))

suspend fun ViewModel.getPagerForArtist(
    api: ApiClient,
    artistId: UUID,
): ApiRequestPager<GetItemsRequest> = songPager(api, artistSongsRequest(artistId))

suspend fun ViewModel.getPagerForPlaylist(
    api: ApiClient,
    playlistId: UUID,
): ApiRequestPager<GetItemsRequest> = songPager(api, playlistSongsRequest(playlistId))

suspend fun ViewModel.getPagerForMusicLibrary(
    api: ApiClient,
    libraryId: UUID,
    userId: UUID?,
): ApiRequestPager<GetItemsRequest> = songPager(api, librarySongsRequest(libraryId, userId))

private suspend fun ViewModel.songPager(
    api: ApiClient,
    request: GetItemsRequest,
) = ApiRequestPager(api, request, GetItemsRequestHandler, viewModelScope).init()
