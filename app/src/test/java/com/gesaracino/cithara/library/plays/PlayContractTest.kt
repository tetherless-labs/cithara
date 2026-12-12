package com.gesaracino.cithara.library.plays

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.repository.SongRepository
import com.gesaracino.cithara.subsonic.RetrofitClient
import com.gesaracino.cithara.testutil.subsonic.FixtureDispatcher
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/** Captured protocol fixtures exercised through the production network-only write transport. */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class PlayContractTest {
    private val mock = MockWebServer()
    @get:Rule val subsonic = SubsonicClientRule.forMockServer(mock)
    @Before fun start() { mock.start(InetAddress.getByName("127.0.0.1"), 0) }
    @After fun stop() { mock.shutdown() }

    @Test fun allSupportedFixturesReceiveTheOriginalTimeAndSubmission() = runBlocking {
        for ((server, version) in SERVERS) {
            val dispatcher = FixtureDispatcher().apply {
                add(server, version, "scrobble", "submission-with-time")
                select("scrobble", "submission-with-time")
            }
            mock.dispatcher = dispatcher
            val client = subsonic.client()
            val writer = OutboxWriteClient({ client }, { false }, { RetrofitClient(it).retrofit })
            val answer = writer.send("test-server", "revision", WriteOperation.SCROBBLE,
                listOf("id" to "song-7", "submission" to "true", "time" to "1700000123456"))
            assertTrue("$server: $answer", answer is WriteResult.Confirmed)
            val request = mock.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("/rest/scrobble", request.requestUrl!!.encodedPath)
            assertEquals("song-7", request.requestUrl!!.queryParameter("id"))
            assertEquals("true", request.requestUrl!!.queryParameter("submission"))
            assertEquals("1700000123456", request.requestUrl!!.queryParameter("time"))
            assertTrue(request.headers["Cache-Control"].orEmpty().contains("no-store"))
            assertTrue("$server: ${dispatcher.unmatched}", dispatcher.unmatched.isEmpty())
        }
    }

    @Test fun missingSongFixturesRemainClassifiedWithoutTreatingErrorsAsSuccess() = runBlocking {
        for ((server, version) in SERVERS) {
            val dispatcher = FixtureDispatcher().apply {
                add(server, version, "scrobble", "missing")
                select("scrobble", "missing")
            }
            mock.dispatcher = dispatcher
            val client = subsonic.client()
            val writer = OutboxWriteClient({ client }, { false }, { RetrofitClient(it).retrofit })
            val result = writer.send("test-server", "revision", WriteOperation.SCROBBLE,
                listOf("id" to "zz-no-such-song", "submission" to "true", "time" to "123"))
            when (server) {
                "navidrome", "lms" -> assertTrue("$server: $result", result is WriteResult.Confirmed)
                "ampache", "nextcloud-music" -> assertTrue("$server: $result", result is WriteResult.Refused)
                else -> assertTrue("$server: $result", result is WriteResult.Uncertain)
            }
            assertNotNull(mock.takeRequest(5, TimeUnit.SECONDS))
        }
    }

    @Test fun liveNowPlayingHasNoTimeAndNeverSubmitsAPlay() {
        val dispatcher = FixtureDispatcher().apply {
            add("navidrome", "0.64.2", "scrobble", "now-playing")
            select("scrobble", "now-playing")
        }
        mock.dispatcher = dispatcher
        subsonic.signIn()
        SongRepository().nowPlaying("song-7")
        val request = mock.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("false", request.requestUrl!!.queryParameter("submission"))
        assertNull(request.requestUrl!!.queryParameter("time"))
    }

    private companion object {
        val SERVERS = listOf("navidrome" to "0.64.2", "gonic" to "0.23.0", "lms" to "3.82.0",
            "ampache" to "8.4.0", "nextcloud-music" to "3.3.1")
    }
}
