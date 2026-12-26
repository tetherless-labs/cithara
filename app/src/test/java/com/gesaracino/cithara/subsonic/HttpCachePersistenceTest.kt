package com.gesaracino.cithara.subsonic

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.testutil.subsonic.CachedList
import com.gesaracino.cithara.testutil.subsonic.CachedListDispatcher
import com.gesaracino.cithara.testutil.subsonic.HttpCacheOwner
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.testutil.subsonic.isDeviceOnline
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress

/**
 * A refreshed list is what every client reads from the HTTP cache at once, and what is still there for the next process.
 * One client stores list a and refreshes it to b; another, which had read before the refresh, reads b without a network;
 * the process ends; a new one reads b without a network. Neither offline read sends a request.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class HttpCachePersistenceTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @Volatile private var version = "a"

    @Before
    fun startServer() {
        mock.dispatcher = CachedListDispatcher { version }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stopServer() = mock.shutdown()

    private fun refreshedListIsKept(list: CachedList) {
        val writer = subsonic.client()
        val reader = subsonic.client()
        assertEquals("a", list.read(writer))
        assertEquals("a", list.read(reader))

        version = "b"
        assertEquals("b", list.read(writer, refresh = true))

        isDeviceOnline(false)
        val asked = mock.requestCount
        assertEquals("another client, at once", "b", list.stored(reader))

        HttpCacheOwner.endProcess()
        assertEquals("the next process", "b", list.stored(subsonic.client()))
        assertEquals("no request", asked, mock.requestCount)
    }

    @Test
    fun podcastChannels() = refreshedListIsKept(CachedList.PODCASTS)

    @Test
    fun newestPodcastEpisodes() = refreshedListIsKept(CachedList.NEWEST_PODCASTS)

    @Test
    fun shares() = refreshedListIsKept(CachedList.SHARES)

    @Test
    fun musicFolders() = refreshedListIsKept(CachedList.MUSIC_FOLDERS)

    @Test
    fun indexes() = refreshedListIsKept(CachedList.INDEXES)

    @Test
    fun musicDirectory() = refreshedListIsKept(CachedList.MUSIC_DIRECTORY)
}
