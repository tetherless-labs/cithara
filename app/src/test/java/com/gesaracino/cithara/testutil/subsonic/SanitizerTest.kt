@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.testutil.subsonic

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.security.MessageDigest
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/**
 * TEST-004: the recorder's sanitiser ([Sanitizer]), its fixture writer ([FixtureWriter]) and the
 * forwarding dispatcher ([RecordingDispatcher]).
 *
 * The "live server" is a second local MockWebServer; no real server is contacted. Fixtures are
 * written into a temporary folder, never into the source tree. The credentials below are test
 * values only. A failure message names what was checked, never a value: the saved report must not
 * hold a secret or a request line with its query.
 */
class SanitizerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val live = MockWebServer()
    private val recorderServer = MockWebServer()
    private val http = OkHttpClient.Builder().followRedirects(false).build()
    private lateinit var outputRoot: File

    @Before
    fun setUp() {
        outputRoot = tmp.newFolder("subsonic")
        live.start(InetAddress.getByName("127.0.0.1"), 0)
        recorderServer.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun tearDown() {
        recorderServer.shutdown()
        live.shutdown()
    }

    // ---- request credentials -------------------------------------------------------------------

    @Test
    fun queryCredentialsBecomePlaceholdersAndOtherParametersStay() {
        val out = sanitizer().sanitize(getUser("u=$USER&t=$TOKEN&s=$SALT&v=1.16.1&c=Cithara&f=json&id=al-123"))

        assertEquals(
            mapOf(
                "u" to listOf("{{u}}"), "t" to listOf("{{t}}"), "s" to listOf("{{s}}"),
                "v" to listOf("1.16.1"), "c" to listOf("Cithara"), "f" to listOf("json"), "id" to listOf("al-123"),
            ),
            out.query,
        )
        assertEquals("getUser", out.operation)
        assertEquals("/rest/getUser", out.path)
        assertTrue(out.form.isEmpty())
    }

    @Test
    @SpecRequirement("SUB-AUTH-004")
    fun passwordInPlainAndInEncHexFormIsRemoved() {
        val plain = sanitizer().sanitize(getUser("u=$USER&p=$PASSWORD&v=1.16.1&c=Cithara&f=json"))
        val enc = sanitizer().sanitize(getUser("u=$USER&p=enc:${hex(PASSWORD)}&v=1.16.1&c=Cithara&f=json"))

        assertEquals(listOf("{{p}}"), plain.query["p"])
        assertEquals(listOf("{{p}}"), enc.query["p"])
        assertEquals(listOf("{{u}}"), enc.query["u"])
    }

    @Test
    fun apiKeyAndCredentialNamesInAnyLetterCaseKeepTheirOwnPlaceholder() {
        val out = sanitizer().sanitize(getUser("APIKEY=$API_KEY&U=$USER&Password=$PASSWORD&id=x"))

        assertEquals(listOf("{{APIKEY}}"), out.query["APIKEY"])
        assertEquals(listOf("{{U}}"), out.query["U"])
        assertEquals(listOf("{{Password}}"), out.query["Password"])
        assertEquals(listOf("x"), out.query["id"])
    }

    @Test
    fun formBodyCredentialsAreRemovedAndRepeatedParametersKeepTheirOrder() {
        val form = "u=$USER&t=$TOKEN&s=$SALT&songId=s-2&songId=s-1&name=Mix+tape"
        val out = sanitizer().sanitize(
            RawExchange(RawRequest("POST", "/rest/createPlaylist", null, form), RawResponse(200, emptyList(), ByteArray(0))),
        )

        assertEquals(listOf("{{u}}"), out.form["u"])
        assertEquals(listOf("{{t}}"), out.form["t"])
        assertEquals(listOf("{{s}}"), out.form["s"])
        assertEquals(listOf("s-2", "s-1"), out.form["songId"])
        assertEquals(listOf("Mix tape"), out.form["name"])
        assertTrue(out.query.isEmpty())
    }

    @Test
    fun pathOutsideRestIsRefusedWithoutAValueInTheMessage() {
        try {
            sanitizer().sanitize(RawExchange(RawRequest("GET", "/other/page", "u=$USER"), RawResponse(200, emptyList(), ByteArray(0))))
            fail("a path outside /rest/ must be refused")
        } catch (e: IllegalArgumentException) {
            assertClean("the refusal message", e.message.orEmpty())
        }
        assertEquals("getAlbum", Sanitizer.operationOf("/navidrome/rest/getAlbum.view"))
        assertEquals(null, Sanitizer.operationOf("/rest"))
    }

    // ---- secrets in answers ---------------------------------------------------------------------

    @Test
    fun userNameAndPasswordInABodyAreRemoved() {
        val body = """
            {"subsonic-response":{"status":"failed","version":"1.16.1",
              "error":{"code":40,"message":"Wrong username or password for '$USER' (password $PASSWORD, salt $SALT, token $TOKEN)"},
              "user":{"username":"$USER","email":"a@b.invalid","apiKey":"$API_KEY","note":"shared with $OTHER"}}}
        """.trimIndent()
        val out = sanitizer().sanitize(answer("u=$USER&t=$TOKEN&s=$SALT&f=json", body))

        val json = (out.body as SanitizedBody.Json).tree.toString()
        assertClean("the sanitised body", json)
        assertTrue(json.contains("\"username\":\"{{u}}\""))
        assertTrue(json.contains("\"apiKey\":\"{{apiKey}}\""))
        assertTrue(json.contains("Wrong username or password for '{{u}}'"))
        assertTrue(json.contains("\"status\":\"failed\""))
    }

    @Test
    fun secretsInTheUrlEncodedXmlEscapedAndHexFormsAreRemoved() {
        val tricky = Secrets(user = "ann & <bob>", password = "p@ss word\"x")
        val sanitizer = Sanitizer(tricky)
        val xml = "<subsonic-response status=\"failed\"><error code=\"40\" message=\"" +
            "ann &amp; &lt;bob&gt; / ann%20%26%20%3Cbob%3E / p%40ss%20word%22x / ${hex("p@ss word\"x")}\"/></subsonic-response>"
        val out = sanitizer.sanitize(
            RawExchange(
                RawRequest("GET", "/rest/ping", "f=xml"),
                RawResponse(200, listOf("Content-Type" to "text/xml"), xml.toByteArray()),
            ),
        )

        val text = (out.body as SanitizedBody.Text).text
        for (form in listOf("ann &amp;", "ann%20%26", "p%40ss", "word", hex("p@ss word\"x"))) {
            assertFalse("the XML body still holds one of the secret forms", text.contains(form))
        }
        assertTrue(text.contains("{{u}}"))
        assertTrue(text.contains("{{p}}"))
    }

    @Test
    fun credentialNamedMembersAttributesAndElementsAreReplacedByTheirNamePlaceholder() {
        val json = sanitizer().sanitize(
            answer("f=json", """{"subsonic-response":{"status":"ok","info":{"password":"abc123","token":"zzz","salt":"","secret":7,"hasPassword":true}}}"""),
        ).body as SanitizedBody.Json
        val info = json.tree.asJsonObject.getAsJsonObject("subsonic-response").getAsJsonObject("info")
        assertEquals("{{password}}", info.get("password").asString)
        assertEquals("{{token}}", info.get("token").asString)
        assertEquals("", info.get("salt").asString) // empty: nothing to hide
        assertEquals("{{secret}}", info.get("secret").asString)
        assertTrue(info.get("hasPassword").asBoolean)

        val xml = sanitizer().sanitize(
            RawExchange(
                RawRequest("GET", "/rest/getUser", "f=xml"),
                RawResponse(200, listOf("Content-Type" to "application/xml"), "<r><user password=\"abc123\"/><token>zzz</token></r>".toByteArray()),
            ),
        ).body as SanitizedBody.Text
        assertEquals("<r><user password=\"{{password}}\"/><token>{{token}}</token></r>", xml.text)
    }

    @Test
    fun bearerCredentialsAndWebTokensAreReplaced() {
        val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ4eHh4eHh4eCJ9.c2lnbmF0dXJlLXZhbHVl"
        val out = sanitizer().sanitize(
            answer("f=json", """{"a":"Bearer abcdefghijklmnopqrstuvwxyz0123","b":"$jwt","c":"Basic dXNlcjpwYXNzd29yZA=="}"""),
        ).body as SanitizedBody.Json
        val text = out.tree.toString()
        assertFalse(text.contains("abcdefghijklmnopqrstuvwxyz0123"))
        assertFalse(text.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(text.contains("dXNlcjpwYXNzd29yZA"))
    }

    @Test
    fun aShortSecretIsReplacedOnlyAsAWholeWord() {
        val out = Sanitizer(Secrets(user = "a")).sanitize(
            answer("u=a&f=json", """{"subsonic-response":{"status":"ok","name":"a","owner":"a b"}}"""),
        )
        val tree = (out.body as SanitizedBody.Json).tree.toString()
        assertTrue(tree.contains("\"status\":\"ok\""))
        assertTrue(tree.contains("\"name\":\"{{u}}\""))
        assertTrue(tree.contains("\"owner\":\"{{u}} b\""))
        assertEquals(listOf("{{u}}"), out.query["u"])
    }

    // ---- hosts and addresses ---------------------------------------------------------------------

    @Test
    fun hostNamesAddressesAndUrlsAreRemovedFromBodiesAndHeaders() {
        val liveUrl = "http://${live.hostName}:${live.port}"
        val body = """
            {"subsonic-response":{"status":"ok","urls":[
              "$liveUrl/rest/stream?id=1&u=$USER&t=$TOKEN&s=$SALT",
              "https://music.example.org:8443/share/abc?x=1",
              "ftp://$USER:$PASSWORD@files.example.net/dir",
              "reachable at 10.20.30.40:4533 and 192.168.1.5, also [fe80::1]:80 and docker-host-name:4533",
              "http:\/\/escaped.example.org\/path"]}}
        """.trimIndent()
        val out = Sanitizer(Secrets(USER, PASSWORD), Sanitizer.hostsOf(live.url("/")) + "docker-host-name").sanitize(
            RawExchange(
                RawRequest("GET", "/rest/getShares", "u=$USER&t=$TOKEN&s=$SALT&f=json"),
                RawResponse(
                    200,
                    listOf("Content-Type" to "application/json", "Location" to "$liveUrl/rest/getShares?u=$USER&p=$PASSWORD", "Server" to "docker-host-name"),
                    body.toByteArray(),
                ),
            ),
        )

        val text = (out.body as SanitizedBody.Json).tree.toString()
        for (leftover in listOf(live.hostName, live.port.toString(), "example.org", "example.net", "10.20.30.40", "192.168.1.5", "fe80", "docker-host-name", "files.")) {
            assertFalse("the body still holds a host or an address", text.contains(leftover))
        }
        assertTrue(text.contains("http://host.invalid/rest/stream?id=1&u={{u}}&t={{t}}&s={{s}}"))
        val headers = out.headers.toMap()
        assertEquals("http://host.invalid/rest/getShares?u={{u}}&p={{p}}", headers["Location"])
        assertEquals("host.invalid", headers["Server"])
        assertClean("the sanitised headers", headers.toString())
    }

    @Test
    fun publicXmlNamespacesAndVersionsStay() {
        val xml = """<subsonic-response xmlns="http://subsonic.org/restapi" status="ok" version="1.16.1" serverVersion="0.64.2"/>"""
        val out = sanitizer().sanitize(
            RawExchange(RawRequest("GET", "/rest/ping", "f=xml"), RawResponse(200, listOf("Content-Type" to "text/xml"), xml.toByteArray())),
        )
        assertEquals(xml, (out.body as SanitizedBody.Text).text)
    }

    // ---- headers ----------------------------------------------------------------------------------

    @Test
    fun cookieAndAuthorizationHeadersBecomePlaceholdersAndVolatileHeadersAreDropped() {
        val out = sanitizer().sanitize(
            RawExchange(
                RawRequest("GET", "/rest/ping", "f=json"),
                RawResponse(
                    200,
                    listOf(
                        "Content-Type" to "application/json",
                        "set-cookie" to "session=$COOKIE; Path=/; HttpOnly",
                        "Set-Cookie" to "other=$COOKIE; Path=/",
                        "Cookie" to "session=$COOKIE",
                        "Authorization" to "Bearer abcdefghijklmnopqrstuvwxyz0123",
                        "Proxy-Authorization" to "Basic dXNlcjpwYXNz",
                        "X-Auth-Token" to "abcdef0123456789",
                        "Date" to "Wed, 25 Nov 2026 10:00:00 GMT",
                        "Content-Length" to "2",
                        "Transfer-Encoding" to "chunked",
                        "Connection" to "close",
                        "Cache-Control" to "no-store",
                    ),
                    "{}".toByteArray(),
                ),
            ),
        )

        assertEquals(
            listOf(
                "Content-Type" to "application/json",
                "Set-Cookie" to "{{Set-Cookie}}",
                "Cookie" to "{{Cookie}}",
                "Authorization" to "{{Authorization}}",
                "Proxy-Authorization" to "{{Proxy-Authorization}}",
                "X-Auth-Token" to "{{X-Auth-Token}}",
                "Cache-Control" to "no-store",
            ),
            out.headers,
        )
    }

    // ---- bodies ------------------------------------------------------------------------------------

    @Test
    fun aBinaryBodyIsKeptAsItsFirstSixtyFourBytesItsHashAndItsLength() {
        val image = ByteArray(1000) { (it * 7 + 3).toByte() }
        val out = sanitizer().sanitize(
            RawExchange(
                RawRequest("GET", "/rest/getCoverArt", "id=cover-1&size=300&u=$USER"),
                RawResponse(200, listOf("Content-Type" to "image/png", "Content-Length" to "1000"), image),
            ),
        )

        val binary = out.body as SanitizedBody.Binary
        assertEquals(hex(image.copyOf(64)), binary.firstBytesHex)
        assertEquals(128, binary.firstBytesHex.length)
        assertEquals(sha256(image), binary.sha256)
        assertEquals(1000L, binary.length)
        assertEquals(listOf("Content-Type" to "image/png"), out.headers)

        // And as a file: the whole body is nowhere in it.
        val text = writer().write(TARGET, "cover", out).readText()
        assertFalse(text.contains(hex(image.copyOf(65))))
        val loaded = FixtureLoader.parse(text)
        assertArrayEquals(image.copyOf(64), loaded.response.binary!!.firstBytes.toByteArray())
        assertTrue(loaded.response.body.size == 0)
    }

    @Test
    fun aBodyThatIsNotUtf8IsBinaryEvenWithATextType() {
        val bytes = byteArrayOf(0x4f, 0x4b, 0xff.toByte(), 0xfe.toByte(), 0x00, 0x01)
        val out = sanitizer().sanitize(
            RawExchange(RawRequest("GET", "/rest/download", "id=1"), RawResponse(200, listOf("Content-Type" to "text/plain"), bytes)),
        )
        assertTrue(out.body is SanitizedBody.Binary)
        assertEquals(hex(bytes), (out.body as SanitizedBody.Binary).firstBytesHex)
    }

    @Test
    @SpecRequirement("SUB-ERR-002")
    fun anXmlErrorDocumentFromAMediaOperationIsKeptAsTextNotAsMedia() {
        val xml = "<subsonic-response status=\"failed\"><error code=\"70\" message=\"Song not found\"/></subsonic-response>"
        val out = sanitizer().sanitize(
            RawExchange(RawRequest("GET", "/rest/stream", "id=nope"), RawResponse(200, listOf("Content-Type" to "text/xml;charset=UTF-8"), xml.toByteArray())),
        )
        assertEquals(SanitizedBody.Text(xml), out.body)
    }

    @Test
    fun anEmptyBodyIsKeptEmpty() {
        val out = sanitizer().sanitize(answer("f=json", ""))
        assertEquals(SanitizedBody.Empty, out.body)
    }

    @Test
    fun aJsonAnswerKeepsItsNumbersAndOrder() {
        val out = sanitizer().sanitize(answer("f=json", """{"subsonic-response":{"status":"ok","duration":201.50,"id":"x","count":12}}"""))
        assertEquals("""{"subsonic-response":{"status":"ok","duration":201.50,"id":"x","count":12}}""", (out.body as SanitizedBody.Json).tree.toString())
    }

    // ---- writing fixtures ------------------------------------------------------------------------

    @Test
    fun theWrittenFixtureIsAcceptedByTheLoaderUnchanged() {
        val sanitized = sanitizer().sanitize(getUser("u=$USER&t=$TOKEN&s=$SALT&v=1.16.1&c=Cithara&f=json&id=al-123"))
        val file = writer().write(TARGET, "multi-disc", sanitized)

        assertEquals("navidrome-0.64.2/getUser/multi-disc.json", file.relativeTo(outputRoot).path.replace(File.separatorChar, '/'))
        val text = file.readText()
        assertClean("the written fixture", text)
        val fixture = FixtureLoader.parse(text, "subsonic/navidrome-0.64.2/getUser/multi-disc.json")
        assertEquals(Fixture.Source.RECORDED, fixture.metadata.source)
        assertEquals(TARGET.imageDigest, fixture.metadata.imageDigest)
        assertEquals(TARGET.recordedAt, fixture.metadata.recordedAt)
        assertEquals(listOf("{{u}}"), fixture.request.query["u"])
        assertEquals("navidrome-0.64.2/getUser/multi-disc", fixture.id)
        assertEquals(FixtureDescription.EXPECTED_TO_WRITE, fixture.metadata.expected)
        assertEquals("Endpoints/getUser.md", fixture.metadata.specRef)
    }

    /** A member sent as `null` is part of the answer: a server can send an empty list that way. */
    @Test
    fun aMemberSentAsNullStaysInTheWrittenFixture() {
        val body = """{"subsonic-response":{"status":"ok","podcasts":{"channel":null}}}"""
        val file = writer().write(TARGET, "empty", sanitizer().sanitize(answer("f=json", body, path = "/rest/getPodcasts")))

        val written = FixtureLoader.parse(file.readText(), "subsonic/navidrome-0.64.2/getPodcasts/empty.json")
        assertEquals(body, written.response.body.utf8())
    }

    @Test
    fun aNewFixtureTakesTheDescriptionTheCallerGives() {
        val file = writer().write(TARGET, "ok", sanitizer().sanitize(getUser("u=$USER&f=json")), FixtureDescription("Cithara shows the user.", "Endpoints/getUser.md"))
        val metadata = json(file).getAsJsonObject("metadata")
        assertEquals("Cithara shows the user.", metadata.get("expected").asString)
    }

    @Test
    fun reRecordingKeepsTheHandWrittenExpectedAndSpecRefAndUpdatesTheRest() {
        val seed = File(outputRoot, "navidrome-0.64.2/getUser/ok.json")
        seed.parentFile!!.mkdirs()
        seed.writeText(
            """
            {
              "formatVersion": 1,
              "metadata": {
                "server": "navidrome", "serverVersion": "0.64.2", "imageDigest": "n/a",
                "operation": "getUser", "scenario": "ok", "recordedAt": "2026-11-25",
                "expected": "$HAND_EXPECTED", "specRef": "$HAND_SPEC_REF", "source": "source-derived"
              },
              "request": { "method": "GET", "path": "/rest/getUser", "query": { "u": "{{u}}", "username": "old" } },
              "response": { "status": 200, "body": { "subsonic-response": { "status": "ok", "marker": "old answer" } } }
            }
            """.trimIndent(),
        )
        val newer = RecordingTarget("navidrome", "0.64.2", DIGEST_B, LocalDate.of(2026, 12, 1))
        val answer = answer("u=$USER&t=$TOKEN&s=$SALT&f=json", """{"subsonic-response":{"status":"ok","marker":"new answer"}}""")

        val file = writer().write(newer, "ok", sanitizer().sanitize(answer), FixtureDescription("ignored: an existing fixture keeps its own", "Endpoints/ignored.md"))

        val fixture = FixtureLoader.parse(file.readText(), "subsonic/navidrome-0.64.2/getUser/ok.json")
        assertEquals(HAND_EXPECTED, fixture.metadata.expected)
        assertEquals(HAND_SPEC_REF, fixture.metadata.specRef)
        assertEquals(Fixture.Source.RECORDED, fixture.metadata.source)
        assertEquals(DIGEST_B, fixture.metadata.imageDigest)
        assertEquals(LocalDate.of(2026, 12, 1), fixture.metadata.recordedAt)
        assertTrue(fixture.response.body.utf8().contains("new answer"))
        assertFalse(fixture.response.body.utf8().contains("old answer"))
        assertFalse(fixture.request.query.containsKey("username"))
    }

    @Test
    fun reRecordingKeepsABodyFileAndRewritesIt() {
        val folder = File(outputRoot, "navidrome-0.64.2/getUser").apply { mkdirs() }
        File(folder, "long.json").writeText(
            """
            {
              "formatVersion": 1,
              "metadata": {
                "server": "navidrome", "serverVersion": "0.64.2", "imageDigest": "n/a",
                "operation": "getUser", "scenario": "long", "recordedAt": "2026-11-25",
                "expected": "$HAND_EXPECTED", "specRef": "$HAND_SPEC_REF", "source": "source-derived"
              },
              "request": { "method": "GET", "path": "/rest/getUser" },
              "response": { "status": 200, "bodyFile": "long.body.json" }
            }
            """.trimIndent(),
        )
        File(folder, "long.body.json").writeText("""{"stale":true}""")

        val file = writer().write(TARGET, "long", sanitizer().sanitize(answer("f=json", """{"subsonic-response":{"status":"ok","marker":"fresh"}}""")))

        val parsed = json(file)
        assertEquals("long.body.json", parsed.getAsJsonObject("response").get("bodyFile").asString)
        assertFalse(parsed.getAsJsonObject("response").has("body"))
        assertTrue(File(folder, "long.body.json").readText().contains("fresh"))
        assertEquals(HAND_EXPECTED, parsed.getAsJsonObject("metadata").get("expected").asString)
        FixtureLoader.parse(file.readText(), "subsonic/navidrome-0.64.2/getUser/long.json") { name -> File(folder, name).takeIf { it.isFile }?.readBytes() }
    }

    @Test
    fun aRecordingWithoutAPinnedImageDigestIsRefusedAndNothingIsWritten() {
        val unpinned = RecordingTarget("navidrome", "0.64.2", "n/a", LocalDate.of(2026, 12, 1))
        try {
            writer().write(unpinned, "ok", sanitizer().sanitize(getUser("u=$USER&f=json")))
            fail("a recorded fixture without an image digest must be refused")
        } catch (e: FixtureFormatException) {
            assertTrue(e.message.orEmpty().contains("imageDigest"))
            assertClean("the refusal message", e.message.orEmpty())
        }
        assertTrue(outputRoot.walkTopDown().none { it.isFile })
    }

    @Test
    fun aFolderNameThatIsNotSafeIsRefused() {
        val unsafe = RecordingTarget("../evil", "1", DIGEST_A)
        try {
            writer().write(unsafe, "ok", sanitizer().sanitize(getUser("u=$USER&f=json")))
            fail("an unsafe server name must be refused")
        } catch (e: FixtureFormatException) {
            assertTrue(e.message.orEmpty().contains("server"))
        }
        assertTrue(outputRoot.walkTopDown().none { it.isFile })
        assertFalse(File(outputRoot, "../evil-1").exists())
    }

    @Test
    fun anExistingFileThatCannotBeReadIsNotOverwrittenAndTheWriterNeedsItsFolder() {
        val broken = File(outputRoot, "navidrome-0.64.2/getUser/ok.json").apply { parentFile!!.mkdirs(); writeText("not json at all {") }
        try {
            writer().write(TARGET, "ok", sanitizer().sanitize(getUser("u=$USER&f=json")))
            fail("an unreadable existing fixture must stop the write")
        } catch (e: IllegalStateException) {
            assertTrue(e.message.orEmpty().contains("not overwritten"))
        }
        assertEquals("not json at all {", broken.readText())

        try {
            FixtureWriter(File(outputRoot, "missing")).write(TARGET, "ok", sanitizer().sanitize(getUser("u=$USER&f=json")))
            fail("a missing recording folder must stop the write")
        } catch (e: IllegalStateException) {
            assertTrue(e.message.orEmpty().contains("does not exist"))
        }
        assertFalse(File(outputRoot, "missing").exists())
    }

    @Test
    fun theSwitchIsTheServerRecordSystemProperty() {
        assertEquals("cithara.serverIt.record", RecordingSwitch.PROPERTY)
        assertTrue(RecordingSwitch.isEnabled { if (it == RecordingSwitch.PROPERTY) "true" else null })
        assertFalse(RecordingSwitch.isEnabled { if (it == RecordingSwitch.PROPERTY) "false" else null })
        assertFalse(RecordingSwitch.isEnabled { null })
        assertTrue(RecordingSwitch.defaultOutputRoot().path.replace(File.separatorChar, '/').endsWith("src/test/resources/subsonic"))
    }

    // ---- the forwarding dispatcher -------------------------------------------------------------------

    @Test
    fun theDispatcherForwardsReturnsTheLiveAnswerUnchangedAndWritesASanitisedFixture() {
        val recorder = startRecorder(recording = true)
        recorder.describe("getUser", "ok", expected = "Cithara shows the user.", specRef = "Endpoints/getUser.md")
        val liveBody = """{"subsonic-response":{"status":"ok","version":"1.16.1","user":{"username":"$USER","scrobblingEnabled":true}}}"""
        live.enqueue(
            MockResponse.Builder().code(200)
                .addHeader("Content-Type", "application/json")
                .addHeader("Set-Cookie", "session=$COOKIE; Path=/")
                .addHeader("X-Custom", "kept")
                .body(liveBody).build(),
        )

        val query = "u=$USER&t=$TOKEN&s=$SALT&v=1.16.1&c=Cithara&f=json&username=$USER"
        val (code, headers, body) = get("/rest/getUser?$query")

        // The client sees the live answer, secrets included: only the fixture is sanitised.
        assertEquals(200, code)
        assertEquals(liveBody, body)
        assertTrue(headers["Set-Cookie"].orEmpty().startsWith("session="))
        assertEquals("kept", headers["X-Custom"])
        // The live server got Cithara's own request.
        val seen = live.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/rest/getUser", seen.requestUrl!!.encodedPath)
        assertTrue(seen.requestUrl!!.queryParameter("u") == USER)
        assertTrue(seen.requestUrl!!.queryParameter("t") == TOKEN)
        assertTrue(seen.requestUrl!!.queryParameter("s") == SALT)

        recorder.assertNoProblems()
        val file = File(outputRoot, "navidrome-0.64.2/getUser/ok.json")
        assertEquals(listOf(file), recorder.written)
        val text = file.readText()
        assertClean("the recorded fixture", text)
        val fixture = FixtureLoader.parse(text, "subsonic/navidrome-0.64.2/getUser/ok.json")
        assertEquals(Fixture.Source.RECORDED, fixture.metadata.source)
        assertEquals("Cithara shows the user.", fixture.metadata.expected)
        assertEquals(listOf("{{u}}"), fixture.request.query["username"])
        assertEquals(listOf("{{t}}"), fixture.request.query["t"])
        assertTrue(fixture.response.headers.contains("Set-Cookie" to "{{Set-Cookie}}"))
        assertTrue(fixture.response.headers.contains("X-Custom" to "kept"))
        assertTrue(fixture.response.body.utf8().contains("\"username\":\"{{u}}\""))
    }

    @Test
    fun withRecordingOffTheDispatcherOnlyForwards() {
        val recorder = startRecorder(recording = false)
        live.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body("""{"subsonic-response":{"status":"ok"}}""").build())

        val (code, _, body) = get("/rest/ping?u=$USER&t=$TOKEN&s=$SALT&f=json")

        assertEquals(200, code)
        assertTrue(body.contains("\"ok\""))
        assertTrue(recorder.written.isEmpty())
        assertTrue(outputRoot.walkTopDown().none { it.isFile })
        assertEquals(1, live.requestCount)
    }

    @Test
    fun aBinaryAnswerPassesWholeAndIsStoredAsAPrefixAndAHash() {
        val recorder = startRecorder(recording = true)
        val audio = ByteArray(5000) { (it % 251).toByte() }
        live.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "audio/mpeg").body(Buffer().write(audio)).build())

        val response = http.newCall(Request.Builder().url(recorderServer.url("/rest/stream?id=s-1&u=$USER&t=$TOKEN&s=$SALT")).build()).execute()
        val received = response.use { it.body.bytes() }

        assertArrayEquals(audio, received)
        recorder.assertNoProblems()
        val text = File(outputRoot, "navidrome-0.64.2/stream/ok.json").readText()
        assertClean("the recorded fixture", text)
        val fixture = FixtureLoader.parse(text)
        assertEquals(5000L, fixture.response.binary!!.length)
        assertEquals(sha256(audio), fixture.response.binary.sha256)
        assertArrayEquals(audio.copyOf(64), fixture.response.binary.firstBytes.toByteArray())
        assertTrue(text.length < 2000)
    }

    @Test
    fun aFormPostIsForwardedWithItsBodyAndRecordedWithPlaceholders() {
        val recorder = startRecorder(recording = true)
        live.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body("""{"subsonic-response":{"status":"ok"}}""").build())

        val form = FormBody.Builder().add("u", USER).add("t", TOKEN).add("s", SALT).add("name", "Road").add("songId", "s-1").add("songId", "s-2").build()
        http.newCall(Request.Builder().url(recorderServer.url("/rest/createPlaylist")).post(form).build()).execute().close()

        val seen = live.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("POST", seen.method)
        assertTrue(seen.body.snapshot().utf8().contains("name=Road&songId=s-1&songId=s-2"))
        recorder.assertNoProblems()
        val fixture = FixtureLoader.parse(File(outputRoot, "navidrome-0.64.2/createPlaylist/ok.json").readText())
        assertEquals("POST", fixture.request.method)
        assertEquals(listOf("{{u}}"), fixture.request.form["u"])
        assertEquals(listOf("s-1", "s-2"), fixture.request.form["songId"])
    }

    @Test
    fun aRedirectPassesThroughTheRecorderAndTheFixtureHoldsNoAddress() {
        val recorder = startRecorder(recording = true)
        recorder.scenario("getCoverArt", "redirect")
        live.enqueue(
            MockResponse.Builder().code(302)
                .addHeader("Location", "http://${live.hostName}:${live.port}/rest/getCoverArt?id=2&u=$USER&t=$TOKEN&s=$SALT")
                .build(),
        )

        val (code, headers, _) = get("/rest/getCoverArt?id=1&u=$USER&t=$TOKEN&s=$SALT")

        assertEquals(302, code)
        assertTrue("the redirect must stay on the recorder", headers["Location"].orEmpty().startsWith("http://${recorderServer.hostName}:${recorderServer.port}/rest/getCoverArt"))
        recorder.assertNoProblems()
        val text = File(outputRoot, "navidrome-0.64.2/getCoverArt/redirect.json").readText()
        assertClean("the recorded redirect", text)
        assertFalse(text.contains(live.port.toString()))
        assertTrue(text.contains("http://host.invalid/rest/getCoverArt?id=2&u={{u}}&t={{t}}&s={{s}}"))
    }

    @Test
    fun aLaterExchangeOfTheSameScenarioReplacesTheFileAndKeepsTheDescription() {
        val recorder = startRecorder(recording = true)
        recorder.describe("ping", "ok", expected = HAND_EXPECTED, specRef = HAND_SPEC_REF)
        for (marker in listOf("first", "second")) {
            live.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body("""{"subsonic-response":{"status":"ok","marker":"$marker"}}""").build())
            get("/rest/ping?u=$USER&t=$TOKEN&s=$SALT&f=json")
        }
        recorder.assertNoProblems()
        assertEquals(2, recorder.written.size)
        val fixture = FixtureLoader.parse(File(outputRoot, "navidrome-0.64.2/ping/ok.json").readText())
        assertTrue(fixture.response.body.utf8().contains("second"))
        assertEquals(HAND_EXPECTED, fixture.metadata.expected)
    }

    @Test
    fun aRequestOutsideRestIsForwardedButNotCaptured() {
        val recorder = startRecorder(recording = true)
        live.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "text/html").body("<html/>").build())

        val (code, _, _) = get("/app/index.html?u=$USER")

        assertEquals(200, code)
        assertEquals(listOf("/app/index.html"), recorder.notCaptured)
        assertTrue(recorder.written.isEmpty())
        assertTrue(outputRoot.walkTopDown().none { it.isFile })
    }

    @Test
    fun whenTheLiveServerIsDownTheClientGetsA502AndNothingIsStored() {
        val recorder = startRecorder(recording = true)
        live.shutdown()

        val (code, _, body) = get("/rest/ping?u=$USER&t=$TOKEN&s=$SALT&f=json")

        assertEquals(502, code)
        assertClean("the 502 answer", body)
        assertTrue(recorder.written.isEmpty())
        assertEquals(1, recorder.problems.size)
        assertClean("the problem list", recorder.problems.toString())
        assertTrue(outputRoot.walkTopDown().none { it.isFile })
    }

    @Test
    fun theTypesOfTheRecorderNeverPrintASecret() {
        val raw = getUser("u=$USER&t=$TOKEN&s=$SALT&f=json")
        assertClean("RawExchange.toString", raw.toString())
        assertClean("Secrets.toString", Secrets(USER, PASSWORD, API_KEY, listOf(OTHER)).toString())
        assertFalse(raw.toString().contains("?"))
    }

    // ---- the scan of AT-07 for the recorder's output and the source tree ----------------------------

    @Test
    fun everyFileTheRecorderWroteHoldsNoTestCredential() {
        val recorder = startRecorder(recording = true)
        val answers = mapOf(
            "getUser" to """{"subsonic-response":{"status":"ok","user":{"username":"$USER","password":"$PASSWORD"}}}""",
            "getShares" to """{"subsonic-response":{"status":"ok","shares":{"share":[{"url":"http://${live.hostName}:${live.port}/share/1?u=$USER&t=$TOKEN&s=$SALT"}]}}}""",
            "ping" to """{"subsonic-response":{"status":"failed","error":{"code":40,"message":"Wrong username or password for $USER $PASSWORD $API_KEY $OTHER"}}}""",
        )
        for ((operation, body) in answers) {
            live.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").addHeader("Set-Cookie", "s=$COOKIE").body(body).build())
            get("/rest/$operation?u=$USER&t=$TOKEN&s=$SALT&p=enc:${hex(PASSWORD)}&apiKey=$API_KEY&f=json")
        }
        recorder.assertNoProblems()
        assertEquals(3, recorder.written.size)
        val files = outputRoot.walkTopDown().filter { it.isFile && it.extension == "json" }.toList()
        assertEquals(3, files.size)
        for (file in files) assertClean("a file written by the recorder", file.readText())
    }

    @Test
    fun noFixtureOfTheSourceTreeHoldsATestCredential() {
        val root = sourceTreeFixtures()
        assertNotNull("the fixture folder of the source tree was not found", root)
        val files = root!!.walkTopDown().filter { it.isFile && it.extension == "json" }.toList()
        assertTrue("the fixture folder has no fixture to scan", files.isNotEmpty())
        val bad = files.filter { file ->
            val text = file.readText()
            ALL_SECRET_FORMS.any { text.contains(it) } ||
                TEST_PASSWORDS_AS_WORDS.any { it.containsMatchIn(text) } ||
                TOKEN_IN_URL.containsMatchIn(text) || TOKEN_MEMBER.containsMatchIn(text)
        }
        assertTrue(
            "these fixture files hold a test credential: ${bad.joinToString { it.relativeTo(root).path }}",
            bad.isEmpty(),
        )
    }

    // ---- helpers ------------------------------------------------------------------------------------

    private fun sanitizer() = Sanitizer.forServer(live.url("/"), Secrets(USER, PASSWORD, API_KEY, listOf(OTHER)))

    private fun writer() = FixtureWriter(outputRoot)

    private fun getUser(query: String) = answer(query, """{"subsonic-response":{"status":"ok","version":"1.16.1"}}""", path = "/rest/getUser")

    private fun answer(query: String, body: String, path: String = "/rest/getUser"): RawExchange =
        RawExchange(
            RawRequest("GET", path, query),
            RawResponse(200, listOf("Content-Type" to "application/json"), body.toByteArray()),
        )

    private fun startRecorder(recording: Boolean): RecordingDispatcher {
        val dispatcher = RecordingDispatcher(
            liveBaseUrl = live.url("/"),
            target = TARGET,
            sanitizer = sanitizer(),
            outputRoot = outputRoot,
            recording = recording,
        )
        recorderServer.dispatcher = dispatcher
        return dispatcher
    }

    private data class Answer(val code: Int, val headers: Map<String, String>, val body: String)

    private fun get(pathAndQuery: String): Answer {
        val url: HttpUrl = recorderServer.url(pathAndQuery)
        http.newCall(Request.Builder().url(url).build()).execute().use { response: Response ->
            return Answer(response.code, response.headers.toMap(), response.body.string())
        }
    }

    private fun json(file: File): JsonObject = JsonParser.parseString(file.readText()).asJsonObject

    private fun hex(text: String) = hex(text.toByteArray())

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private fun sha256(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** Fails naming [label] only: the text may hold a secret, so it is never in the message. */
    private fun assertClean(label: String, text: String) {
        val leaked = ALL_SECRET_FORMS.count { text.contains(it) }
        assertTrue("$label holds $leaked secret form(s)", leaked == 0)
    }

    /** The source-tree fixture folder: the module's `src/test/resources/subsonic`, else the classpath folder. */
    private fun sourceTreeFixtures(): File? {
        val source = RecordingSwitch.defaultOutputRoot()
        if (source.isDirectory) return source
        val resource = SanitizerTest::class.java.classLoader!!.getResource(FixtureLoader.ROOT)
        return resource?.takeIf { it.protocol == "file" }?.let { File(it.toURI()) }
    }

    private companion object {
        // Test credentials only; none is the password of any other test ("sesame" is scanned for below).
        const val USER = "ruby-recorder"
        const val PASSWORD = "pw-Zk93-recorder"
        const val SALT = "q7r2xz"
        const val API_KEY = "ak-4d9f27c1-recorder"
        const val OTHER = "share-pw-7741"
        const val COOKIE = "c00k1e-7f3a9d-recorder"
        val TOKEN: String = MessageDigest.getInstance("MD5").digest((PASSWORD + SALT).toByteArray()).joinToString("") { "%02x".format(it) }

        const val DIGEST_A = "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val DIGEST_B = "sha256:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        val TARGET = RecordingTarget("navidrome", "0.64.2", DIGEST_A, LocalDate.of(2026, 11, 26))

        const val HAND_EXPECTED = "Cithara shows the account with its role flags."
        const val HAND_SPEC_REF = "Endpoints/getUser.md and server/subsonic/users.go:40"

        fun hexOf(text: String) = text.toByteArray().joinToString("") { "%02x".format(it) }

        /** Every spelling of a test secret that must never reach a fixture or a message. */
        val ALL_SECRET_FORMS: List<String> = listOf(
            USER, PASSWORD, hexOf(PASSWORD), "enc:" + hexOf(PASSWORD), SALT, TOKEN, API_KEY, OTHER, COOKIE,
        )

        // The password that the other fixture tests sign in with, and the tokens that look like one.
        val TEST_PASSWORDS_AS_WORDS = listOf(Regex("(?i)\\bsesame\\b"))
        val TOKEN_IN_URL = Regex("(?i)(?:[?&;]|&amp;)t=[0-9a-f]{32}(?![0-9a-f])")
        val TOKEN_MEMBER = Regex("(?i)\"t\"\\s*:\\s*\"[0-9a-f]{32}\"")
    }
}
