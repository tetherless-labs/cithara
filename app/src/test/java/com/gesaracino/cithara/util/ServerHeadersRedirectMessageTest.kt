package com.gesaracino.cithara.util

import com.gesaracino.cithara.model.ServerContext
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetAddress

/**
 * MEDIA-001b (F-31): the exception of a download that is redirected too often is logged by its
 * caller (`ExternalAudioWriter`), so its message must not hold the download address, which carries
 * the credentials (`t` and `s`, or `p`).
 */
@OptIn(ExperimentalOkHttpApi::class)
class ServerHeadersRedirectMessageTest {
    private val mock = MockWebServer()
    private val secret = "tokenValue0123456789"

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            // Redirects to itself for ever.
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse.Builder().code(302).addHeader("Location", "/loop").build()
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        // Custom headers make the redirects be followed by openConnectionForActiveServer itself.
        ServerHeaders.setTestServer(ServerContext(addresses = listOf("http://127.0.0.1:${mock.port}"), customHeaders = "X-A: 1"))
    }

    @After
    fun tearDown() {
        ServerHeaders.setTestServer(null)
        mock.shutdown()
    }

    @Test
    fun tooManyRedirects_doesNotNameTheAddress() {
        val failure = try {
            ServerHeaders.openConnectionForActiveServer("http://127.0.0.1:${mock.port}/rest/stream?id=song-1&t=$secret&s=salt0123") {}
            null
        } catch (e: IOException) {
            e
        }

        assertNotNull("Harness check: the redirect loop must end in an exception", failure)
        assertEquals("Too many redirects", failure!!.message)
        assertFalse(failure.toString().contains(secret))
        assertFalse(failure.toString().contains("127.0.0.1"))
    }
}
