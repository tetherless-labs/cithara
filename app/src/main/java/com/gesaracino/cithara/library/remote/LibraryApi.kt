package com.gesaracino.cithara.library.remote

import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.base.ApiResponse
import retrofit2.Call

/**
 * Thin seam between [LibraryRemoteDataSource] and the Java Subsonic clients. It lets the result
 * classification be tested on the JVM with fake [Call]s, without building Retrofit or OkHttp
 * clients.
 */
interface LibraryApi {
    fun albumList2(type: String, size: Int, offset: Int, musicFolderId: String?): Call<ApiResponse>

    /** `getAlbumList2` of type `byYear` for the years [fromYear] to [toYear], the first page of [size] albums. */
    fun albumList2ByYear(fromYear: Int, toYear: Int, size: Int, musicFolderId: String?): Call<ApiResponse>

    fun album(id: String): Call<ApiResponse>

    fun scanStatus(): Call<ApiResponse>

    fun artists(musicFolderId: String?): Call<ApiResponse>

    fun artist(id: String): Call<ApiResponse>

    fun bookmarks(): Call<ApiResponse> = throw UnsupportedOperationException()
    fun createBookmark(id: String, position: Long): Call<ApiResponse> = throw UnsupportedOperationException()
    fun deleteBookmark(id: String): Call<ApiResponse> = throw UnsupportedOperationException()

    fun starred2(): Call<ApiResponse>

    /** Fresh sync reads: unlike the legacy screen clients, these revalidate HTTP cache entries. */
    fun genresForSync(): Call<ApiResponse> = throw UnsupportedOperationException()
    fun playlistsForSync(): Call<ApiResponse> = throw UnsupportedOperationException()
}

/**
 * [LibraryApi] backed by the clients of one [Subsonic] instance. The library keeps its own copy, with its own
 * freshness times, so every content read asks the server: the HTTP cache may keep the answer, never give it.
 */
class SubsonicLibraryApi(private val subsonic: Subsonic) : LibraryApi {
    override fun albumList2(
        type: String,
        size: Int,
        offset: Int,
        musicFolderId: String?,
    ): Call<ApiResponse> =
        subsonic.albumSongListClient.getAlbumList2ForSync(type, size, offset, null, null, musicFolderId)

    override fun albumList2ByYear(fromYear: Int, toYear: Int, size: Int, musicFolderId: String?): Call<ApiResponse> =
        subsonic.albumSongListClient.getAlbumList2ForSync("byYear", size, 0, fromYear, toYear, musicFolderId)

    override fun album(id: String): Call<ApiResponse> = subsonic.browsingClient.getAlbumForSync(id)

    override fun scanStatus(): Call<ApiResponse> =
        subsonic.mediaLibraryScanningClient.getScanStatus()

    override fun artists(musicFolderId: String?): Call<ApiResponse> =
        subsonic.browsingClient.getArtistsForSync(musicFolderId)

    override fun artist(id: String): Call<ApiResponse> = subsonic.browsingClient.getArtistForSync(id)

    override fun bookmarks(): Call<ApiResponse> = subsonic.bookmarksClient.getBookmarks()
    override fun createBookmark(id: String, position: Long): Call<ApiResponse> = subsonic.bookmarksClient.createBookmark(id, position)
    override fun deleteBookmark(id: String): Call<ApiResponse> = subsonic.bookmarksClient.deleteBookmark(id)

    override fun starred2(): Call<ApiResponse> = subsonic.albumSongListClient.getStarred2ForSync()

    override fun genresForSync(): Call<ApiResponse> = subsonic.browsingClient.getGenresForSync()

    override fun playlistsForSync(): Call<ApiResponse> = subsonic.playlistClient.getPlaylistsForSync()
}
