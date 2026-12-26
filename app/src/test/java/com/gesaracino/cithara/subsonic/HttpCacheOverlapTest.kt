package com.gesaracino.cithara.subsonic

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.api.sharing.SharingService
import com.gesaracino.cithara.testutil.subsonic.CachedList
import com.gesaracino.cithara.testutil.subsonic.CachedListDispatcher
import com.gesaracino.cithara.testutil.subsonic.HttpCacheOwner
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.testutil.subsonic.isDeviceOnline
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress

/**
 * One client makes its first request while another writes the answer of a refresh into the HTTP cache. The refreshed
 * list is what is stored afterwards.
 *
 * No timing is involved. The writing client's call is run through the call factory of its Retrofit, which gives the
 * answer as soon as its headers have arrived: the entry is then being written and is not published until the body has
 * been read, which this test does after the other client's request.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class HttpCacheOverlapTest {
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

    @Test
    fun aListThatAPlainReadStoresSurvivesAnotherClientsFirstRequest() = refreshedWhileAnotherClientStarts { service, params ->
        service.getShares(params)
    }

    @Test
    fun aListThatARefreshStoresSurvivesAnotherClientsFirstRequest() = refreshedWhileAnotherClientStarts { service, params ->
        service.getSharesForRefresh(params)
    }

    private fun refreshedWhileAnotherClientStarts(
        read: (SharingService, Map<String, String>) -> retrofit2.Call<com.gesaracino.cithara.subsonic.base.ApiResponse>,
    ) {
        val server = subsonic.client()
        val writer = RetrofitClient(server).retrofit
        val shares = writer.create(SharingService::class.java)
        assertEquals("a", CachedList.SHARES.markOf(shares.getShares(server.params).execute()))

        version = "b"
        writer.callFactory().newCall(read(shares, server.params).request()).execute().use { answer ->
            assertTrue("the refresh came from the server", answer.networkResponse != null)
            // The entry of list b is being written. Another endpoint's client now opens the directory, if it has its own.
            CachedList.MUSIC_FOLDERS.call(server, refresh = false).execute()
            assertTrue(answer.body.string().contains("\"id\":\"b\""))
        }

        HttpCacheOwner.endProcess()
        isDeviceOnline(false)
        val asked = mock.requestCount
        val stored = CachedList.SHARES.call(subsonic.client(), refresh = false).execute()
        assertEquals("the stored list is lost: offline the read has no answer", 200, stored.code())
        assertEquals("b", CachedList.SHARES.markOf(stored))
        assertNull("the cache answered", stored.raw().networkResponse)
        assertEquals("no request", asked, mock.requestCount)
    }
}
