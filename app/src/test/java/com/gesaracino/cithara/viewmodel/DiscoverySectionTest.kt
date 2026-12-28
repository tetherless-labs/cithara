package com.gesaracino.cithara.viewmodel

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity
import com.gesaracino.cithara.library.album.LibraryJson
import com.gesaracino.cithara.library.songlist.SavedSongListStore
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.testutil.FakeSavedSongListDao
import com.gesaracino.cithara.testutil.savedSongListStore
import com.gesaracino.cithara.ui.section.SectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import java.util.function.Function
import java.util.function.Supplier

/**
 * Home's Discovery section (AOS-11): the last random pick is saved and shown at once, and a new
 * pick is asked of the server only when the saved one is missing or older than an hour, or on a
 * pull to refresh. The server is scripted: a test ends each request when it wants, in the order the
 * repository does (the songs, then the outcome). The saved picks are the real store over a fake DAO.
 */
class DiscoverySectionTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val hour = TimeUnit.HOURS.toMillis(1)

    /** A request of the reporting `getRandomSample`: the way to end it as the repository does. */
    private class Request(val live: MutableLiveData<List<Child>>, val onOutcome: Consumer<Boolean>) {
        fun answer(vararg ids: String) {
            live.value = songs(*ids)
            onOutcome.accept(false)
        }

        /** No usable answer: nothing is posted. */
        fun fail() = onOutcome.accept(true)
    }

    private val requests = mutableListOf<Request>()
    private val dao = FakeSavedSongListDao()
    private var active: String? = "srv-a"
    private var folder = "all"
    private var now = 100 * hour
    private val offline = MutableLiveData(false)

    private val store by lazy { savedSongListStore(dao, { active }, { now }) }

    /** A section whose requests are recorded in [requests] and end when a test says so. */
    private fun newSection() = DiscoverySection(
        Function { onOutcome -> MutableLiveData<List<Child>>().also { requests += Request(it, onOutcome) } },
        Supplier { store },
        Supplier { folder },
        offline,
        { now },
    )

    private val section: DiscoverySection by lazy { newSection() }

    private val states = mutableListOf<SectionState?>()

    private fun observe() {
        if (states.isEmpty()) {
            section.state.observeForever { states += it }
            section.items.observeForever { }
        }
    }

    private val state get() = section.state.value
    private val shown get() = section.items.value?.map { it.id }

    private fun key(scope: String = "all") = SavedSongListStore.discoveryKey(scope)

    /** Puts a saved pick in, [agoMillis] old. */
    private fun seed(vararg ids: String, serverId: String = "srv-a", scope: String = "all", agoMillis: Long = hour / 2) {
        dao.seed(LibrarySavedSongListEntity(serverId, key(scope), LibraryJson.gson.toJson(songs(*ids)), now - agoMillis))
    }

    private fun savedIds(serverId: String = "srv-a", scope: String = "all"): List<String>? =
        dao.row(serverId, key(scope))?.let { row -> LibraryJson.gson.fromJson(row.songsJson, Array<Child>::class.java).map { it.id } }

    @Test
    fun counterAdvanceBeforeFragmentEventRejectsOldPick() {
        observe()
        section.refresh()
        val counter = com.gesaracino.cithara.library.LibraryGraph.serverChangeCounter
        counter.changed("srv-a")
        requests[0].answer("stale")
        assertNull(shown)
        assertNull(savedIds())
        section.refresh()
        requests[1].answer("fresh")
        assertEquals(listOf("fresh"), shown)
        assertEquals(listOf("fresh"), savedIds())
    }

    @Test
    fun folderSwitchShowsFreshSavedPickAndRequestsReplacement() {
        seed("saved", scope = "new")
        observe()
        folder = "new"
        section.clear()
        section.loadForFolderSwitch()
        assertEquals(listOf("saved"), shown)
        assertEquals(1, requests.size)
        requests.single().answer("fresh")
        assertEquals(listOf("fresh"), shown)
    }

    @Test
    fun offlineFolderSwitchKeepsSavedPickAndDefersRequestUntilReconnect() {
        seed("saved", scope = "new")
        observe()
        offline.value = true
        folder = "new"
        section.clear()
        section.loadForFolderSwitch()
        assertEquals(listOf("saved"), shown)
        assertTrue(requests.isEmpty())
        offline.value = false
        section.reloadIfFailed()
        assertEquals(1, requests.size)
    }

    // ---- shown at once, and when a new pick is asked

    @Test
    fun theSavedPickIsShownAtOnceAndNoRequestIsMadeWhileItIsYoungerThanAnHour() {
        seed("s1", "s2", agoMillis = hour - 1)
        observe()

        section.load()

        assertEquals(listOf("s1", "s2"), shown)
        assertEquals(SectionState.DATA, state)
        assertTrue("no request: the pick is young", requests.isEmpty())
        assertEquals(listOf(SectionState.LOADING, SectionState.DATA), states.distinct())
    }

    @Test
    fun aSavedPickWithNoSongsThatIsYoungIsNoContentAndNotLoading() {
        seed(agoMillis = 10 * 60_000L)
        observe()

        section.load()

        assertEquals(emptyList<String>(), shown)
        assertEquals("the saved answer was nothing", SectionState.EMPTY, state)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun anOldSavedPickIsShownAndANewOneIsAskedAndReplacesAndIsSaved() {
        seed("old1", "old2", agoMillis = hour + 1)
        observe()

        section.load()

        assertEquals("the saved pick is on screen while the request runs", listOf("old1", "old2"), shown)
        assertEquals(SectionState.DATA, state)
        assertEquals(1, requests.size)

        now += 5_000
        requests.single().answer("n1", "n2", "n3")

        assertEquals(listOf("n1", "n2", "n3"), shown)
        assertEquals(SectionState.DATA, state)
        assertEquals("the new pick is saved", listOf("n1", "n2", "n3"), savedIds())
        assertEquals("with the time it was saved", now, dao.row("srv-a", key())!!.savedAt)
    }

    @Test
    fun withNothingSavedItIsLoadingThenTheAnswerIsShownAndSaved() {
        observe()

        section.load()

        assertEquals(SectionState.LOADING, state)
        assertEquals(1, requests.size)
        assertEquals(1, dao.reads)

        requests.single().answer("n1")

        assertEquals(listOf("n1"), shown)
        assertEquals(SectionState.DATA, state)
        assertEquals(listOf("n1"), savedIds())
    }

    @Test
    fun theHourIsTheLimitAndAClockThatWentBackAsksAgain() {
        seed("s1", agoMillis = hour - 1)
        section.load()
        assertEquals("59 minutes and 59.999 seconds: young", 0, requests.size)

        seed("s1", agoMillis = hour)
        section.load()
        assertEquals("an hour: old", 1, requests.size)

        seed("s1", agoMillis = -5_000L) // saved "in the future"
        section.load()
        assertEquals("a clock that went back: ask", 2, requests.size)
    }

    @Test
    fun anAnswerWithNoSongsIsNoContentAndIsSavedAsSuch() {
        observe()
        section.load()

        requests.single().answer()

        assertEquals(SectionState.EMPTY, state)
        assertEquals(emptyList<String>(), savedIds())
    }

    @Test
    fun aViewCreatedAgainWithAPickOnScreenAsksAndReadsNothing() {
        seed("s1")
        section.loadIfEmpty()
        val reads = dao.reads

        section.loadIfEmpty()

        assertEquals(reads, dao.reads)
        assertTrue(requests.isEmpty())
        assertEquals(listOf("s1"), shown)
    }

    // ---- the pull to refresh

    @Test
    fun aPullToRefreshAlwaysAsksEvenWithAYoungPickAndReplacesAndSavesIt() {
        seed("s1", agoMillis = 60_000L)
        observe()
        section.load()
        assertTrue(requests.isEmpty())

        section.refresh()

        assertEquals("a new pick is asked at once", 1, requests.size)
        assertEquals("the pick on screen stays until it arrives", listOf("s1"), shown)
        requests.single().answer("p1", "p2")
        assertEquals(listOf("p1", "p2"), shown)
        assertEquals(listOf("p1", "p2"), savedIds())
    }

    @Test
    fun aPullToRefreshReadsNoSavedCopy() {
        observe()
        section.refresh()

        assertEquals(0, dao.reads)
        assertEquals(1, requests.size)
    }

    // ---- a failure

    @Test
    fun aFailureKeepsThePickWithTheNoticeOnlineAndWithoutItOffline() {
        seed("s1", "s2", agoMillis = 2 * hour)
        observe()
        section.load()

        requests.single().fail()

        assertEquals(listOf("s1", "s2"), shown)
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
        assertEquals("the failure saved nothing", 0, dao.writes)
        assertEquals(listOf("s1", "s2"), savedIds())

        offline.value = true
        assertEquals(SectionState.DATA, state)
    }

    @Test
    fun aFailureWithNothingSavedIsCouldntUpdateOnlineAndNotAvailableOffline() {
        observe()
        section.load()

        requests.single().fail()

        assertNull(shown)
        assertEquals(SectionState.NOTICE_ONLY, state)
        assertEquals(0, dao.writes)

        offline.value = true
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state)
    }

    @Test
    fun aPullToRefreshThatFailsKeepsThePick() {
        seed("s1", agoMillis = 60_000L)
        observe()
        section.load()

        section.refresh()
        requests.single().fail()

        assertEquals(listOf("s1"), shown)
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
    }

    // ---- the reconnect

    @Test
    fun aReconnectAsksAgainOnlyAfterAFailure() {
        seed("s1", agoMillis = 60_000L)
        observe()
        section.load()
        section.reloadIfFailed()
        assertTrue("an answer (the saved pick) is left alone", requests.isEmpty())

        section.refresh()
        requests.last().fail()
        assertTrue(section.hasFailed())

        section.reloadIfFailed()

        assertEquals(2, requests.size)
        assertFalse("the notice goes while it loads", section.hasFailed())
        assertEquals(SectionState.DATA, state)
        requests.last().answer("n1")
        assertEquals(listOf("n1"), shown)
    }

    // The pull's own answers are what end the offline mode, so the reconnect arrives while its request runs.
    @Test
    fun aReconnectWhileThePullsRequestRunsAsksNothingAndThePullsAnswerIsShown() {
        observe()
        section.load()
        requests.single().fail()
        val results = mutableListOf<PullResult>()

        section.refresh(Consumer { results += said(it) })
        section.reloadIfFailed()

        assertEquals("the failed load and the pull, no reload", 2, requests.size)
        requests.last().answer("n1")
        assertEquals(listOf("n1"), shown)
        assertFalse(section.hasFailed())
        assertEquals(listOf(PullResult.DONE), results)
    }

    @Test
    fun aReconnectAfterAPullThatFailedAsksAgain() {
        observe()
        section.refresh(Consumer { })
        requests.single().fail()

        section.reloadIfFailed()

        assertEquals(2, requests.size)
    }

    @Test
    fun aReconnectBeforeAnyLoadAsksNothing() {
        section.reloadIfFailed()

        assertTrue(requests.isEmpty())
        assertEquals(0, dao.reads)
    }

    // ---- the folder and the server

    @Test
    fun aPickSavedForAnotherFolderOrServerIsNotShown() {
        seed("other-folder", scope = "F1", agoMillis = 60_000L)
        seed("other-server", serverId = "srv-b", agoMillis = 60_000L)
        observe()

        section.load()

        assertNull(shown)
        assertEquals("nothing for this server and folder: ask", 1, requests.size)
        requests.single().answer("n1")
        assertEquals(listOf("n1"), savedIds())
        assertEquals("the others are untouched", listOf("other-folder"), savedIds(scope = "F1"))
        assertEquals(listOf("other-server"), savedIds(serverId = "srv-b"))
    }

    @Test
    fun aFolderChangeShowsThatFoldersSavedPickOrLoads() {
        seed("all1", agoMillis = 60_000L)
        seed("f1a", "f1b", scope = "F1", agoMillis = 60_000L)
        observe()
        section.load()
        assertEquals(listOf("all1"), shown)

        folder = "F1"
        section.clear()
        assertNull("the old folder's pick is gone at once", shown)
        section.load()

        assertEquals(listOf("f1a", "f1b"), shown)
        assertTrue("that folder's pick is young: no request", requests.isEmpty())

        folder = "F2"
        section.clear()
        section.load()

        assertNull(shown)
        assertEquals("no pick for that folder: ask", 1, requests.size)
        requests.single().answer("f2a")
        assertEquals(listOf("f2a"), savedIds(scope = "F2"))
    }

    @Test
    fun aSavedCopyThatIsReadAfterAFolderChangeIsDropped() {
        seed("all1", agoMillis = 60_000L)
        observe()
        dao.holdReads()
        section.load()

        folder = "F1"
        section.clear()
        dao.releaseReads()

        assertNull("the copy of the old folder does not show", shown)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun anAnswerThatArrivesAfterAFolderChangeIsDroppedAndNotSaved() {
        observe()
        section.load()
        val old = requests.single()

        folder = "F1"
        section.clear()
        section.load()
        val current = requests.last()
        old.answer("late")

        assertNull("the late answer shows nothing", shown)
        assertNull(savedIds())
        assertEquals(SectionState.LOADING, state)

        current.answer("n1")

        assertEquals(listOf("n1"), shown)
        assertEquals(listOf("n1"), savedIds(scope = "F1"))
        assertNull("nothing was saved for the old folder", savedIds(scope = "all"))
    }

    @Test
    fun aSavedCopyThatIsReadAfterAnAnswerIsDropped() {
        seed("saved", agoMillis = 60_000L)
        observe()
        dao.holdReads()
        section.load()

        section.refresh() // a pull to refresh while the copy is being read
        requests.single().answer("fresh")
        dao.releaseReads()

        assertEquals("the answer is not replaced by the older copy", listOf("fresh"), shown)
        assertEquals(1, requests.size)
    }

    @Test
    fun aSavedCopyThatIsReadAfterTheServerChangedIsDropped() {
        seed("saved", agoMillis = 60_000L)
        observe()
        dao.holdReads()
        section.load()

        active = "srv-b"
        dao.releaseReads()

        assertNull(shown)
        assertTrue("no request for the server that is gone", requests.isEmpty())
    }

    @Test
    fun anAnswerForAServerThatIsNoLongerActiveIsDroppedAndNotSaved() {
        observe()
        section.load()

        active = "srv-b"
        requests.single().answer("late")

        assertNull(shown)
        assertEquals(0, dao.rowCount())
    }

    @Test
    fun onlyTheNewestRequestMayDeliver() {
        observe()
        section.refresh()
        section.refresh()
        val (first, second) = requests

        second.answer("new")
        first.answer("old")

        assertEquals(listOf("new"), shown)
        assertEquals(listOf("new"), savedIds())
    }

    // ---- what is saved

    @Test
    fun anUnreadableSavedValueIsNothingSaved() {
        for (broken in listOf("not json", "{}", "null", "[1,2,", "\"text\"")) {
            requests.clear()
            dao.seed(LibrarySavedSongListEntity("srv-a", key(), broken, now - 60_000L))
            val model = newSection()

            model.load()

            assertNull("$broken: nothing is shown", model.items.value)
            assertEquals("$broken: a new pick is asked", 1, requests.size)
        }
    }

    @Test
    fun aSavedListWithAHoleKeepsTheSongsAroundIt() {
        dao.seed(LibrarySavedSongListEntity("srv-a", key(), "[{\"id\":\"s1\"},null,{\"id\":\"s2\"}]", now - 60_000L))

        section.load()

        assertEquals(listOf("s1", "s2"), shown)
    }

    @Test
    fun theSavedPickHoldsNoUrlAndTheSongsInOrder() {
        observe()
        section.load()

        requests.single().answer("c", "a", "b")

        val json = dao.row("srv-a", key())!!.songsJson
        assertFalse("no URL, so no credentials", json.contains("http", ignoreCase = true) || json.contains("token") || json.contains("password"))
        assertEquals(listOf("c", "a", "b"), savedIds())
    }

    @Test
    fun theSectionsListIsACopyThatTheViewMayFilterWithoutChangingWhatIsSaved() {
        observe()
        section.load()
        val request = requests.single()

        request.answer("a", "b", "c")
        (section.items.value as MutableList<Child>).removeAt(0) // the fragment filters the list in place

        assertEquals(listOf("a", "b", "c"), request.live.value!!.map { it.id })
        assertEquals(listOf("a", "b", "c"), savedIds())
    }

    @Test
    fun theSavedPickIsACopyThatTheViewMayFilter() {
        seed("a", "b", agoMillis = 60_000L)
        section.load()

        (section.items.value as MutableList<Child>).removeAt(0)

        assertEquals(listOf("b"), shown)
        assertEquals("the table is not touched", listOf("a", "b"), savedIds())
    }

    // ---- no active server

    @Test
    fun withoutAnActiveServerItAsksAndReadsAndSavesNothing() {
        active = null
        observe()

        section.load()
        assertEquals(1, requests.size)
        requests.single().answer("n1")

        assertEquals(listOf("n1"), shown)
        assertEquals(0, dao.reads)
        assertEquals(0, dao.rowCount())
        assertNotNull(state)
    }

    // ---- the request that ends before it returns

    @Test
    fun aRequestThatEndsBeforeItReturnsIsHandledLikeAnyOther() {
        active = null
        val early = DiscoverySection(
            Function { onOutcome ->
                MutableLiveData<List<Child>>(songs("e1")).also { onOutcome.accept(false) }
            },
            Supplier { store },
            Supplier { folder },
            offline,
            { now },
        )
        early.state.observeForever { }

        early.load()

        assertEquals(listOf("e1"), early.items.value?.map { it.id })
        assertEquals(SectionState.DATA, early.state.value)
    }

    @Test
    fun aReportingPullAsksOnceAndReportsOneResultPerPull() {
        seed("saved")
        observe()
        val results = mutableListOf<PullResult>()

        section.refresh { results += said(it) }
        assertEquals(1, requests.size)
        assertTrue(results.isEmpty())
        requests[0].answer("fresh")
        assertEquals(listOf(PullResult.DONE), results)
        assertEquals(listOf("fresh"), shown)

        section.refresh { results += said(it) }
        requests[1].fail()
        assertEquals(listOf(PullResult.DONE, PullResult.FAILED), results)
        assertEquals(listOf("fresh"), shown)
    }

    @Test
    fun aReportingPullThatEndsAtOnceReportsOnce() {
        observe()
        val results = mutableListOf<PullResult>()
        val instant = DiscoverySection(
            Function { onOutcome -> MutableLiveData<List<Child>>().also { onOutcome.accept(true) } },
            Supplier { store },
            Supplier { folder },
            offline,
            { now },
        )

        instant.refresh { results += said(it) }

        assertEquals(listOf(PullResult.FAILED), results)
    }

    // ---- the view is made again while a pull runs: that load sends nothing, so the state stays the request's

    private fun pull() = section.refresh(Consumer<PullEnd> { })

    @Test
    fun anOpeningAndAPullThatFailAreSaidAfterTheViewWasMadeAgain() {
        observe()
        section.loadIfEmpty()
        pull()
        section.loadIfEmpty()
        requests.toList().forEach { it.fail() }
        assertEquals(2, requests.size)
        assertTrue(section.hasFailed())
    }

    @Test
    fun aPullThatFailsIsSaidAfterTheViewWasMadeAgain() {
        observe()
        pull()
        section.loadIfEmpty()
        requests.toList().forEach { it.fail() }
        assertTrue(section.hasFailed())
    }

    @Test
    fun anEmptyAnswerEndsTheLoadingAfterTheViewWasMadeAgain() {
        observe()
        pull()
        section.loadIfEmpty()
        requests.toList().forEach { it.answer() }
        assertEquals(SectionState.EMPTY, state)
    }

    @Test
    fun aPullThatFailsOverASavedPickIsSaidAfterTheViewWasMadeAgain() {
        seed("s1", agoMillis = 2 * hour)
        observe()
        pull()
        section.loadIfEmpty()
        requests.toList().forEach { it.fail() }
        assertEquals(listOf("s1"), shown)
        assertTrue(section.hasFailed())
    }

    @Test
    fun aPullThatSucceedsTakesAnEarlierFailureAwayAfterTheViewWasMadeAgain() {
        observe()
        section.loadIfEmpty()
        requests[0].fail()
        pull()
        section.loadIfEmpty()
        requests[1].answer("new")
        assertFalse(section.hasFailed())
        assertEquals(listOf("new"), shown)
    }

    @Test
    fun aFolderChangedDuringThePullShowsWhatTheNewFoldersRequestSays() {
        observe()
        pull()
        folder = "7"
        section.clear()
        section.loadForFolderSwitch()
        requests[0].answer("old")
        assertNull(shown)
        requests[1].fail()
        assertTrue(section.hasFailed())
    }

    @Test
    fun ofTwoPullsTheOneSentLastSaysWhetherItFailed() {
        observe()
        pull()
        pull()
        section.loadIfEmpty()
        requests[1].fail()
        requests[0].answer("first")
        assertTrue(section.hasFailed())
        assertEquals(listOf("first"), shown)
    }

    private companion object {
        fun said(end: PullEnd) = if (end == PullEnd.Success) PullResult.DONE else PullResult.FAILED

        fun songs(vararg ids: String): List<Child> = ids.map { Child(id = it, title = "Song $it") }
    }
}
