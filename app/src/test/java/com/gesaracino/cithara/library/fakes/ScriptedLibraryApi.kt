package com.gesaracino.cithara.library.fakes

import com.gesaracino.cithara.library.remote.FakeCall
import com.gesaracino.cithara.library.remote.LibraryApi
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.LibraryRemoteProvider
import com.gesaracino.cithara.library.remote.failedApiResponse
import com.gesaracino.cithara.library.remote.okApiResponse
import com.gesaracino.cithara.library.remote.successCall
import com.gesaracino.cithara.library.remote.rawResponse
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.AlbumList2
import com.gesaracino.cithara.subsonic.models.AlbumWithSongsID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.ArtistWithAlbumsID3
import com.gesaracino.cithara.subsonic.models.ArtistsID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.IndexID3
import com.gesaracino.cithara.subsonic.models.ScanStatus
import com.gesaracino.cithara.subsonic.models.Starred2
import retrofit2.Call
import retrofit2.Response

/**
 * [LibraryApi] driven by two handlers, counting calls per endpoint. [albumListHandler] receives
 * the requested offset, so a test can serve a server-side list of any size page by page.
 */
class ScriptedLibraryApi(
    var albumListHandler: (offset: Int) -> Call<ApiResponse> = { albumPageCall(emptyList()) },
    var scanHandler: () -> Call<ApiResponse> = { scanCall(scanning = false, lastScan = null) },
    var albumHandler: (id: String) -> Call<ApiResponse> = {
        throw UnsupportedOperationException("not used by the catalogue synchronizer")
    },
    var artistsHandler: (musicFolderId: String?) -> Call<ApiResponse> = { artistIndexCall(emptyList()) },
    var artistHandler: (id: String) -> Call<ApiResponse> = {
        throw UnsupportedOperationException("not used by the artist index synchronizer")
    },
    var starredHandler: () -> Call<ApiResponse> = { starredCall() },
) : LibraryApi {
    /** Number of `getStarred2` calls. */
    var starredCalls = 0
        private set

    /** Offsets of every `getAlbumList2` call, in order. */
    val albumListOffsets = mutableListOf<Int>()
    val albumListSizes = mutableListOf<Int>()

    /** Types and music folder ids of every `getAlbumList2` call, in order. */
    val albumListTypes = mutableListOf<String>()
    val albumListFolders = mutableListOf<String?>()
    var scanCalls = 0
        private set
    var albumCalls = 0
        private set

    /** Music folder ids of every `getArtists` call, in order. */
    val artistsFolders = mutableListOf<String?>()

    /** Ids of every `getArtist` call, in order. */
    val artistIds = mutableListOf<String>()

    /** Ids of every `getAlbum` call, in order. */
    val albumIds = mutableListOf<String>()

    override fun albumList2(type: String, size: Int, offset: Int, musicFolderId: String?): Call<ApiResponse> {
        albumListOffsets += offset
        albumListSizes += size
        albumListTypes += type
        albumListFolders += musicFolderId
        return albumListHandler(offset)
    }

    /** Answer of `getAlbumList2` type `byYear`; tests replace it. */
    var albumListByYearHandler: () -> Call<ApiResponse> = { albumPageCall(emptyList()) }

    /** The `(fromYear, toYear, size)` of every `byYear` request, and its music folder, in order. */
    val byYearRequests = mutableListOf<Triple<Int, Int, Int>>()
    val byYearFolders = mutableListOf<String?>()

    override fun albumList2ByYear(fromYear: Int, toYear: Int, size: Int, musicFolderId: String?): Call<ApiResponse> {
        byYearRequests += Triple(fromYear, toYear, size)
        byYearFolders += musicFolderId
        return albumListByYearHandler()
    }

    override fun album(id: String): Call<ApiResponse> {
        albumCalls++
        albumIds += id
        return albumHandler(id)
    }

    override fun scanStatus(): Call<ApiResponse> {
        scanCalls++
        return scanHandler()
    }

    override fun artists(musicFolderId: String?): Call<ApiResponse> {
        artistsFolders += musicFolderId
        return artistsHandler(musicFolderId)
    }

    override fun artist(id: String): Call<ApiResponse> {
        artistIds += id
        return artistHandler(id)
    }

    override fun starred2(): Call<ApiResponse> {
        starredCalls++
        return starredHandler()
    }

    val totalCalls: Int
        get() = albumListOffsets.size + byYearRequests.size + scanCalls + albumCalls + artistsFolders.size + artistIds.size + starredCalls

    /** Serves `ids` page by page as a server does, and `{}` past the end. */
    fun serve(ids: () -> List<String>) {
        albumListHandler = { offset ->
            // The page size is the one of the latest request.
            val size = albumListSizes.last()
            albumPageCall(ids().drop(offset).take(size))
        }
    }
}

/** [LibraryRemoteProvider] that hands out one fixed [api] for [knownServers], and null for others. */
class FakeRemoteProvider(
    private val api: LibraryApi,
    private val knownServers: Set<String>,
) : LibraryRemoteProvider {
    var forServerCalls = 0
        private set

    override suspend fun forServer(serverId: String): LibraryRemoteDataSource? {
        forServerCalls++
        return if (serverId in knownServers) LibraryRemoteDataSource(api) else null
    }
}

fun testAlbum(id: String?) = AlbumID3(id = id, name = "Album $id")

/** A `getAlbumList2` answer. An empty list is the server's `"albumList2":{}`. */
fun albumPageCall(ids: List<String?>, fromNetwork: Boolean = true): FakeCall =
    FakeCall(
        response = Response.success(
            okApiResponse {
                albumList2 = AlbumList2().apply { if (ids.isNotEmpty()) albums = ids.map { testAlbum(it) } }
            },
            rawResponse(200, fromNetwork),
        ),
    )

/** A `getAlbumList2` answer with these albums as they are (a test sets `created` and the rest). */
fun albumsCall(albums: List<AlbumID3>): FakeCall =
    FakeCall(
        response = Response.success(
            okApiResponse {
                albumList2 = AlbumList2().apply { if (albums.isNotEmpty()) this.albums = albums }
            },
            rawResponse(200, true),
        ),
    )

fun scanCall(scanning: Boolean, lastScan: String?): FakeCall =
    FakeCall(
        response = Response.success(
            okApiResponse {
                scanStatus = ScanStatus().apply {
                    isScanning = scanning
                    this.lastScan = lastScan
                }
            },
            rawResponse(200),
        ),
    )

/**
 * A `getArtists` answer. Each element of [groups] is one `index` group; a null group list is a
 * group without an `artist` array, and a null id is an artist without an id.
 */
fun artistIndexCall(
    groups: List<List<String?>?>,
    lastModified: Long? = null,
    fromNetwork: Boolean = true,
): FakeCall =
    FakeCall(
        response = Response.success(
            okApiResponse {
                artists = ArtistsID3().apply {
                    indices = groups.mapIndexed { i, ids ->
                        IndexID3().apply {
                            name = ('A' + i).toString()
                            artists = ids?.map { testArtist(it) }
                        }
                    }
                    this.lastModified = lastModified
                }
            },
            rawResponse(200, fromNetwork),
        ),
    )

fun testArtist(id: String?) = ArtistID3(id = id, name = "Artist $id", albumCount = 2)

/**
 * A `getArtist` answer with the given album ids. Every album carries the release type `Album`, so
 * tests can check that album extras are mapped.
 */
fun artistDetailCall(id: String, albumIds: List<String>, name: String = "Artist $id"): FakeCall =
    successCall(
        okApiResponse {
            artist = ArtistWithAlbumsID3(
                albums = albumIds.map { AlbumID3(id = it, name = "Album $it", releaseTypes = listOf("Album")) },
            ).also {
                it.id = id
                it.name = name
                it.albumCount = albumIds.size
            }
        },
    )

/** A `getAlbum` answer with the given track ids. */
fun albumDetailCall(id: String, trackIds: List<String>, name: String = "Album $id"): FakeCall =
    successCall(
        okApiResponse {
            album = AlbumWithSongsID3(songs = trackIds.mapIndexed { i, t -> Child(id = t, title = "Track $t", track = i + 1) })
                .also {
                    it.id = id
                    it.name = name
                }
        },
    )

/**
 * A `getStarred2` answer. All lists empty is Navidrome's `"starred2":{}` (no keys at all); a null
 * list is a missing key.
 */
fun starredCall(
    albums: List<AlbumID3>? = null,
    artists: List<ArtistID3>? = null,
    songs: List<Child>? = null,
    fromNetwork: Boolean = true,
): FakeCall =
    successCall(
        okApiResponse {
            starred2 = Starred2().also {
                it.albums = albums
                it.artists = artists
                it.songs = songs
            }
        },
        fromNetwork,
    )

/** A failed `getAlbum` answer (HTTP 200 with `status = failed`), for example code 70 for "not found". */
fun subsonicFailureCall(code: Int): FakeCall = successCall(failedApiResponse(code))
