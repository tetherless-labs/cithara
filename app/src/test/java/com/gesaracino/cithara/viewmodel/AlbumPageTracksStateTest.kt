package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.album.AlbumDetail
import com.gesaracino.cithara.library.album.AlbumLibraryRepository
import com.gesaracino.cithara.library.album.TracksState
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.repository.AlbumRepository
import com.gesaracino.cithara.repository.ArtistRepository
import com.gesaracino.cithara.repository.FavoriteRepository
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.testutil.FakeAlbumExtrasDao
import com.gesaracino.cithara.testutil.albumExtrasStore
import com.gesaracino.cithara.ui.section.SectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.whenever
import java.util.function.Consumer

/**
 * What the album page's track list shows (AOS-3), by the screen rule of `SectionAvailability`: its
 * data is the tracks when the album detail is `AVAILABLE`, its outcome follows the detail (loading
 * none, available "not failed" or "last refresh failed", unavailable failed) and the user's own
 * pull-to-refresh, and `OfflineMode` decides the rest. The library repository is scripted: a test
 * pushes each [AlbumDetail] and ends each forced refresh when it wants.
 */
class AlbumPageTracksStateTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val details = mutableMapOf<String, MutableLiveData<AlbumDetail>>()
    private val refreshes = mutableListOf<Pair<String, Consumer<SyncOutcome>>>()
    private val offline = MutableLiveData(false)

    private val library = mock(AlbumLibraryRepository::class.java).also { repo ->
        whenever(repo.albumDetailLiveData(any())).thenAnswer { invocation ->
            details.getOrPut(invocation.arguments[0] as String) { MutableLiveData() }
        }
        whenever(repo.refreshAlbumForcedAsync(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            refreshes += (invocation.arguments[0] as String) to (invocation.arguments[1] as Consumer<SyncOutcome>)
            null
        }
    }

    private val albums = mock(AlbumRepository::class.java).also { repo ->
        whenever(repo.getAlbumInfo(any(), anyOrNull())).thenAnswer { MutableLiveData<com.gesaracino.cithara.subsonic.models.AlbumInfo>() }
    }

    private val viewModel = AlbumPageViewModel(
        mock(Application::class.java), albums, mock(ArtistRepository::class.java), mock(FavoriteRepository::class.java),
        { library }, { albumExtrasStore(FakeAlbumExtrasDao()) }, offline, 0L, pullEnvironment(),
    )

    private val owner: LifecycleOwner by lazy {
        object : LifecycleOwner {
            val registry = LifecycleRegistry(this).also { it.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) }
            override val lifecycle: Lifecycle get() = registry
        }
    }

    private val states = mutableListOf<SectionState>()
    private val tracksStates = mutableListOf<TracksState>()

    /** Shows the album and observes what the page observes: the section state and the tracks state. */
    private fun open(id: String = "a1") {
        states.clear()
        tracksStates.clear()
        viewModel.setAlbum(owner, AlbumID3(id = id, name = "Album $id"))
        viewModel.tracksSectionState.observeForever { states += it }
        viewModel.tracksState.observeForever { tracksStates += it }
    }

    private fun songs(vararg ids: String) = ids.map { Child(it) }

    private fun push(state: TracksState, tracks: List<Child> = emptyList(), failed: Boolean = false, id: String = "a1") {
        details.getValue(id).value = AlbumDetail(AlbumID3(id = id, name = "Album $id"), tracks, state, failed)
    }

    private val current get() = states.last()

    private val network = SyncOutcome.Failed(RemoteError.Network)

    // ---- the cases of the rule

    @Test
    fun theFirstLoadWithNothingSavedIsLoading() {
        open()
        push(TracksState.LOADING)

        assertEquals(SectionState.LOADING, current)
    }

    @Test
    fun beforeAnythingArrivesTheListIsLoadingToo() {
        open()

        // The detail has not emitted: online, a list that has no data and no outcome is still loading.
        assertEquals(listOf(SectionState.LOADING), states.distinct())
    }

    @Test
    fun theTracksShowWithNoNotice() {
        open()
        push(TracksState.AVAILABLE, songs("t1", "t2"))

        assertEquals(SectionState.DATA, current)
    }

    @Test
    fun tracksWhoseLastRefreshFailedShowWithTheCouldntUpdateNoticeWhenOnline() {
        open()
        push(TracksState.AVAILABLE, songs("t1"), failed = true)

        assertEquals(SectionState.DATA_WITH_NOTICE, current)
    }

    @Test
    fun savedTracksWhoseLastRefreshFailedShowWithNoNoticeWhenOffline() {
        offline.value = true
        open()
        push(TracksState.AVAILABLE, songs("t1"), failed = true)

        assertEquals("the toolbar chip already says Offline", SectionState.DATA, current)
    }

    @Test
    fun offlineWithNothingSavedIsNotAvailableOffline() {
        offline.value = true
        open()
        push(TracksState.UNAVAILABLE)

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, current)
    }

    @Test
    fun offlineWithDownloadedSongsOfAnUnfetchedAlbumShowsThemAsSavedOnly() {
        offline.value = true
        open()
        viewModel.albumSongLiveList.observeForever { }
        viewModel.savedOnlyCount.observeForever { }
        details.getValue("a1").value = AlbumDetail(
            AlbumID3(id = "a1", name = "Album a1", songCount = 10), emptyList(), TracksState.UNAVAILABLE, false, songs("d1", "d2"),
        )

        assertEquals(SectionState.DATA_SAVED_ONLY, current)
        assertEquals("Play and Shuffle follow this list", listOf("d1", "d2"), viewModel.albumSongLiveList.value!!.map { it.id })
        assertEquals(2, viewModel.savedOnlyCount.value)
        assertEquals("the page still says it could not load the album", TracksState.UNAVAILABLE, tracksStates.last())
    }

    @Test
    fun onlineWithAFailedLoadSavedSongsAreStillOnlyWhatIsSaved() {
        open()
        details.getValue("a1").value = AlbumDetail(
            AlbumID3(id = "a1", name = "Album a1"), emptyList(), TracksState.UNAVAILABLE, false, songs("d1"),
        )

        assertEquals("a part of an album is never shown as the album", SectionState.DATA_SAVED_ONLY, current)
    }

    @Test
    fun savedSongsNeverStandInWhileTheFirstLoadRuns() {
        open()
        viewModel.savedOnlyCount.observeForever { }
        details.getValue("a1").value = AlbumDetail(
            AlbumID3(id = "a1", name = "Album a1"), emptyList(), TracksState.LOADING, false, songs("d1"),
        )

        assertEquals(SectionState.LOADING, current)
        assertNull(viewModel.savedOnlyCount.value)
    }

    @Test
    fun onceTheAlbumIsFetchedTheSavedOnlyStateEnds() {
        offline.value = true
        open()
        viewModel.albumSongLiveList.observeForever { }
        viewModel.savedOnlyCount.observeForever { }
        details.getValue("a1").value = AlbumDetail(
            AlbumID3(id = "a1", name = "Album a1"), emptyList(), TracksState.UNAVAILABLE, false, songs("d1"),
        )
        assertEquals(SectionState.DATA_SAVED_ONLY, current)

        offline.value = false
        push(TracksState.AVAILABLE, songs("t1", "t2", "t3"))

        assertEquals(SectionState.DATA, current)
        assertNull(viewModel.savedOnlyCount.value)
        assertEquals(listOf("t1", "t2", "t3"), viewModel.albumSongLiveList.value!!.map { it.id })
    }

    @Test
    fun onlineWithNothingSavedAndAFailedLoadIsCouldntUpdateAlone() {
        open()
        push(TracksState.UNAVAILABLE)

        assertEquals(SectionState.NOTICE_ONLY, current)
    }

    @Test
    fun anAlbumTheServerAnsweredWithNoTracksIsNoContent() {
        open()
        push(TracksState.AVAILABLE, emptyList())

        assertEquals(SectionState.EMPTY, current)
    }

    @Test
    fun anEmptyAvailableAlbumWhoseRefreshFailedIsCouldntUpdateAlone() {
        open()
        push(TracksState.AVAILABLE, emptyList(), failed = true)

        assertEquals(SectionState.NOTICE_ONLY, current)
    }

    @Test
    fun partialTrackRowsOfAnAlbumNeverFetchedAreNotData() {
        open()
        // The repository gives no tracks unless AVAILABLE; even if it did, LOADING has no data here.
        push(TracksState.LOADING, songs("starred-only"))

        assertEquals(SectionState.LOADING, current)
    }

    @Test
    fun theStateFollowsTheOfflineModeAsSoonAsItChanges() {
        open()
        push(TracksState.UNAVAILABLE)
        assertEquals(SectionState.NOTICE_ONLY, current)

        offline.value = true
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, current)

        offline.value = false
        push(TracksState.AVAILABLE, songs("t1"))
        assertEquals("the reconnect refresh brought the tracks", SectionState.DATA, current)
    }

    @Test
    fun theNoticeGoesWhenTheNextRefreshAnswers() {
        open()
        push(TracksState.AVAILABLE, songs("t1"), failed = true)
        assertEquals(SectionState.DATA_WITH_NOTICE, current)

        push(TracksState.AVAILABLE, songs("t1", "t2"), failed = false)

        assertEquals(SectionState.DATA, current)
    }

    // ---- REMOVED

    @Test
    fun anAlbumTheServerSaysIsGoneIsStillReportedForThePageToClose() {
        open()
        push(TracksState.REMOVED)

        assertEquals(TracksState.REMOVED, tracksStates.last())
        // Its list shows no message while the page closes.
        assertEquals(SectionState.LOADING, current)
    }

    // ---- the user's pull-to-refresh

    @Test
    fun aFailedPullKeepsTheSavedTracksAndSaysCouldntUpdate() {
        open()
        push(TracksState.AVAILABLE, songs("t1"))
        viewModel.pull.refresh(null)

        refreshes[0].second.accept(network)

        assertEquals(SectionState.DATA_WITH_NOTICE, current)
    }

    @Test
    fun aFailedPullWhoseFailureTheRepositoryRecordedShowsTheNoticeOnce() {
        open()
        push(TracksState.AVAILABLE, songs("t1"))
        viewModel.pull.refresh(null)
        // The forced refresh records its failure in the album's sync state, so the detail says so first.
        push(TracksState.AVAILABLE, songs("t1"), failed = true)

        refreshes[0].second.accept(network)

        assertEquals(SectionState.DATA_WITH_NOTICE, current)
    }

    @Test
    fun aPullThatAnswersReplacesTheTracksAndClearsTheNotice() {
        open()
        push(TracksState.AVAILABLE, songs("t1"), failed = true)
        viewModel.pull.refresh(null)

        push(TracksState.AVAILABLE, songs("t1", "t2"))
        refreshes[0].second.accept(SyncOutcome.Success)

        assertEquals(SectionState.DATA, current)
    }

    @Test
    fun aPullSuccessClearsAFailureOfAnEarlierPullEvenBeforeTheDetailSaysSo() {
        open()
        push(TracksState.AVAILABLE, songs("t1"))
        viewModel.pull.refresh(null)
        refreshes[0].second.accept(network)
        assertEquals(SectionState.DATA_WITH_NOTICE, current)

        viewModel.pull.refresh(null)
        refreshes[1].second.accept(SyncOutcome.Success)

        assertEquals(SectionState.DATA, current)
    }

    @Test
    fun theFailureOfAPullEndsWhenTheDetailLaterSaysTheAlbumIsFine() {
        open()
        push(TracksState.AVAILABLE, songs("t1"))
        viewModel.pull.refresh(null)
        refreshes[0].second.accept(network)
        assertEquals(SectionState.DATA_WITH_NOTICE, current)

        // For example the reconnect refresh answered.
        push(TracksState.AVAILABLE, songs("t1"), failed = false)

        assertEquals(SectionState.DATA, current)
    }

    @Test
    fun aSkippedPullAndAnAlbumThatIsGoneChangeNothing() {
        open()
        push(TracksState.AVAILABLE, songs("t1"))

        viewModel.pull.refresh(null)
        refreshes[0].second.accept(SyncOutcome.Skipped("network-only"))
        assertEquals(SectionState.DATA, current)

        viewModel.pull.refresh(null)
        refreshes[1].second.accept(SyncOutcome.Failed(RemoteError.Subsonic(70)))
        assertEquals(SectionState.DATA, current)
    }

    @Test
    fun aFailedPullWithNothingSavedOnlineIsCouldntUpdateAlone() {
        open()
        push(TracksState.UNAVAILABLE)
        viewModel.pull.refresh(null)

        refreshes[0].second.accept(network)

        assertEquals(SectionState.NOTICE_ONLY, current)
    }

    @Test
    fun aFailedPullOnAnOfflinePhoneKeepsTheDataWithNoNotice() {
        offline.value = true
        open()
        push(TracksState.AVAILABLE, songs("t1"))
        viewModel.pull.refresh(null)

        refreshes[0].second.accept(network)

        assertEquals(SectionState.DATA, current)
    }

    // ---- the page moves on

    @Test
    fun aPullThatEndsAfterTheNextAlbumWasShownDoesNotTouchItsList() {
        open("a1")
        push(TracksState.AVAILABLE, songs("t1"), id = "a1")
        viewModel.pull.refresh(null)

        open("a2")
        push(TracksState.AVAILABLE, songs("u1"), id = "a2")
        refreshes[0].second.accept(network)

        assertEquals("the first album's failure is not the second one's", SectionState.DATA, current)
    }

    @Test
    fun aNewAlbumStartsItsListWithNothingAndNoOutcome() {
        open("a1")
        push(TracksState.UNAVAILABLE, id = "a1")
        assertEquals(SectionState.NOTICE_ONLY, current)

        open("a2")

        assertEquals("not the previous album's failure", SectionState.LOADING, states.first())
    }

    @Test
    fun theFailureOfAPullDoesNotFollowTheViewModelToTheNextAlbum() {
        open("a1")
        push(TracksState.AVAILABLE, songs("t1"), id = "a1")
        viewModel.pull.refresh(null)
        refreshes[0].second.accept(network)

        open("a2")
        push(TracksState.AVAILABLE, songs("u1"), id = "a2")

        assertEquals(SectionState.DATA, current)
    }

    @Test
    fun noValueOfTheSectionIsAnythingButTheDocumentedStates() {
        open()
        push(TracksState.LOADING)
        push(TracksState.AVAILABLE, songs("t1"))
        push(TracksState.AVAILABLE, songs("t1"), failed = true)

        assertEquals(setOf(SectionState.LOADING, SectionState.DATA, SectionState.DATA_WITH_NOTICE), states.toSet())
    }

    @Test
    fun thePlayButtonsListIsStillTheTracksOfTheDetail() {
        open()
        viewModel.albumSongLiveList.observeForever { }
        push(TracksState.AVAILABLE, songs("t1", "t2"))

        assertEquals(listOf("t1", "t2"), viewModel.albumSongLiveList.value!!.map { it.id })
    }
}
