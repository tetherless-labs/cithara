package com.gesaracino.cithara.ui.playback

import androidx.media3.common.Player
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.viewmodel.PullScreensHarness
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.`when`
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner

/**
 * The person's own Play, as the app wires it: with the server marked unreachable it is asked once whether it is back, and
 * the play request follows its answer. A pull asks no such question (`PullIsTheAttemptTest`).
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(RobolectricTestRunner::class)
class PlayRequestAsksTheServerTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = "play-asks-the-server")

    private val server by lazy { PullScreensHarness(mock, subsonic) }

    /** What had been sent to the server each time the player was told to play. */
    private val played = mutableListOf<List<String>>()
    private val player = mock(Player::class.java)

    @Before
    fun setUp() {
        server.setUp()
        `when`(player.isCommandAvailable(anyInt())).thenReturn(true)
        doAnswer { played += server.requests(); null }.`when`(player).play()
    }

    @After
    fun tearDown() {
        server.tearDown()
    }

    @Test
    fun aPlayAsksAServerMarkedUnreachableOnceAndIsSentAfterItsAnswer() {
        server.markServerUnreachable()

        PlayRequest.request(player)
        server.await("the play request is sent") { played.isNotEmpty() }

        assertEquals(listOf(listOf("ping")), played)
        assertEquals(false, NetworkGraph.offlineMode.current())
    }

    @Test
    fun aPlayWithAServerThatIsNotMarkedUnreachableIsSentAtOnce() {
        PlayRequest.request(player)

        assertEquals(listOf(emptyList<String>()), played)
    }
}
