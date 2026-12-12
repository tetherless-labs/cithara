package com.gesaracino.cithara.ui.server

import com.gesaracino.cithara.model.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerFormTest {
    private val valid = ServerFormInput(
        address = "https://music.example.com",
        username = "admin",
        password = "secret",
    )

    private val saved = Server(
        serverId = "id-1",
        serverName = "Home",
        username = "admin",
        password = "secret",
        address = "https://music.example.com",
        timestamp = 5L,
        isLowSecurity = true,
        clientCert = "my-cert",
        customHeaders = "CF-Access-Client-Id: abc",
    )

    // ---- Validation

    @Test
    fun aFormWithAddressUsernameAndPasswordIsValid() {
        assertTrue(ServerForm.validate(valid).isEmpty)
    }

    @Test
    fun theNameAndTheOptionsAreOptional() {
        assertTrue(ServerForm.validate(valid.copy(name = "", clientCert = "", customHeaders = "")).isEmpty)
    }

    @Test
    fun theRequiredFieldsAreReportedEachOnItsOwn() {
        val errors = ServerForm.validate(ServerFormInput())
        assertEquals(ServerFormErrors.AddressError.REQUIRED, errors.address)
        assertTrue(errors.username)
        assertTrue(errors.password)
        assertFalse(errors.isEmpty)
    }

    @Test
    fun anAddressThatIsNotAnHttpUrlIsInvalid() {
        assertEquals(ServerFormErrors.AddressError.INVALID, ServerForm.validate(valid.copy(address = "music.example.com")).address)
        assertEquals(ServerFormErrors.AddressError.INVALID, ServerForm.validate(valid.copy(address = "ftp://music.example.com")).address)
    }

    @Test
    fun anAddressWithACapitalisedSchemeIsValid() {
        assertTrue(ServerForm.validate(valid.copy(address = "Http://192.168.1.20:4533")).isEmpty)
    }

    @Test
    fun theFirstInvalidHeaderLineIsReported() {
        val errors = ServerForm.validate(valid.copy(customHeaders = "CF-Access-Client-Id: abc\nnot a header\nalso wrong"))
        assertEquals(2, errors.invalidHeaderLine)
        assertTrue(ServerForm.validate(valid.copy(customHeaders = "# a comment\n\nX-Token: 1")).isEmpty)
    }

    // ---- What is saved

    @Test
    fun aServerIsSavedTheWayTheEditorAlwaysSavedIt() {
        val server = ServerForm.toServer(valid, "new-id", 42L)
        assertEquals(
            Server(
                serverId = "new-id",
                serverName = "music.example.com",
                username = "admin",
                password = "secret",
                address = "https://music.example.com",
                timestamp = 42L,
                isLowSecurity = false,
                clientCert = "",
                customHeaders = null,
            ),
            server
        )
    }

    @Test
    fun theOptionsAreKeptAsTheyAreStored() {
        val server = ServerForm.toServer(ServerFormInput.from(saved), saved.serverId, saved.timestamp)
        assertEquals(saved, server)
    }

    @Test
    fun theAddressIsSavedNormalised() {
        val server = ServerForm.toServer(valid.copy(address = " Http://192.168.1.20:4533"), "id", 1L)
        assertEquals("http://192.168.1.20:4533", server.address)
    }

    @Test
    fun anEmptyNameIsTheHostOfTheAddress() {
        assertEquals("10.0.2.2:4533", ServerForm.toServer(valid.copy(address = "http://10.0.2.2:4533", name = "  "), "id", 1L).serverName)
        assertEquals("Home", ServerForm.toServer(valid.copy(name = " Home "), "id", 1L).serverName)
    }

    @Test
    fun blankHeadersAreSavedAsNullAndOthersTrimmed() {
        assertNull(ServerForm.toServer(valid.copy(customHeaders = " \n "), "id", 1L).customHeaders)
        assertEquals("X-Token: 1", ServerForm.toServer(valid.copy(customHeaders = "X-Token: 1\n"), "id", 1L).customHeaders)
    }

    // ---- Duplicate

    @Test
    fun aDuplicateHasTheSameFieldsAndANameStartingWithCopyOf() {
        val input = ServerForm.duplicate(saved) { "Copy of $it" }
        assertEquals("Copy of Home", input.name)
        assertEquals(ServerFormInput.from(saved).copy(name = "Copy of Home"), input)
    }

    @Test
    fun aDuplicateIsSavedUnderTheNewIdAndKeepsEveryOption() {
        val copy = ServerForm.toServer(ServerForm.duplicate(saved) { "Copy of $it" }, "new-id", 99L)
        assertEquals("new-id", copy.serverId)
        assertEquals(saved.copy(serverId = "new-id", serverName = "Copy of Home", timestamp = 99L), copy)
    }

    // ---- Advanced options

    @Test
    fun theOptionsInUseAreListedInTheOrderOfTheSection() {
        assertEquals(emptyList<ServerForm.AdvancedOption>(), ServerForm.advancedOptionsInUse(valid))
        assertEquals(
            listOf(
                ServerForm.AdvancedOption.CLIENT_CERTIFICATE,
                ServerForm.AdvancedOption.CUSTOM_HEADERS,
                ServerForm.AdvancedOption.LEGACY_SIGN_IN,
            ),
            ServerForm.advancedOptionsInUse(ServerFormInput.from(saved))
        )
        assertEquals(
            listOf(ServerForm.AdvancedOption.LEGACY_SIGN_IN),
            ServerForm.advancedOptionsInUse(valid.copy(legacySignIn = true))
        )
    }

    @Test
    fun blankHeadersAreNotAnOptionInUse() {
        assertEquals(emptyList<ServerForm.AdvancedOption>(), ServerForm.advancedOptionsInUse(valid.copy(customHeaders = "  ")))
    }

    @Test
    fun theHeaderCountIgnoresCommentsAndBlankLines() {
        assertEquals(0, ServerForm.headerCount(null))
        assertEquals(0, ServerForm.headerCount(""))
        assertEquals(2, ServerForm.headerCount("A: 1\n# note\n\nB: 2"))
    }
}
