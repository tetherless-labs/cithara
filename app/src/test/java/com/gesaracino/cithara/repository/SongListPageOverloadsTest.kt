package com.gesaracino.cithara.repository

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.remote.FakeCall
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.api.albumsonglist.AlbumSongListClient
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.Songs
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Timeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import java.io.IOException
import java.util.function.Consumer

/**
 * The calls behind the song list page (AOS-5): the genre's songs (`getGenreSample`, on either of its
 * two requests), a later page of a genre (`getSongsByGenre`) and the genre filter (`getSongsByGenres`).
 * Each reporting overload follows the failure signal: a failed call posts nothing and reports true, an
 * answer posts its list (empty if none) and reports false, and a server without the operation
 * answered with no songs. The old signatures keep their behaviour. The retrofit client is mocked behind
 * `App` (static mock); [FakeCall] answers synchronously and [HeldCall] when the test says so.
 */
class SongListPageOverloadsTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private fun answer(status: String = ResponseStatus.OK, fill: SubsonicResponse.() -> Unit = {}): Call<ApiResponse> =
        FakeCall(Response.success(ApiResponse().apply { subsonicResponse.status = status; subsonicResponse.fill() }))

    private fun httpError(): Call<ApiResponse> =
        FakeCall(Response.error(500, "".toResponseBody("application/json".toMediaType())))

    private fun transportFailure(): Call<ApiResponse> = FakeCall(failure = IOException("offline"))

    private fun failures() = listOf(httpError(), answer(ResponseStatus.FAILED), transportFailure())

    private fun notSupported(): List<Call<ApiResponse>> = listOf(
        FakeCall(Response.error(501, "Not Implemented".toResponseBody("text/plain".toMediaType()))),
        FakeCall(Response.error(404, "404 page not found".toResponseBody("text/plain".toMediaType()))),
    )

    private fun songs(vararg ids: String) = ids.map { Child(it) }
    private fun ids(list: List<Child>?) = list?.map { it.id }

    private fun randomSongs(vararg ids: String) = answer { randomSongs = Songs().apply { songs = songs(*ids) } }
    private fun songsByGenre(vararg ids: String) = answer { songsByGenre = Songs().apply { songs = songs(*ids) } }

    /** A call that answers when the test ends it, so the order of arrival is the test's. */
    private class HeldCall : Call<ApiResponse> {
        private var callback: Callback<ApiResponse>? = null
        fun end(with: Call<ApiResponse>) = with.enqueue(callback!!)
        override fun enqueue(callback: Callback<ApiResponse>) { this.callback = callback }
        override fun execute(): Response<ApiResponse> = throw UnsupportedOperationException()
        override fun isExecuted() = callback != null
        override fun cancel() = Unit
        override fun isCanceled() = false
        override fun clone(): Call<ApiResponse> = HeldCall()
        override fun request(): Request = Request.Builder().url("http://localhost/").build()
        override fun timeout(): Timeout = Timeout.NONE
    }

    private fun <T> withClient(setup: AlbumSongListClient.() -> Unit, block: () -> T): T {
        val client = mock(AlbumSongListClient::class.java)
        client.setup()
        val subsonic = mock(Subsonic::class.java)
        whenever(subsonic.albumSongListClient).thenReturn(client)

        mockStatic(App::class.java).use { app ->
            app.`when`<Subsonic> { App.getSubsonicClientInstance(false) }.thenReturn(subsonic)
            return block()
        }
    }

    private fun outcomes() = mutableListOf<Boolean>()
    private fun MutableList<Boolean>.sink() = Consumer<Boolean> { this += it }

    /** A repository for the genre page that asks `getRandomSongs` ([needsSongsByGenre] false) or `getSongsByGenre`. */
    private fun repository(needsSongsByGenre: Boolean) = SongRepository { needsSongsByGenre }

    private fun genreSampleClient(call: Call<ApiResponse>): AlbumSongListClient.() -> Unit = {
        whenever(getRandomSongs(eq(500), eq(0), eq(3000), eq("Rock"))).thenReturn(call)
        whenever(getSongsByGenre(eq("Rock"), eq(500), eq(0))).thenReturn(call)
    }

    // ---- the genre's songs: the reporting overload, on both requests

    @Test
    fun theGenreSampleAnswerPostsTheSongsAndIsNotFailed() {
        listOf(false, true).forEach { needsSongsByGenre ->
            val seen = outcomes()
            val call = if (needsSongsByGenre) songsByGenre("a", "b") else randomSongs("a", "b")
            val live = withClient(genreSampleClient(call)) { repository(needsSongsByGenre).getGenreSample(500, 3000, "Rock", seen.sink()) }

            assertEquals("songsByGenre=$needsSongsByGenre", setOf("a", "b"), ids(live.value)?.toSet())
            assertEquals(listOf(false), seen)
        }
    }

    @Test
    fun theGenreSampleAnswerWithoutSongsPostsAnEmptyListAndIsNotFailed() {
        listOf(false, true).forEach { needsSongsByGenre ->
            val seen = outcomes()
            val live = withClient(genreSampleClient(answer())) { repository(needsSongsByGenre).getGenreSample(500, 3000, "Rock", seen.sink()) }

            assertEquals(emptyList<String>(), ids(live.value))
            assertEquals(listOf(false), seen)
        }
    }

    @Test
    fun aFailedGenreSampleCallPostsNothingAndIsFailed() {
        listOf(false, true).forEach { needsSongsByGenre ->
            failures().forEach { call ->
                val seen = outcomes()
                val live = withClient(genreSampleClient(call)) { repository(needsSongsByGenre).getGenreSample(500, 3000, "Rock", seen.sink()) }

                assertNull("no value: a caller keeps the list it has", live.value)
                assertEquals(listOf(true), seen)
            }
        }
    }

    @Test
    fun aServerWithoutTheOperationAnsweredTheGenreSampleWithNoSongs() {
        listOf(false, true).forEach { needsSongsByGenre ->
            notSupported().forEach { call ->
                val seen = outcomes()
                val live = withClient(genreSampleClient(call)) { repository(needsSongsByGenre).getGenreSample(500, 3000, "Rock", seen.sink()) }

                assertEquals(emptyList<String>(), ids(live.value))
                assertEquals(listOf(false), seen)
            }
        }
    }

    @Test
    fun otherHttpErrorsAreStillFailuresForTheGenreSample() {
        listOf(500, 502, 503, 429, 403).forEach { status ->
            val seen = outcomes()
            val call = FakeCall(Response.error(status, "".toResponseBody("text/plain".toMediaType())))
            val live = withClient(genreSampleClient(call)) { repository(false).getGenreSample(500, 3000, "Rock", seen.sink()) }

            assertNull("$status", live.value)
            assertEquals("$status", listOf(true), seen)
        }
    }

    @Test
    fun theGenreSampleOldSignatureStillPostsAnEmptyListOnAFailedAnswer() {
        val live = withClient(genreSampleClient(httpError())) { repository(false).getGenreSample(500, 3000, "Rock") }
        assertEquals(emptyList<String>(), ids(live.value))
    }

    @Test
    fun theGenreSampleOldSignatureStillPostsNothingOnATransportFailure() {
        listOf(false, true).forEach { needsSongsByGenre ->
            val live = withClient(genreSampleClient(transportFailure())) { repository(needsSongsByGenre).getGenreSample(500, 3000, "Rock") }
            assertNull(live.value)
        }
    }

    @Test
    fun theGenreSampleOldSignatureStillPostsTheAnswer() {
        val live = withClient(genreSampleClient(randomSongs("a"))) { repository(false).getGenreSample(500, 3000, "Rock") }
        assertEquals(listOf("a"), ids(live.value))
    }

    @Test
    fun theGenreSampleReportingOverloadWithNoListenerStillWorks() {
        val live = withClient(genreSampleClient(randomSongs("a"))) { repository(false).getGenreSample(500, 3000, "Rock", null) }
        assertEquals(listOf("a"), ids(live.value))
    }

    // ---- a later page of a genre

    private fun pageClient(call: Call<ApiResponse>): AlbumSongListClient.() -> Unit = {
        whenever(getSongsByGenre(eq("Rock"), eq(100), eq(200))).thenReturn(call)
    }

    @Test
    fun aLaterPageAnswerPostsTheSongsAndIsNotFailed() {
        val seen = outcomes()
        val live = withClient(pageClient(songsByGenre("a", "b"))) { SongRepository().getSongsByGenre("Rock", 2, seen.sink()) }

        assertEquals(listOf("a", "b"), ids(live.value))
        assertEquals(listOf(false), seen)
    }

    @Test
    fun aLaterPageAnswerWithoutSongsPostsAnEmptyListAndIsNotFailed() {
        val seen = outcomes()
        val live = withClient(pageClient(answer())) { SongRepository().getSongsByGenre("Rock", 2, seen.sink()) }

        assertEquals(emptyList<String>(), ids(live.value))
        assertEquals(listOf(false), seen)
    }

    @Test
    fun aFailedLaterPagePostsNothingAndIsFailed() {
        failures().forEach { call ->
            val seen = outcomes()
            val live = withClient(pageClient(call)) { SongRepository().getSongsByGenre("Rock", 2, seen.sink()) }

            assertNull(live.value)
            assertEquals(listOf(true), seen)
        }
    }

    @Test
    fun aServerWithoutTheOperationAnsweredALaterPageWithNoSongs() {
        notSupported().forEach { call ->
            val seen = outcomes()
            val live = withClient(pageClient(call)) { SongRepository().getSongsByGenre("Rock", 2, seen.sink()) }

            assertEquals(emptyList<String>(), ids(live.value))
            assertEquals(listOf(false), seen)
        }
    }

    @Test
    fun theLaterPageOldSignatureIsUnchanged() {
        val answered = withClient(pageClient(songsByGenre("a"))) { SongRepository().getSongsByGenre("Rock", 2) }
        assertEquals(listOf("a"), ids(answered.value))

        failures().forEach { call ->
            val live = withClient(pageClient(call)) { SongRepository().getSongsByGenre("Rock", 2) }
            assertNull("the old call posts nothing when it fails", live.value)
        }
    }

    // ---- the genre filter

    private fun genresClient(vararg byGenre: Pair<String, Call<ApiResponse>>): AlbumSongListClient.() -> Unit = {
        byGenre.forEach { (genre, call) -> whenever(getSongsByGenre(eq(genre), eq(500), eq(0))).thenReturn(call) }
    }

    @Test
    fun theGenreFilterPostsTheSongsOfEveryGenreOnceInTheOrderOfTheFilter() {
        val seen = outcomes()
        val rock = HeldCall()
        val jazz = HeldCall()
        val posted = mutableListOf<List<String?>?>()
        val live = withClient(genresClient("Rock" to rock, "Jazz" to jazz)) {
            SongRepository().getSongsByGenres(arrayListOf("Rock", "Jazz"), seen.sink())
        }
        live.observeForever { posted += ids(it) }

        jazz.end(songsByGenre("j1", "shared"))
        assertEquals("not before every genre has answered", emptyList<Any>(), posted)
        assertEquals(emptyList<Boolean>(), seen)
        rock.end(songsByGenre("r1", "shared"))

        assertEquals("one post: the filter's order, a song once", listOf<List<String?>?>(listOf("r1", "shared", "j1")), posted)
        assertEquals(listOf(false), seen)
    }

    @Test
    fun theGenreFilterOfOneGenreIsThatGenresSongs() {
        val seen = outcomes()
        val live = withClient(genresClient("Rock" to songsByGenre("a", "b"))) {
            SongRepository().getSongsByGenres(arrayListOf("Rock"), seen.sink())
        }

        assertEquals(listOf("a", "b"), ids(live.value))
        assertEquals(listOf(false), seen)
    }

    @Test
    fun theGenreFilterWithNoSongsInAnyGenrePostsAnEmptyListAndIsNotFailed() {
        val seen = outcomes()
        val live = withClient(genresClient("Rock" to answer(), "Jazz" to answer())) {
            SongRepository().getSongsByGenres(arrayListOf("Rock", "Jazz"), seen.sink())
        }

        assertEquals(emptyList<String>(), ids(live.value))
        assertEquals(listOf(false), seen)
    }

    @Test
    fun theGenreFilterFailsAsAWholeWhenAnyGenreFailsWhicheverArrivesFirst() {
        failures().forEach { failure ->
            listOf(true, false).forEach { failureFirst ->
                val seen = outcomes()
                val rock = HeldCall()
                val jazz = HeldCall()
                val live = withClient(genresClient("Rock" to rock, "Jazz" to jazz)) {
                    SongRepository().getSongsByGenres(arrayListOf("Rock", "Jazz"), seen.sink())
                }

                if (failureFirst) {
                    rock.end(failure)
                    jazz.end(songsByGenre("j1"))
                } else {
                    jazz.end(songsByGenre("j1"))
                    rock.end(failure)
                }

                assertNull("nothing is posted: the page keeps the list it has", live.value)
                assertEquals("reported once", listOf(true), seen)
            }
        }
    }

    @Test
    fun theGenreFilterWhereEveryGenreFailsReportsOnce() {
        val seen = outcomes()
        val live = withClient(genresClient("Rock" to httpError(), "Jazz" to transportFailure())) {
            SongRepository().getSongsByGenres(arrayListOf("Rock", "Jazz"), seen.sink())
        }

        assertNull(live.value)
        assertEquals(listOf(true), seen)
    }

    @Test
    fun aServerWithoutTheOperationAnsweredTheGenreFilterWithNoSongs() {
        notSupported().forEach { call ->
            val seen = outcomes()
            val live = withClient(genresClient("Rock" to call, "Jazz" to songsByGenre("j1"))) {
                SongRepository().getSongsByGenres(arrayListOf("Rock", "Jazz"), seen.sink())
            }

            assertEquals(listOf("j1"), ids(live.value))
            assertEquals(listOf(false), seen)
        }
    }

    @Test
    fun theGenreFilterWithNoGenreAtAllPostsAnEmptyListAndIsNotFailed() {
        val seen = outcomes()
        val live = withClient(genresClient()) { SongRepository().getSongsByGenres(arrayListOf(), seen.sink()) }

        assertEquals(emptyList<String>(), ids(live.value))
        assertEquals(listOf(false), seen)
    }

    @Test
    fun theGenreFilterOldSignatureStillPostsEachGenresAnswerAsItArrives() {
        val rock = HeldCall()
        val jazz = HeldCall()
        val live = withClient(genresClient("Rock" to rock, "Jazz" to jazz)) {
            SongRepository().getSongsByGenres(arrayListOf("Rock", "Jazz"))
        }

        rock.end(songsByGenre("r1"))
        assertEquals(listOf("r1"), ids(live.value))
        jazz.end(songsByGenre("j1"))
        assertEquals("each answer replaces the last, as it always did", listOf("j1"), ids(live.value))
    }
}
