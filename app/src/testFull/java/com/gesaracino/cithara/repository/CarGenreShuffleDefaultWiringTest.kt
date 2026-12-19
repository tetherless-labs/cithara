package com.gesaracino.cithara.repository

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.session.LibraryResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * The production wiring of the car's genre shuffle rule: the repository built the way the app builds it (no rule
 * given) reads the rule from the profile of the active server, [SongRepository.genreSampleNeedsSongsByGenre]. With an
 * LMS profile active the shuffle asks `getSongsByGenre`; with another server's profile it asks `getRandomSongs`.
 * [CarGenreShuffleLmsTest] covers the two paths with the rule given; this covers where the rule comes from.
 *
 * `ActiveServer` stays bound to the preferences of the first Robolectric test of the process (FU-19), so its
 * `current()` is given the id the sign-in stored; the profile store is the real one.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class CarGenreShuffleDefaultWiringTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    private lateinit var activeServer: MockedStatic<ActiveServer>

    @Before
    fun setUp() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        activeServer = mockStatic(ActiveServer::class.java)
        activeServer.`when`<String?> { ActiveServer.current() }.thenReturn(subsonic.serverId)
    }

    @After
    fun tearDown() {
        activeServer.close()
        mock.shutdown()
    }

    private fun enqueueSongs(outer: String) {
        val songs = (1..3).joinToString(",") { """{"id":"j$it","title":"T$it","isDir":false,"genre":"Jazz"}""" }
        mock.enqueue(
            MockResponse.Builder().addHeader("Content-Type", "application/json")
                .body("""{"subsonic-response":{"status":"ok","version":"1.16.1","$outer":{"song":[$songs]}}}""").build(),
        )
    }

    private fun await(future: ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!future.isDone) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < deadline) { "Timed out waiting for the answer" }
            Thread.sleep(10)
        }
        assertEquals(LibraryResult.RESULT_SUCCESS, future.get().resultCode)
    }

    /** Asserts the operation the default-built repository's shuffled genre list asks, with [type] as the active server's profile. */
    private fun assertShuffleAsks(operation: String, type: String, outer: String) {
        ServerProfileStore().put(subsonic.serverId, ServerProfile(type = type))
        enqueueSongs(outer)
        await(AutomotiveRepository().getSongsByGenre("Jazz", 50, true))
        RequestAssertions.of(mock.takeRequest(5, TimeUnit.SECONDS)!!).operation(operation).parameter("genre", "Jazz")
    }

    @Test
    fun withAnLmsProfileActiveTheDefaultRepositoryShufflesTheSongsOfTheGenre() {
        assertShuffleAsks("getSongsByGenre", ServerPolicies.TYPE_LMS, "songsByGenre")
    }

    @Test
    fun withAnotherServersProfileActiveTheDefaultRepositoryAsksForRandomSongs() {
        assertShuffleAsks("getRandomSongs", ServerPolicies.TYPE_NAVIDROME, "randomSongs")
    }
}
