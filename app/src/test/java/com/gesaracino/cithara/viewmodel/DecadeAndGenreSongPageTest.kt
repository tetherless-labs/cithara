@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.viewmodel

import android.app.Application
import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.ScriptedSubsonicServer
import com.gesaracino.cithara.library.okAnswer
import com.gesaracino.cithara.library.operation
import com.gesaracino.cithara.library.parameter
import com.gesaracino.cithara.repository.ArtistRepository
import com.gesaracino.cithara.repository.SavedSongsSource
import com.gesaracino.cithara.repository.songRepositoryForAServerThatIgnoresTheFilters
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.Constants
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/**
 * BS-000-506: the song list of a decade or of a genre, as the screen loads and pulls it, with the
 * real repository and client over a mock server. The repository is told that the server is one
 * that ignores the years and the genre of a random-songs request (LMS): it answers songs of every
 * year, and the list must hold only those of the decade.
 */
@RunWith(AndroidJUnit4::class)
class DecadeAndGenreSongPageTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    val specification = SpecificationRule()

    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    private val server = ScriptedSubsonicServer()

    /** Records the years the page asks its downloads for. */
    private class Downloads : SavedSongsSource {
        val yearsAsked = mutableListOf<Pair<Int, Int>>()
        override fun forGenres(names: List<String>, callback: Consumer<List<Child>>) = callback.accept(emptyList())
        override fun forYears(from: Int, to: Int, callback: Consumer<List<Child>>) {
            yearsAsked += from to to
            callback.accept(emptyList())
        }
        override fun topSongsOf(artistId: String, callback: Consumer<List<Child>>) = callback.accept(emptyList())
    }

    private val downloads = Downloads()

    private val page by lazy {
        SongListPageViewModel(
            mock(Application::class.java), songRepositoryForAServerThatIgnoresTheFilters(), mock(ArtistRepository::class.java),
            MutableLiveData(false), 0L, downloads, pullEnvironment(),
        ).also { it.songList.observeForever { } }
    }

    @Before
    fun startServer() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        mock.dispatcher = server
        subsonic.signIn()
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }

    @Test
    fun aDecadeShowsItsSongsAndNoneOfTheYearsFarFromIt() {
        everyYear("first")

        openTheNineties()

        assertTheNineties("first", shownWhen("first-1990"))
    }

    @Test
    fun aPullOfADecadeShowsItsSongsAndNoneOfTheYearsFarFromIt() {
        everyYear("first")
        openTheNineties()
        shownWhen("first-1990")
        everyYear("second")
        server.forget()

        page.pull.pull()

        assertTheNineties("second", shownWhen("second-1990"))
        assertEquals("one request", listOf("getRandomSongs"), server.operations)
    }

    @KnownDeviation("BS-000-506", "songs of the years after the decade expected:<\\[\\]> but was:<\\[first-2000\\]>")
    @Test
    fun aDecadeShowsNoSongOfTheNextDecade() {
        everyYear("first")
        openTheNineties()

        val shown = shownWhen("first-1990")

        assertTrue("the last year of the decade is shown", "first-1999" in shown)
        assertEquals("songs of the years after the decade", emptyList<String>(), shown.filter { it == "first-2000" })
    }

    /** A server that does filter by year is given the range: it has to be the ten years of the decade. */
    @KnownDeviation("BS-000-506", "years asked of the server expected:<\\[1990, 1999\\]> but was:<\\[1990, 2000\\]>")
    @Test
    fun aDecadeAsksTheServerForItsTenYears() {
        everyYear("first")
        openTheNineties()
        shownWhen("first-1990")

        val request = mock.takeRequest(5, TimeUnit.SECONDS)!!

        assertEquals("the request", "getRandomSongs", request.operation())
        assertEquals("years asked of the server", listOf("1990", "1999"), listOf(request.parameter("fromYear"), request.parameter("toYear")))
    }

    @KnownDeviation("BS-000-506", "years read from the downloads expected:<\\[\\(1990, 1999\\)\\]> but was:<\\[\\(1990, 2000\\)\\]>")
    @Test
    fun aDecadeThatCannotBeLoadedShowsTheDownloadsOfItsTenYears() {
        server.on("getRandomSongs") { MockResponse.Builder().code(500).build() }

        openTheNineties()
        waitUntil("the downloads are read") { downloads.yearsAsked.isNotEmpty() }

        assertEquals("years read from the downloads", listOf(1990 to 1999), downloads.yearsAsked)
    }

    /** The genre of such a server is asked as a genre's songs, on opening and on a pull. */
    @Test
    fun aPullOfAGenreAsksForTheSongsOfTheGenre() {
        server.on("getSongsByGenre") { songsAnswer("songsByGenre", listOf("first" to 1990)) }
        page.title = Constants.MEDIA_BY_GENRE
        page.genre = Genre("Jazz")
        page.maxNumberByGenre = 500
        page.openList()
        shownWhen("first-1990")
        server.on("getSongsByGenre") { songsAnswer("songsByGenre", listOf("second" to 1990)) }

        page.pull.pull()

        assertEquals(listOf("second-1990"), shownWhen("second-1990"))
        assertEquals("never random songs", listOf("getSongsByGenre", "getSongsByGenre"), server.operations)
        val pulled = generateSequence { mock.takeRequest(1, TimeUnit.SECONDS) }.take(2).last()
        assertEquals("Jazz", pulled.parameter("genre"))
    }

    private fun openTheNineties() {
        page.title = Constants.MEDIA_BY_YEAR
        page.year = 1990
        page.openList()
    }

    /** Random songs of every year, as a server that ignores the years answers: ids are "<mark>-<year>". */
    private fun everyYear(mark: String) {
        server.on("getRandomSongs") { songsAnswer("randomSongs", listOf(1989, 1990, 1999, 2000, 2001, null).map { mark to it }) }
    }

    private fun songsAnswer(container: String, songs: List<Pair<String, Int?>>): MockResponse {
        val items = songs.joinToString(",") { (mark, year) ->
            """{"id":"$mark-${year ?: "none"}","title":"t","isDir":false${if (year == null) "" else ""","year":$year"""}}"""
        }
        return okAnswer(""","$container":{"song":[$items]}""", cacheControl = "no-store")
    }

    private fun assertTheNineties(mark: String, shown: List<String>) {
        assertTrue("both ends of the decade are shown: $shown", shown.containsAll(listOf("$mark-1990", "$mark-1999")))
        assertEquals(
            "songs far from the decade or without a year",
            emptyList<String>(), shown.filter { it in listOf("$mark-1989", "$mark-2001", "$mark-none") },
        )
    }

    private fun shownWhen(id: String): List<String> {
        waitUntil("$id is shown") { page.songList.value?.any { it.id == id } == true }
        return page.songList.value!!.map { it.id }
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < deadline) { "timed out: $what" }
            Thread.sleep(5)
        }
    }
}
