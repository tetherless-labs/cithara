package com.gesaracino.cithara.library.remote

import android.util.Log
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Bookmark
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.AlbumList2
import com.gesaracino.cithara.subsonic.models.AlbumWithSongsID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.ArtistWithAlbumsID3
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.ScanStatus
import com.gesaracino.cithara.subsonic.models.Starred2
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import com.gesaracino.cithara.subsonic.utils.JsonMembersAware
import com.google.gson.stream.MalformedJsonException
import java.io.IOException
import com.gesaracino.cithara.core.network.FailureCause
import kotlin.coroutines.cancellation.CancellationException
import retrofit2.Call
import retrofit2.awaitResponse

/**
 * The artist index of `getArtists`, flattened over its index groups in server order.
 * [lastModified] is the server's change token for the index, or null when it sends none.
 * [emptinessInferred] is true when `getArtists` did not say that the index is empty: it answered
 * error 70, and the app concluded it from the album list (see
 * [LibraryRemoteDataSource.getArtistIndex]).
 */
data class ArtistIndex(
    val artists: List<ArtistID3>,
    val lastModified: Long?,
    val emptinessInferred: Boolean = false,
    /** False when the answer also had artists without an id: one missing from [artists] can still be on the server. */
    val whole: Boolean = true,
)

/**
 * The bookmarks of `getBookmarks` that name an item. [whole] is false when the answer also had entries that name
 * none: an item missing from [entries] can then still have a bookmark on the server.
 */
data class BookmarkList(val entries: List<Bookmark>, val whole: Boolean)

/**
 * Remote side of library sync. It reuses the Subsonic clients through [LibraryApi] and turns
 * every outcome into a [RemoteResult], so callers never see network or parsing exceptions.
 * Coroutine cancellation is not an outcome: it propagates, and cancels the underlying [Call].
 */
class LibraryRemoteDataSource(private val api: LibraryApi) {

    /**
     * The server's bookmarks, judged one by one. An entry without an entry id is left out, and the list is then not
     * [BookmarkList.whole]. A list with entries of which none has an id says nothing about the bookmarks: it is
     * [RemoteError.Malformed], like a missing `bookmarks` wrapper or a list sent as `null`. An entry at position 0,
     * or without `position` (Navidrome omits it at 0), is a valid bookmark and stays in the result: it is present on
     * the server, which the deletion outbox needs to know. It is never a resume point, so the code that builds resume
     * points skips it ([BookmarkSynchronizer]).
     */
    suspend fun getBookmarks(): RemoteResult<BookmarkList> =
        execute({ api.bookmarks() }, requireUncached = true) {
            val wrapper = it.bookmarks
            // Gson can leave a null entry in the list and a null id in an entry.
            val listed: List<Bookmark?> = wrapper?.bookmarks.orEmpty()
            if (wrapper == null || noneHasAnId(listed) { bookmark -> bookmark.entry?.id as String? }) {
                RemoteResult.Failure(RemoteError.Malformed)
            } else {
                val usable = listed.filterNotNull().filter { bookmark -> !(bookmark.entry?.id as String?).isNullOrBlank() }
                RemoteResult.Success(BookmarkList(usable, whole = usable.size == listed.size))
            }
        }

    suspend fun createBookmark(id: String, position: Long): RemoteResult<Unit> =
        execute({ api.createBookmark(id, position) }) { RemoteResult.Success(Unit) }

    suspend fun deleteBookmark(id: String): RemoteResult<Unit> =
        execute({ api.deleteBookmark(id) }) { RemoteResult.Success(Unit) }

    /**
     * One page of `getAlbumList2`. An empty list is the end of the list (Navidrome answers
     * `"albumList2":{}` past the last page). An `ok` answer without the `albumList2` wrapper, with
     * a list sent as `null` or with albums of which none has an id says nothing about the albums:
     * it is [RemoteError.Malformed] (see [AlbumList2.usableAlbums]).
     */
    suspend fun getAlbumListPage(
        type: String,
        size: Int,
        offset: Int,
        musicFolderId: String?,
    ): RemoteResult<List<AlbumID3>> =
        execute({ api.albumList2(type, size, offset, musicFolderId) }) { response -> albumsOf(response) }

    /**
     * The first [size] albums of `getAlbumList2` type `byYear` for the years [fromYear] to [toYear]
     * (this year's albums when both are the current year). What counts as a list is as for
     * [getAlbumListPage].
     */
    suspend fun getAlbumListByYear(
        fromYear: Int,
        toYear: Int,
        size: Int,
        musicFolderId: String?,
    ): RemoteResult<List<AlbumID3>> =
        execute({ api.albumList2ByYear(fromYear, toYear, size, musicFolderId) }) { response -> albumsOf(response) }

    private fun albumsOf(response: SubsonicResponse): RemoteResult<List<AlbumID3>> {
        val albums = response.albumList2?.usableAlbums()
        return if (albums == null) RemoteResult.Failure(RemoteError.Malformed) else RemoteResult.Success(albums)
    }

    /**
     * `getAlbum`. An album without songs is an answer only when the server sent `songCount` as 0;
     * otherwise, with `song` sent as `null` and with songs of which none has an id it is [RemoteError.Malformed]: the saved tracks
     * stay. Subsonic error 70 (not found) arrives as `Failure(RemoteError.Subsonic(70))`.
     */
    suspend fun getAlbum(id: String): RemoteResult<AlbumWithSongsID3> =
        execute({ api.album(id) }) { response ->
            val album = response.album
            if (album == null || isIncomplete(album, album.songs, "song", "songCount", album.songCount) ||
                noneHasAnId(album.songs) { it.id as String? }
            ) {
                RemoteResult.Failure(RemoteError.Malformed)
            } else {
                RemoteResult.Success(album)
            }
        }

    suspend fun getScanStatus(): RemoteResult<ScanStatus> =
        execute({ api.scanStatus() }) { response ->
            val status = response.scanStatus
            if (status == null) RemoteResult.Failure(RemoteError.Malformed) else RemoteResult.Success(status)
        }

    /**
     * `getArtists`, flattened in server order: absent `artist` lists and artists without an id are
     * skipped, and with the latter the index is not [ArtistIndex.whole]. A response without the `artists`
     * wrapper, with `index` or the `artist` list of a group sent as `null`, or with groups of which none
     * has an artist with an id is [RemoteError.Malformed]; a wrapper without `index`, or with an empty
     * one, is an empty index.
     *
     * Subsonic error 70 alone proves nothing: Navidrome answers it for a library with no artists,
     * and also for a music folder that does not exist or that the user may not see. It is read as
     * an empty index ([ArtistIndex.emptinessInferred], no change token) only when the scan status
     * does not say that a scan is running and the album list of the same folder, asked next, is
     * explicitly empty. Otherwise the answer stays `Failure(RemoteError.Subsonic(70))`.
     *
     * This is a policy of the app, an inference observed on Navidrome 0.64.2, and not a guarantee
     * of the protocol: a server with artists and no album in the folder would be read as empty.
     */
    suspend fun getArtistIndex(musicFolderId: String?): RemoteResult<ArtistIndex> {
        val result = execute({ api.artists(musicFolderId) }) { response ->
            val artists = response.artists
            val indices = artists?.indices.orEmpty()
            val listed = indices.flatMap { it.artists.orEmpty() }
            val flat = listed.filter { !it.id.isNullOrBlank() }
            if (artists == null || artists.sentAsNull("index") || indices.any { it.sentAsNull("artist") } ||
                (indices.isNotEmpty() && flat.isEmpty())
            ) {
                RemoteResult.Failure(RemoteError.Malformed)
            } else {
                RemoteResult.Success(ArtistIndex(flat, artists.lastModified, whole = flat.size == listed.size))
            }
        }
        val notFound = result is RemoteResult.Failure && result.error == RemoteError.Subsonic(NOT_FOUND)
        return if (notFound && isFolderWithoutAlbums(musicFolderId)) {
            RemoteResult.Success(ArtistIndex(emptyList(), null, emptinessInferred = true))
        } else {
            result
        }
    }

    /**
     * The second answer [getArtistIndex] needs before it reads error 70 as "no artists". The scan
     * status comes first: while a scan fills an empty library the album list is still empty, and a
     * scan that ended between the two requests would go unnoticed the other way round. A scan status
     * that fails or is refused is "not known" and does not block, as in the album catalogue pass.
     */
    private suspend fun isFolderWithoutAlbums(musicFolderId: String?): Boolean {
        val scan = getScanStatus()
        if (scan is RemoteResult.Success && scan.value.isScanning) return false
        val albums = getAlbumListPage("alphabeticalByName", 1, 0, musicFolderId)
        return albums is RemoteResult.Success && albums.value.isEmpty()
    }

    /**
     * `getArtist`. An artist without albums is an answer only when the server sent `albumCount` as
     * 0, as for [getAlbum]; a count above the albums listed is accepted (the servers disagree on
     * what it counts). Albums of which none has an id are [RemoteError.Malformed] too. Subsonic error 70 (not found) arrives as
     * `Failure(RemoteError.Subsonic(70))`.
     */
    suspend fun getArtist(id: String): RemoteResult<ArtistWithAlbumsID3> =
        execute({ api.artist(id) }) { response ->
            val artist = response.artist
            if (artist == null || isIncomplete(artist, artist.albums, "album", "albumCount", artist.albumCount) ||
                noneHasAnId(artist.albums) { it.id }
            ) {
                RemoteResult.Failure(RemoteError.Malformed)
            } else {
                RemoteResult.Success(artist)
            }
        }

    /**
     * True when [children] cannot replace the saved ones: [member] sent as `null`, or no children
     * without a [countMember] of 0 that was really sent. For an object the app's client did not
     * read, the value of the count is all there is.
     */
    private fun isIncomplete(
        answer: JsonMembersAware,
        children: List<*>?,
        member: String,
        countMember: String,
        count: Int?,
    ): Boolean {
        if (answer.sentAsNull(member)) return true
        if (!children.isNullOrEmpty()) return false
        val countNotSent = answer.jsonMembers?.wasSent(countMember) == false || answer.sentAsNull(countMember)
        return count != 0 || countNotSent
    }

    /**
     * `getStarred2`. A response without the `starred2` wrapper, with one of its lists sent as
     * `null`, or with a list of which no item has an id ([noneHasAnId]) is [RemoteError.Malformed]. A wrapper
     * without `album`, `artist` or `song` keys is a valid answer (Navidrome sends `"starred2":{}`
     * when nothing is starred): the returned [Starred2] always has all three lists non-null, empty
     * when the server sent none.
     */
    suspend fun getStarred2(): RemoteResult<Starred2> =
        execute({ api.starred2() }) { response ->
            val starred = response.starred2
            if (starred == null || listOf("album", "artist", "song").any { starred.sentAsNull(it) } ||
                noneHasAnId(starred.albums) { it.id } || noneHasAnId(starred.artists) { it.id } ||
                noneHasAnId(starred.songs) { it.id as String? }
            ) {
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
     * list inside that wrapper is the fixture-compatible empty form, a list sent as `null` is
     * [RemoteError.Malformed]. Invalid entries are rejected
     * as a whole so malformed nonempty data cannot clear a saved index. Explicit operation
     * refusal remains a classified failure for optional-operation UI handling.
     */
    suspend fun getGenres(): RemoteResult<List<Genre>> =
        execute({ api.genresForSync() }) { response ->
            // Legacy optional-operation behavior treats an `ok` envelope with no genres payload
            // as unavailable: keep saved rows, but never count it as a successful sync.
            val wrapper = response.genres ?: return@execute RemoteResult.Failure(RemoteError.Malformed)
            val rawGenres = wrapper.genres.orEmpty()
            val genres = rawGenres.filterNotNull()
            if (wrapper.sentAsNull("genre") || genres.size != rawGenres.size ||
                (genres.isNotEmpty() && genres.none { !it.genre.isNullOrBlank() })
            ) {
                RemoteResult.Failure(RemoteError.Malformed)
            } else {
                RemoteResult.Success(genres)
            }
        }

    /**
     * The complete server-wide `getPlaylists` answer. A playlists wrapper is required; both an
     * empty wrapper and a present empty nested list are complete empty answers, a list sent as
     * `null` is not. Every entry needs
     * an id before it can be used to reconcile saved rows.
     */
    suspend fun getPlaylists(): RemoteResult<List<Playlist>> =
        execute({ api.playlistsForSync() }) { response ->
            val wrapper = response.playlists ?: return@execute RemoteResult.Failure(RemoteError.Malformed)
            val rawPlaylists = wrapper.playlists.orEmpty()
            val playlists = rawPlaylists.filterNotNull()
            if (wrapper.sentAsNull("playlist") || playlists.size != rawPlaylists.size || playlists.any { playlist ->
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
     * 2. `IOException` from the request: [RemoteError.Network]; but Gson's `MalformedJsonException`: [RemoteError.Malformed].
     * 3. Any other exception from the request (for example a Gson parse error): [RemoteError.Malformed].
     * 4. `raw().networkResponse == null`: [RemoteError.NotNetworkFresh].
     * 5. Non-2xx status: [RemoteError.Http]; but under 401 and 403 a Subsonic code with a documented meaning in the
     *    body says more than the status: [RemoteError.Subsonic]. The body is the one already received.
     * 6. Null body or `subsonicResponse`: [RemoteError.Malformed].
     * 7. `status != ok`: [RemoteError.Subsonic].
     * 8. [extract].
     *
     * [createCall] runs inside the same guard, so a failure to build the client is classified
     * too. `awaitResponse` cancels the [Call] when the coroutine is cancelled.
     */
    private suspend fun <T> execute(
        createCall: () -> Call<ApiResponse>,
        requireUncached: Boolean = false,
        extract: (SubsonicResponse) -> RemoteResult<T>,
    ): RemoteResult<T> {
        val response = try {
            createCall().awaitResponse()
        } catch (e: CancellationException) {
            throw e
        } catch (e: MalformedJsonException) {
            // An IOException by its type, but an answer of the server that cannot be read.
            Log.d(TAG, "request failed: malformed (${e.javaClass.simpleName})")
            return RemoteResult.Failure(RemoteError.Malformed)
        } catch (e: IOException) {
            Log.d(TAG, "request failed: network (${e.javaClass.simpleName})")
            return RemoteResult.Failure(RemoteError.Network, FailureCause.of(e))
        } catch (e: Exception) {
            Log.d(TAG, "request failed: malformed (${e.javaClass.simpleName})")
            return RemoteResult.Failure(RemoteError.Malformed)
        }

        if (response.raw().networkResponse == null || (requireUncached && response.raw().cacheResponse != null)) {
            return failure(RemoteError.NotNetworkFresh)
        }
        if (!response.isSuccessful) {
            val status = response.code()
            val code = if (status == 401 || status == 403) subsonicCode(ApiOutcomeClassifier.DEFAULT.classify(response)) else null
            return failure(if (code != null) RemoteError.Subsonic(code) else RemoteError.Http(status))
        }
        // The Kotlin type is non-null, but Gson can still store null for an explicit JSON null.
        val subsonicResponse: SubsonicResponse? = response.body()?.subsonicResponse
        if (subsonicResponse == null) {
            return failure(RemoteError.Malformed)
        }
        if (subsonicResponse.status != ResponseStatus.OK) {
            return failure(RemoteError.Subsonic(subsonicResponse.error?.code))
        }
        return extract(subsonicResponse)
    }

    /** The Subsonic code that decided [outcome] of a failed status, or null when the status did. */
    private fun subsonicCode(outcome: ApiOutcome): Int? = when (outcome) {
        ApiOutcome.WrongCredentials -> 40
        is ApiOutcome.MethodRefused -> outcome.code
        is ApiOutcome.AuthConflict -> outcome.code
        ApiOutcome.NotAuthorized -> 50
        ApiOutcome.NotFound -> 70
        ApiOutcome.MissingParameter -> 10
        is ApiOutcome.VersionMismatch -> outcome.code
        is ApiOutcome.ServerError -> outcome.code
        else -> null
    }

    private fun failure(error: RemoteError): RemoteResult.Failure {
        Log.d(TAG, "request failed: ${error.code}")
        return RemoteResult.Failure(error)
    }

    companion object {
        private const val TAG = "LibraryRemote"

        /** Subsonic error 70: the requested data was not found. */
        private const val NOT_FOUND = 70

        /**
         * True for a list that has items and not one with an id: it names nothing, so it must not replace what is
         * saved. An empty or absent list is not such a list, and in a list where some items have an id the others
         * are left to the code that reads it.
         */
        @JvmStatic
        fun <T : Any> noneHasAnId(items: List<T?>?, id: (T) -> String?): Boolean =
            !items.isNullOrEmpty() && items.all { it == null || id(it).isNullOrBlank() }

        /**
         * True when every item has an id. Only such a list shows what the server no longer has: one that is
         * not whole updates and adds the items it names, and removes nothing.
         */
        fun <T : Any> allHaveAnId(items: List<T?>?, id: (T) -> String?): Boolean =
            items.orEmpty().all { it != null && !id(it).isNullOrBlank() }
    }
}
