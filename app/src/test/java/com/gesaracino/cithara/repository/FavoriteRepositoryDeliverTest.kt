package com.gesaracino.cithara.repository

import com.gesaracino.cithara.interfaces.StarCallback
import com.gesaracino.cithara.library.favorites.StarOutcomeCallback
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Error
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.util.FavoriteRegistry
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.util.UUID

/**
 * The answer to an online star or unstar. Only a change the server accepted runs the
 * `onAccepted` hook, which for the screens refreshes the saved starred data that Home's starred
 * sections read (before, an online star never reached them until the cached data was an hour old).
 */
class FavoriteRepositoryDeliverTest {

    private val events = mutableListOf<String>()
    private val callback = object : StarCallback {
        override fun onSuccess() { events += "success" }
        override fun onRefused() { events += "refused" }
        override fun onError() { events += "error" }
    }
    private val onAccepted = Runnable { events += "refresh" }

    private fun record() = FavoriteRegistry.set(FavoriteRegistry.Kind.ALBUM, "al-${UUID.randomUUID()}", true)

    private fun answer(status: String) = Response.success(ApiResponse().apply { subsonicResponse.status = status })

    @Test
    fun anAcceptedChangeRefreshesTheStarredDataBeforeTheCallback() {
        FavoriteRepository.deliver(answer(ResponseStatus.OK), record(), callback, onAccepted)
        assertEquals(listOf("refresh", "success"), events)
    }

    @Test
    fun aRefusedChangeDoesNotRefresh() {
        FavoriteRepository.deliver(answer(ResponseStatus.FAILED), record(), callback, onAccepted)
        assertEquals(listOf("refused"), events)
    }

    @Test
    fun anUndeliveredChangeDoesNotRefresh() {
        val error = Response.error<ApiResponse>(503, "".toResponseBody(null))
        FavoriteRepository.deliver(error, record(), callback, onAccepted)
        assertEquals(listOf("error"), events)
    }

    // ---- SYNC-001: a callback that takes the meaning of the answer (the outbox) ----

    private val outcomes = mutableListOf<ApiOutcome>()
    private val outcomeCallback = object : StarOutcomeCallback {
        override fun onOutcome(outcome: ApiOutcome) { outcomes += outcome; events += "outcome" }
        override fun onSuccess() { events += "success" }
        override fun onRefused() { events += "refused" }
        override fun onError() { events += "error" }
    }

    private fun failed(code: Int?, message: String? = null) = Response.success(
        ApiResponse().apply {
            subsonicResponse.status = ResponseStatus.FAILED
            if (code != null) subsonicResponse.error = Error().also { it.code = code; it.message = message }
        },
    )

    private fun deliverOutcome(response: Response<ApiResponse>, record: FavoriteRegistry.Record? = record()) =
        FavoriteRepository.deliver(response, record, outcomeCallback, onAccepted)

    @Test
    fun anAcceptedChangeTellsTheOutcomeAfterTheRefresh() {
        deliverOutcome(answer(ResponseStatus.OK))
        assertEquals(listOf("refresh", "outcome"), events)
        assertEquals(listOf<ApiOutcome>(ApiOutcome.Ok), outcomes)
    }

    @Test
    fun error70IsTheItemGoneAndDoesNotRefresh() {
        val record = record()
        deliverOutcome(failed(70, "Album not found"), record)
        assertEquals(listOf("outcome"), events)
        assertEquals(listOf<ApiOutcome>(ApiOutcome.NotFound), outcomes)
        assertFalse(FavoriteRegistry.isCurrent(record))
    }

    @Test
    fun everyOtherErrorCodeIsToldAsItsOwnOutcomeNotAsARefusal() {
        deliverOutcome(failed(0, "Something went wrong"))
        deliverOutcome(failed(40))
        deliverOutcome(failed(41))
        deliverOutcome(failed(42))
        deliverOutcome(failed(43))
        deliverOutcome(failed(44))
        deliverOutcome(failed(50))
        deliverOutcome(failed(60, "Trial is over"))
        assertEquals(
            listOf(
                ApiOutcome.ServerError(0, "Something went wrong"),
                ApiOutcome.WrongCredentials,
                ApiOutcome.MethodRefused(41),
                ApiOutcome.MethodRefused(42),
                ApiOutcome.AuthConflict(43),
                ApiOutcome.AuthConflict(44),
                ApiOutcome.NotAuthorized,
                ApiOutcome.ServerError(60, "Trial is over"),
            ),
            outcomes,
        )
        // Never through the plain callbacks, and no refresh: nothing was accepted.
        assertEquals(List(8) { "outcome" }, events)
    }

    @Test
    fun aKeptLikeStaysTheCurrentDecisionOfTheRegistry() {
        val record = record()
        deliverOutcome(failed(40), record)
        assertTrue(FavoriteRegistry.isCurrent(record))
    }

    @Test
    fun httpErrorsAreToldWithTheirStatus() {
        deliverOutcome(Response.error(500, "".toResponseBody(null)))
        deliverOutcome(Response.error(401, "".toResponseBody(null)))
        // A 404 without a Subsonic answer is "no such operation" for an API call.
        deliverOutcome(Response.error(404, "".toResponseBody(null)))
        assertEquals(listOf(ApiOutcome.Http(500), ApiOutcome.Http(401), ApiOutcome.NotSupported), outcomes)
        assertEquals(List(3) { "outcome" }, events)
    }

    @Test
    fun theOfflineAnswerIsCacheOnly() {
        val raw = okhttp3.Response.Builder()
            .request(Request.Builder().url("http://localhost/rest/star").header("Cache-Control", "only-if-cached").build())
            .protocol(Protocol.HTTP_1_1)
            .code(504)
            .message("Unsatisfiable Request (only-if-cached)")
            .body("".toResponseBody(null))
            .build()
        deliverOutcome(Response.error("".toResponseBody(null), raw))
        assertEquals(listOf<ApiOutcome>(ApiOutcome.CacheOnly), outcomes)
    }

    @Test
    fun aRequestWithoutAnAnswerIsANetworkOutcome() {
        FavoriteRepository.deliverFailure(IOException("unreachable"), record(), outcomeCallback, onAccepted)
        assertEquals(1, outcomes.size)
        assertTrue(outcomes.single() is ApiOutcome.Network)
        assertEquals(listOf("outcome"), events)
    }

    @Test
    fun aRequestWithoutAnAnswerStillRetriesForACallbackThatDoesNotTakeOutcomes() {
        FavoriteRepository.deliverFailure(IOException("unreachable"), record(), callback, onAccepted)
        assertEquals(listOf("error"), events)
    }

    @Test
    fun aSupersededDecisionIsWithdrawnButTheOutboxIsStillTold() {
        val id = "al-${UUID.randomUUID()}"
        val first = FavoriteRegistry.set(FavoriteRegistry.Kind.ALBUM, id, true)
        FavoriteRegistry.set(FavoriteRegistry.Kind.ALBUM, id, false)

        deliverOutcome(Response.error(500, "".toResponseBody(null)), first)

        assertEquals(listOf<ApiOutcome>(ApiOutcome.Http(500)), outcomes)
        assertFalse(FavoriteRegistry.isCurrent(first))
    }

    @Test
    fun theOtherCallbacksKeepTheirOldBehaviourForEveryErrorCode() {
        // The screens' callbacks: a Subsonic failure is "refused", any other failure is retried.
        FavoriteRepository.deliver(failed(40), record(), callback, onAccepted)
        FavoriteRepository.deliver(failed(70), record(), callback, onAccepted)
        FavoriteRepository.deliver(Response.error(500, "".toResponseBody(null)), record(), callback, onAccepted)
        assertEquals(listOf("refused", "refused", "error"), events)
    }
}
