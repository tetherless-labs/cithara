package com.gesaracino.cithara.ui.server

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * OUX-2.08 on the real call chain (the real client, `SignInNegotiator`, `SystemRepository`, the checker): the status
 * a failed connection becomes names its cause. The original exception must survive the sign-in transport.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class ServerCheckCauseTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, password = "a test password", serverId = "cause-server")

    @Before
    fun startServer() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }

    private fun check(address: String): ServerStatus {
        val answered = CountDownLatch(1)
        var status: ServerStatus? = null
        val server: Server = subsonic.server().copy(address = address)
        SystemServerConnectionChecker().check(server) {
            status = it
            answered.countDown()
        }
        assertTrue("the check did not answer", answered.await(20, TimeUnit.SECONDS))
        return status!!
    }

    @Test
    fun anUnresolvableHostIsHostNotFound() {
        assertEquals(
            ServerStatus.Unreachable(ServerStatus.Unreachable.Reason.HOST_NOT_FOUND),
            check("http://cithara-no-such-host.invalid:4533/"),
        )
    }

    @Test
    fun aClosedPortIsRefused() {
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        assertEquals(
            ServerStatus.Unreachable(ServerStatus.Unreachable.Reason.REFUSED),
            check("http://127.0.0.1:$port/"),
        )
    }

    @Test
    fun httpsAgainstAPlainHttpServerIsACertificateFailure() {
        // Like a Go or Node server that gets a TLS hello on a plain port: it answers with a plain 400 and closes.
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { plain ->
            val thread = Thread {
                runCatching {
                    plain.accept().use { socket ->
                        socket.getInputStream().read(ByteArray(512))
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            flush()
                        }
                    }
                }
            }.also { it.isDaemon = true; it.start() }
            val status = check("https://127.0.0.1:${plain.localPort}/")
            thread.join(5000)
            assertEquals(status.toString(), ServerStatus.CertificateRefused, status)
        }
    }
}
