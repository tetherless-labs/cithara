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
        // COR-07: 501 and 404 are not failures, 500 is, and a 200 with any envelope (error 70 included) is an answer.
        val body = "".toResponseBody("application/json".toMediaType())
        assertFalse(LoadOutcome.isHttpFailureUnlessNotSupported(Response.error<ApiResponse>(501, body), null))
        assertFalse(LoadOutcome.isHttpFailureUnlessNotSupported(Response.error<ApiResponse>(404, body), null))
        assertTrue(LoadOutcome.isHttpFailureUnlessNotSupported(Response.error<ApiResponse>(500, body), null))
        assertTrue(LoadOutcome.isHttpFailureUnlessNotSupported(null, IOException("offline")))
        assertFalse(LoadOutcome.isHttpFailureUnlessNotSupported(ok(), null))
        assertFalse(LoadOutcome.isHttpFailureUnlessNotSupported(ok(ResponseStatus.FAILED), null)) // error 70 envelope
    }

    @Test
    fun aServerWithoutTheOperationIsNotAFailureButA500Is() {
        // COR-07: getLyricsBySongId answered 501 (or 404): an answer with nothing, not a failure.
        val body = "".toResponseBody("application/json".toMediaType())
        assertFalse(LoadOutcome.isFailureUnlessNotSupported(Response.error<ApiResponse>(501, body), null))
        assertFalse(LoadOutcome.isFailureUnlessNotSupported(Response.error<ApiResponse>(404, body), null))
        assertTrue(LoadOutcome.isFailureUnlessNotSupported(Response.error<ApiResponse>(500, body), null))
        assertTrue(LoadOutcome.isFailureUnlessNotSupported(null, IOException("offline")))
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
