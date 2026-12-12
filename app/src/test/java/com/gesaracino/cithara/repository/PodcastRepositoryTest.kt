package com.gesaracino.cithara.repository

import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.remote.FakeCall
import com.gesaracino.cithara.repository.PodcastRepository.Result.Kind
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.api.podcast.PodcastClient
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.profile.Capabilities
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.verify
import org.mockito.kotlin.whenever
import retrofit2.Call
import retrofit2.Response
import java.io.IOException

/**
 * The podcast actions of [PodcastRepository] that the view models used to run themselves (ARCH-007,
 * APP-ARCH-001): for each of them, what the view model receives on success, on HTTP 501 (Navidrome
 * answers it for podcasts when they are off), on a failed status, on any other HTTP answer and when
 * the request fails on the way. The Subsonic client behind [App] is a mock that returns [FakeCall]s.
 */
class PodcastRepositoryTest {
    /** One action of the repository: how to call it, how to make the fake client answer it, and what the client must have been asked. */
    private class Action(
        val name: String,
        val run: (PodcastRepository, PodcastRepository.ResultListener) -> Unit,
        val stub: (PodcastClient, Call<ApiResponse>) -> Unit,
        val verifyCall: (PodcastClient) -> Unit,
    )

    private val actions = listOf(
        Action(
            "createPodcastChannel",
            { repo, listener -> repo.createPodcastChannel("https://feed.example/rss", listener) },
            { client, call -> whenever(client.createPodcastChannel("https://feed.example/rss")).thenReturn(call) },
            { client -> verify(client).createPodcastChannel("https://feed.example/rss") },
        ),
        Action(
            "deletePodcastChannel",
            { repo, listener -> repo.deletePodcastChannel("c1", listener) },
            { client, call -> whenever(client.deletePodcastChannel("c1")).thenReturn(call) },
            { client -> verify(client).deletePodcastChannel("c1") },
        ),
        Action(
            "deletePodcastEpisode",
            { repo, listener -> repo.deletePodcastEpisode("e1", listener) },
            { client, call -> whenever(client.deletePodcastEpisode("e1")).thenReturn(call) },
            { client -> verify(client).deletePodcastEpisode("e1") },
        ),
        Action(
            "downloadPodcastEpisode",
            { repo, listener -> repo.downloadPodcastEpisode("e1", listener) },
            { client, call -> whenever(client.downloadPodcastEpisode("e1")).thenReturn(call) },
            { client -> verify(client).downloadPodcastEpisode("e1") },
        ),
    )

    /** Runs [action] against a client that answers with [call] and returns what the listener got. */
    private fun run(action: Action, call: Call<ApiResponse>): List<PodcastRepository.Result> {
        val client = mock(PodcastClient::class.java)
        action.stub(client, call)
        val subsonic = mock(Subsonic::class.java)
        whenever(subsonic.podcastClient).thenReturn(client)

        val received = mutableListOf<PodcastRepository.Result>()
        mockStatic(App::class.java).use { app ->
            app.`when`<Subsonic> { App.getSubsonicClientInstance(false) }.thenReturn(subsonic)
            // Capabilities over an in-memory store: the default one reads App.getContext(), a mock here.
            val capabilities = Capabilities(ServerProfileStore(FakeSharedPreferences()), { "srv" })
            action.run(PodcastRepository(capabilities)) { received += it }
        }
        action.verifyCall(client)
        return received
    }

    private fun answer(status: String): Call<ApiResponse> =
        FakeCall(Response.success(ApiResponse().apply { subsonicResponse.status = status }))

    private fun httpError(code: Int, body: String = ""): Call<ApiResponse> =
        FakeCall(Response.error(code, body.toResponseBody("text/plain".toMediaType())))

    private fun single(action: Action, call: Call<ApiResponse>): PodcastRepository.Result {
        val received = run(action, call)
        assertEquals("${action.name}: one result", 1, received.size)
        return received.single()
    }

    @Test
    fun anOkStatusIsASuccess() {
        for (action in actions) {
            val result = single(action, answer(ResponseStatus.OK))
            assertEquals(action.name, Kind.OK, result.kind)
            assertEquals(action.name, 200, result.httpCode)
            assertNull(action.name, result.serverMessage)
            assertNull(action.name, result.error)
        }
    }

    @Test
    fun http501IsReportedAsNotSupported() {
        for (action in actions) {
            val result = single(action, httpError(501, "Not implemented"))
            assertEquals(action.name, Kind.NOT_SUPPORTED, result.kind)
            assertEquals(action.name, 501, result.httpCode)
            assertNull("${action.name}: the body of a 501 is not read", result.serverMessage)
        }
    }

    @Test
    fun aFailedStatusIsNotASuccessAndNotAnHttpError() {
        for (action in actions) {
            val result = single(action, answer(ResponseStatus.FAILED))
            assertEquals(action.name, Kind.FAILED_STATUS, result.kind)
            assertEquals(action.name, 200, result.httpCode)
        }
    }

    @Test
    fun anHttpErrorCarriesTheCodeAndTheTextTheServerSent() {
        for (action in actions) {
            val result = single(action, httpError(500, "boom"))
            assertEquals(action.name, Kind.HTTP_ERROR, result.kind)
            assertEquals(action.name, 500, result.httpCode)
            assertEquals(action.name, "boom", result.serverMessage)
        }
    }

    @Test
    fun anHttpErrorWithAnEmptyBodyHasNoServerText() {
        for (action in actions) {
            val result = single(action, httpError(404))
            assertEquals(action.name, Kind.HTTP_ERROR, result.kind)
            assertEquals(action.name, 404, result.httpCode)
            assertNull(action.name, result.serverMessage)
        }
    }

    @Test
    fun anErrorBodyThatCannotBeReadLeavesTheCodeAlone() {
        val unreadable = object : ResponseBody() {
            override fun contentType() = "text/plain".toMediaType()
            override fun contentLength() = -1L
            override fun source(): BufferedSource = throw IOException("closed")
        }
        for (action in actions) {
            val result = single(action, FakeCall(Response.error(500, unreadable)))
            assertEquals(action.name, Kind.HTTP_ERROR, result.kind)
            assertEquals(action.name, 500, result.httpCode)
            assertNull(action.name, result.serverMessage)
        }
    }

    @Test
    fun aSuccessfulAnswerWithoutABodyIsAnHttpError() {
        for (action in actions) {
            val result = single(action, FakeCall(Response.success<ApiResponse>(null)))
            assertEquals(action.name, Kind.HTTP_ERROR, result.kind)
            assertEquals(action.name, 200, result.httpCode)
            assertNull(action.name, result.serverMessage)
        }
    }

    @Test
    fun aTransportFailureIsPassedOnWithItsCause() {
        val failure = IOException("timeout")
        for (action in actions) {
            val result = single(action, FakeCall(failure = failure))
            assertEquals(action.name, Kind.NETWORK_ERROR, result.kind)
            assertEquals(action.name, 0, result.httpCode)
            assertSame(action.name, failure, result.error)
            assertEquals(action.name, "timeout", result.error?.message)
        }
    }

    @Test
    fun nothingIsReportedUntilTheServerAnswers() {
        for (action in actions) {
            val received = run(action, FakeCall())
            assertTrue("${action.name}: pending request, no result", received.isEmpty())
        }
    }
}
