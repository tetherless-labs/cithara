package com.gesaracino.cithara.repository

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.Response
import java.io.IOException

/** The outcome of a legacy action (OUX-2.03): pure JVM, on the rules of LoadOutcome. */
class ActionResultTest {
    private fun ok(status: String? = ResponseStatus.OK) = Response.success(ApiResponse().apply { subsonicResponse.status = status })

    private fun http(code: Int, body: String = "") =
        Response.error<ApiResponse>(code, body.toResponseBody("application/json".toMediaType()))

    @Test
    fun aTransportFailureFails() {
        assertEquals(ActionResult.FAILED, ActionResults.of(null, IOException("Unable to resolve host")))
        assertEquals("the failure wins over any response", ActionResult.FAILED, ActionResults.of(ok(), IOException("x")))
    }

    @Test
    fun anHttpErrorFails() {
        assertEquals(ActionResult.FAILED, ActionResults.of(http(500), null))
        assertEquals(ActionResult.FAILED, ActionResults.of(http(503), null))
    }

    @Test
    fun aFailedEnvelopeFails() {
        assertEquals(ActionResult.FAILED, ActionResults.of(ok(ResponseStatus.FAILED), null))
    }

    @Test
    fun http501IsAFailureNotAFactAboutTheServer() {
        assertEquals(ActionResult.FAILED, ActionResults.of(http(501), null))
    }

    @Test
    fun a404WithoutAnEnvelopeIsAFailureNotAFactAboutTheServer() {
        assertEquals(ActionResult.FAILED, ActionResults.of(http(404, "404 page not found"), null))
    }

    @Test
    fun aGoodAnswerIsDoneOrEmpty() {
        assertEquals(ActionResult.DONE, ActionResults.of(ok(), null))
        assertEquals(ActionResult.EMPTY, ActionResults.of(ok(), null, empty = true))
    }

    @Test
    fun emptyNeverHidesAFailure() {
        assertEquals(ActionResult.FAILED, ActionResults.of(http(500), null, empty = true))
        assertEquals(ActionResult.FAILED, ActionResults.of(null, IOException(), empty = true))
    }
}
