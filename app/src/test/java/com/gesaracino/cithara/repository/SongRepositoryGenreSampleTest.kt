package com.gesaracino.cithara.repository

import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.subsonic.FixtureDispatcher
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * LIB-005 (F-15), the genre page: which request [SongRepository.getGenreSample] sends under the active server's
 * profile, with the real client and a mock server that replays recorded answers.
 *
 * LMS ignores the genre of `getRandomSongs` and answers random songs of every genre (the recorded
 * `lms-3.82.0/getRandomSongs/genre-page` holds 500 songs of nine genres), so with the rule
 * [ServerPolicies.LMS_RANDOM_SONGS_IGNORES_GENRE_YEARS] active the page asks `getSongsByGenre` and the list is the
 * recorded `lms-3.82.0/getSongsByGenre/filter-jazz`. Every other server, and a profile that names no known type, is
 * asked as before: `getRandomSongs` with the genre and the years 0 to 3000.
 *
 * Nothing here prints or asserts a credential value.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
@SpecRequirement("SUB-LIST-001")
class SongRepositoryGenreSampleTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @Before
    fun startServer() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }

    /** Signs in to the mock server and stores [type] as the profile of the active server (null: no profile at all). */
    private fun signedInAs(type: String?) {
        subsonic.signIn()
        if (type != null) ServerProfileStore().put(subsonic.serverId, ServerProfile(type = type))
    }

    /** The value of [live], once the client's answer has reached the main thread. */
    private fun <T> valueOf(live: LiveData<T>): T {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (live.value == null && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertNotNull("the page got no answer", live.value)
        return live.value!!
    }

    /**
     * The page's request choice with the profile stored above. The id of the active server is the rule's: `ActiveServer`
     * stays bound to the preferences of the first Robolectric test of the process (FU-19), so the repository is given
     * the same decision as its default one, read from the profile store for the server id the sign-in stored.
     */
    private fun songsOfThePage(): List<Child> {
        val repository = SongRepository { SongRepository.genreSampleNeedsSongsByGenre(ServerProfileStore(), subsonic.serverId) }
        return valueOf(repository.getGenreSample(500, 3000, "Jazz"))
    }

    // ---- the request, per profile

    @Test
    fun lmsAsksForTheSongsOfTheGenreAndGetsTheRecordedList() {
        mock.dispatcher = FixtureDispatcher().add("lms", "3.82.0", "getSongsByGenre", "filter-jazz")
        signedInAs(ServerPolicies.TYPE_LMS)

        val songs = songsOfThePage()

        assertEquals("one request", 1, mock.requestCount)
        RequestAssertions.of(mock.takeRequest(5, TimeUnit.SECONDS)!!)
            .operation("getSongsByGenre").parameter("genre", "Jazz").parameter("count", "500").parameter("offset", "0")
        // The recorded answer holds the seven songs tagged Jazz (some of them Soul too); none is twice.
        assertEquals("the songs of the genre", 7, songs.size)
        assertEquals("a song is listed twice", 7, songs.map { it.id }.toSet().size)
    }

    @Test
    fun lmsListIsInARandomOrderLikeTheOtherServersPage() {
        mock.dispatcher = FixtureDispatcher().add("lms", "3.82.0", "getSongsByGenre", "filter-jazz")
        signedInAs(ServerPolicies.TYPE_LMS)
        // The server's own order, from the same fixture through the client without the shuffle.
        val serverOrder = subsonic.client().albumSongListClient.getSongsByGenre("Jazz", 500, 0).execute()
            .body()!!.subsonicResponse.songsByGenre!!.songs!!.map { it.id }

        // Seven songs have 5040 orders: ten pages that all keep the server's order is as good as impossible.
        val orders = (1..10).map { songsOfThePage().map { it.id } }

        assertTrue("every page has the same songs", orders.all { it.toSet() == serverOrder.toSet() })
        assertTrue("no page was shuffled", orders.any { it != serverOrder })
    }

    @Test
    fun navidromeStillAsksForRandomSongsOfTheGenre() {
        mock.dispatcher = FixtureDispatcher().add("navidrome", "0.64.2", "getRandomSongs", "genre-page")
        signedInAs(ServerPolicies.TYPE_NAVIDROME)

        val songs = songsOfThePage()

        assertEquals("one request", 1, mock.requestCount)
        RequestAssertions.of(mock.takeRequest(5, TimeUnit.SECONDS)!!)
            .operation("getRandomSongs").parameter("genre", "Jazz").parameter("size", "500")
            .parameter("fromYear", "0").parameter("toYear", "3000")
        assertEquals("the recorded Jazz songs", 7, songs.size)
    }

    @Test
    fun aServerThatNothingIsKnownAboutStillAsksForRandomSongsOfTheGenre() {
        mock.dispatcher = FixtureDispatcher().add("navidrome", "0.64.2", "getRandomSongs", "genre-page")
        signedInAs(null)

        songsOfThePage()

        RequestAssertions.of(mock.takeRequest(5, TimeUnit.SECONDS)!!).operation("getRandomSongs").parameter("genre", "Jazz")
    }

    @Test
    fun anUnknownTypeStillAsksForRandomSongsOfTheGenre() {
        mock.dispatcher = FixtureDispatcher().add("navidrome", "0.64.2", "getRandomSongs", "genre-page")
        signedInAs("a server nobody has heard of")

        songsOfThePage()

        RequestAssertions.of(mock.takeRequest(5, TimeUnit.SECONDS)!!).operation("getRandomSongs").parameter("genre", "Jazz")
    }

    // ---- the decision

    @Test
    fun onlyLmsNeedsSongsByGenre() {
        val types = mapOf(
            ServerPolicies.TYPE_LMS to true,
            "LMS" to true,
            ServerPolicies.TYPE_NAVIDROME to false,
            ServerPolicies.TYPE_AMPACHE to false,
            ServerPolicies.TYPE_NEXTCLOUD_MUSIC to false,
            "gonic" to false,
            "an unknown server" to false,
        )
        types.forEach { (type, expected) ->
            assertEquals(type, expected, SongRepository.genreSampleNeedsSongsByGenre(ServerProfile(type = type)))
        }
        assertFalse("no type", SongRepository.genreSampleNeedsSongsByGenre(ServerProfile(type = null)))
        assertFalse("empty profile", SongRepository.genreSampleNeedsSongsByGenre(ServerProfile.EMPTY))
    }

    @Test
    fun noActiveServerNeedsNothingSpecial() {
        assertFalse(SongRepository.genreSampleNeedsSongsByGenre(ServerProfileStore(), null))
        assertFalse(SongRepository.genreSampleNeedsSongsByGenre(ServerProfileStore(), ""))
    }
}
