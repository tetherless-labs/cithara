package com.gesaracino.cithara.subsonic.media

import com.gesaracino.cithara.subsonic.auth.PasswordEncoding
import com.gesaracino.cithara.subsonic.media.MediaUrlFactory.Transcoding
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * ARCH-001: [MediaUrlFactory] builds the media URL text from the values it is given, on the plain
 * JVM. One case per builder and mode, with the whole string compared (parameter order included:
 * stored download URLs are reused verbatim). The values are placeholders; the end-to-end strings
 * through the real client are pinned by [MediaUrlCharacterisationTest].
 *
 * MEDIA-001: every value is percent-encoded; the cases at the end build URLs with a password and
 * ids full of reserved characters, parse them back and send them to a MockWebServer. The test
 * password is a test value, not a credential; no message holds a URL.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
class MediaUrlFactoryTest {

    private val mock = MockWebServer()

    @Before
    fun startServer() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }


    private val tokenAuth = mapOf(
        "u" to "listener",
        "s" to "salt-value",
        "t" to "token-value",
        "v" to "1.16.1",
        "c" to "Cithara",
        "f" to "json",
    )

    private val legacyAuth = mapOf(
        "u" to "listener",
        "p" to "legacy-value",
        "v" to "1.16.1",
        "c" to "Cithara",
        "f" to "json",
    )

    private val base = "http://music.example.test:4533/rest/"
    private val tokenPrefix = "u=listener&s=salt-value&t=token-value&v=1.16.1&c=Cithara"
    private val legacyPrefix = "u=listener&p=legacy-value&v=1.16.1&c=Cithara"

    private fun token() = MediaUrlFactory(base, tokenAuth)
    private fun legacy() = MediaUrlFactory(base, legacyAuth)

    // --- stream ---

    @Test
    fun streamRawSendsBitrateZeroAndRawFormat() {
        assertEquals(
            "${base}stream?$tokenPrefix&maxBitRate=0&format=raw&id=song-1",
            token().stream("song-1", 0, Transcoding("0", "raw"))
        )
    }

    @Test
    fun streamTranscodedSendsItsBitrateAndFormat() {
        assertEquals(
            "${base}stream?$tokenPrefix&maxBitRate=128&format=opus&id=song-1",
            token().stream("song-1", 0, Transcoding("128", "opus"))
        )
    }

    @Test
    fun streamWhenTheServerDecidesSendsNeitherBitrateNorFormat() {
        assertEquals(
            "${base}stream?$tokenPrefix&id=song-1",
            token().stream("song-1", 0, null)
        )
    }

    @Test
    fun streamTimeOffsetComesBeforeTheId() {
        assertEquals(
            "${base}stream?$tokenPrefix&maxBitRate=128&format=opus&timeOffset=90&id=song-1",
            token().stream("song-1", 90, Transcoding("128", "opus"))
        )
    }

    @Test
    fun streamTimeOffsetAloneWhenTheServerDecides() {
        assertEquals(
            "${base}stream?$tokenPrefix&timeOffset=45&id=song-1",
            token().stream("song-1", 45, null)
        )
    }

    @Test
    fun streamWithAZeroOrNegativeOffsetSendsNoOffset() {
        val expected = "${base}stream?$tokenPrefix&maxBitRate=0&format=raw&id=song-1"
        assertEquals(expected, token().stream("song-1", 0, Transcoding("0", "raw")))
        assertEquals(expected, token().stream("song-1", -5, Transcoding("0", "raw")))
    }

    @Test
    fun streamInLegacyModeSendsThePasswordOnly() {
        assertEquals(
            "${base}stream?$legacyPrefix&maxBitRate=96&format=mp3&id=song-1",
            legacy().stream("song-1", 0, Transcoding("96", "mp3"))
        )
    }

    @Test
    fun theIdIsPercentEncoded() {
        // MEDIA-001: it was appended as given (`&id=a b/c`).
        assertEquals(
            "${base}stream?$tokenPrefix&id=a%20b%2Fc",
            token().stream("a b/c", 0, null)
        )
    }

    // --- rewriting a stream URL (queued item after a network change) ---

    @Test
    fun rewritingMovesTheTranscodingAfterTheId() {
        val queued = token().stream("song-1", 0, Transcoding("0", "raw"))

        assertEquals(
            "${base}stream?$tokenPrefix&id=song-1&maxBitRate=96&format=opus",
            MediaUrlFactory.withTranscoding(queued, Transcoding("96", "opus"))
        )
    }

    @Test
    fun rewritingTwiceKeepsOneBitrateAndOneFormat() {
        val once = MediaUrlFactory.withTranscoding(
            token().stream("song-1", 0, Transcoding("128", "opus")), Transcoding("128", "opus")
        )

        assertEquals(
            "${base}stream?$tokenPrefix&id=song-1&maxBitRate=128&format=opus",
            MediaUrlFactory.withTranscoding(once, Transcoding("128", "opus"))
        )
    }

    @Test
    fun rewritingWhenTheServerDecidesLeavesNeither() {
        val queued = token().stream("song-1", 0, Transcoding("128", "opus"))

        assertEquals(
            "${base}stream?$tokenPrefix&id=song-1",
            MediaUrlFactory.withTranscoding(queued, null)
        )
    }

    @Test
    fun rewritingRemovesTheParametersWhereverTheySit() {
        assertEquals(
            "${base}stream?$tokenPrefix&timeOffset=7&id=song-1&maxBitRate=64&format=aac",
            MediaUrlFactory.withTranscoding(
                "${base}stream?$tokenPrefix&maxBitRate=320&format=flac&timeOffset=7&id=song-1&maxBitRate=1&format=mp3",
                Transcoding("64", "aac")
            )
        )
    }

    // --- download ---

    @Test
    fun downloadUsesTheDownloadOperationWithNoTranscodingParameters() {
        assertEquals("${base}download?$tokenPrefix&id=song-1", token().download("song-1"))
        assertEquals("${base}download?$legacyPrefix&id=song-1", legacy().download("song-1"))
    }

    // --- transcoded download ---

    @Test
    fun transcodedDownloadSendsItsBitrateAndFormat() {
        assertEquals(
            "${base}stream?$tokenPrefix&maxBitRate=96&format=opus&id=song-1",
            token().transcodedDownload("song-1", Transcoding("96", "opus"))
        )
    }

    @Test
    fun transcodedDownloadRawSendsBitrateZero() {
        assertEquals(
            "${base}stream?$tokenPrefix&maxBitRate=0&format=raw&id=song-1",
            token().transcodedDownload("song-1", Transcoding("0", "raw"))
        )
    }

    @Test
    fun transcodedDownloadWhenTheServerDecidesSendsNeitherBitrateNorFormat() {
        assertEquals(
            "${base}stream?$tokenPrefix&id=song-1",
            token().transcodedDownload("song-1", null)
        )
    }

    @Test
    fun transcodedDownloadInLegacyMode() {
        assertEquals(
            "${base}stream?$legacyPrefix&maxBitRate=128&format=mp3&id=song-1",
            legacy().transcodedDownload("song-1", Transcoding("128", "mp3"))
        )
    }

    // --- cover art ---

    @Test
    fun coverWithASizeSendsItBeforeTheId() {
        assertEquals(
            "${base}getCoverArt?$tokenPrefix&size=300&id=cover-1",
            token().cover("cover-1", 300)
        )
    }

    @Test
    fun coverWithoutASizeSendsNoSize() {
        assertEquals(
            "${base}getCoverArt?$tokenPrefix&id=cover-1",
            token().cover("cover-1", -1)
        )
    }

    @Test
    fun coverInLegacyMode() {
        assertEquals(
            "${base}getCoverArt?$legacyPrefix&size=600&id=cover-1",
            legacy().cover("cover-1", 600)
        )
    }

    // --- address and parameters ---

    @Test
    fun aLocalAddressIsUsedAsGiven() {
        val local = MediaUrlFactory("http://192.0.2.10:4533/rest/", tokenAuth)

        assertEquals(
            "http://192.0.2.10:4533/rest/stream?$tokenPrefix&maxBitRate=128&format=opus&id=song-1",
            local.stream("song-1", 0, Transcoding("128", "opus"))
        )
        assertEquals("http://192.0.2.10:4533/rest/download?$tokenPrefix&id=song-1", local.download("song-1"))
        assertEquals(
            "http://192.0.2.10:4533/rest/stream?$tokenPrefix&maxBitRate=64&format=mp3&id=song-1",
            local.transcodedDownload("song-1", Transcoding("64", "mp3"))
        )
        assertEquals(
            "http://192.0.2.10:4533/rest/getCoverArt?$tokenPrefix&size=300&id=cover-1",
            local.cover("cover-1", 300)
        )
    }

    @Test
    fun everyCommonParameterIsPercentEncoded() {
        // MEDIA-001: only `u` was encoded (form style, a space as `+`); the others were appended as given.
        val factory = MediaUrlFactory(base, mapOf("u" to "a b&c", "s" to "x y", "v" to "1.16.1", "c" to "Cithara"))

        assertEquals(
            "${base}download?u=a%20b%26c&s=x%20y&v=1.16.1&c=Cithara&id=song-1",
            factory.download("song-1")
        )
    }

    @Test
    fun theCommonParametersComeInTheFixedOrderWhateverTheMapOrder() {
        val shuffled = linkedMapOf(
            "c" to "Cithara", "t" to "token-value", "v" to "1.16.1", "f" to "json", "s" to "salt-value", "u" to "listener",
        )

        assertEquals(
            "${base}download?$tokenPrefix&id=song-1",
            MediaUrlFactory(base, shuffled).download("song-1")
        )
    }

    @Test
    fun aMissingOrNullParameterIsLeftOut() {
        val factory = MediaUrlFactory(base, mapOf("u" to "listener", "p" to null, "v" to "1.16.1"))

        assertEquals("${base}download?u=listener&v=1.16.1&id=song-1", factory.download("song-1"))
    }

    @Test
    fun withoutAUserTheNextParameterStartsWithAnAmpersand() {
        // Today's behaviour, kept as it is: the query mark is written with `u` only.
        val factory = MediaUrlFactory(base, mapOf("v" to "1.16.1", "c" to "Cithara"))

        assertEquals("${base}download&v=1.16.1&c=Cithara&id=song-1", factory.download("song-1"))
    }

    // --- MEDIA-001: every value is percent-encoded ---

    // A test value: `&`, `#`, `+`, `%41` (looks like an escape), a space and a letter outside ASCII.
    private val reservedPassword = "a&b#c+d%41 è"
    private val reservedIds = listOf("x&y", "a b", "dc-1:2", "al-1_ab12")

    private fun legacyWithReservedPassword() = MediaUrlFactory(
        "http://music.example.test:4533/rest/",
        mapOf(
            "u" to "listener",
            "p" to PasswordEncoding.hex(reservedPassword),
            "v" to "1.16.1",
            "c" to "Cithara",
            "f" to "json",
        )
    )

    /** Every URL the factory can build for [id], by builder name. */
    private fun everyUrl(factory: MediaUrlFactory, id: String) = mapOf(
        "stream" to factory.stream(id, 90, Transcoding("128", "opus")),
        "stream, server decides" to factory.stream(id, 0, null),
        "download" to factory.download(id),
        "transcodedDownload" to factory.transcodedDownload(id, Transcoding("96", "mp3")),
        "cover" to factory.cover(id, 300),
        "cover, no size" to factory.cover(id, -1),
    )

    @Test
    fun theLegacyPasswordIsSentAsEncAndItsHexAndNotEncodedTwice() {
        val url = legacyWithReservedPassword().download("song-1").toHttpUrl()
        val hex = PasswordEncoding.hex(reservedPassword)

        // The hex form has no reserved character: the only escape in p is the colon.
        assertEquals("p=enc%3A${hex.removePrefix("enc:")}", url.encodedQuery!!.split('&').first { it.startsWith("p=") })
        assertEquals(hex, url.queryParameter("p"))
        assertTrue("p is not enc: and lower-case hex pairs", Regex("enc:([0-9a-f]{2})*").matches(url.queryParameter("p")!!))
        // The reserved characters of the password itself are nowhere in the text.
        val text = url.toString()
        assertTrue("a raw character of the password reached the URL", listOf("&b", "#c", "+d", "%41", " ", "è").none { text.contains(it) })
    }

    @Test
    fun aPlainValueWithReservedCharactersInPIsEncodedToo() {
        // The factory does not know what a value is: whatever it is given reaches the server as given.
        val factory = MediaUrlFactory(base, mapOf("u" to "listener", "p" to reservedPassword, "v" to "1.16.1", "c" to "Cithara"))

        val url = factory.download("song-1")

        assertEquals("${base}download?u=listener&p=a%26b%23c%2Bd%2541%20%C3%A8&v=1.16.1&c=Cithara&id=song-1", url)
        assertEquals(reservedPassword, url.toHttpUrl().queryParameter("p"))
    }

    @Test
    fun theReservedIdsHaveTheirExactEncoding() {
        assertEquals("${base}download?$legacyPrefix&id=x%26y", legacy().download("x&y"))
        assertEquals("${base}download?$legacyPrefix&id=a%20b", legacy().download("a b"))
        assertEquals("${base}download?$legacyPrefix&id=dc-1%3A2", legacy().download("dc-1:2"))
        assertEquals("${base}download?$legacyPrefix&id=al-1_ab12", legacy().download("al-1_ab12"))
    }

    @Test
    fun everyValueSurvivesAParseInEveryBuilderAndEveryMode() {
        for (factory in listOf(token(), legacy(), legacyWithReservedPassword())) {
            for (id in reservedIds) {
                for ((builder, text) in everyUrl(factory, id)) {
                    val url = text.toHttpUrl()
                    assertEquals("$builder: the id changed", id, url.queryParameter("id"))
                    assertEquals("$builder: u changed", "listener", url.queryParameter("u"))
                    assertEquals("$builder: v is missing or changed", "1.16.1", url.queryParameter("v"))
                    assertEquals("$builder: c is missing or changed", "Cithara", url.queryParameter("c"))
                    for (name in listOf("id", "u", "v", "c")) {
                        assertEquals("$builder: $name is not sent once", 1, url.queryParameterValues(name).size)
                    }
                }
            }
        }
    }

    @Test
    fun theTranscodingAndSeekValuesSurviveAParse() {
        val url = legacy().stream("x&y", 90, Transcoding("128", "opus")).toHttpUrl()

        assertEquals("128", url.queryParameter("maxBitRate"))
        assertEquals("opus", url.queryParameter("format"))
        assertEquals("90", url.queryParameter("timeOffset"))
        assertEquals("x&y", url.queryParameter("id"))
    }

    @Test
    fun theCoverSizeSurvivesAParseAndAnIdWithReservedCharactersStaysOneParameter() {
        val url = token().cover("x&y=z#w", 300).toHttpUrl()

        assertEquals("300", url.queryParameter("size"))
        assertEquals("x&y=z#w", url.queryParameter("id"))
        assertEquals(setOf("u", "s", "t", "v", "c", "size", "id"), url.queryParameterNames)
    }

    @Test
    fun aNonAsciiClientNameAndUserSurviveAParse() {
        val factory = MediaUrlFactory(base, mapOf("u" to "ünï cödé", "v" to "1.16.1", "c" to "Cithara & Co"))

        val url = factory.download("song-1").toHttpUrl()

        assertEquals("ünï cödé", url.queryParameter("u"))
        assertEquals("Cithara & Co", url.queryParameter("c"))
        assertEquals("1.16.1", url.queryParameter("v"))
    }

    @Test
    fun onlyTheUnreservedCharactersAreLeftAlone() {
        assertEquals("AZaz09-._~", MediaUrlFactory.encode("AZaz09-._~"))
        assertEquals("%20%2B%26%23%25%3D%3A%2F%3F%2A%27%28%29", MediaUrlFactory.encode(" +&#%=:/?*'()"))
        assertEquals("%C3%A8", MediaUrlFactory.encode("è"))
        assertEquals("%F0%9F%8E%B5", MediaUrlFactory.encode("🎵"))
        assertEquals("", MediaUrlFactory.encode(""))
    }

    @Test
    fun aNullIdIsWrittenAsTheTextNullAsItAlwaysWas() {
        assertEquals("${base}download?$tokenPrefix&id=null", token().download(null))
    }

    // --- MEDIA-001: rewriting reads and writes parameters ---

    @Test
    fun rewritingKeepsTheEncodedIdAndCredentialsAsTheyAre() {
        val queued = legacyWithReservedPassword().stream("x&y", 0, Transcoding("0", "raw"))

        val rewritten = MediaUrlFactory.withTranscoding(queued, Transcoding("96", "opus"))

        assertEquals(queued.replace("&maxBitRate=0&format=raw", "") + "&maxBitRate=96&format=opus", rewritten)
        val url = rewritten.toHttpUrl()
        assertEquals("x&y", url.queryParameter("id"))
        assertEquals(PasswordEncoding.hex(reservedPassword), url.queryParameter("p"))
        assertEquals(listOf("96"), url.queryParameterValues("maxBitRate"))
        assertEquals(listOf("opus"), url.queryParameterValues("format"))
    }

    @Test
    fun rewritingDoesNotTakeTheTextInsideAValueForAParameter() {
        // An id that spells a transcoding parameter is one value: it is escaped, so it is not a pair.
        val queued = token().stream("1&format=flac&maxBitRate=9", 0, Transcoding("0", "raw"))

        val rewritten = MediaUrlFactory.withTranscoding(queued, Transcoding("64", "aac"))

        assertEquals("1&format=flac&maxBitRate=9", rewritten.toHttpUrl().queryParameter("id"))
        assertEquals(listOf("64"), rewritten.toHttpUrl().queryParameterValues("maxBitRate"))
        assertEquals(listOf("aac"), rewritten.toHttpUrl().queryParameterValues("format"))
    }

    @Test
    fun rewritingRemovesAFirstOrEncodedTranscodingParameterToo() {
        assertEquals(
            "${base}stream?id=song-1&maxBitRate=64&format=aac",
            MediaUrlFactory.withTranscoding("${base}stream?format=flac&id=song-1&max%42itRate=9", Transcoding("64", "aac"))
        )
    }

    @Test
    fun rewritingAUrlWithNoQueryGivesItOne() {
        assertEquals(
            "http://radio.example.test/live?maxBitRate=64&format=aac",
            MediaUrlFactory.withTranscoding("http://radio.example.test/live", Transcoding("64", "aac"))
        )
        assertEquals(
            "http://radio.example.test/live",
            MediaUrlFactory.withTranscoding("http://radio.example.test/live", null)
        )
    }

    @Test
    fun rewritingAStoredAddressInTheOldFormKeepsItsParametersVerbatim() {
        // A URL built before MEDIA-001: raw id, raw colon in p, `+` for a space in u.
        val old = "${base}stream?u=a+b&p=enc:6162&v=1.16.1&c=Cithara&maxBitRate=0&format=raw&id=a b/c"

        assertEquals(
            "${base}stream?u=a+b&p=enc:6162&v=1.16.1&c=Cithara&id=a b/c&maxBitRate=64&format=aac",
            MediaUrlFactory.withTranscoding(old, Transcoding("64", "aac"))
        )
    }

    // --- MEDIA-001: what a server receives ---

    @Test
    fun aRequestCapturedByAServerHasTheDecodedValues() {
        val factory = MediaUrlFactory(
            mock.url("/rest/").toString(),
            mapOf(
                "u" to "listener",
                "p" to PasswordEncoding.hex(reservedPassword),
                "v" to "1.16.1",
                "c" to "Cithara & Co",
            )
        )
        val client = OkHttpClient()

        for (id in reservedIds) {
            mock.enqueue(MockResponse.Builder().body("audio").build())
            client.newCall(Request.Builder().url(factory.stream(id, 30, Transcoding("128", "opus")).toHttpUrl()).build())
                .execute().close()
            val recorded = mock.takeRequest(5, TimeUnit.SECONDS)
            assertNotNull("the server received no request", recorded)

            val seen = recorded!!.requestUrl!!
            assertEquals("/rest/stream", seen.encodedPath)
            assertEquals("u", "listener", seen.queryParameter("u"))
            assertEquals("p", PasswordEncoding.hex(reservedPassword), seen.queryParameter("p"))
            assertEquals("v", "1.16.1", seen.queryParameter("v"))
            assertEquals("c", "Cithara & Co", seen.queryParameter("c"))
            assertEquals("maxBitRate", "128", seen.queryParameter("maxBitRate"))
            assertEquals("format", "opus", seen.queryParameter("format"))
            assertEquals("timeOffset", "30", seen.queryParameter("timeOffset"))
            assertEquals("id", id, seen.queryParameter("id"))
            // Eight parameters, each one value: no reserved character of a value split the query.
            assertEquals(8, seen.encodedQuery!!.split('&').size)
            assertEquals(8, seen.querySize)
        }
    }

    /** P3-D-03: a queued request carries the token it was built with; a re-send gives it the pair of the session now. */
    @Test
    fun aStoredAddressGetsTheCredentialsOfTheSessionNowAndKeepsTheRest() {
        val stored = "https://music.example.test/rest/stream?u=listener&s=old-salt&t=old-token&v=1.16.1&c=Cithara&maxBitRate=128&format=opus&id=song%7C1"
        val now = mapOf("u" to "listener", "s" to "new-salt", "t" to "new-token", "v" to "9", "c" to "Other")

        val fresh = MediaUrlFactory.withCredentials(stored, now)

        assertEquals(
            "https://music.example.test/rest/stream?u=listener&s=new-salt&t=new-token&v=1.16.1&c=Cithara&maxBitRate=128&format=opus&id=song%7C1",
            fresh,
        )
    }

    @Test
    fun aLegacyPasswordReplacesAToken() {
        val stored = "https://music.example.test/rest/download?u=listener&s=old-salt&t=old-token&v=1.16.1&c=Cithara&id=9"

        val fresh = MediaUrlFactory.withCredentials(stored, mapOf("u" to "listener", "p" to "enc:6162"))

        assertEquals("https://music.example.test/rest/download?u=listener&p=enc%3A6162&v=1.16.1&c=Cithara&id=9", fresh)
    }

    @Test
    fun aSessionWithNoSecretLeavesTheStoredAddressAsItIs() {
        val stored = "https://music.example.test/rest/download?u=listener&s=old-salt&t=old-token&id=9"

        assertEquals(stored, MediaUrlFactory.withCredentials(stored, mapOf("u" to "listener", "v" to "1.16.1")))
    }
}
