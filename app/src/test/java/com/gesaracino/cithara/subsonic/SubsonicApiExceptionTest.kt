package com.gesaracino.cithara.subsonic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which sign-in errors are which: only 40 says the password is wrong. */
class SubsonicApiExceptionTest {
    private fun flags(code: Int?): Triple<Boolean, Boolean, Boolean> =
        SubsonicApiException(code, "x").let { Triple(it.isWrongCredentials, it.isMethodRefused, it.isAuthConflict) }

    @Test
    fun error40IsWrongCredentialsOnly() {
        assertEquals(Triple(true, false, false), flags(40))
    }

    @Test
    fun errors41And42AreARefusedMethodOnly() {
        assertEquals(Triple(false, true, false), flags(41))
        assertEquals(Triple(false, true, false), flags(42))
    }

    @Test
    fun errors43And44AreAnAuthConflictOnly() {
        assertEquals(Triple(false, false, true), flags(43))
        assertEquals(Triple(false, false, true), flags(44))
    }

    @Test
    fun otherCodesAndNoCodeAreNoneOfThem() {
        for (code in listOf(0, 10, 20, 30, 39, 45, 50, 70, null)) {
            assertEquals("code $code", Triple(false, false, false), flags(code))
        }
    }

    @Test
    fun theMessageKeepsItsForm() {
        val error = SubsonicApiException(41, "Token auth not supported")
        assertEquals("41 - Token auth not supported", error.message)
        assertEquals(41, error.code)
        assertTrue(error.isMethodRefused)
        assertFalse(error.isWrongCredentials)
    }
}
