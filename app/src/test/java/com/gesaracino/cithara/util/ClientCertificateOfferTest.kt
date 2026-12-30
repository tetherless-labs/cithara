@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.util

import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.testutil.network.AppClientCertificate
import com.gesaracino.cithara.testutil.network.AppClients
import com.gesaracino.cithara.testutil.network.AppRequests
import com.gesaracino.cithara.testutil.network.LocalWeb
import com.gesaracino.cithara.testutil.network.SyntheticKeyChain
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * BS-004-014 (004-5): the client certificate of the server in use is offered to that server, and another host that asks
 * for a certificate gets none. Real handshakes with local servers that ask for one, through the clients of API requests,
 * covers and songs; the app's key manager chooses. The device's key store is replaced.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33], shadows = [SyntheticKeyChain::class])
@androidx.annotation.OptIn(UnstableApi::class)
class ClientCertificateOfferTest {
    private val certificate = AppClientCertificate()
    private val webs = ArrayList<LocalWeb>()

    @get:Rule
    val subsonic = SubsonicClientRule({ server.url(host = "music.test") })

    private lateinit var server: LocalWeb

    @Before
    fun setUp() {
        certificate.setUp()
        server = web()
        subsonic.signIn()
    }

    @After
    fun tearDown() {
        certificate.restore()
        webs.forEach { it.close() }
    }

    @Test
    fun theServerInUseGetsItsCertificateFromEveryClient() {
        certificate.choose()

        for ((name, client) in clients()) {
            val web = if (name == "API requests") server else web().also { signInAt(it) }
            assertEquals(name, 200, AppClients.get(client, web.url("/rest/ping", host = "music.test")))
            assertTrue("$name: the server in use got no certificate", certificate.offeredWith(web.requests.single()))
        }
    }

    @Test
    fun anotherHostThatAsksForACertificateGetsNone() {
        certificate.choose()

        // Another saved server, a station's server and any other host.
        for (host in listOf("other.test", "radio.test")) {
            for ((name, client) in clients()) {
                val web = web()
                assertEquals("$name at $host", 200, AppClients.get(client, web.url("/x", host = host)))
                assertFalse("$name: a certificate was offered to $host", certificate.offeredWith(web.requests.single()))
            }
        }
        // A radio station and a folder download use the system's connection, with the same factory.
        val station = web()
        AppRequests.onAnotherThread {
            (URL(station.url("/live")).openConnection() as HttpsURLConnection).inputStream.use { it.read() }
        }
        assertFalse("a certificate was offered to a station", certificate.offeredWith(station.requests.single()))
    }

    @Test
    fun noCertificateIsOfferedWhenNoneIsChosen() {
        assertEquals(200, AppClients.get(clients().getValue("API requests"), server.url("/x", host = "music.test")))

        assertFalse("a certificate was offered although none is chosen", certificate.offeredWith(server.requests.single()))
    }

    /** The clients of the app, new for each call, so no connection and no choice is carried over. */
    private fun clients(): Map<String, OkHttpClient> = mapOf(
        "API requests" to AppClients.api(),
        "covers" to AppClients.covers(),
        "songs" to DownloadUtil.buildMediaHttpClient(),
    ).mapValues { it.value.newBuilder().dns(AppClientCertificate.names).build() }

    private fun signInAt(web: LocalWeb) = Preferences.setServer(web.url(host = "music.test"))

    private fun web() = LocalWeb(certificate.tls, askForClientCertificate = true).also { webs += it }
}
