package com.gesaracino.cithara.library.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteErrorTest {

    @Test
    fun fixedErrorsHaveStableCodes() {
        assertEquals("NETWORK", RemoteError.Network.code)
        assertTrue(RemoteError.Network.retryable)
        assertEquals("NOT_NETWORK_FRESH", RemoteError.NotNetworkFresh.code)
        assertTrue(RemoteError.NotNetworkFresh.retryable)
        assertEquals("MALFORMED", RemoteError.Malformed.code)
        assertFalse(RemoteError.Malformed.retryable)
    }

    @Test
    fun httpRetryableOnlyFor5xxAnd429() {
        for (status in listOf(500, 502, 503, 599, 429)) {
            assertTrue("$status", RemoteError.Http(status).retryable)
        }
        for (status in listOf(301, 400, 401, 403, 404, 499)) {
            assertFalse("$status", RemoteError.Http(status).retryable)
        }
        assertEquals("HTTP_503", RemoteError.Http(503).code)
    }

    @Test
    fun subsonicAuthCodesMapToAuth() {
        for (code in listOf(40, 41, 42, 44)) {
            assertEquals("$code", "AUTH", RemoteError.Subsonic(code).code)
            assertTrue("$code", RemoteError.Subsonic(code).signInRequired)
        }
    }

    @Test
    fun error43IsAClientErrorThatAsksForNoSignIn() {
        assertEquals("SUBSONIC_43", RemoteError.Subsonic(43).code)
        assertFalse(RemoteError.Subsonic(43).signInRequired)
    }

    @Test
    fun onlyHttp401AsksForASignInAndKeepsItsCode() {
        assertTrue(RemoteError.Http(401).signInRequired)
        assertEquals("HTTP_401", RemoteError.Http(401).code)
        for (status in listOf(400, 403, 404, 500)) assertFalse("$status", RemoteError.Http(status).signInRequired)
        assertFalse(RemoteError.Network.signInRequired)
    }

    @Test
    fun error50NotAuthorisedIsNotASignInFailureAndKeepsItsOwnCode() {
        assertEquals("SUBSONIC_50", RemoteError.Subsonic(50).code)
        assertFalse(RemoteError.Subsonic(50).retryable)
    }

    @Test
    fun otherSubsonicCodesKeepTheirNumber() {
        assertEquals("SUBSONIC_10", RemoteError.Subsonic(10).code)
        assertEquals("SUBSONIC_70", RemoteError.Subsonic(70).code)
        assertEquals("SUBSONIC_51", RemoteError.Subsonic(51).code)
    }

    @Test
    fun missingSubsonicCodeIsUnknown() {
        assertEquals("SUBSONIC_UNKNOWN", RemoteError.Subsonic(null).code)
    }

    @Test
    fun subsonicErrorsAreNeverRetryable() {
        assertFalse(RemoteError.Subsonic(40).retryable)
        assertFalse(RemoteError.Subsonic(70).retryable)
        assertFalse(RemoteError.Subsonic(null).retryable)
    }
}
