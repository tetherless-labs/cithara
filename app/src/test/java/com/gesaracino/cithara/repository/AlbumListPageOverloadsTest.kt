package com.gesaracino.cithara.repository

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.library.remote.FakeCall
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.api.albumsonglist.AlbumSongListClient
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.AlbumList2
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever
import retrofit2.Call
import retrofit2.Response
import java.io.IOException
import java.util.function.Consumer

/**
 * The call behind the album list page's lists (AOS-10): `getAlbums` of Home's three lists, asked
 * for 500 albums, in reporting mode. A failed call (an ok answer without its list container
 * included) posts nothing and reports true, an answer posts its list (empty if none) and reports
 * false. A missing route is a failed call like any other. The
 * old signature keeps its behaviour. The retrofit client is mocked behind `App` (static
 * mock) and [FakeCall] answers synchronously.
 */
class AlbumListPageOverloadsTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val types = listOf("frequent", "recent", "newest")

    private fun answer(status: String = ResponseStatus.OK, fill: SubsonicResponse.() -> Unit = {}): Call<ApiResponse> =
        FakeCall(Response.success(ApiResponse().apply { subsonicResponse.status = status; subsonicResponse.fill() }))

    private fun albumList(vararg ids: String) =
        answer { albumList2 = AlbumList2().apply { albums = ids.map { AlbumID3(id = it) } } }

    private fun httpError(): Call<ApiResponse> =
        FakeCall(Response.error(500, "".toResponseBody("application/json".toMediaType())))

    private fun transportFailure(): Call<ApiResponse> = FakeCall(failure = IOException("offline"))

    private fun failures() = listOf(httpError(), answer(ResponseStatus.FAILED), transportFailure())

    private fun missingRoute(): List<Call<ApiResponse>> = listOf(
        FakeCall(Response.error(501, "Not Implemented".toResponseBody("text/plain".toMediaType()))),
        FakeCall(Response.error(404, "404 page not found".toResponseBody("text/plain".toMediaType()))),
    )

    private fun <T> withList(type: String, call: Call<ApiResponse>, block: () -> T): T {
        val client = mock(AlbumSongListClient::class.java)
        whenever(client.getAlbumList2(eq(type), eq(500), eq(0), anyOrNull(), anyOrNull())).thenReturn(call)
        val subsonic = mock(Subsonic::class.java)
        whenever(subsonic.albumSongListClient).thenReturn(client)

        mockStatic(App::class.java).use { app ->
            app.`when`<Subsonic> { App.getSubsonicClientInstance(false) }.thenReturn(subsonic)
            mockStatic(AppDatabase::class.java).use { db ->
                db.`when`<AppDatabase> { AppDatabase.getInstance() }.thenReturn(mock(AppDatabase::class.java))
                return block()
            }
        }
    }

    private fun outcomes() = mutableListOf<Boolean>()
    private fun MutableList<Boolean>.sink() = Consumer<Boolean> { this += it }

    @Test
    fun theListsAreAskedForByTheirTypeAndDeliverTheAlbums() {
        for (type in types) {
            val seen = outcomes()
            val live = withList(type, albumList("a", "b")) { AlbumRepository().getAlbums(type, 500, null, null, seen.sink()) }

            assertEquals(type, listOf(false), seen)
            assertEquals(type, listOf("a", "b"), live.value!!.map { it.id })
        }
    }

    @Test
    fun anAnswerWithNoAlbumsIsNotFailedAndPostsAnEmptyList() {
        for (type in types) {
            val seen = outcomes()
            val live = withList(type, albumList()) { AlbumRepository().getAlbums(type, 500, null, null, seen.sink()) }

            assertEquals(listOf(false), seen)
            assertEquals(emptyList<AlbumID3>(), live.value)
        }
    }

    @Test
    fun anOkAnswerWithNoListContainerIsAFailureAndAnEmptyContainerHasNoAlbums() {
        val seen = outcomes()
        val missing = withList("frequent", answer()) { AlbumRepository().getAlbums("frequent", 500, null, null, seen.sink()) }

        assertEquals(listOf(true), seen)
        assertNull(missing.value)

        seen.clear()
        val empty = withList("frequent", answer { albumList2 = AlbumList2() }) {
            AlbumRepository().getAlbums("frequent", 500, null, null, seen.sink())
        }
        assertEquals(listOf(false), seen)
        assertEquals(emptyList<AlbumID3>(), empty.value)
    }

    @Test
    fun aFailedCallPostsNothingAndReportsTrue() {
        for (type in types) {
            failures().forEach { call ->
                val seen = outcomes()
                val live = withList(type, call) { AlbumRepository().getAlbums(type, 500, null, null, seen.sink()) }

                assertEquals(listOf(true), seen)
                assertNull("the old signature posts an empty list here; the reporting one does not", live.value)
            }
        }
    }

    @Test
    fun aMissingRouteIsAFailureThatPostsNothing() {
        missingRoute().forEach { call ->
            val seen = outcomes()
            val live = withList("frequent", call) { AlbumRepository().getAlbums("frequent", 500, null, null, seen.sink()) }

            assertEquals("the answer says nothing about the albums", listOf(true), seen)
            assertNull("the saved page is not replaced by an empty one", live.value)
        }
    }

    @Test
    fun theOldSignatureStillStartsEmptyAndPostsAnEmptyListOnAFailureAndOnAMissingRoute() {
        for (type in types) {
            (failures() + missingRoute()).forEach { call ->
                val live = withList(type, call) { AlbumRepository().getAlbums(type, 500, null, null) }
                assertEquals(emptyList<AlbumID3>(), live.value)
            }
        }
    }

    @Test
    fun theOldSignatureStillDeliversTheAlbums() {
        val live = withList("newest", albumList("a")) { AlbumRepository().getAlbums("newest", 500, null, null) }

        assertEquals(listOf("a"), live.value!!.map { it.id })
    }
}
