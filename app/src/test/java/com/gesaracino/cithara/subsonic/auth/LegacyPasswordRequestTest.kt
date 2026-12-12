package com.gesaracino.cithara.subsonic.auth

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.MusicUtil
import com.gesaracino.cithara.util.Preferences
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * AUTH-004 (F-02, F-32): in Legacy sign-in mode the password leaves the app as `p=enc:` followed by
 * the lower-case hex of its UTF-8 bytes, on API calls and in media URLs, and token mode does not
 * change.
 *
 * The test password holds a space, `&`, `#`, `+`, `%`, a letter outside ASCII and an emoji (a test
 * value, not a credential). No assertion message holds the password, its hex or a request line.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
@SpecRequirement("SUB-AUTH-004", "SUB-AUTH-005")
class LegacyPasswordRequestTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, password = PASSWORD, lowSecurity = true)

    @Before
    fun startServer() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }

    private fun ping(lowSecurity: Boolean): RecordedRequest {
        mock.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body(OK_PING).build())
        subsonic.client(lowSecurity).systemClient.ping().execute()
        val request = mock.takeRequest(5, TimeUnit.SECONDS)
        assertNotNull("the client sent no request", request)
        return request!!
    }

    /** [p] is `enc:` and lower-case hex pairs only, and decodes back to [PASSWORD]. */
    private fun assertEncodedPassword(p: String?) {
        assertNotNull("p is not sent", p)
        assertTrue("p is not enc: followed by lower-case hex pairs", Regex("enc:([0-9a-f]{2})*").matches(p!!))
        assertTrue("p does not decode to the password", PASSWORD == String(hexBytes(p.removePrefix("enc:")), Charsets.UTF_8))
    }

    private fun hexBytes(hex: String) =
        ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun assertMediaUrlCarriesEncodedPassword(uri: Uri) {
        assertEquals("a media URL holds p once", 1, uri.getQueryParameters("p").size)
        assertEncodedPassword(uri.getQueryParameter("p"))
        assertFalse("a media URL has no t", uri.queryParameterNames.contains("t"))
        assertFalse("a media URL has no s", uri.queryParameterNames.contains("s"))
        // Nothing of the raw password is left in the query: the hex has no reserved character.
        assertTrue("the query holds a raw character of the password", uri.encodedQuery.orEmpty().none { it in " #+é" || it.code > 0x7e })
    }

    @Test
    fun anApiRequestCarriesTheEncodedPassword() {
        val request = ping(lowSecurity = true)

        RequestAssertions.of(request).operation("ping").passwordCredentials(subsonic.user)
        assertEncodedPassword(request.requestUrl!!.queryParameter("p"))
        // The raw query (what a server log would hold) has the hex form, not the escaped password.
        // OkHttp writes the colon of a query value as %3A, which every server decodes; nothing
        // else in p is escaped.
        val rawQuery = request.requestUrl!!.encodedQuery.orEmpty()
        assertTrue(
            "the raw query does not carry p as enc: plus hex",
            Regex("(^|&)p=enc(:|%3A)[0-9a-f]*(&|$)").containsMatchIn(rawQuery),
        )
    }

    @Test
    fun aMediaUrlCarriesTheEncodedPassword() {
        subsonic.signIn(lowSecurity = true)

        assertMediaUrlCarriesEncodedPassword(MusicUtil.getStreamUri("song-1"))
        assertMediaUrlCarriesEncodedPassword(MusicUtil.getDownloadUri("song-1"))
    }

    @Test
    fun theStoredPasswordStaysWhatTheUserTypedAfterRebuildingTheClientTwice() {
        subsonic.signIn(lowSecurity = true)

        App.refreshSubsonicClient()
        App.refreshSubsonicClient()

        // App.getSubsonicClient() writes the authentication's password back to the preferences.
        assertTrue("the stored password is not the typed one", PASSWORD == Preferences.getPassword())
        assertEncodedPassword(App.getSubsonicClientInstance(false).params["p"])
        val uri = MusicUtil.getStreamUri("song-1")
        assertMediaUrlCarriesEncodedPassword(uri)
        assertEquals("p is encoded more than once", 1, uri.getQueryParameter("p")!!.split("enc:").size - 1)
    }

    @Test
    fun aServerBuiltClientAlsoSendsTheEncodedPasswordOnEveryRebuild() {
        val client = subsonic.client(lowSecurity = true)

        assertEncodedPassword(client.params["p"])
        assertEncodedPassword(client.params["p"]) // reading the parameters does not change them
    }

    @Test
    fun tokenModeIsUnchanged() {
        val request = ping(lowSecurity = false)

        RequestAssertions.of(request).operation("ping").tokenCredentials(subsonic.user, PASSWORD)
        subsonic.signIn(lowSecurity = false)
        val uri = MusicUtil.getStreamUri("song-1")
        assertEquals("a token media URL holds t once", 1, uri.getQueryParameters("t").size)
        assertEquals("a token media URL holds s once", 1, uri.getQueryParameters("s").size)
        assertFalse("a token media URL has no p", uri.queryParameterNames.contains("p"))
    }

    private companion object {
        const val PASSWORD = "p ss&#+%é 🎵"
        const val OK_PING = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""
    }
}
