package com.gesaracino.cithara.library.remote

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.AlbumList2
import com.gesaracino.cithara.subsonic.models.AlbumWithSongsID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.ArtistWithAlbumsID3
import com.gesaracino.cithara.subsonic.models.ArtistsID3
import com.gesaracino.cithara.subsonic.models.IndexID3
import com.gesaracino.cithara.subsonic.models.Genres
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.subsonic.models.Playlists
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.Bookmarks
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.ScanStatus
import com.gesaracino.cithara.subsonic.models.Starred2
import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryRemoteDataSourceTest {

    @Test
    fun bookmarkReadsAndWritesRequireFreshSubsonicOk() = runTest {
        assertTrue(source(successCall(okApiResponse { bookmarks = Bookmarks() })).getBookmarks() is RemoteResult.Success)
        assertTrue(source(successCall(okApiResponse())).createBookmark("id", 50) is RemoteResult.Success)
        assertEquals(RemoteError.NotNetworkFresh, failureOf(source(successCall(okApiResponse(), false)).getBookmarks()))
        assertEquals(RemoteError.NotNetworkFresh, failureOf(source(successCall(okApiResponse(), false)).createBookmark("id", 50)))
        assertEquals(RemoteError.Subsonic(40), failureOf(source(successCall(failedApiResponse(40))).getBookmarks()))
        assertEquals(RemoteError.Subsonic(40), failureOf(source(successCall(failedApiResponse(40))).createBookmark("id", 50)))
    }

    private fun source(call: FakeCall) = LibraryRemoteDataSource(FakeLibraryApi(call))

    private fun album(id: String) = AlbumID3().apply { this.id = id }

    private suspend fun page(call: FakeCall) = source(call).getAlbumListPage("alphabeticalByName", 50, 0, null)

    private fun failureOf(result: RemoteResult<*>): RemoteError {
        assertTrue("expected Failure but was $result", result is RemoteResult.Failure)
        return (result as RemoteResult.Failure).error
    }

    @Test
    fun successPageReturnsAlbums() = runTest {
        val body = okApiResponse {
            albumList2 = AlbumList2().apply { albums = listOf(album("a1"), album("a2")) }
        }

        val result = page(successCall(body))

        assertTrue(result is RemoteResult.Success)
        assertEquals(listOf("a1", "a2"), (result as RemoteResult.Success).value.map { it.id })
    }

    @Test
    fun albumListArgumentsArePassedToApi() = runTest {
        val api = FakeLibraryApi(successCall(okApiResponse { albumList2 = AlbumList2() }))

        LibraryRemoteDataSource(api).getAlbumListPage("newest", 20, 40, "folder-1")

        assertEquals(listOf<Any?>("newest", 20, 40, "folder-1"), api.lastAlbumListArgs)
    }

    @Test
    fun byYearArgumentsArePassedToApiAndTheAlbumsAreReturned() = runTest {
        val api = FakeLibraryApi(
            successCall(okApiResponse { albumList2 = AlbumList2().apply { albums = listOf(album("a1"), album("a2")) } }),
        )

        val result = LibraryRemoteDataSource(api).getAlbumListByYear(2026, 2026, 500, "folder-1")

        assertEquals(listOf<Any?>(2026, 2026, 500, "folder-1"), api.lastAlbumListByYearArgs)
        assertEquals(listOf("a1", "a2"), (result as RemoteResult.Success).value.map { it.id })
    }

    @Test
    fun byYearWithoutTheWrapperIsMalformedAndAFailureIsClassified() = runTest {
        assertEquals(
            RemoteError.Malformed,
            failureOf(LibraryRemoteDataSource(FakeLibraryApi(successCall(okApiResponse { }))).getAlbumListByYear(2026, 2026, 500, null)),
        )
        assertEquals(
            RemoteError.Network,
            failureOf(LibraryRemoteDataSource(FakeLibraryApi(FakeCall(failure = IOException("offline")))).getAlbumListByYear(2026, 2026, 500, null)),
        )
    }

    @Test
    fun emptyAlbumList2IsEndOfListNotAnError() = runTest {
        val result = page(successCall(okApiResponse { albumList2 = AlbumList2() }))

        assertEquals(RemoteResult.Success(emptyList<AlbumID3>()), result)
    }

    @Test
    fun missingAlbumList2IsMalformed() = runTest {
        assertEquals(RemoteError.Malformed, failureOf(page(successCall(okApiResponse()))))
    }

    @Test
    fun error70OnGetArtistsAloneStaysAFailure() = runTest {
        // The same failed answer for the scan status and the album list: nothing shows that the folder is empty.
        // The cases with a second answer are in LibraryEmptyIndexEvidenceTest.
        val result = index(successCall(failedApiResponse(70)))

        assertEquals(RemoteError.Subsonic(70), failureOf(result))
    }

    @Test
    fun error70StaysAFailureOutsideGetArtists() = runTest {
        assertEquals(RemoteError.Subsonic(70), failureOf(page(successCall(failedApiResponse(70)))))
        assertEquals(RemoteError.Subsonic(70), failureOf(source(successCall(failedApiResponse(70))).getAlbum("al1")))
        assertEquals(RemoteError.Subsonic(70), failureOf(source(successCall(failedApiResponse(70))).getScanStatus()))
        assertEquals(RemoteError.Subsonic(70), failureOf(starred(successCall(failedApiResponse(70)))))
    }

    @Test
    fun otherErrorsOnGetArtistsStayFailures() = runTest {
        assertEquals(RemoteError.Subsonic(0), failureOf(index(successCall(failedApiResponse(0)))))
        assertEquals(RemoteError.Subsonic(50), failureOf(index(successCall(failedApiResponse(50)))))
    }

    @Test
    fun failedWithCode40IsAuthError() = runTest {
        val error = failureOf(page(successCall(failedApiResponse(40))))

        assertEquals(RemoteError.Subsonic(40), error)
        assertEquals("AUTH", error.code)
        assertFalse(error.retryable)
    }

    @Test
    fun failedWithCode70IsGenericSubsonicError() = runTest {
        val error = failureOf(page(successCall(failedApiResponse(70))))

        assertEquals(RemoteError.Subsonic(70), error)
        assertEquals("SUBSONIC_70", error.code)
    }

    @Test
    fun failedStatusWinsOverPresentPayload() = runTest {
        val body = failedApiResponse(10).apply {
            subsonicResponse.albumList2 = AlbumList2().apply { albums = listOf(album("a1")) }
        }

        assertEquals(RemoteError.Subsonic(10), failureOf(page(successCall(body))))
    }

    @Test
    fun http500IsRetryable() = runTest {
        val error = failureOf(page(httpErrorCall(500)))

        assertEquals(RemoteError.Http(500), error)
        assertEquals("HTTP_500", error.code)
        assertTrue(error.retryable)
    }

    @Test
    fun http404IsNotRetryable() = runTest {
        val error = failureOf(page(httpErrorCall(404)))

        assertEquals(RemoteError.Http(404), error)
        assertFalse(error.retryable)
    }

    @Test
    fun ioExceptionIsNetworkError() = runTest {
        val error = failureOf(page(FakeCall(failure = IOException("boom"))))

        assertEquals(RemoteError.Network, error)
        assertTrue(error.retryable)
    }

    @Test
    fun jsonSyntaxExceptionIsMalformed() = runTest {
        val error = failureOf(page(FakeCall(failure = JsonSyntaxException("bad json"))))

        assertEquals(RemoteError.Malformed, error)
        assertFalse(error.retryable)
    }

    @Test
    fun responseNotServedByNetworkIsNotFresh() = runTest {
        val body = okApiResponse { albumList2 = AlbumList2() }

        val error = failureOf(page(successCall(body, fromNetwork = false)))

        assertEquals(RemoteError.NotNetworkFresh, error)
        assertTrue(error.retryable)
    }

    @Test
    fun notNetworkFreshWinsOverHttpError() = runTest {
        val call = FakeCall(
            response = retrofit2.Response.error(
                "{}".toResponseBody(null),
                rawResponse(504, fromNetwork = false),
            ),
        )

        assertEquals(RemoteError.NotNetworkFresh, failureOf(page(call)))
    }

    @Test
    fun nullBodyIsMalformed() = runTest {
        assertEquals(RemoteError.Malformed, failureOf(page(successCall(null))))
    }

    @Test
    fun getAlbumReturnsAlbumWithSongs() = runTest {
        val body = okApiResponse { album = AlbumWithSongsID3().apply { id = "a1" } }

        val result = source(successCall(body)).getAlbum("a1")

        assertEquals("a1", (result as RemoteResult.Success).value.id)
    }

    @Test
    fun getAlbumWithNullAlbumIsMalformed() = runTest {
        val result = source(successCall(okApiResponse())).getAlbum("a1")

        assertEquals(RemoteError.Malformed, failureOf(result))
    }

    @Test
    fun getScanStatusParsesLastScanFromGson() = runTest {
        val json = """
            {"subsonic-response":{"status":"ok","version":"1.16.1",
             "scanStatus":{"scanning":false,"count":2659,"folderCount":12,
             "lastScan":"2026-11-19T10:15:30.123Z"}}}
        """.trimIndent()
        val body = Gson().fromJson(json, ApiResponse::class.java)

        val result = source(successCall(body)).getScanStatus()

        val status: ScanStatus = (result as RemoteResult.Success).value
        assertEquals("2026-11-19T10:15:30.123Z", status.lastScan)
        assertEquals(12L, status.folderCount)
        assertEquals(2659L, status.count)
        assertFalse(status.isScanning)
    }

    @Test
    fun getScanStatusWithoutScanStatusIsMalformed() = runTest {
        val result = source(successCall(okApiResponse())).getScanStatus()

        assertEquals(RemoteError.Malformed, failureOf(result))
    }

    private fun group(vararg ids: String?) = IndexID3().apply { artists = ids.map { ArtistID3(id = it, name = "N $it") } }

    private suspend fun index(call: FakeCall, folder: String? = null) = source(call).getArtistIndex(folder)

    @Test
    fun artistIndexIsFlattenedInServerOrderAcrossGroups() = runTest {
        val body = okApiResponse {
            artists = ArtistsID3().apply { indices = listOf(group("b1", "b2"), group("a1"), group("z1")) }
        }

        val result = index(successCall(body))

        assertEquals(listOf("b1", "b2", "a1", "z1"), (result as RemoteResult.Success).value.artists.map { it.id })
    }

    @Test
    fun artistIndexSkipsNullListsAndNullIds() = runTest {
        val body = okApiResponse {
            artists = ArtistsID3().apply {
                indices = listOf(group("a1", null, "a2"), IndexID3().apply { name = "empty" }, group(null), group("a3"))
            }
        }

        val result = index(successCall(body))

        assertEquals(listOf("a1", "a2", "a3"), (result as RemoteResult.Success).value.artists.map { it.id })
    }

    @Test
    fun artistIndexLastModifiedIsParsedFromJson() = runTest {
        val json = """
            {"subsonic-response":{"status":"ok","version":"1.16.1",
             "artists":{"ignoredArticles":"The El","lastModified":1763543730123,
              "index":[{"name":"A","artist":[{"id":"ar1","name":"Abba","albumCount":3,
                        "coverArt":"ar-ar1","starred":"2026-01-02T03:04:05.000Z"}]},
                       {"name":"B","artist":[{"id":"ar2","name":"Beck","albumCount":1}]}]}}}
        """.trimIndent()
        val body = Gson().fromJson(json, ApiResponse::class.java)

        val result = index(successCall(body)) as RemoteResult.Success

        assertEquals(1763543730123L, result.value.lastModified)
        assertEquals(listOf("ar1", "ar2"), result.value.artists.map { it.id })
        assertEquals(3, result.value.artists[0].albumCount)
        assertEquals("ar-ar1", result.value.artists[0].coverArtId)
    }

    @Test
    fun artistIndexWithoutLastModifiedHasANullToken() = runTest {
        val body = okApiResponse { artists = ArtistsID3().apply { indices = listOf(group("a1")) } }

        assertEquals(null, (index(successCall(body)) as RemoteResult.Success).value.lastModified)
    }

    @Test
    fun artistIndexWithoutTheArtistsWrapperIsMalformed() = runTest {
        assertEquals(RemoteError.Malformed, failureOf(index(successCall(okApiResponse()))))
    }

    @Test
    fun artistIndexWithNullIndicesIsEmpty() = runTest {
        val body = okApiResponse { artists = ArtistsID3().apply { lastModified = 5L } }

        val result = index(successCall(body))

        assertEquals(RemoteResult.Success(ArtistIndex(emptyList(), 5L)), result)
    }

    @Test
    fun artistIndexPassesTheFolderToTheApiAndClassifiesFailures() = runTest {
        val api = FakeLibraryApi(successCall(failedApiResponse(40)))

        val result = LibraryRemoteDataSource(api).getArtistIndex("folder-9")

        assertEquals("folder-9", api.lastArtistsFolder)
        assertEquals(RemoteError.Subsonic(40), failureOf(result))
        assertEquals(RemoteError.Http(500), failureOf(index(httpErrorCall(500))))
        assertEquals(RemoteError.Network, failureOf(index(FakeCall(failure = IOException("x")))))
    }

    @Test
    fun getArtistReturnsArtistWithAlbums() = runTest {
        val body = okApiResponse {
            artist = ArtistWithAlbumsID3(albums = listOf(album("al1"), album("al2"))).also { it.id = "ar1" }
        }
        val api = FakeLibraryApi(successCall(body))

        val result = LibraryRemoteDataSource(api).getArtist("ar1")

        val artist = (result as RemoteResult.Success).value
        assertEquals("ar1", api.lastArtistId)
        assertEquals("ar1", artist.id)
        assertEquals(listOf("al1", "al2"), artist.albums?.map { it.id })
    }

    @Test
    fun getArtistErrorCode70FlowsThroughAsSubsonic70() = runTest {
        val result = source(successCall(failedApiResponse(70))).getArtist("gone")

        val error = failureOf(result)
        assertEquals(RemoteError.Subsonic(70), error)
        assertEquals("SUBSONIC_70", error.code)
    }

    @Test
    fun getArtistWithNullArtistIsMalformed() = runTest {
        assertEquals(RemoteError.Malformed, failureOf(source(successCall(okApiResponse())).getArtist("ar1")))
    }

    private suspend fun starred(call: FakeCall) = source(call).getStarred2()

    @Test
    fun getStarred2ReturnsTheThreeLists() = runTest {
        val body = okApiResponse {
            starred2 = Starred2().also {
                it.albums = listOf(AlbumID3(id = "al1"))
                it.artists = listOf(ArtistID3(id = "ar1"))
                it.songs = listOf(Child(id = "s1"))
            }
        }

        val result = starred(successCall(body)) as RemoteResult.Success

        assertEquals(listOf("al1"), result.value.albums!!.map { it.id })
        assertEquals(listOf("ar1"), result.value.artists!!.map { it.id })
        assertEquals(listOf("s1"), result.value.songs!!.map { it.id })
    }

    @Test
    fun anEmptyStarred2IsAValidAnswerWithEmptyLists() = runTest {
        // Navidrome answers "starred2":{} when nothing is starred: no album, artist or song key.
        val json = """{"subsonic-response":{"status":"ok","version":"1.16.1","starred2":{}}}"""
        val body = Gson().fromJson(json, ApiResponse::class.java)

        val result = starred(successCall(body)) as RemoteResult.Success

        assertEquals(emptyList<AlbumID3>(), result.value.albums)
        assertEquals(emptyList<ArtistID3>(), result.value.artists)
        assertEquals(emptyList<Child>(), result.value.songs)
    }

    @Test
    fun aResponseWithoutTheStarred2WrapperIsMalformed() = runTest {
        assertEquals(RemoteError.Malformed, failureOf(starred(successCall(okApiResponse()))))
    }

    @Test
    fun theRealNavidromeShapeIsParsedWithNanosecondTimestamps() = runTest {
        val json = """
            {"subsonic-response":{"status":"ok","version":"1.16.1","starred2":{
              "artist":[{"id":"ar1","name":"Ensemble","albumCount":1,"sortName":"ensemble",
                         "starred":"2026-11-21T05:51:59.229182927Z"}],
              "album":[{"id":"al1","name":"Amber","artistId":"ar1","songCount":3,
                        "starred":"2026-11-21T05:51:59.229182927Z"}],
              "song":[{"id":"s1","title":"First Light","albumId":"al1","track":1,
                       "starred":"2026-11-21T05:51:59.229182927Z"}]}}}
        """.trimIndent()
        val gson = com.google.gson.GsonBuilder()
            .registerTypeAdapter(java.util.Date::class.java, com.gesaracino.cithara.subsonic.utils.EmptyDateTypeAdapter())
            .create()
        val body = gson.fromJson(json, ApiResponse::class.java)

        val result = starred(successCall(body)) as RemoteResult.Success

        val expected = 1_795_240_319_229L // 2026-11-21T05:51:59.229Z, nanoseconds cut to milliseconds
        assertEquals(expected, result.value.albums!!.single().starred!!.time)
        assertEquals(expected, result.value.artists!!.single().starred!!.time)
        assertEquals(expected, result.value.songs!!.single().starred!!.time)
        assertEquals("al1", result.value.songs!!.single().albumId)
    }

    @Test
    fun getStarred2ClassifiesFailuresLikeTheOtherCalls() = runTest {
        assertEquals(RemoteError.Network, failureOf(starred(FakeCall(failure = IOException("offline")))))
        assertEquals(RemoteError.Http(500), failureOf(starred(httpErrorCall(500))))
        assertEquals(RemoteError.Subsonic(40), failureOf(starred(successCall(failedApiResponse(40)))))
        assertEquals(RemoteError.Malformed, failureOf(starred(successCall(null))))
        // An answer from the HTTP cache is not a fresh answer.
        val cached = okApiResponse { starred2 = Starred2() }
        assertEquals(RemoteError.NotNetworkFresh, failureOf(starred(successCall(cached, fromNetwork = false))))
    }

    @Test
    fun genreIndexRequiresItsWrapperAndAcceptsAValidEmptyWrapper() = runTest {
        val source = source(successCall(okApiResponse { genres = Genres() }))
        assertEquals(RemoteResult.Success(emptyList<Genre>()), source.getGenres())
        assertEquals(RemoteError.UnsupportedOperation, failureOf(source(successCall(okApiResponse())).getGenres()))
    }

    @Test
    fun genreIndexReturnsItemsAndRejectsMalformedNestedEntries() = runTest {
        val body = okApiResponse {
            genres = Genres().apply { genres = listOf(Genre(" "), Genre("Jazz"), Genre("Classical")) }
        }
        assertEquals(listOf("Jazz", "Classical"), (source(successCall(body)).getGenres() as RemoteResult.Success).value.mapNotNull { it.genre?.takeIf(String::isNotBlank) })

        val malformed = Gson().fromJson(
            """{"subsonic-response":{"status":"ok","genres":{"genre":[null,{"songCount":2}]}}}""",
            ApiResponse::class.java,
        )
        assertEquals(RemoteError.Malformed, failureOf(source(successCall(malformed)).getGenres()))

        val whollyUnusable = okApiResponse { genres = Genres().apply { genres = listOf(Genre(" ")) } }
        assertEquals(RemoteError.Malformed, failureOf(source(successCall(whollyUnusable)).getGenres()))
    }

    @Test
    fun playlistCatalogueRequiresWrapperAndAcceptsBothEmptyShapes() = runTest {
        listOf(
            okApiResponse { playlists = Playlists() },
            Gson().fromJson("""{"subsonic-response":{"status":"ok","playlists":{"playlist":[]}}}""", ApiResponse::class.java),
        ).forEach { assertEquals(RemoteResult.Success(emptyList<Playlist>()), source(successCall(it)).getPlaylists()) }
        assertEquals(RemoteError.Malformed, failureOf(source(successCall(okApiResponse())).getPlaylists()))
    }

    @Test
    fun playlistCatalogueValidatesEveryIdBeforeReturningACompleteAnswer() = runTest {
        val body = okApiResponse {
            playlists = Playlists(listOf(Playlist("p1", "One"), Playlist("p2", "Two")))
        }
        assertEquals(listOf("p1", "p2"), (source(successCall(body)).getPlaylists() as RemoteResult.Success).value.map { it.id })

        listOf(
            """{"subsonic-response":{"status":"ok","playlists":{"playlist":[{"id":""}]}}}""",
            """{"subsonic-response":{"status":"ok","playlists":{"playlist":[{"name":"Missing id"}]}}}""",
            """{"subsonic-response":{"status":"ok","playlists":{"playlist":[{"id":null}]}}}""",
            """{"subsonic-response":{"status":"ok","playlists":{"playlist":[null]}}}""",
        ).forEach { json ->
            val malformed = Gson().fromJson(json, ApiResponse::class.java)
            assertEquals(RemoteError.Malformed, failureOf(source(successCall(malformed)).getPlaylists()))
        }
    }

    @Test
    fun genreAndPlaylistReadsRequireNetworkFreshSuccessfulAnswers() = runTest {
        val genres = okApiResponse { genres = Genres() }
        val playlists = okApiResponse { playlists = Playlists() }
        assertEquals(RemoteError.NotNetworkFresh, failureOf(source(successCall(genres, false)).getGenres()))
        assertEquals(RemoteError.NotNetworkFresh, failureOf(source(successCall(playlists, false)).getPlaylists()))
        assertEquals(RemoteError.Subsonic(40), failureOf(source(successCall(failedApiResponse(40))).getGenres()))
        assertEquals(RemoteError.Subsonic(40), failureOf(source(successCall(failedApiResponse(40))).getPlaylists()))
        assertEquals(RemoteError.Http(500), failureOf(source(httpErrorCall(500)).getGenres()))
        assertEquals(RemoteError.Http(500), failureOf(source(httpErrorCall(500)).getPlaylists()))
        assertEquals(RemoteError.UnsupportedOperation, failureOf(source(httpErrorCall(501)).getGenres()))
        assertEquals(RemoteError.Network, failureOf(source(FakeCall(failure = IOException("offline"))).getPlaylists()))
    }

    @Test
    fun catalogueReadsUseNoFolderApiMethods() = runTest {
        val api = FakeLibraryApi(successCall(okApiResponse { genres = Genres(); playlists = Playlists() }))
        val remote = LibraryRemoteDataSource(api)
        remote.getGenres()
        remote.getPlaylists()
        assertEquals(1, api.genreSyncCalls)
        assertEquals(1, api.playlistSyncCalls)
    }

    @Test
    fun cancellingTheCoroutineCancelsTheCall() = runTest {
        val call = FakeCall() // never calls back
        val job = launch(start = CoroutineStart.UNDISPATCHED) { page(call) }
        assertTrue("request should be pending", call.isExecuted)
        assertEquals(0, call.cancelCalls)

        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(1, call.cancelCalls)
    }
}
