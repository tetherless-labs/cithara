package com.gesaracino.cithara.testutil.subsonic

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.net.InetAddress
import java.security.MessageDigest
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import java.util.logging.Level
import java.util.logging.Logger

/**
 * TEST-003: the fixture loader, the dispatcher that replays fixtures, the request assertions, and
 * a replay through Cithara's real client. The connectivity and cache set-up is the one of
 * `ClientSpikeTest`; TEST-002's `SubsonicClientRule` will replace it.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class FixtureLoaderTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val mock = MockWebServer()
    private val http = OkHttpClient()

    // Held by a field: java.util.logging keeps loggers weakly. Switched off so that the saved test
    // report never holds a request line with its query (see ClientSpikeTest).
    private val okHttpLog = Logger.getLogger(OkHttpClient::class.java.name)
    private var okHttpLogLevel: Level? = null

    @Before
    fun setUp() {
        okHttpLogLevel = okHttpLog.level
        okHttpLog.level = Level.OFF
        connectOnline()
        emptyCache()
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun tearDown() {
        mock.shutdown()
        emptyCache()
        okHttpLog.level = okHttpLogLevel
    }

    private fun connectOnline() {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
    }

    private fun emptyCache() {
        App.getContext().cacheDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    // --- Loader ---------------------------------------------------------------------------

    @Test
    fun load_validFixture_readsEveryField() {
        val fixture = FixtureLoader.load("spec-dfbfccf/ping/ok.json")

        assertEquals(1, fixture.formatVersion)
        assertEquals("spec-dfbfccf/ping/ok", fixture.id)
        with(fixture.metadata) {
            assertEquals("spec", server)
            assertEquals("dfbfccf", serverVersion)
            assertEquals("n/a", imageDigest)
            assertEquals("ping", operation)
            assertEquals("ok", scenario)
            assertEquals(LocalDate.of(2026, 11, 25), recordedAt)
            assertTrue(expected.isNotBlank())
            assertTrue(specRef.startsWith("Endpoints/ping.md"))
            assertEquals(Fixture.Source.SPECIFICATION_EXAMPLE, source)
        }
        assertEquals("GET", fixture.request.method)
        assertEquals("/rest/ping", fixture.request.path)
        assertEquals(listOf("{{u}}"), fixture.request.query["u"])
        assertEquals(listOf("{{t}}"), fixture.request.query["t"])
        assertEquals(200, fixture.response.status)
        assertTrue(fixture.response.headers.contains("Content-Type" to "application/json"))
        assertTrue(fixture.response.body.utf8().startsWith("""{"subsonic-response":{"status":"ok""""))
    }

    @Test
    fun load_byParts_readsTheSameFixture() {
        assertEquals(
            FixtureLoader.load("spec-dfbfccf/ping/ok.json"),
            FixtureLoader.load("spec", "dfbfccf", "ping", "ok"),
        )
    }

    @Test
    fun load_fixtureWithoutMetadata_failsWithAClearMessage() {
        val e = assertRejected { FixtureLoader.load("loader-test-0/ping/no-metadata.json") }

        assertTrue(e.message!!, e.message!!.contains("subsonic/loader-test-0/ping/no-metadata.json"))
        assertTrue(e.message!!, e.message!!.contains("has no metadata"))
    }

    @Test
    fun load_missingFile_failsNamingTheResource() {
        val e = assertRejected { FixtureLoader.load("spec-dfbfccf/ping/nope.json") }

        assertTrue(e.message!!, e.message!!.contains("not found on the test classpath"))
    }

    @Test
    fun load_pathOutsideTheTree_isRejected() {
        assertRejected { FixtureLoader.load("../ping/ok.json") }
        assertRejected { FixtureLoader.load("/spec-dfbfccf/ping/ok.json") }
    }

    @Test
    fun load_fixtureFiledUnderTheWrongName_isRejected() {
        val loader = object : ClassLoader(null) {
            override fun getResourceAsStream(name: String) =
                if (name == "subsonic/navidrome-0.64.2/ping/ok.json") validJson().byteInputStream() else null
        }

        val e = assertRejected { FixtureLoader.load("navidrome-0.64.2/ping/ok.json", loader) }

        assertTrue(e.message!!, e.message!!.contains("spec-dfbfccf/ping/ok.json"))
    }

    @Test
    fun parse_eachMetadataFieldIsRequired_andNamedInTheMessage() {
        for (field in listOf("server", "serverVersion", "imageDigest", "operation", "scenario", "recordedAt", "expected", "specRef", "source")) {
            val e = assertRejected { FixtureLoader.parse(validJson { it.metadata().remove(field) }) }
            assertTrue("$field: ${e.message}", e.message!!.contains(field))
        }
    }

    @Test
    fun parse_blankMetadataField_isRejected() {
        val e = assertRejected { FixtureLoader.parse(validJson { it.metadata().addProperty("expected", "  ") }) }

        assertTrue(e.message!!, e.message!!.contains("expected"))
    }

    @Test
    fun parse_allMissingFieldsAreListedTogether() {
        val e = assertRejected {
            FixtureLoader.parse(validJson {
                it.metadata().remove("expected")
                it.metadata().remove("specRef")
            })
        }

        assertTrue(e.message!!, e.message!!.contains("expected, specRef"))
    }

    @Test
    fun parse_unknownSource_isRejected() {
        val e = assertRejected { FixtureLoader.parse(validJson { it.metadata().addProperty("source", "guessed") }) }

        assertTrue(e.message!!, e.message!!.contains("metadata.source"))
    }

    @Test
    fun parse_recordedFixture_needsAnImageDigest() {
        val recorded = { digest: String ->
            validJson {
                it.metadata().addProperty("source", "recorded")
                it.metadata().addProperty("imageDigest", digest)
            }
        }

        assertRejected { FixtureLoader.parse(recorded("n/a")) }
        assertEquals(Fixture.Source.RECORDED, FixtureLoader.parse(recorded("sha256:" + "ab".repeat(32))).metadata.source)
    }

    @Test
    fun parse_badDate_unknownKey_andWrongFormatVersion_areRejected() {
        assertRejected { FixtureLoader.parse(validJson { it.metadata().addProperty("recordedAt", "yesterday") }) }
        assertRejected { FixtureLoader.parse(validJson { it.addProperty("extra", 1) }) }
        assertRejected { FixtureLoader.parse(validJson { it.metadata().addProperty("specref", "x") }) }
        assertRejected { FixtureLoader.parse(validJson { it.addProperty("formatVersion", 2) }) }
        assertRejected { FixtureLoader.parse(validJson { it.remove("formatVersion") }) }
        assertRejected { FixtureLoader.parse("not json") }
        assertRejected { FixtureLoader.parse("[]") }
    }

    @Test
    fun parse_credentialValueInTheRequest_isRejectedWithoutPrintingIt() {
        val secret = "plain-secret-value"
        for (where in listOf("query", "form")) {
            for (name in listOf("u", "p", "t", "s", "apiKey")) {
                val e = assertRejected {
                    FixtureLoader.parse(validJson {
                        val request = it.getAsJsonObject("request")
                        request.addProperty("method", "POST")
                        request.add(where, JsonObject().apply { addProperty(name, secret) })
                    })
                }
                assertTrue("$where.$name: ${e.message}", e.message!!.contains("request.$where.$name"))
                assertTrue(e.message!!, e.message!!.contains("{{$name}}"))
                assertFalse("the message prints the value", e.message!!.contains(secret))
            }
        }
    }

    @Test
    fun parse_credentialNameIsMatchedIgnoringCase_andOnePlainValueAmongPlaceholdersIsRejected() {
        assertRejected {
            FixtureLoader.parse(validJson { it.getAsJsonObject("request").getAsJsonObject("query").addProperty("APIKEY", "x") })
        }
        assertRejected {
            FixtureLoader.parse(validJson {
                it.getAsJsonObject("request").getAsJsonObject("query")
                    .add("t", com.google.gson.JsonArray().apply { add("{{t}}"); add("x") })
            })
        }
    }

    @Test
    fun parse_credentialResponseHeader_mustBeAPlaceholder() {
        val withHeader = { value: String ->
            validJson { it.getAsJsonObject("response").getAsJsonObject("headers").addProperty("Set-Cookie", value) }
        }

        val e = assertRejected { FixtureLoader.parse(withHeader("session=abc")) }

        assertFalse(e.message!!, e.message!!.contains("abc"))
        assertEquals(1, FixtureLoader.parse(withHeader("{{Set-Cookie}}")).response.headers.count { it.first == "Set-Cookie" })
    }

    @Test
    fun parse_repeatedAndNumericParameters_keepTheirOrder() {
        val fixture = FixtureLoader.parse(validJson {
            val query = it.getAsJsonObject("request").getAsJsonObject("query")
            query.addProperty("size", 20)
            query.add("songId", com.google.gson.JsonArray().apply { add("a"); add("b") })
        })

        assertEquals(listOf("20"), fixture.request.query["size"])
        assertEquals(listOf("a", "b"), fixture.request.query["songId"])
    }

    @Test
    fun load_bodyFile_isResolvedRelativeToTheFixture() {
        val fixture = FixtureLoader.load("loader-test-0/ping/body-file.json")

        assertTrue(fixture.response.body.utf8().contains("Wrong username or password"))
        assertEquals("/rest/ping.view", fixture.request.path)
    }

    @Test
    fun parse_bodyFile_missingOrEscaping_isRejected() {
        val withFile = { name: String -> validJson { it.getAsJsonObject("response").apply { remove("body"); addProperty("bodyFile", name) } } }

        assertRejected { FixtureLoader.parse(withFile("absent.json")) }
        assertRejected { FixtureLoader.parse(withFile("../secret.json")) { "x".toByteArray() } }
        assertRejected { FixtureLoader.parse(withFile("/etc/passwd")) { "x".toByteArray() } }
        assertEquals("x", FixtureLoader.parse(withFile("a/b.json")) { "x".toByteArray() }.response.body.utf8())
    }

    @Test
    fun parse_onlyOneOfBodyBodyFileAndBinary() {
        assertRejected {
            FixtureLoader.parse(validJson { it.getAsJsonObject("response").addProperty("bodyFile", "x.json") }) { "x".toByteArray() }
        }
        val binary = FixtureLoader.parse(validJson {
            it.getAsJsonObject("response").apply {
                remove("body")
                add("binary", JsonObject().apply {
                    addProperty("firstBytesHex", "ffd8ffe0")
                    addProperty("sha256", "0".repeat(64))
                    addProperty("length", 4096)
                })
            }
        })
        assertEquals("ffd8ffe0", binary.response.binary!!.firstBytes.hex())
        assertEquals(4096L, binary.response.binary!!.length)
    }

    // --- Dispatcher -----------------------------------------------------------------------

    @Test
    fun dispatch_byOperation_withAndWithoutViewSuffix() {
        val dispatcher = FixtureDispatcher().add("spec", "dfbfccf", "ping", "ok")
        mock.dispatcher = dispatcher

        val plain = get("/rest/ping?v=1")
        val view = get("/rest/ping.view?v=1")

        assertEquals(200, plain.code)
        assertEquals(200, view.code)
        assertTrue(plain.body.contains(""""status":"ok""""))
        assertEquals(listOf("spec-dfbfccf/ping/ok", "spec-dfbfccf/ping/ok"), dispatcher.served)
        assertTrue(dispatcher.unmatched.isEmpty())
        assertTrue(dispatcher.neverServed.isEmpty())
    }

    @Test
    fun dispatch_byScenario_servesTheSelectedOne() {
        val ok = FixtureLoader.load("spec", "dfbfccf", "ping", "ok")
        val body = FixtureLoader.load("loader-test-0/ping/body-file.json")
        val dispatcher = FixtureDispatcher(listOf(ok, body))
        mock.dispatcher = dispatcher

        dispatcher.select("ping", "body-file")
        assertTrue(get("/rest/ping").body.contains("Wrong username"))
        dispatcher.select("ping", "ok")
        assertTrue(get("/rest/ping").body.contains(""""status":"ok""""))

        assertEquals(listOf("loader-test-0/ping/body-file", "spec-dfbfccf/ping/ok"), dispatcher.served)
    }

    @Test
    fun dispatch_severalScenariosWithoutSelection_answersAClear409() {
        val dispatcher = FixtureDispatcher(
            listOf(FixtureLoader.load("spec", "dfbfccf", "ping", "ok"), FixtureLoader.load("loader-test-0/ping/body-file.json")),
        )
        mock.dispatcher = dispatcher

        val answer = get("/rest/ping")

        assertEquals(409, answer.code)
        assertTrue(answer.body, answer.body.contains("'ping'") && answer.body.contains("select"))
        assertTrue(dispatcher.served.isEmpty())
    }

    @Test
    fun select_unknownScenario_throws() {
        val dispatcher = FixtureDispatcher().add("spec", "dfbfccf", "ping", "ok")

        try {
            dispatcher.select("ping", "nope")
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!, e.message!!.contains("nope"))
        }
    }

    @Test
    fun dispatch_operationWithoutFixture_answersA404NamingItAndNoQuery() {
        val dispatcher = FixtureDispatcher().add("spec", "dfbfccf", "ping", "ok")
        mock.dispatcher = dispatcher

        val answer = get("/rest/getGenres?u=%7B%7Bu%7D%7D&p=topsecretvalue")

        assertEquals(404, answer.code)
        assertTrue(answer.body, answer.body.contains("No fixture for operation 'getGenres'"))
        assertTrue(answer.body, answer.body.contains("ping"))
        assertFalse(answer.body, answer.body.contains("topsecretvalue") || answer.body.contains("?"))
        assertEquals(listOf("getGenres"), dispatcher.unmatched)
        assertEquals(listOf("spec-dfbfccf/ping/ok"), dispatcher.neverServed)
    }

    @Test
    fun dispatch_pathOutsideRest_answersA404() {
        mock.dispatcher = FixtureDispatcher().add("spec", "dfbfccf", "ping", "ok")

        val answer = get("/other/ping")

        assertEquals(404, answer.code)
        assertTrue(answer.body, answer.body.contains("/other/ping"))
    }

    @Test
    fun dispatch_cachingHeaders_areStrippedUnlessAskedFor() {
        val fixture = FixtureLoader.load("spec", "dfbfccf", "ping", "ok")

        mock.dispatcher = FixtureDispatcher(listOf(fixture))
        val stripped = get("/rest/ping")
        mock.dispatcher = FixtureDispatcher(listOf(fixture), keepCachingHeaders = true)
        val kept = get("/rest/ping")

        assertNull(stripped.cacheControl)
        assertEquals("max-age=3600", kept.cacheControl)
        assertEquals("application/json", stripped.contentType)
    }

    @Test
    fun dispatch_binaryFixture_servesItsFirstBytes() {
        val fixture = FixtureLoader.parse(validJson(operation = "stream") {
            it.getAsJsonObject("response").apply {
                remove("body")
                add("binary", JsonObject().apply {
                    addProperty("firstBytesHex", "494433")
                    addProperty("sha256", "1".repeat(64))
                })
            }
        })
        mock.dispatcher = FixtureDispatcher(listOf(fixture))

        val bytes = http.newCall(Request.Builder().url(mock.url("/rest/stream?id=1")).build()).execute()
            .use { it.body.bytes() }

        assertEquals("ID3", String(bytes, Charsets.US_ASCII))
    }

    @Test
    fun add_sameFixtureTwice_throws() {
        val fixture = FixtureLoader.load("spec", "dfbfccf", "ping", "ok")

        try {
            FixtureDispatcher(listOf(fixture, fixture))
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!, e.message!!.contains("spec-dfbfccf/ping/ok"))
        }
    }

    // --- Replay through the real client -----------------------------------------------------

    @Test
    fun replay_pingThroughTheRealClient_parsesTheFixtureAndTheRequestMatchesIt() {
        val fixture = FixtureLoader.load("spec", "dfbfccf", "ping", "ok")
        val dispatcher = FixtureDispatcher(listOf(fixture))
        mock.dispatcher = dispatcher

        val response = App.getSubsonicClientInstance(signedInServer(lowSecurity = false)).systemClient.ping().execute()

        assertTrue(response.isSuccessful)
        val body = response.body()!!.subsonicResponse
        assertEquals(ResponseStatus.OK, body.status)
        assertEquals("1.16.1", body.version)
        assertEquals(listOf(fixture.id), dispatcher.served)

        val request = mock.takeRequest(5, TimeUnit.SECONDS)
        assertNotNull("the client sent no request", request)
        RequestAssertions.of(request!!)
            .method("GET")
            .operation("ping")
            .path("/rest/ping")
            .onlyParameters("u", "v", "c", "f", "t", "s")
            .matchesFixture(fixture)
            .parameter("c", "Cithara")
            .tokenCredentials(user = "tester", password = TEST_PASSWORD)
    }

    @Test
    fun replay_samePingTwice_isServedTwice_neverFromTheCache() {
        val dispatcher = FixtureDispatcher().add("spec", "dfbfccf", "ping", "ok")
        mock.dispatcher = dispatcher
        val client = App.getSubsonicClientInstance(signedInServer(lowSecurity = true))

        client.systemClient.ping().execute()
        client.systemClient.ping().execute()

        assertEquals(2, dispatcher.served.size)
        assertEquals(2, mock.requestCount)
    }

    @Test
    fun replay_unknownOperationThroughTheRealClient_isTheNamed404() {
        mock.dispatcher = FixtureDispatcher().add("spec", "dfbfccf", "ping", "ok")

        val response = App.getSubsonicClientInstance(signedInServer(lowSecurity = false)).systemClient.ping().execute()
        assertTrue(response.isSuccessful)

        val answer = get("/rest/getOpenSubsonicExtensions")
        assertEquals(404, answer.code)
        assertTrue(answer.body.contains("'getOpenSubsonicExtensions'"))
    }

    // --- Request assertions ---------------------------------------------------------------

    private val token = md5("$TEST_PASSWORD$SALT")
    private val tokenUrl = "http://127.0.0.1:1/rest/ping?u=tester&v=1.16.1&c=Cithara&f=json&t=$token&s=$SALT".toHttpUrl()

    @Test
    fun assertions_passOnAMatchingRequest() {
        RequestAssertions("GET", tokenUrl)
            .method("GET")
            .path("/rest/ping")
            .operation("ping")
            .hasParameters("u", "t")
            .lacksParameters("p", "apiKey")
            .onlyParameters("u", "v", "c", "f", "t", "s")
            .parameter("v", "1.16.1")
            .tokenCredentials(user = "tester", password = TEST_PASSWORD)
        RequestAssertions("GET", "http://h/rest/ping.view?u=tester&p=enc%3A73657361&v=1".toHttpUrl())
            .operation("ping", viewSuffix = true)
            .passwordCredentials(user = "tester")
        RequestAssertions("GET", "http://h/app/rest/ping?apiKey=abc".toHttpUrl())
            .operation("ping")
            .apiKeyCredentials()
    }

    @Test
    fun assertions_failuresNeverPrintTheQueryOrASecret() {
        val failures = listOf<() -> Unit>(
            { RequestAssertions("GET", tokenUrl).method("POST") },
            { RequestAssertions("GET", tokenUrl).path("/rest/getSong") },
            { RequestAssertions("GET", tokenUrl).operation("getSong") },
            { RequestAssertions("GET", tokenUrl).hasParameters("id") },
            { RequestAssertions("GET", tokenUrl).lacksParameters("t") },
            { RequestAssertions("GET", tokenUrl).onlyParameters("u") },
            { RequestAssertions("GET", tokenUrl).parameter("c", "Other") },
            { RequestAssertions("GET", tokenUrl).passwordCredentials() },
            { RequestAssertions("GET", tokenUrl).apiKeyCredentials() },
            { RequestAssertions("GET", tokenUrl).tokenCredentials(password = "wrong") },
            { RequestAssertions("GET", "http://h/rest/ping?u=tester&t=SHORT&s=$SALT".toHttpUrl()).tokenCredentials() },
        )

        for (failure in failures) {
            val e = try {
                failure()
                fail("the assertion did not fail")
                return
            } catch (e: AssertionError) {
                e
            }
            val message = e.message.orEmpty()
            assertTrue(message, message.startsWith("GET /rest/ping"))
            for (secret in listOf(token, SALT, "SHORT", TEST_PASSWORD, "?")) {
                assertFalse("the message holds '$secret': $message", message.contains(secret))
            }
        }
    }

    @Test
    fun assertions_credentialValuesCannotBeReadThroughParameter() {
        for (name in listOf("p", "t", "s", "apiKey")) {
            try {
                RequestAssertions("GET", tokenUrl).parameter(name, "x")
                fail("expected IllegalArgumentException for $name")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message!!, e.message!!.contains("credential"))
            }
        }
    }

    @Test
    fun assertions_encodedValue_acceptsCorrectEscapingOfUnicodeAndReservedCharacters() {
        val value = "Beyoncé & Jay-Z #1 100%+ 日本"
        val url = "http://h/rest/search3".toHttpUrl().newBuilder().addQueryParameter("query", value).build()

        RequestAssertions("GET", url).parameter("query", value).encodedValue("query", value)
        // The raw text really holds the escapes.
        val raw = url.encodedQuery!!
        assertTrue(raw, raw.contains("%26") && raw.contains("%23") && raw.contains("%2B") && raw.contains("%25") && raw.contains("%C3%A9"))
    }

    @Test
    fun assertions_encodedValue_rejectsRawPlusBadEscapeAndWrongValue() {
        fun problem(rawQuery: String, expected: String): String =
            try {
                RequestAssertions("GET", "http://h/rest/search3?$rawQuery".toHttpUrl()).encodedValue("q", expected)
                ""
            } catch (e: AssertionError) {
                e.message.orEmpty()
            }

        assertTrue(problem("q=a+b", "a b").contains("literal '+'"))
        assertTrue(problem("q=100%", "100%").contains("'%'"))
        assertTrue(problem("q=a%20b", "a c").contains("different value"))
        assertEquals("", problem("q=a%20b", "a b"))
        assertEquals("", problem("q=%E6%97%A5", "日"))
    }

    @Test
    fun assertions_formBody_isReadLikeTheQuery() {
        val url = "http://h/rest/createPlaylist".toHttpUrl()
        val form = "name=Rock+%26+Roll&songId=1&songId=2&u=tester&p=enc%3A73657361"

        RequestAssertions("POST", url, form)
            .method("POST")
            .parameter("name", "Rock & Roll")
            .encodedValue("name", "Rock & Roll")
            .parameterValues("songId", "1", "2")
            .passwordCredentials(user = "tester")
    }

    @Test
    fun assertions_matchesFixture_failsOnADifferentValueOrParameterSet() {
        val fixture = FixtureLoader.load("spec", "dfbfccf", "ping", "ok")

        RequestAssertions("GET", tokenUrl).matchesFixture(fixture)
        assertAssertionFails { RequestAssertions("GET", "http://h/rest/ping?u=tester&v=1.14.0&c=Cithara&f=json&t=$token&s=$SALT".toHttpUrl()).matchesFixture(fixture) }
        assertAssertionFails { RequestAssertions("GET", "http://h/rest/ping?u=tester&v=1.16.1&c=Cithara&f=json&p=x".toHttpUrl()).matchesFixture(fixture) }
        assertAssertionFails { RequestAssertions("GET", "http://h/rest/ping?u=tester&v=1.16.1&c=Cithara&f=json&t=NOTHEX&s=$SALT".toHttpUrl()).matchesFixture(fixture) }
        assertAssertionFails { RequestAssertions("POST", tokenUrl).matchesFixture(fixture) }
    }

    // --- Helpers ----------------------------------------------------------------------------

    private class Answer(val code: Int, val body: String, val cacheControl: String?, val contentType: String?)

    private fun get(pathAndQuery: String): Answer =
        http.newCall(Request.Builder().url(mock.url(pathAndQuery)).build()).execute().use {
            Answer(it.code, it.body.string(), it.header("Cache-Control"), it.header("Content-Type")?.substringBefore(';'))
        }

    private fun signedInServer(lowSecurity: Boolean) = Server(
        serverId = "fixture-loader-test",
        serverName = "Fixture loader test",
        username = "tester",
        password = TEST_PASSWORD,
        address = "http://127.0.0.1:${mock.port}",        timestamp = 0L,
        isLowSecurity = lowSecurity,
        clientCert = null,
    )

    private fun assertRejected(block: () -> Unit): FixtureFormatException =
        try {
            block()
            fail("the fixture was accepted")
            throw IllegalStateException()
        } catch (e: FixtureFormatException) {
            e
        }

    private fun assertAssertionFails(block: () -> Unit) {
        try {
            block()
        } catch (e: AssertionError) {
            return
        }
        fail("the assertion did not fail")
    }

    private fun JsonObject.metadata(): JsonObject = getAsJsonObject("metadata")

    /** A valid fixture, as text, after [mutate] has changed its tree. */
    private fun validJson(operation: String = "ping", mutate: (JsonObject) -> Unit = {}): String {
        val root = JsonParser.parseString(VALID.replace("\"ping\"", "\"$operation\"").replace("/rest/ping", "/rest/$operation")).asJsonObject
        mutate(root)
        return root.toString()
    }

    private fun md5(text: String) =
        MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        // Test credentials only.
        const val TEST_PASSWORD = "sesame"
        const val SALT = "c19b2d"

        const val VALID = """
            {
              "formatVersion": 1,
              "metadata": {
                "server": "spec", "serverVersion": "dfbfccf", "imageDigest": "n/a",
                "operation": "ping", "scenario": "ok", "recordedAt": "2026-11-25",
                "expected": "ping is parsed", "specRef": "Endpoints/ping.md", "source": "specification-example"
              },
              "request": {
                "method": "GET", "path": "/rest/ping",
                "query": { "u": "{{u}}", "t": "{{t}}", "s": "{{s}}", "v": "1.16.1" }
              },
              "response": {
                "status": 200,
                "headers": { "Content-Type": "application/json" },
                "body": { "subsonic-response": { "status": "ok", "version": "1.16.1" } }
              }
            }
        """
    }
}
