package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.remote.FakeCall
import com.gesaracino.cithara.repository.ActionResult
import com.gesaracino.cithara.repository.PodcastRepository
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.api.podcast.PodcastClient
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.PodcastChannel
import com.gesaracino.cithara.subsonic.models.PodcastEpisode
import com.gesaracino.cithara.subsonic.models.Podcasts
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.capability.ServerOperations
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.ui.feedback.LegacyActionMessages
import com.gesaracino.cithara.ui.section.SectionState
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.whenever
import retrofit2.Call
import retrofit2.Response
import java.io.File
import java.io.IOException

/**
 * OUX-2.06: the channel page and its "download on the server" action. The Subsonic client behind [App] is a
 * mock that returns [FakeCall]s, so the real repository classifies the answers. Nothing is said before the call
 * ends, and the outcome is DONE, NOT_SUPPORTED or FAILED, worded from the offline state at that moment.
 */
class PodcastChannelPageViewModelTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val offline = MutableLiveData(false)
    private val channel = PodcastChannel(id = "c1", title = "Channel")

    /** Runs [block] with the client answering every podcast call with [call]. */
    private fun <T> withServer(call: Call<ApiResponse>, block: (PodcastChannelPageViewModel) -> T): T {
        val client = mock(PodcastClient::class.java)
        whenever(client.downloadPodcastEpisode("e1")).thenReturn(call)
        whenever(client.getPodcasts(true, "c1")).thenReturn(call)
        val subsonic = mock(Subsonic::class.java)
        whenever(subsonic.podcastClient).thenReturn(client)
        return mockStatic(App::class.java).use { app ->
            app.`when`<Subsonic> { App.getSubsonicClientInstance(false) }.thenReturn(subsonic)
            val capabilities = ServerOperations.forServer("srv", ServerProfileStore(FakeSharedPreferences()))
            val viewModel = PodcastChannelPageViewModel(mock(Application::class.java), PodcastRepository(capabilities), offline, 0L, pullEnvironment())
            viewModel.podcastChannel = channel
            block(viewModel)
        }
    }

    private fun answer(status: String = ResponseStatus.OK, init: ApiResponse.() -> Unit = {}): Call<ApiResponse> =
        FakeCall(Response.success(ApiResponse().apply { subsonicResponse.status = status; init() }))

    private fun httpError(code: Int): Call<ApiResponse> =
        FakeCall(Response.error(code, "".toResponseBody("text/plain".toMediaType())))

    private fun download(viewModel: PodcastChannelPageViewModel): List<ActionResult> {
        val results = mutableListOf<ActionResult>()
        viewModel.requestPodcastEpisodeDownload(PodcastEpisode(id = "e1")) { results += it }
        return results
    }

    // ---- the download action

    @Test
    fun aNetworkErrorIsAFailureNotTheRequestSentMessage() {
        val results = withServer(FakeCall(failure = IOException("no route"))) { download(it) }

        assertEquals(listOf(ActionResult.FAILED), results)
        val text = LegacyActionMessages.podcastDownloadTextFor(results.single(), offline = false)
        assertEquals(R.string.podcast_action_failed, text)
        assertTrue(text != R.string.podcast_episode_download_request_snackbar)
    }

    @Test
    fun aNetworkErrorOfflineIsTheOfflineSentence() {
        assertEquals(R.string.podcast_download_offline, LegacyActionMessages.podcastDownloadTextFor(ActionResult.FAILED, offline = true))
    }

    @Test
    fun anOkAnswerIsDoneAndOnlyThenTheRequestIsSaidToBeSent() {
        val results = withServer(answer()) { download(it) }

        assertEquals(listOf(ActionResult.DONE), results)
        assertEquals(R.string.podcast_episode_download_request_snackbar, LegacyActionMessages.podcastDownloadTextFor(ActionResult.DONE, offline = false))
    }

    @Test
    fun aServerErrorOnlineIsAFailure() {
        assertEquals(listOf(ActionResult.FAILED), withServer(httpError(500)) { download(it) })
        assertEquals(listOf(ActionResult.FAILED), withServer(answer(ResponseStatus.FAILED)) { download(it) })
    }

    @Test
    fun http501IsAFailure() {
        assertEquals(listOf(ActionResult.FAILED), withServer(httpError(501)) { download(it) })
        // Only a server documented to have no podcasts is said not to support them.
        assertEquals(R.string.podcast_channel_not_supported_snackbar, LegacyActionMessages.podcastDownloadTextFor(ActionResult.NOT_SUPPORTED, offline = false))
    }

    @Test
    fun nothingIsReportedBeforeTheCallEnds() {
        // A call that never answers: no outcome, so no message.
        val results = withServer(FakeCall()) { download(it) }

        assertEquals(emptyList<ActionResult>(), results)
    }

    @Test
    fun anEpisodeWithNoIdIsAFailureAtOnce() {
        val results = mutableListOf<ActionResult>()
        withServer(answer()) { it.requestPodcastEpisodeDownload(PodcastEpisode(), { r -> results += r }) }

        assertEquals(listOf(ActionResult.FAILED), results)
    }

    @Test
    fun theFragmentSaysNothingBeforeTheOutcome() {
        val root = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
        val fragment = File(root, "src/main/java/com/gesaracino/cithara/ui/fragment/PodcastChannelPageFragment.java").readText()
        val body = fragment.substringAfter("public void onPodcastEpisodeAltClick(")
        assertTrue(body.contains("LegacyActionMessages.podcastDownloadText(result)"))
        assertTrue("no message of its own", !body.contains("R.string.podcast_episode_download_request_snackbar"))
    }

    // ---- the episodes

    private fun stateOf(viewModel: PodcastChannelPageViewModel): SectionState {
        var seen: SectionState? = null
        viewModel.state.observeForever { seen = it }
        return seen!!
    }

    @Test
    fun aFailureOnlineIsCouldntUpdateNotNoEpisodes() {
        val state = withServer(httpError(500)) { viewModel ->
            viewModel.load()
            stateOf(viewModel)
        }

        assertEquals(SectionState.NOTICE_ONLY, state)
    }

    @Test
    fun aFailureOfflineIsTheOfflineText() {
        offline.value = true
        val state = withServer(FakeCall(failure = IOException("offline"))) { viewModel ->
            viewModel.load()
            stateOf(viewModel)
        }

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state)
    }

    @Test
    fun theEpisodesOfTheAnsweredChannelAreShown() {
        val (state, shown) = withServer(answer {
            subsonicResponse.podcasts = Podcasts().apply {
                channels = listOf(PodcastChannel(id = "c1", episodes = listOf(PodcastEpisode(id = "e1"), PodcastEpisode(id = "e2"))))
            }
        }) { viewModel ->
            viewModel.load()
            var episodes: List<PodcastEpisode>? = null
            viewModel.episodes.observeForever { episodes = it }
            stateOf(viewModel) to episodes?.map { it.id }
        }

        assertEquals(SectionState.DATA, state)
        assertEquals(listOf("e1", "e2"), shown)
    }

    @Test
    fun aChannelWithNoEpisodeIsEmpty() {
        val state = withServer(answer {
            subsonicResponse.podcasts = Podcasts().apply { channels = listOf(PodcastChannel(id = "c1")) }
        }) { viewModel ->
            viewModel.load()
            stateOf(viewModel)
        }

        assertEquals(SectionState.EMPTY, state)
    }

    @Test
    fun http501AndAnAnswerWithoutTheListAreCouldntUpdateNotNoEpisodes() {
        for (call in listOf(httpError(501), answer())) {
            val state = withServer(call) { viewModel ->
                viewModel.load()
                stateOf(viewModel)
            }

            assertEquals(SectionState.NOTICE_ONLY, state)
        }
    }
}
