package com.gesaracino.cithara.library.album

import com.gesaracino.cithara.library.remote.LibraryApi
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.LibraryRemoteProvider
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.AlbumList2
import com.gesaracino.cithara.subsonic.models.AlbumWithSongsID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.ArtistWithAlbumsID3
import com.gesaracino.cithara.subsonic.models.ArtistsID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.IndexID3
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.ScanStatus
import com.gesaracino.cithara.subsonic.models.Starred2
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import java.util.Date
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Timeout
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

/*
 * Minimal fakes for the instrumented catalogue sync tests. They mirror the JVM fakes in
 * src/test (androidTest cannot see that source set). All data is fake.
 */

/** Fake [Call] that answers [enqueue] synchronously with [response] or [failure]. */
internal class FakeCall(
    private val response: Response<ApiResponse>? = null,
    private val failure: Throwable? = null,
) : Call<ApiResponse> {
    private var executed = false
    private var canceled = false

    override fun enqueue(callback: Callback<ApiResponse>) {
        executed = true
        when {
            failure != null -> callback.onFailure(this, failure)
            response != null -> callback.onResponse(this, response)
        }
    }

    override fun execute(): Response<ApiResponse> = throw UnsupportedOperationException()
    override fun isExecuted(): Boolean = executed
    override fun cancel() { canceled = true }
    override fun isCanceled(): Boolean = canceled
    override fun clone(): Call<ApiResponse> = FakeCall(response, failure)
    override fun request(): Request = REQUEST
    override fun timeout(): Timeout = Timeout.NONE
}

private val REQUEST: Request = Request.Builder().url("http://localhost/rest/test").build()

private fun rawResponse(code: Int = 200): okhttp3.Response {
    fun base() = okhttp3.Response.Builder()
        .request(REQUEST)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("test")
    return base().networkResponse(base().build()).build()
}

private fun okApiResponse(configure: SubsonicResponse.() -> Unit): ApiResponse =
    ApiResponse().apply {
        subsonicResponse = SubsonicResponse().apply {
            status = ResponseStatus.OK
            configure()
        }
    }

internal fun subsonicErrorCall(code: Int): FakeCall =
    FakeCall(
        response = Response.success(
            ApiResponse().apply {
                subsonicResponse = SubsonicResponse().apply {
                    status = ResponseStatus.FAILED
                    error = com.gesaracino.cithara.subsonic.models.Error().also { it.code = code }
                }
            },
            rawResponse(),
        ),
    )

internal fun httpErrorCall(code: Int): FakeCall =
    FakeCall(
        response = Response.error(
            "{}".toResponseBody("application/json".toMediaType()),
            rawResponse(code),
        ),
    )

internal fun timeoutCall(): FakeCall = FakeCall(failure = java.net.SocketTimeoutException("timeout"))

internal fun albumPageCall(albums: List<AlbumID3>): FakeCall =
    FakeCall(
        response = Response.success(
            okApiResponse { albumList2 = AlbumList2().apply { if (albums.isNotEmpty()) this.albums = albums } },
            rawResponse(),
        ),
    )

internal fun scanCall(scanning: Boolean = false, lastScan: String? = null): FakeCall =
    FakeCall(
        response = Response.success(
            okApiResponse {
                scanStatus = ScanStatus().apply {
                    isScanning = scanning
                    this.lastScan = lastScan
                }
            },
            rawResponse(),
        ),
    )

/**
 * A `getArtists` answer: [groups] are the `index` groups (each a list of artists), [lastModified]
 * is the change token. All data is fake.
 */
internal fun artistIndexCall(groups: List<List<ArtistID3>>, lastModified: Long? = 1L): FakeCall =
    FakeCall(
        response = Response.success(
            okApiResponse {
                artists = ArtistsID3().apply {
                    indices = groups.mapIndexed { i, list ->
                        IndexID3().apply {
                            name = ('A' + i % 26).toString()
                            artists = list
                        }
                    }
                    this.lastModified = lastModified
                }
            },
            rawResponse(),
        ),
    )

/** A fully mapped fake artist. [label] keeps the data of two servers apart. */
internal fun fakeArtist(id: String, label: String = "X", starredAt: Long? = 1_700_000_000_000L): ArtistID3 =
    ArtistID3(
        id = id,
        name = "$label artist $id",
        coverArtId = "ar-$id",
        albumCount = 3,
        starred = starredAt?.let(::Date),
    )

/** A fully mapped fake album. [label] keeps the data of two servers apart. */
internal fun fakeAlbum(id: String, label: String = "X", year: Int = 2001): AlbumID3 =
    AlbumID3(
        id = id,
        name = "$label album $id",
        artist = "$label artist",
        artistId = "ar-$id",
        coverArtId = "al-$id",
        songCount = 12,
        duration = 2_400,
        playCount = 3L,
        created = Date(1_700_000_000_000L),
        year = year,
        genre = "Test Genre",
    )

/**
 * A `getArtist` answer: [id] with the given [albums] (a null album list is an artist without an
 * `album` array). All data is fake.
 */
internal fun artistDetailCall(id: String, albums: List<AlbumID3>?, label: String = "X"): FakeCall =
    FakeCall(
        response = Response.success(
            okApiResponse {
                artist = ArtistWithAlbumsID3(albums = albums).also {
                    it.id = id
                    it.name = "$label artist $id"
                    it.coverArtId = "ar-$id"
                    it.albumCount = albums?.size ?: 0
                }
            },
            rawResponse(),
        ),
    )

/**
 * A `getStarred2` answer. All lists null or empty is Navidrome's `"starred2":{}` (no keys at all).
 * All data is fake.
 */
internal fun starredCall(
    albums: List<AlbumID3>? = null,
    artists: List<ArtistID3>? = null,
    songs: List<Child>? = null,
): FakeCall =
    FakeCall(
        response = Response.success(
            okApiResponse {
                starred2 = Starred2().also {
                    it.albums = albums
                    it.artists = artists
                    it.songs = songs
                }
            },
            rawResponse(),
        ),
    )

/** A `getAlbum` answer: [id] with one track per entry of [trackIds]. */
internal fun albumDetailCall(
    id: String,
    trackIds: List<String>,
    label: String = "X",
    albumRating: Int? = null,
    trackRatings: Map<String, Int> = emptyMap(),
): FakeCall =
    FakeCall(
        response = Response.success(
            okApiResponse {
                album = AlbumWithSongsID3(
                    songs = trackIds.mapIndexed { i, t -> Child(id = t, title = "$label track $t", track = i + 1, userRating = trackRatings[t]) },
                ).also {
                    it.id = id
                    it.name = "$label album $id"
                    it.artist = "$label artist"
                    it.year = 2002
                    it.userRating = albumRating
                }
            },
            rawResponse(),
        ),
    )

/**
 * Fake server: serves the albums of [albums] page by page like Navidrome does (`{}` past the
 * end), and counts `getAlbumList2` calls. [failAt] can replace the answer of one offset.
 */
internal class FakeServerApi(var albums: List<AlbumID3> = emptyList()) : LibraryApi {
    var token: String? = "token-1"

    /** Answers of `getAlbumList2` per type. A type that is not listed here is served from [albums]. */
    var albumsByType: Map<String, List<AlbumID3>> = emptyMap()
    val types = mutableListOf<String>()
    var failAt: Pair<Int, () -> Call<ApiResponse>>? = null
    val offsets = mutableListOf<Int>()

    /** Answer of `getAlbum` per album id. */
    var albumHandler: (String) -> Call<ApiResponse> = { throw UnsupportedOperationException() }
    val albumIds = mutableListOf<String>()

    override fun albumList2(type: String, size: Int, offset: Int, musicFolderId: String?): Call<ApiResponse> {
        offsets += offset
        types += type
        failAt?.let { (failOffset, call) -> if (failOffset == offset) return call() }
        return albumPageCall((albumsByType[type] ?: albums).drop(offset).take(size))
    }

    /** The years asked of `getAlbumList2` type `byYear` (from, to), and the albums it answers with. */
    val byYearRequests = mutableListOf<Pair<Int, Int>>()
    var byYearAlbums: List<AlbumID3> = emptyList()

    override fun albumList2ByYear(fromYear: Int, toYear: Int, size: Int, musicFolderId: String?): Call<ApiResponse> {
        byYearRequests += fromYear to toYear
        return albumPageCall(byYearAlbums.take(size))
    }

    override fun album(id: String): Call<ApiResponse> {
        albumIds += id
        return albumHandler(id)
    }

    override fun scanStatus(): Call<ApiResponse> = scanCall(scanning = false, lastScan = token)

    /** Answer of `getArtists`; the artist index tests replace it. */
    var artistsHandler: (String?) -> Call<ApiResponse> = { throw UnsupportedOperationException() }
    val artistsFolders = mutableListOf<String?>()

    /** Answer of `getArtist` per artist id. */
    var artistHandler: (String) -> Call<ApiResponse> = { throw UnsupportedOperationException() }
    val artistIds = mutableListOf<String>()

    override fun artists(musicFolderId: String?): Call<ApiResponse> {
        artistsFolders += musicFolderId
        return artistsHandler(musicFolderId)
    }

    override fun artist(id: String): Call<ApiResponse> {
        artistIds += id
        return artistHandler(id)
    }

    /** Answer of `getStarred2`; the starred tests replace it. */
    var starredHandler: () -> Call<ApiResponse> = { throw UnsupportedOperationException() }
    var starredCalls = 0

    override fun starred2(): Call<ApiResponse> {
        starredCalls++
        return starredHandler()
    }
}

/** Hands out the [LibraryApi] registered for a server id. */
internal class FakeRemoteProvider(private val apis: Map<String, LibraryApi>) : LibraryRemoteProvider {
    override suspend fun forServer(serverId: String): LibraryRemoteDataSource? =
        apis[serverId]?.let { LibraryRemoteDataSource(it) }
}
