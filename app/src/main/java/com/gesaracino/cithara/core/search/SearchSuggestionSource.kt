package com.gesaracino.cithara.core.search

import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.dao.DownloadDao
import com.gesaracino.cithara.database.library.dao.LibraryAlbumDao
import com.gesaracino.cithara.database.library.dao.LibraryArtistDao
import com.gesaracino.cithara.library.album.toAlbumID3
import com.gesaracino.cithara.library.artist.toArtistID3
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.repository.SearchingRepository
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SearchResult3
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import kotlin.coroutines.resume

/**
 * The requests behind the search screen: the typed suggestions of the search view, the full results
 * of the results page, and the saved playlists of the user (matched by name, since `search3` does
 * not return playlists). Cancelling the coroutine cancels the call.
 */
@UnstableApi
class SearchSuggestionSource @JvmOverloads constructor(
    private val searching: SearchingRepository,
    private val playlists: PlaylistRepository,
    private val activeServer: () -> String? = ActiveServer::current,
    private val artistDao: () -> LibraryArtistDao = { AppDatabase.getInstance().libraryArtistDao() },
    private val albumDao: () -> LibraryAlbumDao = { AppDatabase.getInstance().libraryAlbumDao() },
    private val downloadDao: () -> DownloadDao = { AppDatabase.getInstance().downloadDao() },
) {
    /** The suggestions, or null when the server did not answer or answered with an error. */
    suspend fun load(query: String): List<SearchSuggestion>? {
        val body = searching.typedSuggestionsCall(query).await() ?: return null
        val response = body.subsonicResponse
        if (response.status == ResponseStatus.FAILED) return null
        return SearchSuggestionMapper.map(response.searchResult3, savedPlaylists(), query)
    }

    /**
     * What the phone holds that matches, as suggestions: saved albums and artists, the active
     * server's downloaded songs and the saved playlists. What the list shows offline.
     */
    suspend fun offline(query: String): List<SearchSuggestion> {
        val saved = savedMatches(query, SearchSuggestionMapper.MAX_PER_TYPE)
        val found = SearchResult3().apply {
            artists = saved.artists
            albums = saved.albums
            songs = saved.songs
        }
        return SearchSuggestionMapper.map(found, savedPlaylists(), query)
    }

    /**
     * The saved artists and albums by name and the completed downloads by title, album or artist
     * that match [query], at most [limit] of each type, all of the active server. Room only, no
     * request. Empty when there is no active server.
     */
    suspend fun savedMatches(query: String, limit: Int = SavedSearch.RESULT_LIMIT): SavedMatches =
        withContext(Dispatchers.IO) {
            val server = activeServer() ?: return@withContext SavedMatches.EMPTY
            val pattern = SavedSearch.likePattern(query)
            SavedMatches(
                artists = artistDao().searchByName(server, pattern, limit).map { it.toArtistID3() },
                albums = albumDao().searchByName(server, pattern, limit).map { it.toAlbumID3(includeExtras = false) },
                songs = downloadDao().searchCompletedSync(server, pattern, limit),
            )
        }

    /** The full answer for the results page (empty when nothing matched), or null on failure. */
    suspend fun results(query: String): SearchResult3? {
        val body = searching.resultsCall(query).await() ?: return null
        val response = body.subsonicResponse
        if (response.status == ResponseStatus.FAILED) return null
        return response.searchResult3 ?: SearchResult3()
    }

    /** Every song that matches, collected page by page (see [SongPaging]); cancelling stops the paging. */
    suspend fun allSongs(query: String): List<Child> = SongPaging.fetchAll { offset, limit ->
        val body = searching.songsPageCall(query, offset, limit).await()
        val response = body?.subsonicResponse
        if (response == null || response.status == ResponseStatus.FAILED) null
        else response.searchResult3?.songs.orEmpty()
    }

    suspend fun savedPlaylists(): List<Playlist> = withContext(Dispatchers.IO) { playlists.cachedPlaylistsSync() }

    private suspend fun Call<ApiResponse>.await(): ApiResponse? = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback<ApiResponse> {
            override fun onResponse(call: Call<ApiResponse>, response: Response<ApiResponse>) {
                cont.resume(if (response.isSuccessful) response.body() else null)
            }

            override fun onFailure(call: Call<ApiResponse>, t: Throwable) {
                cont.resume(null)
            }
        })
    }
}
