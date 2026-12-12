package com.gesaracino.cithara.util

import com.gesaracino.cithara.model.Server
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The servers of a settings backup: what is exported, which headers are dropped, what an import builds. All values are made up. */
class ServerBackupTest {

    private fun server(
        id: String = "id-1",
        name: String = "Home",
        user: String = "alice",
        address: String = "https://music.example.org",
        lowSecurity: Boolean = true,
        cert: String? = "my-cert-alias",
        headers: String? = "X-Trace: on",
        password: String = "fake-password-123",
    ) = Server(id, name, user, password, address, 1234L, lowSecurity, cert, headers)

    private fun obj(array: JsonArray, index: Int = 0): JsonObject = array[index].asJsonObject

    // ---- The header filter

    @Test
    fun dropsTheNamedCredentialHeaders() {
        for (name in listOf("Authorization", "Proxy-Authorization", "Cookie")) {
            assertTrue(name, ServerBackup.isCredentialHeader(name))
        }
    }

    @Test
    fun dropsEveryNameThatContainsACredentialWord() {
        for (name in listOf(
            "X-Api-Key", "X-API-KEY", "apikey", "CF-Access-Client-Secret", "X-Auth-Token", "X-Token", "X-Access-Token",
            "X-Session-Id", "Session", "X-Auth-User", "X-Authenticated-User", "Secret-Thing", "Keyboard", "Monkey"
        )) {
            assertTrue(name, ServerBackup.isCredentialHeader(name))
        }
    }

    @Test
    fun theCaseOfTheNameDoesNotMatter() {
        for (name in listOf("authorization", "AUTHORIZATION", "aUtHoRiZaTiOn", "COOKIE", "cookie", "Proxy-AUTHORIZATION", "X-SeCrEt")) {
            assertTrue(name, ServerBackup.isCredentialHeader(name))
        }
    }

    @Test
    fun keepsTheOtherHeaders() {
        for (name in listOf("User-Agent", "X-Forwarded-Proto", "CF-Access-Client-Id", "X-Trace", "Accept-Language", "X-Request-Id", "Referer")) {
            assertFalse(name, ServerBackup.isCredentialHeader(name))
        }
    }

    @Test
    fun theCookieRuleIsTheWholeNameNotAPart() {
        // Only "cookie" itself is named; a name that merely holds it is not one of the listed words.
        assertFalse(ServerBackup.isCredentialHeader("X-Cookie-Policy"))
    }

    @Test
    fun shareableHeadersKeepsTheOthersInOrderAndInTheSameForm() {
        val raw = """
            Authorization: Basic YWxpY2U6cGFzcw==
            X-Trace: on
            Cookie: sid=abc
            User-Agent:   MyAgent/1.0
            X-Api-Key: k-123
            CF-Access-Client-Id: id.access
            CF-Access-Client-Secret: s3cret
        """.trimIndent()

        assertEquals("X-Trace: on\nUser-Agent: MyAgent/1.0\nCF-Access-Client-Id: id.access", ServerBackup.shareableHeaders(raw))
    }

    @Test
    fun dropsPasswordAndCredentialNamesAndBearerOrBasicValues() {
        val raw = """
            X-Password: p1
            Password: p2
            X-Credential: c1
            X-Api-Key: k1
            X-Pwd: p3
            X-Bearer: b1
            X-Custom-Thing: Bearer abc.def
            X-Other: basic YWxpY2U6cGFzcw==
            X-Forwarded-Proto: https
        """.trimIndent()

        assertEquals("X-Forwarded-Proto: https", ServerBackup.shareableHeaders(raw))
    }

    @Test
    fun aValueThatMerelyContainsBasicOrBearerIsKept() {
        assertEquals("X-Note: basically fine", ServerBackup.shareableHeaders("X-Note: basically fine"))
        assertFalse(ServerBackup.isCredentialHeader("X-Forwarded-Proto", "https"))
    }

    @Test
    fun shareableHeadersIsNullWhenNothingIsLeft() {
        assertNull(ServerBackup.shareableHeaders("Authorization: Bearer x\nCookie: a=b"))
        assertNull(ServerBackup.shareableHeaders(""))
        assertNull(ServerBackup.shareableHeaders("   "))
        assertNull(ServerBackup.shareableHeaders(null))
    }

    @Test
    fun shareableHeadersDropsCommentsAndInvalidLines() {
        // A comment can hold anything, and an invalid line is not a header the app would send.
        val raw = "# the token is abc123\nnot a header\nX-Trace: on\n"
        assertEquals("X-Trace: on", ServerBackup.shareableHeaders(raw))
    }

    // ---- Export

    @Test
    fun aServerWithEveryFieldIsExportedWithoutWhatSignsIn() {
        val json = ServerBackup.toJson(
            listOf(server(headers = "Authorization: Basic abc\nX-Trace: on\nCookie: s=1\nX-Api-Key: k"))
        )

        val exported = obj(json)
        assertEquals(setOf("name", "address", "username", "legacySignIn", "customHeaders"), exported.keySet())
        assertEquals("Home", exported["name"].asString)
        assertEquals("https://music.example.org", exported["address"].asString)
        assertEquals("alice", exported["username"].asString)
        assertTrue(exported["legacySignIn"].asBoolean)
        assertEquals("X-Trace: on", exported["customHeaders"].asString)

        val text = json.toString()
        assertFalse(text.contains("fake-password-123"))
        assertFalse(text.contains("my-cert-alias"))
        assertFalse(text.contains("id-1"))
        assertFalse(text.contains("Authorization"))
        assertFalse(text.contains("Cookie"))
        assertFalse(text.contains("X-Api-Key"))
        for (field in listOf("password", "token", "salt", "clientCert", "serverId", "\"id\"")) {
            assertFalse(field, text.contains(field, ignoreCase = true))
        }
    }

    @Test
    fun aServerWithNothingOptionalLeavesTheOptionalFieldsOut() {
        val exported = obj(ServerBackup.toJson(listOf(server(headers = null, lowSecurity = false))))

        assertEquals(setOf("name", "address", "username", "legacySignIn"), exported.keySet())
        assertFalse(exported["legacySignIn"].asBoolean)
    }

    @Test
    fun aServerWhoseOnlyHeadersAreCredentialsExportsNoHeaders() {
        val exported = obj(ServerBackup.toJson(listOf(server(headers = "Authorization: Basic abc"))))
        assertFalse(exported.has("customHeaders"))
    }

    // ---- Reading a file

    private fun read(json: String, ids: List<String> = listOf("n1", "n2", "n3", "n4")): List<Server> {
        val queue = ArrayDeque(ids)
        return ServerBackup.fromJson(JsonParser.parseString(json), { queue.removeFirst() }, 99L)
    }

    @Test
    fun anImportedServerHasANewIdAndNoPassword() {
        val servers = read(
            """[{"name":"Home","address":"https://music.example.org","localAddress":"http://192.168.1.5:4533",
                "username":"alice","legacySignIn":true,"customHeaders":"X-Trace: on"}]"""
        )

        val s = servers.single()
        assertEquals("n1", s.serverId)
        assertEquals("", s.password)
        assertEquals("Home", s.serverName)
        assertEquals("alice", s.username)
        assertEquals("https://music.example.org", s.address)
        assertTrue(s.isLowSecurity)
        assertEquals("X-Trace: on", s.customHeaders)
        assertEquals(99L, s.timestamp)
        assertEquals("", s.clientCert)
    }

    @Test
    fun aFileCannotCarryAPasswordTokenSaltCertificateOrIdIntoTheServer() {
        val s = read(
            """[{"name":"Home","address":"https://music.example.org","username":"alice","password":"hacked",
                "token":"t","salt":"s","clientCert":"alias","id":"old-id","serverId":"old-id"}]"""
        ).single()

        assertEquals("", s.password)
        assertEquals("", s.clientCert)
        assertEquals("n1", s.serverId)
    }

    @Test
    fun anEditedFileCannotBringBackACredentialHeader() {
        val s = read(
            """[{"address":"https://music.example.org","username":"alice",
                "customHeaders":"Authorization: Basic x\nX-Trace: on\nX-Api-Key: k"}]"""
        ).single()

        assertEquals("X-Trace: on", s.customHeaders)
    }

    @Test
    fun aMissingNameIsTheHostLikeInTheForm() {
        val s = read("""[{"address":"https://music.example.org:8443","username":"alice"}]""").single()
        assertEquals("music.example.org:8443", s.serverName)
        assertFalse(s.isLowSecurity)
        assertNull(s.customHeaders)
    }

    @Test
    fun malformedEntriesAreSkippedAndTheOthersAreKept() {
        val servers = read(
            """[
                "text",
                null,
                42,
                {"address":"https://a.example.org"},
                {"username":"bob"},
                {"address":"not an address","username":"bob"},
                {"address":"ftp://a.example.org","username":"bob"},
                {"address":"https://b.example.org","username":""},
                {"address":["https://c.example.org"],"username":"bob"},
                {"address":"https://ok.example.org","username":"carol","name":7,"legacySignIn":"yes","localAddress":"nope","customHeaders":5}
            ]"""
        )

        val s = servers.single()
        assertEquals("https://ok.example.org", s.address)
        assertEquals("carol", s.username)
        // The fields of the wrong type are left out, not the whole entry.
        assertEquals("ok.example.org", s.serverName)
        assertFalse(s.isLowSecurity)
        assertNull(s.customHeaders)
    }

    @Test
    fun serversThatIsNotAnArrayReadsAsNone() {
        assertTrue(ServerBackup.fromJson(null, { "x" }, 0L).isEmpty())
        assertTrue(read("""{"address":"https://a.example.org","username":"bob"}""").isEmpty())
        assertTrue(read("\"servers\"").isEmpty())
    }

    // ---- Which of them are added

    @Test
    fun aServerWithTheSameAddressAndUserAsASavedOneIsNotAdded() {
        val saved = listOf(server(id = "keep", address = "https://music.example.org", user = "alice"))
        val imported = listOf(
            server(id = "n1", address = "https://music.example.org", user = "alice", name = "Other name"),
            // The address is compared as the app does: scheme and host in any case, no trailing slash.
            server(id = "n2", address = "HTTPS://Music.Example.org/", user = "alice"),
            server(id = "n3", address = "https://music.example.org", user = "bob"),
            server(id = "n4", address = "https://other.example.org", user = "alice"),
        )

        assertEquals(listOf("n3", "n4"), ServerBackup.toAdd(imported, saved).map { it.serverId })
    }

    @Test
    fun aServerListedTwiceInTheFileIsAddedOnce() {
        val imported = listOf(server(id = "n1"), server(id = "n2"))
        assertEquals(listOf("n1"), ServerBackup.toAdd(imported, emptyList()).map { it.serverId })
    }
}
