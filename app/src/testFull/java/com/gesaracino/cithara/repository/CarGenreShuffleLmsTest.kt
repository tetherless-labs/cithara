package com.gesaracino.cithara.repository

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.session.LibraryResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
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
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * API-002 (F-15), the Android Auto genre shuffle: LMS ignores the genre of `getRandomSongs`, so with the rule active
 * ([SongRepository.genreSampleNeedsSongsByGenre]) the car's shuffled genre list asks `getSongsByGenre` (the genre's own
 * songs) and mixes them on the device, as the phone's genre page does. With the rule inactive (every other server) the
 * shuffle is `getRandomSongs` with the genre, as before. The plain (not shuffled) list is `getSongsByGenre` either way.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class CarGenreShuffleLmsTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @Before
    fun setUp() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
    }

    @After
    fun tearDown() {
        mock.shutdown()
    }

    private val ids = (1..12).map { "j$it" }

    private fun enqueueSongs(key: String, outer: String) {
        val songs = ids.joinToString(",") { """{"id":"$it","title":"T$it","isDir":false,"genre":"Jazz"}""" }
        mock.enqueue(
            MockResponse.Builder().addHeader("Content-Type", "application/json")
                .body("""{"subsonic-response":{"status":"ok","version":"1.16.1","$outer":{"$key":[$songs]}}}""").build(),
        )
    }

    private fun items(future: ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>): List<String> {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!future.isDone) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < deadline) { "Timed out waiting for the answer" }
            Thread.sleep(10)
        }
        val result = future.get()
        assertEquals(LibraryResult.RESULT_SUCCESS, result.resultCode)
        return result.value!!.map { it.mediaId.substringAfterLast('/') }
    }

    private fun car(ruleActive: Boolean) =
        AutomotiveRepository(null, null, RoomCarSavedLibrary(), { false }, { ruleActive })

    @Test
    fun withTheRuleActiveTheShuffleAsksForTheSongsOfTheGenreAndMixesThemHere() {
        val orders = (1..10).map {
            enqueueSongs("song", "songsByGenre")
            val list = items(car(true).getSongsByGenre("Jazz", 50, true))
            RequestAssertions.of(mock.takeRequest(5, TimeUnit.SECONDS)!!)
                .operation("getSongsByGenre").parameter("genre", "Jazz").parameter("count", "50").parameter("offset", "0")
            list
        }
        assertEquals("only the genre's songs", ids.toSet(), orders.first().toSet())
        assertTrue("every list has all songs once", orders.all { it.size == ids.size && it.toSet() == ids.toSet() })
        // Twelve songs have 479 million orders: ten lists in the server's order is as good as impossible.
        assertTrue("never mixed", orders.any { it != ids })
    }

    @Test
    fun withTheRuleInactiveTheShuffleIsStillRandomSongsOfTheGenre() {
        enqueueSongs("song", "randomSongs")
        val list = items(car(false).getSongsByGenre("Jazz", 50, true))
        RequestAssertions.of(mock.takeRequest(5, TimeUnit.SECONDS)!!).operation("getRandomSongs").parameter("genre", "Jazz")
        assertEquals("the server's answer as it came", ids, list)
        assertEquals(1, mock.requestCount)
    }

    @Test
    fun thePlainListIsTheGenresSongsInTheServersOrderWhateverTheRule() {
        for (rule in listOf(true, false)) {
            enqueueSongs("song", "songsByGenre")
            val list = items(car(rule).getSongsByGenre("Jazz", 50, false))
            RequestAssertions.of(mock.takeRequest(5, TimeUnit.SECONDS)!!).operation("getSongsByGenre").parameter("genre", "Jazz")
            assertEquals("rule $rule", ids, list)
        }
    }
}
