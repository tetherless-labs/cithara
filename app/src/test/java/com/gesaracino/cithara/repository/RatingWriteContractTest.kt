package com.gesaracino.cithara.repository

import android.content.Context
import android.net.ConnectivityManager
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.testutil.subsonic.FixtureDispatcher
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.QueueDispatcher
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/**
 * SYNC-005 (F-11, FU-02), contract: the recorded `setRating` answers of Ampache and Navidrome and a
 * cache-served answer, through the real client and the song, album and artist repositories. A
 * rating the server did not store is reported as an outcome that is not [ApiOutcome.Ok], with no
 * change to the cache or the interceptors.
 *
 * Ampache refuses `rating=0` as error 10 ("Required parameter is missing", F-11), as a 200 whose
 * body says failed; Navidrome stores the rating and answers ok.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
@SpecRequirement("SUB-ANNOT-002")
class RatingWriteContractTest {
    private val mock = MockWebServer()
    private val dispatcher = FixtureDispatcher()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @Before
    fun startServer() {
        mock.dispatcher = dispatcher
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }

    /** Makes the recorded answer the one the mock serves for `setRating`. */
    private fun serve(server: String, version: String, scenario: String) {
        dispatcher.add(server, version, "setRating", scenario)
        dispatcher.select("setRating", scenario)
    }

    /** The outcome the repository reports, once the client's answer has reached the main thread. */
    private fun reported(send: (Consumer<ApiOutcome>) -> Unit): ApiOutcome {
        var outcome: ApiOutcome? = null
        var calls = 0
        send(Consumer { calls++; outcome = it })
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (outcome == null && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull("the repository reported nothing", outcome)
        assertEquals("the repository reports exactly once", 1, calls)
        return outcome!!
    }

    // ---- the recorded answers

    @Test
    fun ampacheRefusingRatingZeroOnASongIsReportedAsARefusal() {
        serve("ampache", "8.4.0", "song-0")
        subsonic.signIn()

        val outcome = reported { SongRepository().setRating("so-56", 0, it) }

        assertEquals(ApiOutcome.MissingParameter, outcome)
        assertEquals(1, mock.requestCount)
    }

    @Test
    fun ampacheRefusingRatingZeroOnAnAlbumIsReportedAsARefusal() {
        serve("ampache", "8.4.0", "song-0")
        subsonic.signIn()

        assertEquals(ApiOutcome.MissingParameter, reported { AlbumRepository().setRating("al-1", 0, it) })
    }

    @Test
    fun ampacheRefusingRatingZeroOnAnArtistIsReportedAsARefusal() {
        serve("ampache", "8.4.0", "song-0")
        subsonic.signIn()

        assertEquals(ApiOutcome.MissingParameter, reported { ArtistRepository().setRating("ar-1", 0, it) })
    }

    @Test
    fun navidromeStoringARatingOnASongIsOk() {
        serve("navidrome", "0.64.2", "song-4")
        subsonic.signIn()

        assertEquals(ApiOutcome.Ok, reported { SongRepository().setRating("so-1", 4, it) })
    }

    @Test
    fun navidromeStoringARatingOnAnAlbumAndAnArtistIsOk() {
        serve("navidrome", "0.64.2", "album-3")
        subsonic.signIn()

        assertEquals(ApiOutcome.Ok, reported { AlbumRepository().setRating("al-1", 3, it) })
        assertEquals(ApiOutcome.Ok, reported { ArtistRepository().setRating("ar-1", 3, it) })
    }

    @Test
    fun navidromeSayingTheItemIsGoneIsReportedAsNotFound() {
        serve("navidrome", "0.64.2", "missing")
        subsonic.signIn()

        assertEquals(ApiOutcome.NotFound, reported { SongRepository().setRating("so-gone", 3, it) })
    }

    // ---- no answer from the server

    @Test
    fun aServerThatIsGoneIsReportedAsNoAnswer() {
        subsonic.signIn()
        mock.shutdown()

        val outcome = reported { SongRepository().setRating("so-1", 4, it) }

        assertTrue("$outcome", outcome is ApiOutcome.Network)
    }

    // ---- offline

    private fun goOffline() {
        val manager = App.getContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, null)
    }

    @Test
    fun offlineWithNothingCachedIsNotSentAndTheServerIsNotAsked() {
        serve("navidrome", "0.64.2", "song-4")
        subsonic.signIn()
        goOffline()

        assertEquals(ApiOutcome.CacheOnly, reported { SongRepository().setRating("so-1", 4, it) })
        assertEquals("nothing reached the server", 0, mock.requestCount)
    }

    @Test
    fun anOkServedFromTheHttpCacheWhileOfflineIsNotAStoredRating() {
        // FU-02: with the Legacy sign-in the URL of a repeated rating is the same, so offline it is
        // answered from the cache with the old ok. That ok is not a rating the server stored.
        subsonic.signIn(lowSecurity = true)
        mock.dispatcher = QueueDispatcher()
        mock.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "application/json")
                .addHeader("Cache-Control", "public, max-age=3600")
                .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
                .build(),
        )
        assertEquals("the first one went to the server", ApiOutcome.Ok, reported { SongRepository().setRating("so-1", 4, it) })
        assertEquals(1, mock.requestCount)

        goOffline()

        assertEquals(ApiOutcome.CacheOnly, reported { SongRepository().setRating("so-1", 4, it) })
        assertEquals("the second was answered by the cache", 1, mock.requestCount)
    }
}
