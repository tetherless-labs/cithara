package com.gesaracino.cithara.library.server

import com.gesaracino.cithara.model.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerIdentityTest {
    private val base = Server(
        serverId = "id-1",
        serverName = "Home",
        username = "alice",
        password = "pw",
        address = "https://music.example.com",
        timestamp = 1L,
        isLowSecurity = false,
        clientCert = null,
        customHeaders = null,
    )

    @Test fun fingerprintUsesTheSameIdentityRules() {
        assertEquals(ServerIdentity.fingerprint(base), ServerIdentity.fingerprint(base.copy(address = "  HTTPS://music.example.com:443/  ")))
        assertNotEquals(ServerIdentity.fingerprint(base), ServerIdentity.fingerprint(base.copy(username = "bob")))
        assertNotEquals(ServerIdentity.fingerprint(base), ServerIdentity.fingerprint(base.copy(address = "https://other.example.com")))
    }

    @Test
    fun schemeHostCaseAndTrailingSlashAreIgnored() {
        val a = base.copy(address = "https://Music.Example.com/")
        assertTrue(ServerIdentity.isSameLibrary(a, base))
        assertTrue(ServerIdentity.isSameLibrary(base, a))
        assertTrue(ServerIdentity.isSameLibrary(base.copy(address = "  HTTPS://music.example.com  "), base))
    }

    @Test
    fun defaultPortEqualsNoPort() {
        assertTrue(ServerIdentity.isSameLibrary(base.copy(address = "https://music.example.com:443"), base))
    }

    @Test
    fun unrelatedChangesKeepTheLibrary() {
        assertTrue(ServerIdentity.isSameLibrary(base, base.copy(password = "other")))
        assertTrue(ServerIdentity.isSameLibrary(base, base.copy(serverName = "Renamed")))
        assertTrue(ServerIdentity.isSameLibrary(base, base.copy(customHeaders = "X-Token: abc")))
        assertTrue(ServerIdentity.isSameLibrary(base, base.copy(isLowSecurity = true)))
        assertTrue(ServerIdentity.isSameLibrary(base, base.copy(clientCert = "cert-alias")))
    }

    @Test
    fun anotherHostIsAnotherLibrary() {
        assertFalse(ServerIdentity.isSameLibrary(base, base.copy(address = "https://other.example.com")))
    }

    @Test
    fun anotherPortIsAnotherLibrary() {
        assertFalse(ServerIdentity.isSameLibrary(base, base.copy(address = "https://music.example.com:8443")))
    }

    @Test
    fun anotherSchemeOrPathIsAnotherLibrary() {
        assertFalse(ServerIdentity.isSameLibrary(base, base.copy(address = "http://music.example.com")))
        assertFalse(ServerIdentity.isSameLibrary(base, base.copy(address = "https://music.example.com/navidrome")))
        assertTrue(
            ServerIdentity.isSameLibrary(
                base.copy(address = "https://music.example.com/navidrome/"),
                base.copy(address = "https://Music.Example.com/navidrome"),
            )
        )
    }

    @Test
    fun anotherUsernameIsAnotherLibrary() {
        assertFalse(ServerIdentity.isSameLibrary(base, base.copy(username = "bob")))
    }

    // COR-34 (P3-B-02): the edit that fixes a redirect keeps the library; isSameLibrary itself is unchanged.
    private fun http(address: String) = base.copy(address = address)

    @Test
    fun anEditToTheRedirectOriginKeepsTheLibraryWhateverTheOldHostOrPort() {
        val origin = "https://music.example.com"
        assertTrue(ServerIdentity.isSameLibraryAfterEdit(http("http://music.example.com:4533"), http("https://music.example.com"), origin))
        assertTrue(ServerIdentity.isSameLibraryAfterEdit(http("http://old.example.net/navidrome"), http("https://music.example.com/navidrome"), origin))
        // The origin carries no port, so it means the default one: another port is another address.
        assertTrue(ServerIdentity.isSameLibraryAfterEdit(http("http://music.example.com"), http("https://music.example.com:443"), origin))
        assertFalse(ServerIdentity.isSameLibraryAfterEdit(http("http://music.example.com"), http("https://music.example.com:8443"), origin))
        assertFalse("the plain rule does not know the origin", ServerIdentity.isSameLibrary(http("http://old.example.net"), http("https://music.example.com")))
    }

    @Test
    fun anOriginWithAPortKeepsTheLibraryOnlyForThatPort() {
        val origin = "http://10.0.2.2:4601"
        assertTrue(ServerIdentity.isSameLibraryAfterEdit(http("http://old.example.net:4533"), http("http://10.0.2.2:4601"), origin))
        assertFalse("port dropped", ServerIdentity.isSameLibraryAfterEdit(http("http://old.example.net:4533"), http("http://10.0.2.2"), origin))
        assertFalse("another port", ServerIdentity.isSameLibraryAfterEdit(http("http://old.example.net:4533"), http("http://10.0.2.2:4533"), origin))
    }

    @Test
    fun anEditThatDoesNotPointAtTheOriginOrChangesThePathOrTheUserIsAnotherLibrary() {
        val origin = "https://music.example.com"
        val old = http("http://music.example.com:4533")
        assertFalse(ServerIdentity.isSameLibraryAfterEdit(old, http("https://other.example.com"), origin))
        assertFalse(ServerIdentity.isSameLibraryAfterEdit(old, http("http://music.example.com"), origin))
        assertFalse("another path", ServerIdentity.isSameLibraryAfterEdit(old, http("https://music.example.com/navidrome"), origin))
        assertFalse("another user", ServerIdentity.isSameLibraryAfterEdit(old, base.copy(address = "https://music.example.com", username = "bob"), origin))
        assertFalse("no origin recorded", ServerIdentity.isSameLibraryAfterEdit(old, http("https://other.example.com")))
        assertFalse("a bad origin", ServerIdentity.isSameLibraryAfterEdit(old, http("https://other.example.com"), "not an origin"))
    }

    @Test
    fun aChangeOfOnlyTheSchemeKeepsTheLibraryWithoutAnOrigin() {
        assertTrue(ServerIdentity.isSameLibraryAfterEdit(http("http://music.example.com"), http("https://music.example.com")))
        assertTrue(ServerIdentity.isSameLibraryAfterEdit(http("https://music.example.com/navidrome/"), http("http://Music.Example.com/navidrome")))
        assertTrue("an explicit port that stays", ServerIdentity.isSameLibraryAfterEdit(http("http://music.example.com:4533"), http("https://music.example.com:4533")))
        assertFalse("the port changes with the scheme", ServerIdentity.isSameLibraryAfterEdit(http("http://music.example.com:4533"), http("https://music.example.com")))
        assertFalse("another host", ServerIdentity.isSameLibraryAfterEdit(http("http://music.example.com"), http("https://other.example.com")))
        assertFalse("another path", ServerIdentity.isSameLibraryAfterEdit(http("http://music.example.com"), http("https://music.example.com/x")))
    }

    @Test
    fun anyOtherEditStaysTheSameAsTheStrictRule() {
        assertTrue(ServerIdentity.isSameLibraryAfterEdit(base, base.copy(password = "other", serverName = "Renamed")))
        assertFalse(ServerIdentity.isSameLibraryAfterEdit(base, http("https://music.example.com:8443")))
        assertFalse(ServerIdentity.isSameLibraryAfterEdit(base, http("https://other.example.com")))
        assertFalse(ServerIdentity.isSameLibraryAfterEdit(base, base.copy(username = "bob")))
    }

    @Test
    fun theFormIsFilledWithTheOriginAndTheSavedPath() {
        assertEquals("https://music.example.com", ServerIdentity.addressAtOrigin("http://music.example.com:4533", "https://music.example.com"))
        assertEquals("https://music.example.com/navidrome", ServerIdentity.addressAtOrigin("http://old.example.net:4533/navidrome/", "https://music.example.com"))
        assertEquals("https://[::1]", ServerIdentity.addressAtOrigin("http://[::1]:4533", "https://[::1]"))
        assertEquals("http://10.0.2.2:4601", ServerIdentity.addressAtOrigin("http://old.example.net:4533", "http://10.0.2.2:4601"))
        assertEquals("http://10.0.2.2:4601/navidrome", ServerIdentity.addressAtOrigin("http://old.example.net/navidrome/", "http://10.0.2.2:4601"))
        assertEquals("https://[::1]:8443", ServerIdentity.addressAtOrigin("http://[::1]:4533", "https://[::1]:8443"))
        assertEquals("a default port is omitted", "https://music.example.com", ServerIdentity.addressAtOrigin("http://x:1", "https://music.example.com:443"))
        assertEquals(null, ServerIdentity.addressAtOrigin("not an address", "https://music.example.com"))
        assertEquals(null, ServerIdentity.addressAtOrigin("http://music.example.com", "nope"))
    }

    @Test
    fun unparseableAddressesFallBackToStringNormalization() {
        val a = base.copy(address = "ftp://Music.Example.com/")
        val b = base.copy(address = "ftp://music.example.com")
        assertTrue(ServerIdentity.isSameLibrary(a, b))
        assertFalse(ServerIdentity.isSameLibrary(a, base.copy(address = "ftp://other.example.com")))
    }

    private fun media(address: String, user: String = "alice") = "$address/rest/download?u=$user&s=salt&t=token&v=1.16.1&id=42"

    @Test
    fun aMediaAddressIsOfTheAccountOnlyWithTheSameAddressAndUser() {
        fun isOfBase(url: String) = ServerIdentity.isMediaAddressOf(url, base.address, base.username)
        assertTrue(isOfBase(media("https://music.example.com")))
        assertTrue(isOfBase(media("HTTPS://Music.Example.com:443")))
        assertTrue(ServerIdentity.isMediaAddressOf(media("https://music.example.com"), "  HTTPS://MUSIC.example.com:443/  ", "alice"))
        assertTrue(ServerIdentity.isMediaAddressOf(media("https://music.example.com/music"), "https://music.example.com/music/", "alice"))
        assertFalse(isOfBase(media("http://music.example.com")))
        assertFalse(isOfBase(media("https://music.example.com:8443")))
        assertFalse(isOfBase(media("https://other.example.com")))
        assertFalse(isOfBase(media("https://music.example.com/music")))
        assertFalse(isOfBase(media("https://music.example.com", "bob")))
        assertFalse(isOfBase(media("https://music.example.com", "Alice")))
        assertFalse(isOfBase("https://music.example.com/rest/download?id=42"))
        assertFalse(isOfBase("https://music.example.com/download?u=alice"))
        assertFalse(isOfBase("content://downloads/42"))
        assertFalse(ServerIdentity.isMediaAddressOf(media("https://music.example.com"), base.address, null))
    }

    @Test
    fun theUserNameOfAMediaAddressIsReadDecoded() {
        fun isOf(written: String, user: String) =
            ServerIdentity.isMediaAddressOf(media("https://music.example.com", written), base.address, user)
        assertTrue(isOf("a%20b%26c%2Bd%40e", "a b&c+d@e"))
        assertTrue("a space as older stored addresses wrote it", isOf("a+b", "a b"))
        assertFalse(isOf("a+b", "a+b"))
        assertFalse(isOf("a%zz", "a%zz"))
    }

    @Test
    fun aWaitingRequestMovesToTheNewAddressOfTheSameEntry() {
        val moved = ServerIdentity.movedMediaAddress(media("http://music.example.com"), http("http://music.example.com"), base)
        assertEquals(media("https://music.example.com"), moved)
        assertEquals(
            media("https://new.example.com/music"),
            ServerIdentity.movedMediaAddress(media("https://music.example.com"), base, http("https://new.example.com/music/")),
        )
        assertEquals(
            "a request that is not of the old entry stays",
            null,
            ServerIdentity.movedMediaAddress(media("https://music.example.com", "bob"), base, http("https://new.example.com")),
        )
    }

    @Test
    fun anHttpsRequestBecomesPlainHttpOnlyWithTheAgreement() {
        val secure = media("https://music.example.com")
        val plain = http("http://music.example.com")
        assertEquals(null, ServerIdentity.movedMediaAddress(secure, base, plain))
        assertEquals(media("http://music.example.com"), ServerIdentity.movedMediaAddress(secure, base, plain, allowPlainHttp = true))
    }
}
