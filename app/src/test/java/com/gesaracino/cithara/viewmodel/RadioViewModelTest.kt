package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.sync.RefreshResult
import com.gesaracino.cithara.repository.RadioRepository
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.ui.section.SectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import java.util.function.BiConsumer
import java.util.function.Consumer

/**
 * AOS-8: the Radio tab shows its saved stations at once and follows section 6. The saved copy and the
 * request are two calls to the repository, answered by the test one at a time, so that every order in
 * which they can end is covered: saved before the answer, a late saved copy, an older request
 * that ends after a newer one, a failure, and the reconnect.
 */
class RadioViewModelTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    /** One read of the saved stations, ended by the test. */
    private class PendingRead(private val listener: Consumer<List<InternetRadioStation>>) {
        fun finish(vararg names: String) = listener.accept(names.map { station(it) })
    }

    /** One request to the server, ended by the test: an answer delivers its list, then reports. */
    private class PendingRequest(
        private val answered: Consumer<List<InternetRadioStation>>,
        private val outcome: Consumer<Boolean>,
        /** Asked by the person (a pull or a long press), not by the tab. */
        val manual: Boolean = false,
    ) {
        /** The server answered with these stations (the repository adds the ones of the device). */
        fun answer(vararg names: String) {
            answered.accept(names.map { station(it) })
            outcome.accept(false)
        }

        fun fail() = outcome.accept(true)
    }

    private val reads = mutableListOf<PendingRead>()
    private val requests = mutableListOf<PendingRequest>()
    private val repository = mock(RadioRepository::class.java).also { repo ->
        doAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            reads += PendingRead(invocation.arguments[0] as Consumer<List<InternetRadioStation>>)
            null
        }.`when`(repo).readSavedStations(any())
        doAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            requests += PendingRequest(
                invocation.arguments[0] as Consumer<List<InternetRadioStation>>,
                invocation.arguments[1] as Consumer<Boolean>,
            )
            null
        }.`when`(repo).getInternetRadioStations(any(), any())
        doAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            requests += PendingRequest(
                invocation.arguments[0] as Consumer<List<InternetRadioStation>>,
                invocation.arguments[1] as Consumer<Boolean>,
                manual = true,
            )
            null
        }.`when`(repo).refreshInternetRadioStations(any(), any())
    }
    private val offline = MutableLiveData(false)
    private var reconnectsAtStart = 0L
    private val viewModel by lazy { RadioViewModel(mock(Application::class.java), repository, offline, reconnectsAtStart) }

    private fun state(): SectionState {
        var seen: SectionState? = null
        viewModel.state.observeForever { seen = it }
        return seen!!
    }

    private fun shown(): List<String?>? {
        var seen: List<InternetRadioStation>? = null
        viewModel.internetRadioStations.observeForever { seen = it }
        return seen?.map { it.name }
    }

    // ---- stale-while-revalidate

    @Test
    fun serverChangeQueuesOneReloadAndDoesNotReplayOnSwitch() {
        viewModel.onServerChanges("a", mapOf("a" to 3L))
        viewModel.loadInternetRadioStations()
        viewModel.onServerChanges("a", mapOf("a" to 4L))
        viewModel.onServerChanges("a", mapOf("a" to 4L))
        viewModel.onServerChanges("a", mapOf("a" to 5L))
        assertEquals(1, requests.size)
        requests[0].answer("stale")
        assertEquals(null, shown())
        assertEquals(2, requests.size)
        requests[1].answer("fresh")
        assertEquals(listOf("fresh"), shown())
        viewModel.onServerChanges("b", mapOf("a" to 5L, "b" to 7L))
        viewModel.onServerChanges("b", mapOf("a" to 5L, "b" to 7L))
        assertEquals(2, requests.size)
    }

    @Test
    fun theSavedStationsAreShownBeforeTheServerAnswers() {
        viewModel.loadInternetRadioStations()
        assertEquals("the saved copy and the request go out together", 1, reads.size)
        assertEquals(1, requests.size)

        reads[0].finish("Alpha", "Beta")

        assertEquals(listOf<String?>("Alpha", "Beta"), shown())
        assertEquals(SectionState.DATA, state())
    }

    @Test
    fun theAnswerReplacesTheSavedStations() {
        viewModel.loadInternetRadioStations()
        reads[0].finish("Alpha", "Beta")

        requests[0].answer("Beta renamed", "Gamma")

        assertEquals(listOf<String?>("Beta renamed", "Gamma"), shown())
        assertEquals(SectionState.DATA, state())
    }

    @Test
    fun anAnswerWithNoServerStationLeavesTheStationsOfTheDevice() {
        viewModel.loadInternetRadioStations()
        reads[0].finish("Alpha", "My own")

        // The repository emptied the server's cache and delivers what is left: the device stations.
        requests[0].answer("My own")

        assertEquals(listOf<String?>("My own"), shown())
        assertEquals(SectionState.DATA, state())
    }

    @Test
    fun aFailedRequestKeepsTheSavedStationsUnderTheCouldntUpdateNotice() {
        viewModel.loadInternetRadioStations()
        reads[0].finish("Alpha")

        requests[0].fail()

        assertEquals(listOf<String?>("Alpha"), shown())
        assertEquals(SectionState.DATA_WITH_NOTICE, state())
    }

    @Test
    fun aFailedRequestOfflineKeepsTheSavedStationsWithNoNotice() {
        offline.value = true
        viewModel.loadInternetRadioStations()
        reads[0].finish("Alpha")

        requests[0].fail()

        assertEquals(SectionState.DATA, state())
    }

    @Test
    fun aSavedCopyThatEndsAfterTheAnswerIsDropped() {
        viewModel.loadInternetRadioStations()

        requests[0].answer("New")
        reads[0].finish("Old")

        assertEquals("the saved copy is older than the answer", listOf<String?>("New"), shown())
    }

    @Test
    fun aSavedCopyThatEndsAfterTheAnswerIsDroppedAlsoWhenItIsEmpty() {
        viewModel.loadInternetRadioStations()

        requests[0].answer("New")
        reads[0].finish()

        assertEquals(listOf<String?>("New"), shown())
        assertEquals(SectionState.DATA, state())
    }

    @Test
    fun anOlderSavedReadThatEndsAfterANewerOneIsDropped() {
        viewModel.loadInternetRadioStations()
        viewModel.reloadInternetRadioStations()

        reads[1].finish("Newer")
        reads[0].finish("Older")

        assertEquals(listOf<String?>("Newer"), shown())
    }

    @Test
    fun theAnswerOfAnOlderRequestThatEndsAfterANewerOneIsDropped() {
        viewModel.loadInternetRadioStations()
        viewModel.refreshInternetRadioStations()

        requests[1].answer("Newer")
        requests[0].answer("Older")

        assertEquals(listOf<String?>("Newer"), shown())
    }

    @Test
    fun theAnswerOfARequestThatEndsFirstIsShownWhileANewerOneRuns() {
        viewModel.loadInternetRadioStations()
        viewModel.refreshInternetRadioStations()

        requests[0].answer("First")
        assertEquals(listOf<String?>("First"), shown())

        requests[1].answer("Second")
        assertEquals(listOf<String?>("Second"), shown())
    }

    @Test
    fun theTabAsksOnlyOnceWhileTheFirstRequestRunsAndNotAgainOnceAnswered() {
        viewModel.loadInternetRadioStations()
        viewModel.loadInternetRadioStations()
        assertEquals("a request is on its way", 1, requests.size)

        requests[0].answer("Alpha")
        viewModel.loadInternetRadioStations()
        assertEquals("the server already answered", 1, requests.size)
        assertEquals(1, reads.size)
    }

    @Test
    fun aFailedFirstRequestIsAskedAgainTheNextTimeTheTabOpens() {
        viewModel.loadInternetRadioStations()
        reads[0].finish("Alpha")
        requests[0].fail()

        viewModel.loadInternetRadioStations()

        assertEquals(2, requests.size)
        assertEquals("the stations on screen are not read again", 1, reads.size)
    }

    // ---- what the tab shows

    @Test
    fun nothingDeliveredYetOnlineIsLoading() {
        viewModel.loadInternetRadioStations()
        assertNull(shown())
        assertEquals(SectionState.LOADING, state())
    }

    @Test
    fun noStationAtAllOfflineIsNotAvailableOffline() {
        offline.value = true
        viewModel.loadInternetRadioStations()
        reads[0].finish()
        requests[0].fail()

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state())
    }

    @Test
    fun noStationAtAllOfflineIsNotAvailableOfflineBeforeAnythingEnded() {
        offline.value = true
        viewModel.loadInternetRadioStations()

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state())
    }

    @Test
    fun noStationAtAllAfterAFailureOnlineIsTheCouldntUpdateMessage() {
        viewModel.loadInternetRadioStations()
        reads[0].finish()
        requests[0].fail()

        assertEquals(SectionState.NOTICE_ONLY, state())
    }

    @Test
    fun aSavedEmptyListIsNotNoStationsYetUntilTheServerAnswered() {
        viewModel.loadInternetRadioStations()
        reads[0].finish()

        assertEquals("no guess before the answer", SectionState.LOADING, state())
    }

    @Test
    fun theServerAnsweringWithNoStationAndNoneOnTheDeviceIsTheEmptyState() {
        viewModel.loadInternetRadioStations()
        reads[0].finish("Old")
        requests[0].answer()

        assertEquals(SectionState.EMPTY, state())
    }

    @Test
    fun theEmptyStateComesAlsoWhenTheReadFinishesAfterTheAnswer() {
        viewModel.loadInternetRadioStations()
        requests[0].answer()
        reads[0].finish("Old")

        assertEquals(SectionState.EMPTY, state())
        assertEquals(emptyList<String?>(), shown())
    }

    // ---- reconnect and pull

    @Test
    fun aReconnectSendsAgainOnlyARequestThatFailed() {
        viewModel.loadInternetRadioStations()
        requests[0].answer("Alpha")

        viewModel.onReconnects(1)

        assertEquals("the tab loaded fine", 1, requests.size)
    }

    @Test
    fun aReconnectAfterAFailureSendsTheRequestOnce() {
        offline.value = true
        viewModel.loadInternetRadioStations()
        reads[0].finish("Alpha")
        requests[0].fail()

        offline.value = false
        viewModel.onReconnects(1)
        viewModel.onReconnects(1)

        assertEquals(2, requests.size)
        requests[1].answer("Alpha", "Beta")
        assertEquals(listOf<String?>("Alpha", "Beta"), shown())
        assertEquals(SectionState.DATA, state())
    }

    @Test
    fun aReconnectBeforeTheViewModelWasCreatedDoesNotSendAgain() {
        reconnectsAtStart = 3
        viewModel.loadInternetRadioStations()
        requests[0].fail()

        viewModel.onReconnects(3)

        assertEquals(1, requests.size)
    }

    @Test
    fun aReconnectClearsTheFailureWhileTheNewRequestRuns() {
        viewModel.loadInternetRadioStations()
        reads[0].finish()
        requests[0].fail()
        assertEquals(SectionState.NOTICE_ONLY, state())

        viewModel.onReconnects(1)

        assertEquals("the message gives way to Loading while the request runs", SectionState.LOADING, state())
    }

    @Test
    fun aPullThatFailsKeepsTheStationsUnderTheNotice() {
        viewModel.loadInternetRadioStations()
        requests[0].answer("Alpha")
        assertEquals(SectionState.DATA, state())

        viewModel.refreshInternetRadioStations()
        requests[1].fail()

        assertEquals(listOf<String?>("Alpha"), shown())
        assertEquals(SectionState.DATA_WITH_NOTICE, state())
    }

    @Test
    fun aPullThatIsAnsweredReplacesTheStationsAndClearsTheNotice() {
        viewModel.loadInternetRadioStations()
        reads[0].finish("Alpha")
        requests[0].fail()
        assertEquals(SectionState.DATA_WITH_NOTICE, state())

        viewModel.refreshInternetRadioStations()
        requests[1].answer("Beta")

        assertEquals(listOf<String?>("Beta"), shown())
        assertEquals(SectionState.DATA, state())
    }

    @Test
    fun aPullAnsweredWithNoStationIsTheEmptyState() {
        viewModel.loadInternetRadioStations()
        requests[0].answer("Alpha")

        viewModel.refreshInternetRadioStations()
        requests[1].answer()

        assertEquals(SectionState.EMPTY, state())
    }

    @Test
    fun aPullAsksWhateverTheTabHolds() {
        viewModel.loadInternetRadioStations()
        requests[0].answer("Alpha")

        viewModel.refreshInternetRadioStations()

        assertEquals(2, requests.size)
        assertEquals("a pull reads no saved copy", 1, reads.size)
    }

    // ---- adding, editing and deleting a station

    @Test
    fun aStationAddedOfflineIsShownThoughTheRequestFails() {
        offline.value = true
        viewModel.loadInternetRadioStations()
        reads[0].finish()
        requests[0].fail()
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state())

        // The dialog saved a station of the device and closed.
        viewModel.reloadInternetRadioStations()
        reads[1].finish("My new one")
        requests[1].fail()

        assertEquals(listOf<String?>("My new one"), shown())
        assertEquals(SectionState.DATA, state())
    }

    @Test
    fun aStationAddedOnlineWhileTheServerIsDownIsShownUnderTheNotice() {
        viewModel.loadInternetRadioStations()
        reads[0].finish("Alpha")
        requests[0].answer("Alpha")

        viewModel.reloadInternetRadioStations()
        reads[1].finish("Alpha", "My new one")
        requests[1].fail()

        assertEquals(listOf<String?>("Alpha", "My new one"), shown())
        assertEquals(SectionState.DATA_WITH_NOTICE, state())
    }

    @Test
    fun aSavedCopyAskedForAfterAnEditIsDroppedWhenTheAnswerComesFirst() {
        viewModel.loadInternetRadioStations()
        requests[0].answer("Alpha")

        viewModel.reloadInternetRadioStations()
        requests[1].answer("Alpha", "Edited")
        reads[1].finish("Alpha")

        assertEquals(listOf<String?>("Alpha", "Edited"), shown())
    }

    @Test
    fun theLastStationOfTheDeviceDeletedOnlineLeavesTheEmptyState() {
        viewModel.loadInternetRadioStations()
        requests[0].answer("My own")

        viewModel.reloadInternetRadioStations()
        reads[1].finish()
        requests[1].answer()

        assertEquals(SectionState.EMPTY, state())
    }

    // ---- the pull that reports (OUX-1.04)

    private val prepares = mutableListOf<Consumer<Boolean>>()
    private val backOnlines = mutableListOf<Runnable>()
    private val reporting by lazy {
        RadioViewModel(
            mock(Application::class.java), repository, offline, reconnectsAtStart,
            BiConsumer { done, backOnline -> prepares += done; backOnlines += backOnline },
        )
    }

    @Test
    fun anOfflinePullEndsAtOnceAndAsksQuietlyWhenTheServerAnswers() {
        val results = mutableListOf<RefreshResult>()
        reporting.refreshInternetRadioStations { results += it }
        prepares.removeAt(0).accept(false)
        assertEquals(listOf(RefreshResult.OFFLINE), results)
        assertEquals(0, requests.size)

        backOnlines.single().run()
        assertEquals(1, requests.size)
        requests[0].fail()
        assertEquals(listOf(RefreshResult.OFFLINE), results)
    }

    @Test
    fun aBackOnlineCallbackAfterTheModelIsClearedDoesNothing() {
        reporting.refreshInternetRadioStations { }
        prepares.removeAt(0).accept(false)
        reporting.onCleared()
        backOnlines.single().run()
        assertEquals(0, requests.size)
    }

    @Test
    fun aReportingPullProbesFirstAsksOnceAndReportsOneResultPerPull() {
        val results = mutableListOf<RefreshResult>()
        reporting.refreshInternetRadioStations { results += it }
        assertEquals(0, requests.size)
        prepares.removeAt(0).accept(true)
        assertEquals(1, requests.size)
        requests[0].answer("a")
        assertEquals(listOf(RefreshResult.DONE), results)

        reporting.refreshInternetRadioStations { results += it }
        prepares.removeAt(0).accept(true)
        requests[1].fail()
        assertEquals(listOf(RefreshResult.DONE, RefreshResult.FAILED), results)
    }

    @Test
    fun onlyThePersonsPullAndLongPressAskManually() {
        viewModel.loadInternetRadioStations()
        assertEquals(listOf(false), requests.map { it.manual })
        requests[0].answer("a")

        // The long press (and the pull without a result): manual.
        viewModel.refreshInternetRadioStations()
        // The reload after an edit is automatic.
        viewModel.reloadInternetRadioStations()
        requests[1].answer("a")
        requests[2].answer("a")
        assertEquals(listOf(false, true, false), requests.map { it.manual })

        // The pull that reports: manual too.
        reporting.refreshInternetRadioStations { }
        prepares.removeAt(0).accept(true)
        assertEquals(true, requests.last().manual)
    }

    @Test
    fun aReportingPullThatIsNotOnlineSendsNothingAndReportsOffline() {
        val results = mutableListOf<RefreshResult>()
        reporting.refreshInternetRadioStations { results += it }
        prepares.removeAt(0).accept(false)

        assertEquals(listOf(RefreshResult.OFFLINE), results)
        assertEquals(0, requests.size)
    }

    @Test
    fun aReportingPullDuringAPullJoinsItAndEachCallerGetsOneResult() {
        val first = mutableListOf<RefreshResult>()
        val second = mutableListOf<RefreshResult>()
        reporting.refreshInternetRadioStations { first += it }
        reporting.refreshInternetRadioStations { second += it }
        assertEquals(1, prepares.size)
        prepares.removeAt(0).accept(true)
        requests.single().fail()

        assertEquals(listOf(RefreshResult.FAILED), first)
        assertEquals(listOf(RefreshResult.FAILED), second)
    }

    private companion object {
        fun station(name: String) = InternetRadioStation().apply {
            id = name
            this.name = name
        }
    }
}
