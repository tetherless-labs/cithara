package com.gesaracino.cithara.library.remote

import android.util.Log
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Bookmark
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.AlbumWithSongsID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.ArtistWithAlbumsID3
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.ScanStatus
import com.gesaracino.cithara.subsonic.models.Starred2
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import retrofit2.Call
import retrofit2.awaitResponse

/**
 * The artist index of `getArtists`, flattened over its index groups in server order.
 * [lastModified] is the server's change token for the index, or null when it sends none.
 */
data class ArtistIndex(val artists: List<ArtistID3>, val lastModified: Long?)

/**
 * Remote side of library sync. It reuses the Subsonic clients through [LibraryApi] and turns
 * every outcome into a [RemoteResult], so callers never see network or parsing exceptions.
 * Coroutine cancellation is not an outcome: it propagates, and cancels the underlying [Call].
 */
class LibraryRemoteDataSource(private val api: LibraryApi) {

    /**
     * The server's bookmarks, judged one by one. An entry without an entry id is ignored on its own. An entry at
     * position 0, or without `position` (Navidrome omits it at 0), is a valid bookmark and stays in the result: it
     * is present on the server, which the deletion outbox needs to know. It is never a resume point, so the code that
     * builds resume points skips it ([BookmarkSynchronizer]). A missing `bookmarks` wrapper is still malformed.
     */
    suspend fun getBookmarks(): RemoteResult<List<Bookmark>> =
        execute({ api.bookmarks() }, requireUncached = true, classifyUnsupported = true) {
            val wrapper = it.bookmarks
            if (wrapper == null) RemoteResult.Failure(RemoteError.Malformed)
            else RemoteResult.Success(wrapper.bookmarks.orEmpty().filter { item ->
                val bookmark: Bookmark? = item
                !bookmark?.entry?.id.isNullOrBlank()
            })
        }

    suspend fun createBookmark(id: String, position: Long): RemoteResult<Unit> =
        execute({ api.createBookmark(id, position) }) { RemoteResult.Success(Unit) }

    suspend fun deleteBookmark(id: String): RemoteResult<Unit> =
        execute({ api.deleteBookmark(id) }) { RemoteResult.Success(Unit) }

    /**
     * One page of `getAlbumList2`. An empty list is the end of the list (Navidrome answers
     * `"albumList2":{}` past the last page). An `ok` answer without the `albumList2` wrapper is the
     * same empty page: servers omit empty lists, and a missing list is an empty result, not an
     * error.
     */
    suspend fun getAlbumListPage(
        type: String,
        size: Int,
        offset: Int,
        musicFolderId: String?,
    ): RemoteResult<List<AlbumID3>> =
        execute({ api.albumList2(type, size, offset, musicFolderId) }) { response ->
            RemoteResult.Success(response.albumList2?.albums ?: emptyList())
        }

    /**
     * The first [size] albums of `getAlbumList2` type `byYear` for the years [fromYear] to [toYear]
     * (this year's albums when both are the current year). An answer without the `albumList2`
     * wrapper is an empty list, as for [getAlbumListPage].
     */
    suspend fun getAlbumListByYear(
        fromYear: Int,
        toYear: Int,
        size: Int,
        musicFolderId: String?,
    ): RemoteResult<List<AlbumID3>> =
        execute({ api.albumList2ByYear(fromYear, toYear, size, musicFolderId) }) { response ->
            RemoteResult.Success(response.albumList2?.albums ?: emptyList())
        }

    suspend fun getAlbum(id: String): RemoteResult<AlbumWithSongsID3> =
        execute({ api.album(id) }) { response ->
            val album = response.album
            if (album == null) RemoteResult.Failure(RemoteError.Malformed) else RemoteResult.Success(album)
        }

    suspend fun getScanStatus(): RemoteResult<ScanStatus> =
        execute({ api.scanStatus() }) { response ->
            val status = response.scanStatus
            if (status == null) RemoteResult.Failure(RemoteError.Malformed) else RemoteResult.Success(status)
        }

    /**
     * `getArtists`, flattened in server order: null `artist` lists and artists without an id are
     * skipped. A response without the `artists` wrapper is [RemoteError.Malformed]; a wrapper
     * without `indices` is an empty index. Subsonic error 70 is also an empty index (without a
     * change token): Navidrome answers it for a library with no artists. Only `getArtists` reads 70
     * this way; everywhere else it stays `Failure(RemoteError.Subsonic(70))`.
     */
    suspend fun getArtistIndex(musicFolderId: String?): RemoteResult<ArtistIndex> =
        execute(
            createCall = { api.artists(musicFolderId) },
            recover = { error ->
                if (error.subsonicCode == NOT_FOUND) RemoteResult.Success(ArtistIndex(emptyList(), null)) else null
            },
        ) { response ->
            val artists = response.artists
            if (artists == null) {
                RemoteResult.Failure(RemoteError.Malformed)
            } else {
                val flat = artists.indices.orEmpty()
                    .flatMap { it.artists.orEmpty() }
                    .filter { it.id != null }
                RemoteResult.Success(ArtistIndex(flat, artists.lastModified))
            }
        }

    /** `getArtist`. Subsonic error 70 (not found) arrives as `Failure(RemoteError.Subsonic(70))`. */
    suspend fun getArtist(id: String): RemoteResult<ArtistWithAlbumsID3> =
        execute({ api.artist(id) }) { response ->
            val artist = response.artist
            if (artist == null) RemoteResult.Failure(RemoteError.Malformed) else RemoteResult.Success(artist)
        }

    /**
     * `getStarred2`. A response without the `starred2` wrapper is [RemoteError.Malformed]. A wrapper
     * without `album`, `artist` or `song` keys is a valid answer (Navidrome sends `"starred2":{}`
     * when nothing is starred): the returned [Starred2] always has all three lists non-null, empty
     * when the server sent none.
     */
    suspend fun getStarred2(): RemoteResult<Starred2> =
        execute({ api.starred2() }) { response ->
            val starred = response.starred2
            if (starred == null) {
                RemoteResult.Failure(RemoteError.Malformed)
            } else {
                RemoteResult.Success(
                    Starred2().apply {
                        albums = starred.albums.orEmpty()
                        artists = starred.artists.orEmpty()
                        songs = starred.songs.orEmpty()
                    },
                )
            }
        }

    /**
     * The complete server-wide `getGenres` answer. A genres wrapper is required; an absent nested
     * list inside that wrapper is the fixture-compatible empty form. Invalid entries are rejected
     * as a whole so malformed nonempty data cannot clear a saved index. Explicit operation
     * refusal remains a classified failure for optional-operation UI handling.
     */
    suspend fun getGenres(): RemoteResult<List<Genre>> =
        execute({ api.genresForSync() }, classifyUnsupported = true) { response ->
            // Legacy optional-operation behavior treats an `ok` envelope with no genres payload
            // as unavailable: keep saved rows, but never count it as a successful sync.
            val wrapper = response.genres ?: return@execute RemoteResult.Failure(RemoteError.UnsupportedOperation)
            val rawGenres = wrapper.genres.orEmpty()
            val genres = rawGenres.filterNotNull()
            if (genres.size != rawGenres.size || (genres.isNotEmpty() && genres.none { !it.genre.isNullOrBlank() })) {
                RemoteResult.Failure(RemoteError.Malformed)
            } else {
                RemoteResult.Success(genres)
            }
        }

    /**
     * The complete server-wide `getPlaylists` answer. A playlists wrapper is required; both an
     * empty wrapper and a present empty nested list are complete empty answers. Every entry needs
     * an id before it can be used to reconcile saved rows.
     */
    suspend fun getPlaylists(): RemoteResult<List<Playlist>> =
        execute({ api.playlistsForSync() }) { response ->
            val wrapper = response.playlists ?: return@execute RemoteResult.Failure(RemoteError.Malformed)
            val rawPlaylists = wrapper.playlists.orEmpty()
            val playlists = rawPlaylists.filterNotNull()
            if (playlists.size != rawPlaylists.size || playlists.any { playlist ->
                    val id = playlist.id as? String
                    id.isNullOrBlank()
                }) {
                RemoteResult.Failure(RemoteError.Malformed)
            } else {
                RemoteResult.Success(playlists)
            }
        }

    /**
     * Classification order, the first match wins:
     * 1. `CancellationException`: rethrown.
     * 2. `IOException` from the request: [RemoteError.Network].
     * 3. Any other exception from the request (for example a Gson parse error): [RemoteError.Malformed].
     * 4. `raw().networkResponse == null`: [RemoteError.NotNetworkFresh].
     * 5. Non-2xx status: [RemoteError.Http].
     * 6. Null body or `subsonicResponse`: [RemoteError.Malformed].
     * 7. `status != ok`: [RemoteError.Subsonic], unless [recover] turns it into a result.
     * 8. [extract].
     *
     * [createCall] runs inside the same guard, so a failure to build the client is classified
     * too. `awaitResponse` cancels the [Call] when the coroutine is cancelled.
     */
    private suspend fun <T> execute(
        createCall: () -> Call<ApiResponse>,
        recover: (RemoteError.Subsonic) -> RemoteResult<T>? = { null },
        classifyUnsupported: Boolean = false,
        requireUncached: Boolean = false,
        extract: (SubsonicResponse) -> RemoteResult<T>,
    ): RemoteResult<T> {
        val response = try {
            createCall().awaitResponse()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.d(TAG, "request failed: network (${e.javaClass.simpleName})")
            return RemoteResult.Failure(RemoteError.Network)
        } catch (e: Exception) {
            Log.d(TAG, "request failed: malformed (${e.javaClass.simpleName})")
            return RemoteResult.Failure(RemoteError.Malformed)
        }

        if (response.raw().networkResponse == null || (requireUncached && response.raw().cacheResponse != null)) {
            return failure(RemoteError.NotNetworkFresh)
        }
        if (!response.isSuccessful) {
            if (classifyUnsupported && ApiOutcomeClassifier.DEFAULT.classify(response) is ApiOutcome.NotSupported) {
                return failure(RemoteError.UnsupportedOperation)
            }
            return failure(RemoteError.Http(response.code()))
        }
        // The Kotlin type is non-null, but Gson can still store null for an explicit JSON null.
        val subsonicResponse: SubsonicResponse? = response.body()?.subsonicResponse
        if (subsonicResponse == null) {
            return failure(RemoteError.Malformed)
        }
        if (subsonicResponse.status != ResponseStatus.OK) {
            val error = RemoteError.Subsonic(subsonicResponse.error?.code)
            if (classifyUnsupported && ApiOutcomeClassifier.DEFAULT.classify(response) is ApiOutcome.NotSupported) {
                return failure(RemoteError.UnsupportedOperation)
            }
            return recover(error) ?: failure(error)
        }
        return extract(subsonicResponse)
    }

    private fun failure(error: RemoteError): RemoteResult.Failure {
        Log.d(TAG, "request failed: ${error.code}")
        return RemoteResult.Failure(error)
    }

    private companion object {
        const val TAG = "LibraryRemote"

        /** Subsonic error 70: the requested data was not found. */
        const val NOT_FOUND = 70
    }
}
