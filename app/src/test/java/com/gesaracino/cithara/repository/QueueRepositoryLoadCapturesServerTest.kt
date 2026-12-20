package com.gesaracino.cithara.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.dao.QueueDao
import com.gesaracino.cithara.subsonic.models.PlayQueue
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * "Load saved queue" captures the server (and its epoch) with the request. An answer that arrives
 * after the active server changed is not a queue to load into the player: it is reported as FAILED with no queue.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class QueueRepositoryLoadCapturesServerTest {
    private val server = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(server)

    @get:Rule
    val instantTaskExecutor = androidx.arch.core.executor.testing.InstantTaskExecutorRule()

    private val requestSeen = CountDownLatch(1)
    private val release = CountDownLatch(1)

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestSeen.countDown()
                // The answer is held until the test releases it: the test decides when it arrives.
                release.await(10, TimeUnit.SECONDS)
                return MockResponse.Builder().addHeader("Content-Type", "application/json")
                    .body("""{"subsonic-response":{"status":"ok","version":"1.16.1","playQueue":{"current":"s1","position":0,"entry":[{"id":"s1","isDir":false}]}}}""").build()
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After fun stop() { release.countDown(); server.shutdown() }

    private fun load(switchTo: String?): Pair<PlayQueue?, com.gesaracino.cithara.repository.ActionResult?> {
        subsonic.signIn()
        var active = "A"
        val repository = QueueRepository(mock(QueueDao::class.java)) { active }
        var outcome: ActionResult? = null
        val done = CountDownLatch(1)
        var queue: PlayQueue? = PlayQueue()
        val live = repository.getPlayQueue { outcome = it }
        live.observeForever { queue = it; done.countDown() }
        assertTrue(requestSeen.await(10, TimeUnit.SECONDS))
        if (switchTo != null) active = switchTo
        release.countDown()
        assertTrue("getPlayQueue never answered", done.await(10, TimeUnit.SECONDS))
        return queue to outcome
    }

    @Test fun anAnswerForTheSameServerLoads() {
        val (queue, outcome) = load(null)
        assertEquals(listOf("s1"), queue!!.entries!!.map { it.id })
        assertEquals(ActionResult.DONE, outcome)
    }

    @Test fun anAnswerAfterTheActiveServerChangedIsNotALoadableQueue() {
        val (queue, outcome) = load("B")
        assertNull(queue)
        assertEquals(ActionResult.FAILED, outcome)
    }
}
