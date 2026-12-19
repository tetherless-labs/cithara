package com.gesaracino.cithara.subsonic.contract

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.glide.CustomGlideRequest
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.MusicUtil
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * PROTO-002 (SUB-REQ-002, F-22): every request declares API version 1.16.1, the version of the
 * operations Cithara calls (internet radio writes are 1.16.0), and the media URLs the app builds
 * take it from the same place.
 *
 * The version is compared with the one the client reports ([com.gesaracino.cithara.subsonic.Subsonic.getApiVersion],
 * the single constant) everywhere, and with the literal once, in [theDeclaredVersionIs1_16_1].
 *
 * No message holds a request line or a URL: they carry the query with the credentials.
 */
@SpecRequirement("SUB-REQ-002")
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class ProtocolVersionTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @Before
    fun startServer() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }

    private val declared: String get() = subsonic.client().apiVersion.versionString

    @Test
    fun theDeclaredVersionIs1_16_1() {
        assertEquals("1.16.1", declared)
    }

    @Test
    fun anApiRequestCarriesTheDeclaredVersion() {
        mock.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "application/json")
                .body(OK_PING)
                .build()
        )

        subsonic.client().systemClient.ping().execute()

        val request = mock.takeRequest(5, TimeUnit.SECONDS)
        assertNotNull("the client sent no request", request)
        val query = request!!.requestUrl!!
        assertEquals(listOf("rest", "ping"), query.pathSegments)
        assertEquals(listOf(declared), query.queryParameterValues("v"))
    }

    @Test
    fun aLegacyApiRequestCarriesTheDeclaredVersion() {
        mock.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "application/json")
                .body(OK_PING)
                .build()
        )

        subsonic.client(lowSecurity = true).systemClient.ping().execute()

        val query = mock.takeRequest(5, TimeUnit.SECONDS)!!.requestUrl!!
        assertEquals(listOf(declared), query.queryParameterValues("v"))
    }

    @Test
    fun aStreamUrlCarriesTheDeclaredVersion() {
        subsonic.signIn()

        assertVersionOnce(MusicUtil.getStreamUri("song-1"), "stream")
    }

    @Test
    fun aDownloadUrlCarriesTheDeclaredVersion() {
        subsonic.signIn()

        assertVersionOnce(MusicUtil.getDownloadUri("song-1"), "download")
    }

    @Test
    fun aTranscodedDownloadUrlCarriesTheDeclaredVersion() {
        subsonic.signIn()

        assertVersionOnce(MusicUtil.getTranscodedDownloadUri("song-1"), "stream")
    }

    @Test
    fun aCoverUrlCarriesTheDeclaredVersion() {
        subsonic.signIn()

        assertVersionOnce(Uri.parse(CustomGlideRequest.createUrl("cover-1", 300)), "getCoverArt")
    }

    @Test
    fun aLegacyMediaUrlCarriesTheDeclaredVersion() {
        subsonic.signIn(lowSecurity = true)

        assertVersionOnce(MusicUtil.getStreamUri("song-1"), "stream")
        assertVersionOnce(Uri.parse(CustomGlideRequest.createUrl("cover-1", 300)), "getCoverArt")
    }

    private fun assertVersionOnce(uri: Uri, operation: String) {
        assertEquals(listOf("rest", operation), uri.pathSegments)
        assertEquals(listOf(declared), uri.getQueryParameters("v"))
    }

    private companion object {
        const val OK_PING = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""
    }
}
