@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.core.network

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.testutil.network.AppClientHarness
import mockwebserver3.MockWebServer
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException

/**
 * BS-001-011: when no connection to the server can be made, the app counts as offline, at once and without a check. Each
 * failure is met by the client that the app builds.
 */
@RunWith(AndroidJUnit4::class)
class NoConnectionIsOfflineTest {
    @get:Rule
    val app = AppClientHarness()

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun aRefusedConnectionMakesTheAppOffline() {
        app.signIn(app.refusingAddress())
        assertFalse(app.isOffline)

        app.failureOf(app.client(), app.request("getAlbum"))

        assertOffline(FailureCause.CONNECT_REFUSED)
    }

    @Test
    fun aConnectionThatIsNotMadeInTimeMakesTheAppOffline() {
        app.signIn(app.unansweringAddress())
        assertFalse(app.isOffline)

        app.failureOf(app.client { connectTimeout(500, TimeUnit.MILLISECONDS) }, app.request("getAlbum"))

        assertOffline(FailureCause.CONNECT_TIMEOUT)
    }

    @Test
    fun aCertificateTheAppDoesNotTrustMakesTheAppOffline() {
        val secure = MockWebServer()
        secure.useHttps(untrustedCertificate())
        secure.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            app.signIn("https://127.0.0.1:${secure.port}")
            assertFalse(app.isOffline)

            val error = app.failureOf(app.client(), app.request("getAlbum"))

            assertTrue("$error", generateSequence<Throwable>(error) { it.cause }.any { it is SSLException })
            assertOffline(FailureCause.TLS)
        } finally {
            secure.shutdown()
        }
    }

    @Test
    fun aHostNameThatDoesNotResolveMakesTheAppOffline() {
        app.signIn("http://music.invalid")
        assertFalse(app.isOffline)
        // The JDK's resolver refuses this form at once, so no name is looked up outside this machine.
        val client = app.client { dns(Dns { host -> InetAddress.getAllByName("[$host]").toList() }) }

        app.failureOf(client, app.request("getAlbum"))

        assertOffline(FailureCause.HOST_NOT_FOUND)
    }

    private fun assertOffline(cause: FailureCause) {
        assertEquals(cause, app.cause)
        assertEquals(Reachability.UNREACHABLE, app.state)
        assertTrue("the app counts as offline", app.isOffline)
        assertEquals(0, app.pings.get())
    }

    /** A certificate made for this run, which nothing on the phone trusts. */
    private fun untrustedCertificate() = SSLContext.getInstance("TLS").apply {
        val file = File(folder.newFolder(), "untrusted.p12")
        val pass = UUID.randomUUID().toString()
        val keytool = ProcessBuilder(
            File(System.getProperty("java.home")!!, "bin/keytool").path, "-genkeypair", "-alias", "untrusted", "-keyalg", "RSA",
            "-keysize", "2048", "-validity", "2", "-dname", "CN=localhost", "-ext", "SAN=ip:127.0.0.1",
            "-storetype", "PKCS12", "-keystore", file.path, "-storepass", pass, "-keypass", pass,
        ).redirectErrorStream(true).start()
        check(keytool.waitFor(60, TimeUnit.SECONDS) && keytool.exitValue() == 0) { "no certificate" }
        val store = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, pass.toCharArray()) } }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, pass.toCharArray()) }
        init(keys.keyManagers, null, null)
    }.socketFactory
}
