@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.util

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bumptech.glide.Glide
import com.gesaracino.cithara.App
import com.gesaracino.cithara.radiobrowser.RadioBrowserClient
import com.gesaracino.cithara.testutil.network.AppRequests
import com.gesaracino.cithara.testutil.network.LocalTls
import com.gesaracino.cithara.testutil.network.LocalWeb
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import retrofit2.Call
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory

/**
 * BS-004-016 (004-5): a radio station, a station's cover and the station directory get no sign-in data and no custom
 * header of the server in use. Through the app's data source of radio streams, its cover clients and the client of the
 * directory, against local servers; the evidence is what they received.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
@androidx.annotation.OptIn(UnstableApi::class)
class RadioGetsNothingOfTheServerTest {
    private val webs = ArrayList<LocalWeb>()
    private val server = web()

    @get:Rule
    val subsonic = SubsonicClientRule({ server.url() })

    @Before
    fun setUp() {
        resetDownloadUtil()
        Glide.tearDown()
        subsonic.signIn()
        Preferences.setCustomHeaders("Authorization: Basic aGFybmVzczpoYXJuZXNz\nX-Harness: yes")
    }

    @After
    fun tearDown() {
        resetDownloadUtil()
        Glide.tearDown()
        webs.forEach { it.close() }
    }

    @Test
    fun aRadioStreamAndItsRedirectGetNothingOfTheServer() {
        val station = web()
        val mount = web()
        // Another port of the server's host, then another host.
        station.redirect { mount.url("/live/stream", host = "127.0.0.1") }

        val source = DownloadUtil.getUpstreamDataSourceFactoryForRadio(App.getContext()).createDataSource()
        AppRequests.onAnotherThread {
            try {
                source.open(DataSpec(Uri.parse(station.url("/radio/stream"))))
                source.read(ByteArray(64), 0, 64).also { check(it != C.RESULT_END_OF_INPUT) }
            } finally {
                source.close()
            }
        }

        assertNothingOfTheServer("the station", station.requests)
        assertNothingOfTheServer("where the station redirects", mount.requests)
    }

    @Test
    fun aStationCoverGetsNothingOfTheServer() {
        val pictures = web()

        // As a list shows it, and as it is kept for offline use.
        AppRequests.loadCover(pictures.url("/favicon.png"))
        RadioCoverArtDownloader.downloadCoverArt("station-1", pictures.url("/kept.png"))
        val deadline = System.nanoTime() + 20_000_000_000L
        while (pictures.requests.size < 2 && System.nanoTime() < deadline) Thread.sleep(10)

        assertEquals("both covers were asked for", 2, pictures.requests.size)
        assertNothingOfTheServer("a station cover", pictures.requests)
    }

    @Test
    fun theStationDirectoryGetsNothingOfTheServer() {
        val tls = LocalTls()
        val directory = web(tls)
        directory.answer = { MockResponse.Builder().addHeader("Content-Type", "application/json").body("[]").build() }
        val radio = RadioBrowserClient.getInstance()
        val searches: List<Call<*>> = listOf(
            radio.searchByName("jazz"),
            radio.searchByCountryExact("Italy"),
            radio.searchAdvanced("jazz", "Italy", "italian", "jazz"),
            radio.getCountries(),
        )
        // The client of the app, with its interceptors; only the way to the directory ends on this machine.
        val client = clientOf(searches.first()).newBuilder()
            .proxy(Proxy.NO_PROXY)
            .dns(Dns { listOf(InetAddress.getByAddress(it, byteArrayOf(127, 0, 0, 1))) })
            .socketFactory(ToPort(directory.port))
            .sslSocketFactory(tls.clientSockets, tls.serverTrust)
            .hostnameVerifier { _, _ -> true }
            .build()

        for (search in searches) {
            AppRequests.onAnotherThread { client.newCall(search.request()).execute().use { check(it.isSuccessful) } }
        }

        assertEquals("every search reached the directory", searches.size, directory.requests.size)
        assertTrue("it is the directory that was asked", directory.requests.all { it.requestUrl!!.host.endsWith(".api.radio-browser.info") })
        assertNothingOfTheServer("the station directory", directory.requests)
    }

    private fun assertNothingOfTheServer(where: String, requests: List<RecordedRequest>) {
        assertTrue("$where was asked", requests.isNotEmpty())
        for (request in requests) {
            assertNull("$where: a custom header", request.headers["X-Harness"])
            assertNull("$where: an authorization header", request.headers["Authorization"])
            assertNull("$where: a cookie", request.headers["Cookie"])
            for (name in listOf("u", "p", "t", "s", "apiKey")) {
                assertNull("$where: the sign-in parameter $name", request.requestUrl!!.queryParameter(name))
            }
        }
    }

    private fun clientOf(call: Call<*>): OkHttpClient =
        call.javaClass.getDeclaredField("callFactory").apply { isAccessible = true }.get(call) as OkHttpClient

    /** Sockets that connect to [port] of this machine, whatever address they are given. */
    private class ToPort(private val target: Int) : SocketFactory() {
        override fun createSocket(): Socket = object : Socket() {
            override fun connect(endpoint: SocketAddress?, timeout: Int) =
                super.connect(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), target), timeout)
        }

        override fun createSocket(host: String?, port: Int): Socket = throw UnsupportedOperationException()

        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            throw UnsupportedOperationException()

        override fun createSocket(host: InetAddress?, port: Int): Socket = throw UnsupportedOperationException()

        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
            throw UnsupportedOperationException()
    }

    private fun web(tls: LocalTls? = null) = LocalWeb(tls).also { webs += it }

    private fun resetDownloadUtil() {
        fun field(name: String) = DownloadUtil::class.java.getDeclaredField(name).apply { isAccessible = true }
        (field("downloadCache").get(null) as Cache?)?.let { runCatching { it.release() } }
        (field("databaseProvider").get(null) as StandaloneDatabaseProvider?)?.let { runCatching { it.close() } }
        for (name in listOf("dataSourceFactory", "databaseProvider", "downloadDirectory", "downloadCache")) {
            field(name).set(null, null)
        }
    }
}
