package com.gesaracino.cithara.repository

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.util.function.Consumer

/** The failure signal of the Library tab loads: pure JVM. */
class LoadOutcomeTest {
    private fun ok(status: String? = ResponseStatus.OK) = Response.success(ApiResponse().apply { subsonicResponse.status = status })

    @Test
    fun anOkAnswerIsNotAFailure() {
        assertFalse(LoadOutcome.isFailure(ok(), null))
    }

    @Test
    fun aTransportFailureIsAFailure() {
        assertTrue(LoadOutcome.isFailure(null, IOException("offline")))
        assertTrue("the failure wins over any response", LoadOutcome.isFailure(ok(), IOException("offline")))
    }

    @Test
    fun noResponseIsAFailure() {
        assertTrue(LoadOutcome.isFailure(null, null))
    }

    @Test
    fun anHttpErrorIsAFailure() {
        val body = "".toResponseBody("application/json".toMediaType())
        assertTrue(LoadOutcome.isFailure(Response.error<ApiResponse>(503, body), null))
    }

    @Test
    fun anEmptyBodyIsAFailure() {
        assertTrue(LoadOutcome.isFailure(Response.success<ApiResponse>(null), null))
    }

    @Test
    fun aFailedStatusInsideHttp200IsAFailure() {
        assertTrue(LoadOutcome.isFailure(ok(ResponseStatus.FAILED), null))
        assertTrue(LoadOutcome.isFailure(ok(null), null))
    }

    @Test
    fun theLyricsRequestJudgesTheHttpStatusOnly() {
        // Every HTTP error is a failure, a missing route included; a 200 with any envelope (error 70 included) is an answer.
        val body = "".toResponseBody("application/json".toMediaType())
        for (status in listOf(404, 410, 500, 501)) {
            assertTrue("$status", LoadOutcome.isHttpFailure(Response.error<ApiResponse>(status, body), null))
        }
        assertTrue(LoadOutcome.isHttpFailure(null, IOException("offline")))
        assertFalse(LoadOutcome.isHttpFailure(ok(), null))
        assertFalse(LoadOutcome.isHttpFailure(ok(ResponseStatus.FAILED), null)) // error 70 envelope
    }

    @Test
    fun aMissingRouteIsAFailureAsAServerErrorIs() {
        val body = "".toResponseBody("application/json".toMediaType())
        for (status in listOf(404, 410, 500, 501)) {
            assertTrue("$status", LoadOutcome.isFailure(Response.error<ApiResponse>(status, body), null))
        }
    }

    @Test
    fun reportCallsTheListenerOnceWithTheOutcome() {
        val seen = mutableListOf<Boolean>()
        val listener = Consumer<Boolean> { seen += it }
        LoadOutcome.report(listener, ok(), null)
        LoadOutcome.report(listener, null, IOException())
        assertEquals(listOf(false, true), seen)
    }

    @Test
    fun reportWithoutAListenerDoesNothing() {
        LoadOutcome.report(null, ok(), null)
    }
}
