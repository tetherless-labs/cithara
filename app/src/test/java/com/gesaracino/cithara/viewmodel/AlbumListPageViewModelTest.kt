package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.album.AlbumListState
import com.gesaracino.cithara.library.artist.AlbumsState
import com.gesaracino.cithara.library.artist.ArtistDetail
import com.gesaracino.cithara.library.artist.ArtistLibraryRepository
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.starred.StarredState
import com.gesaracino.cithara.library.sync.RefreshResult
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.repository.AlbumRepository
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.util.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.whenever
import java.util.Calendar
import java.util.Date
import java.util.function.BiConsumer
import java.util.function.Consumer

/**
 * The album list page on the shared screen code (AOS-10), for every list it shows. First the three
 * lists of Home's See all (Most played, Recently played, Recently added): the saved snapshot at
 * once, the server's longer list replacing it, a failure keeping it, a late answer dropped, the
 * reload after a reconnect. Then one group per other list (starred, new releases, an artist's
 * albums, a list given in the arguments, the downloaded albums) that its outcome reaches the state.
 * The repositories are scripted: a test ends each request when it wants, in the order the real
 * one does (the albums, then the outcome).
 */
class AlbumListPageViewModelTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    /** A request of the reporting `getAlbums`: the way to end it as the repository does. */
    private class Call(val type: String, val size: Int, val from: Int?, val to: Int?, val fromServer: Boolean, val live: MutableLiveData<List<AlbumID3>>, val onOutcome: Consumer<Boolean>) {
        fun answer(albums: List<AlbumID3>) {
            live.value = albums
            onOutcome.accept(false)
        }

        /** No usable answer: nothing is posted. */
        fun fail() = onOutcome.accept(true)
    }

    private val calls = mutableListOf<Call>()
    private val snapshots = mutableMapOf<String, MutableLiveData<AlbumListState>>()
    private val snapshotAsks = mutableListOf<String>()
    private val starred = MutableLiveData<StarredState<AlbumID3>>()
    private var starredReloads = 0
    private val details = mutableMapOf<String, MutableLiveData<ArtistDetail>>()
    private val artistRefreshes = mutableListOf<String>()

    private fun snapshot(type: String) = snapshots.getOrPut(type) { MutableLiveData() }

    private val albumRepository = mock(AlbumRepository::class.java).also { repo ->
        whenever(repo.getAlbums(any<String>(), any<Int>(), anyOrNull<Int>(), anyOrNull<Int>(), any<Boolean>(), any<Consumer<Boolean>>())).thenAnswer {
            val live = MutableLiveData<List<AlbumID3>>()
            @Suppress("UNCHECKED_CAST")
            calls += Call(it.arguments[0] as String, it.arguments[1] as Int, it.arguments[2] as Int?, it.arguments[3] as Int?,
                it.arguments[4] as Boolean, live, it.arguments[5] as Consumer<Boolean>)
            live
        }
        whenever(repo.getSavedAlbumList(any<String>())).thenAnswer {
            val type = it.arguments[0] as String
            snapshotAsks += type
            snapshot(type)
        }
        whenever(repo.starredAlbumsState).thenReturn(starred)
        doAnswer { starredReloads++; null }.whenever(repo).reloadStarredAlbums()
    }

    private val artistLibrary = mock(ArtistLibraryRepository::class.java).also { repo ->
        whenever(repo.artistDetailLiveData(any())).thenAnswer { details.getOrPut(it.arguments[0] as String) { MutableLiveData() } }
        doAnswer { artistRefreshes += it.arguments[0] as String; null }.whenever(repo).refreshArtistForcedAsync(any(), any())
    }

    private val offline = MutableLiveData(false)
    private var reconnectsAtStart = 0L

    // Built on first use: the constructor needs the instant executor rule.
    private val viewModel: AlbumListPageViewModel by lazy {
        AlbumListPageViewModel(mock(Application::class.java), albumRepository, { artistLibrary }, offline, reconnectsAtStart)
    }

    private val states = mutableListOf<SectionState?>()

    private fun albums(vararg ids: String) = ids.map { AlbumID3(id = it, name = it) }
    private fun ids(list: List<AlbumID3>?) = list?.map { it.id }
    private val state get() = viewModel.albumsSectionState.value
    private val shown get() = ids(viewModel.albumList.value)

    private fun observe() {
        viewModel.albumsSectionState.observeForever { states += it }
        viewModel.albumList.observeForever { }
    }

    /** Opens the list [title], as the fragment does: the fields, then the load. */
    private fun open(title: String) {
        viewModel.title = title
        viewModel.openList()
        if (states.isEmpty()) observe()
    }

    /** The three lists of Home's See all: the title, the type of the saved snapshot and of the request. */
    private val homeLists = listOf(
        Constants.ALBUM_MOST_PLAYED to "frequent",
        Constants.ALBUM_RECENTLY_PLAYED to "recent",
        Constants.ALBUM_RECENTLY_ADDED to "newest",
    )

    private fun saved(vararg ids: String, settled: Boolean = true, failed: Boolean = false) =
        AlbumListState(albums(*ids), loadFailed = failed, settled = settled)

    // ---- Home's lists: the request and the saved snapshot

    @Test
    fun serverChangeReloadsServerListsAfterAnInFlightLoad() {
        viewModel.onServerChanges("a", mapOf("a" to 3L))
        open(Constants.ALBUM_MOST_PLAYED)
        viewModel.onServerChanges("a", mapOf("a" to 4L))
        viewModel.onServerChanges("a", mapOf("a" to 5L))
        assertEquals(1, calls.size)
        calls[0].answer(albums("old"))
        assertEquals(null, shown)
        assertEquals(false, viewModel.hasServerAnswer())
        assertEquals(2, calls.size)
        calls[1].answer(albums("new"))
        assertEquals(listOf("new"), shown)
        viewModel.onServerChanges("b", mapOf("b" to 8L))
        assertEquals(2, calls.size)
    }

    @Test
    fun serverChangeDoesNotReloadRoomOrLocalLists() {
        viewModel.onServerChanges("a", mapOf("a" to 1L))
        open(Constants.ALBUM_STARRED)
        viewModel.onServerChanges("a", mapOf("a" to 2L))
        assertEquals(0, calls.size)
        assertEquals(0, starredReloads)
    }

    @Test
    fun eachListAsksForItsOwnTypeAndFollowsItsOwnSnapshot() {
        for ((title, type) in homeLists) {
            calls.clear()
            snapshotAsks.clear()
            val model = AlbumListPageViewModel(mock(Application::class.java), albumRepository, { artistLibrary }, offline, 0L)
            model.title = title
            model.openList()

            assertEquals("$title: the saved list of that type", listOf(type), snapshotAsks)
            val call = calls.single()
            assertEquals("$title: the same type, asked for 500", listOf<Any?>(type, 500, null, null), listOf(call.type, call.size, call.from, call.to))
        }
    }

    @Test
    fun theSavedSnapshotIsShownAtOnceBeforeTheServerAnswers() {
        for ((title, type) in homeLists) {
            calls.clear()
            val model = AlbumListPageViewModel(mock(Application::class.java), albumRepository, { artistLibrary }, offline, 0L)
            model.albumsSectionState.observeForever { }
            model.albumList.observeForever { }
            model.title = title
            model.openList()
            assertEquals("$title: nothing yet", SectionState.LOADING, model.albumsSectionState.value)

            snapshot(type).value = saved("a", "b")

            assertEquals("$title: the saved albums", listOf("a", "b"), ids(model.albumList.value))
            assertEquals("$title: shown while the request runs", SectionState.DATA, model.albumsSectionState.value)
            assertFalse("$title: only the snapshot so far", model.hasServerAnswer())
            snapshots.clear()
        }
    }

    @Test
    fun theServersAnswerReplacesTheSnapshot() {
        open(Constants.ALBUM_MOST_PLAYED)
        snapshot("frequent").value = saved("a", "b")

        calls.single().answer(albums("x", "y", "z"))

        assertEquals(listOf("x", "y", "z"), shown)
        assertEquals(SectionState.DATA, state)
        assertTrue(viewModel.hasServerAnswer())
    }

    @Test
    fun theAnswerCanComeBeforeTheSnapshotAndTheSnapshotThenChangesNothing() {
        open(Constants.ALBUM_MOST_PLAYED)
        calls.single().answer(albums("x", "y", "z"))

        snapshot("frequent").value = saved("a", "b")

        assertEquals("the saved top 20 never replaces the longer list", listOf("x", "y", "z"), shown)
    }

    @Test
    fun aSnapshotThatChangesAfterTheAnswerChangesNothing() {
        open(Constants.ALBUM_MOST_PLAYED)
        snapshot("frequent").value = saved("a", "b")
        calls.single().answer(albums("x", "y", "z"))

        snapshot("frequent").value = saved("a", "b", "c") // an hourly sync wrote the table

        assertEquals(listOf("x", "y", "z"), shown)
    }

    @Test
    fun aSnapshotNotYetSettledShowsNothing() {
        open(Constants.ALBUM_MOST_PLAYED)

        snapshot("frequent").value = saved(settled = false)

        assertNull(viewModel.albumList.value)
        assertEquals(SectionState.LOADING, state)
    }

    @Test
    fun theSnapshotIsACopyThePageMaySort() {
        open(Constants.ALBUM_MOST_PLAYED)
        val original = albums("b", "a")

        snapshot("frequent").value = AlbumListState(original, loadFailed = false, settled = true)
        (viewModel.albumList.value as MutableList).sortBy { it.name }

        assertEquals("the repository's list is not touched", listOf("b", "a"), ids(original))
    }

    @Test
    fun anEmptyAnswerReplacesTheSnapshotWithNoContent() {
        open(Constants.ALBUM_RECENTLY_ADDED)
        snapshot("newest").value = saved("a")

        calls.single().answer(emptyList())

        assertEquals("the server answered: No content", SectionState.EMPTY, state)
        assertEquals(emptyList<String>(), shown)
    }

    @Test
    fun aFailureKeepsTheSnapshotWithTheNoticeOnline() {
        open(Constants.ALBUM_RECENTLY_PLAYED)
        snapshot("recent").value = saved("a", "b")

        calls.single().fail()

        assertEquals(listOf("a", "b"), shown)
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
        assertFalse(viewModel.hasServerAnswer())
    }

    @Test
    fun aFailureKeepsTheSnapshotWithNoNoticeOffline() {
        offline.value = true
        open(Constants.ALBUM_RECENTLY_PLAYED)
        snapshot("recent").value = saved("a", "b")

        calls.single().fail()

        assertEquals(listOf("a", "b"), shown)
        // OUX-2.04: the 20-album preview says it is the saved part; the page counts no albums.
        assertEquals("offline: the saved preview, said to be one", SectionState.DATA_SAVED_ONLY, state)
        assertFalse(viewModel.hasServerAnswer())
    }

    @Test
    fun offlineTheSnapshotIsShownAtOnceWhileTheRequestRuns() {
        offline.value = true
        open(Constants.ALBUM_MOST_PLAYED)

        snapshot("frequent").value = saved("a")

        assertEquals(SectionState.DATA_SAVED_ONLY, state)
    }

    @Test
    fun theSavedPreviewStopsBeingOneOnceTheServerAnswersAndTheAppIsBack() {
        offline.value = true
        open(Constants.ALBUM_MOST_PLAYED)
        snapshot("frequent").value = saved("a")
        calls.single().fail()
        assertEquals(SectionState.DATA_SAVED_ONLY, state)

        offline.value = false
        viewModel.onReconnects(1)
        calls.last().answer(albums("x", "y"))

        assertEquals(SectionState.DATA, state)
        assertTrue(viewModel.hasServerAnswer())
    }

    @Test
    fun offlineAnArtistsSavedAlbumsAreShownAsWhatIsSavedWhenTheArtistWasNeverFetched() {
        offline.value = true
        viewModel.artist = ArtistID3(id = "r1", name = "Lumen")
        open(Constants.ALBUM_FROM_ARTIST)

        details.getValue("r1").value = ArtistDetail(null, emptyList(), AlbumsState.UNAVAILABLE, albums("s1", "s2"))

        assertEquals(SectionState.DATA_SAVED_ONLY, state)
        assertEquals(listOf("s1", "s2"), shown)

        details.getValue("r1").value = ArtistDetail(null, albums("s1", "s2", "s3"), AlbumsState.AVAILABLE)
        assertEquals(SectionState.DATA, state)
        assertEquals(listOf("s1", "s2", "s3"), shown)
    }

    @Test
    fun anUnfetchedArtistWithNoSavedAlbumsKeepsTheOfflineText() {
        offline.value = true
        viewModel.artist = ArtistID3(id = "r1", name = "Lumen")
        open(Constants.ALBUM_FROM_ARTIST)

        details.getValue("r1").value = ArtistDetail(null, emptyList(), AlbumsState.UNAVAILABLE)

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state)
    }

    @Test
    fun aSnapshotThatArrivesAfterTheFailureIsStillShown() {
        open(Constants.ALBUM_MOST_PLAYED)
        calls.single().fail()
        assertEquals(SectionState.NOTICE_ONLY, state)

        snapshot("frequent").value = saved("a")

        assertEquals(SectionState.DATA_WITH_NOTICE, state)
    }

    @Test
    fun nothingSavedAndAFailureOnlineIsCouldntUpdate() {
        open(Constants.ALBUM_MOST_PLAYED)
        snapshot("frequent").value = saved(settled = true)

        calls.single().fail()

        assertEquals(SectionState.NOTICE_ONLY, state)
    }

    @Test
    fun nothingSavedOfflineIsNotAvailableOffline() {
        offline.value = true
        open(Constants.ALBUM_MOST_PLAYED)
        assertEquals("at once, there is nothing to wait for", SectionState.UNAVAILABLE_OFFLINE, state)

        snapshot("frequent").value = saved(settled = true, failed = true)
        calls.single().fail()

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state)
    }

    @Test
    fun comingBackOnlineLeavesNotAvailableOfflineForTheLoadsOutcome() {
        offline.value = true
        open(Constants.ALBUM_MOST_PLAYED)
        calls.single().fail()

        offline.value = false

        assertEquals("online and the last load failed", SectionState.NOTICE_ONLY, state)
    }

    @Test
    fun anAnswerWithNoAlbumsAndNoSnapshotIsEmpty() {
        open(Constants.ALBUM_MOST_PLAYED)
        assertEquals(SectionState.LOADING, state)

        calls.single().answer(emptyList())

        assertEquals(SectionState.EMPTY, state)
    }

    @Test
    fun theFirstLoadIsLoadingUntilItEnds() {
        open(Constants.ALBUM_MOST_PLAYED)

        assertEquals(SectionState.LOADING, state)
        assertNull("no list yet", viewModel.albumList.value)
    }

    // ---- Home's lists: a late answer, a new list, the same list again

    @Test
    fun anAnswerForAListThePageLeftIsDropped() {
        open(Constants.ALBUM_MOST_PLAYED)
        val late = calls.single()

        open(Constants.ALBUM_RECENTLY_ADDED)
        assertEquals("the list before is gone at once", SectionState.LOADING, state)
        assertNull(viewModel.albumList.value)
        late.answer(albums("old1", "old2"))

        assertNull("the late answer touched nothing", viewModel.albumList.value)
        assertEquals(SectionState.LOADING, state)
        assertFalse(viewModel.hasServerAnswer())
        calls[1].answer(albums("new"))
        assertEquals(listOf("new"), shown)
    }

    @Test
    fun aLateFailureForAListThePageLeftIsDropped() {
        open(Constants.ALBUM_MOST_PLAYED)
        val late = calls.single()
        open(Constants.ALBUM_RECENTLY_ADDED)

        late.fail()

        assertEquals("still loading, not failed", SectionState.LOADING, state)
    }

    @Test
    fun aLateAnswerDoesNotReplaceANewerOne() {
        open(Constants.ALBUM_MOST_PLAYED)
        calls.single().fail()
        viewModel.onReconnects(1)
        assertEquals(2, calls.size)

        calls[1].answer(albums("new"))
        calls[0].answer(albums("old")) // the first request answers last, as a slow server may

        assertEquals(listOf("new"), shown)
    }

    @Test
    fun aLateFailureDoesNotSpoilANewerAnswer() {
        open(Constants.ALBUM_MOST_PLAYED)
        viewModel.openList() // the same list again (the view was made again): a second request
        assertEquals(2, calls.size)

        calls[1].answer(albums("new"))
        calls[0].fail()

        assertEquals(listOf("new"), shown)
        assertEquals(SectionState.DATA, state)
    }

    @Test
    fun theSnapshotOfAListThePageLeftNoLongerFeedsIt() {
        open(Constants.ALBUM_MOST_PLAYED)
        open(Constants.ALBUM_RECENTLY_ADDED)

        snapshot("frequent").value = saved("old")

        assertNull(viewModel.albumList.value)
    }

    @Test
    fun theSameListAgainKeepsTheServersAnswerAndAsksAgain() {
        open(Constants.ALBUM_MOST_PLAYED)
        calls.single().answer(albums("x", "y"))

        viewModel.openList() // the view was made again, for example after a rotation

        assertEquals("the answer stays while it asks again", listOf("x", "y"), shown)
        assertEquals(SectionState.DATA, state)
        assertEquals(2, calls.size)
        assertEquals("the snapshot was asked for once: it must not replace the answer", listOf("frequent"), snapshotAsks)
        snapshot("frequent").value = saved("a")
        assertEquals(listOf("x", "y"), shown)
    }

    @Test
    fun theSameListAgainAfterAFailureKeepsTheSnapshot() {
        open(Constants.ALBUM_MOST_PLAYED)
        snapshot("frequent").value = saved("a", "b")
        calls.single().fail()

        viewModel.openList()

        assertEquals(listOf("a", "b"), shown)
    }

    // ---- Home's lists: the reload after a reconnect

    @Test
    fun aReconnectReloadsALoadThatFailed() {
        open(Constants.ALBUM_MOST_PLAYED)
        calls.single().fail()

        viewModel.onReconnects(1)
        assertEquals("asked again", 2, calls.size)
        assertEquals("loading again, not the failure", SectionState.LOADING, state)
        calls[1].answer(albums("a"))

        assertEquals(SectionState.DATA, state)
        assertEquals(listOf("a"), shown)
    }

    @Test
    fun aReconnectAfterAFailureKeepsTheSnapshotAndTheAnswerReplacesIt() {
        open(Constants.ALBUM_MOST_PLAYED)
        snapshot("frequent").value = saved("a", "b")
        calls.single().fail()
        assertEquals(SectionState.DATA_WITH_NOTICE, state)

        viewModel.onReconnects(1)
        assertEquals("the saved list stays while it reloads", listOf("a", "b"), shown)
        calls[1].answer(albums("z"))

        assertEquals(listOf("z"), shown)
        assertEquals(SectionState.DATA, state)
    }

    @Test
    fun aReconnectAfterAGoodLoadReloadsNothing() {
        open(Constants.ALBUM_MOST_PLAYED)
        calls.single().answer(albums("a"))

        viewModel.onReconnects(1)

        assertEquals(1, calls.size)
    }

    @Test
    fun aReconnectWhileTheLoadRunsReloadsNothing() {
        open(Constants.ALBUM_MOST_PLAYED)

        viewModel.onReconnects(1)

        assertEquals("its outcome is not known yet", 1, calls.size)
    }

    @Test
    fun aReconnectReloadsOncePerRiseOfTheCount() {
        open(Constants.ALBUM_MOST_PLAYED)
        calls.single().fail()

        viewModel.onReconnects(1)
        calls[1].fail()
        viewModel.onReconnects(1) // the same count again: no new reconnect
        assertEquals(2, calls.size)

        viewModel.onReconnects(2)
        assertEquals(3, calls.size)
    }

    @Test
    fun theCountAtTheStartOfTheViewModelIsNotAReconnect() {
        reconnectsAtStart = 5
        open(Constants.ALBUM_MOST_PLAYED)
        calls.single().fail()

        viewModel.onReconnects(5)

        assertEquals(1, calls.size)
    }

    @Test
    fun aReconnectBeforeAnyListIsOpenedReloadsNothing() {
        viewModel.onReconnects(1)

        assertEquals(0, calls.size)
        assertEquals(0, starredReloads)
    }

    // ---- starred

    private fun starredState(vararg ids: String, settled: Boolean = true, failed: Boolean = false) =
        StarredState(albums(*ids), loadFailed = failed, settled = settled)

    @Test
    fun theStarredAlbumsAreTheSavedCopy() {
        open(Constants.ALBUM_STARRED)
        assertEquals("nothing known yet", SectionState.LOADING, state)

        starred.value = starredState("a", "b")

        assertEquals(listOf("a", "b"), shown)
        assertEquals(SectionState.DATA, state)
        assertEquals("nothing is asked of the server here: the saved copy refreshes itself", 0, calls.size)
    }

    @Test
    fun starredOfflineShowsTheSavedCopyWithNoNotice() {
        offline.value = true
        open(Constants.ALBUM_STARRED)

        starred.value = starredState("a", failed = true)

        assertEquals(listOf("a"), shown)
        assertEquals(SectionState.DATA, state)
    }

    @Test
    fun starredOnlineWithAFailedRefreshShowsTheCopyWithTheNotice() {
        open(Constants.ALBUM_STARRED)

        starred.value = starredState("a", failed = true)

        assertEquals(SectionState.DATA_WITH_NOTICE, state)
    }

    @Test
    fun starredWithNothingSavedOfflineIsNotAvailableOffline() {
        offline.value = true
        open(Constants.ALBUM_STARRED)
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state)

        starred.value = starredState(settled = false)
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state)

        starred.value = starredState(settled = true, failed = true)
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state)
    }

    @Test
    fun starredWithNothingSavedAndAFailureOnlineIsCouldntUpdate() {
        open(Constants.ALBUM_STARRED)

        starred.value = starredState(failed = true)

        assertEquals(SectionState.NOTICE_ONLY, state)
    }

    @Test
    fun starredThatTheServerAnsweredWithNoneIsEmpty() {
        open(Constants.ALBUM_STARRED)

        starred.value = starredState()

        assertEquals(SectionState.EMPTY, state)
    }

    @Test
    fun theStarredCopyIsACopyThePageMaySort() {
        open(Constants.ALBUM_STARRED)
        val items = albums("b", "a")

        starred.value = StarredState(items, loadFailed = false, settled = true)
        (viewModel.albumList.value as MutableList).sortBy { it.name }

        assertEquals(listOf("b", "a"), ids(items))
    }

    @Test
    fun aReconnectAsksForTheStarredAlbumsAgainOnlyAfterAFailure() {
        open(Constants.ALBUM_STARRED)
        starred.value = starredState("a")
        viewModel.onReconnects(1)
        assertEquals("a good load is left alone", 0, starredReloads)

        starred.value = starredState("a", failed = true)
        viewModel.onReconnects(2)

        assertEquals(1, starredReloads)
        assertEquals("the server's list is not asked for in this mode", 0, calls.size)
    }

    // ---- new releases

    private val year = Calendar.getInstance().get(Calendar.YEAR)

    private fun created(id: String, day: Long?) = AlbumID3(id = id, name = id, created = day?.let { Date(it * 86_400_000L) })

    @Test
    fun theNewReleasesAreThisYearsAlbumsNewestFirstAndAtMost20() {
        open(Constants.ALBUM_NEW_RELEASES)
        val call = calls.single()
        assertEquals("this year's albums", listOf<Any?>("byYear", 500, year, year), listOf(call.type, call.size, call.from, call.to))
        assertEquals("the saved list of Home's New releases is followed", listOf("newReleases"), snapshotAsks)
        assertEquals(SectionState.LOADING, state)

        call.answer((1L..25L).map { created("a$it", it) } + created("none", null))

        assertEquals(20, shown!!.size)
        assertEquals("the newest first", "a25", shown!!.first())
        assertEquals(SectionState.DATA, state)
    }

    @Test
    fun theNewReleasesShowTheSavedListAtOnceAndTheServersAnswerReplacesIt() {
        open(Constants.ALBUM_NEW_RELEASES)
        assertEquals(SectionState.LOADING, state)

        snapshot("newReleases").value = saved("s1", "s2")

        assertEquals("the saved list, while the request runs", listOf("s1", "s2"), shown)
        assertEquals(SectionState.DATA, state)
        assertFalse("only the saved list so far", viewModel.hasServerAnswer())

        calls.single().answer((1L..3L).map { created("n$it", it) })

        assertEquals(listOf("n3", "n2", "n1"), shown)
        assertTrue(viewModel.hasServerAnswer())

        snapshot("newReleases").value = saved("s1", "s2", "s3") // an hourly sync wrote the table
        assertEquals("the saved list no longer feeds the page", listOf("n3", "n2", "n1"), shown)
    }

    @Test
    fun aNewReleasesFailureKeepsTheSavedListWithTheNoticeOnlineAndWithoutItOffline() {
        open(Constants.ALBUM_NEW_RELEASES)
        snapshot("newReleases").value = saved("s1")

        calls.single().fail()

        assertEquals(listOf("s1"), shown)
        assertEquals(SectionState.DATA_WITH_NOTICE, state)

        // OUX-2.04: offline the saved list is said to be the saved part (no notice about the update).
        offline.value = true
        assertEquals(SectionState.DATA_SAVED_ONLY, state)
    }

    @Test
    fun anEmptyNewReleasesAnswerReplacesTheSavedListWithNoContent() {
        open(Constants.ALBUM_NEW_RELEASES)
        snapshot("newReleases").value = saved("s1")

        calls.single().answer(emptyList())

        assertEquals(SectionState.EMPTY, state)
        assertEquals(emptyList<String>(), shown)
    }

    @Test
    fun aSavedNewReleasesListNeverShowsOnAnotherListsPage() {
        open(Constants.ALBUM_NEW_RELEASES)
        snapshot("newReleases").value = saved("s1")
        assertEquals(listOf("s1"), shown)

        open(Constants.ALBUM_MOST_PLAYED)

        assertNull("the page moved on: nothing of the new releases is shown", shown)
        snapshot("newReleases").value = saved("s1", "s2")
        assertNull(shown)
    }

    @Test
    fun theNewReleasesFailureIsCouldntUpdateOnlineAndNotAvailableOfflineWithNothing() {
        open(Constants.ALBUM_NEW_RELEASES)

        calls.single().fail()
        assertEquals(SectionState.NOTICE_ONLY, state)

        offline.value = true
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state)
    }

    @Test
    fun theNewReleasesAnsweredWithNoneAreEmpty() {
        open(Constants.ALBUM_NEW_RELEASES)

        calls.single().answer(emptyList())

        assertEquals(SectionState.EMPTY, state)
    }

    @Test
    fun aReconnectReloadsTheNewReleasesAfterAFailure() {
        open(Constants.ALBUM_NEW_RELEASES)
        calls.single().fail()

        viewModel.onReconnects(1)
        calls[1].answer(albums("a"))

        assertEquals(2, calls.size)
        assertEquals(listOf("a"), shown)
    }

    // ---- an artist's albums

    private val artist = ArtistID3(id = "r1", name = "Artist r1")

    private fun openArtist() {
        viewModel.artist = artist
        open(Constants.ALBUM_FROM_ARTIST)
    }

    private fun detail(state: AlbumsState, vararg ids: String) = ArtistDetail(artist, albums(*ids), state)
    private val artistDetail get() = details.getValue("r1")

    @Test
    fun anArtistsAlbumsAreTheSavedCopyOnceTheArtistWasFetched() {
        openArtist()
        assertEquals(SectionState.LOADING, state)

        artistDetail.value = detail(AlbumsState.LOADING)
        assertEquals("the first load has not finished", SectionState.LOADING, state)

        artistDetail.value = detail(AlbumsState.AVAILABLE, "a", "b")

        assertEquals(listOf("a", "b"), shown)
        assertEquals(SectionState.DATA, state)
        assertEquals("nothing is asked of the server here: the saved artist refreshes itself", 0, calls.size)
    }

    @Test
    fun anArtistNeverFetchedIsNotAvailableOfflineAndCouldntUpdateOnline() {
        openArtist()

        artistDetail.value = detail(AlbumsState.UNAVAILABLE)
        assertEquals(SectionState.NOTICE_ONLY, state)

        offline.value = true
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state)
    }

    @Test
    fun anArtistWithNoAlbumsIsEmpty() {
        openArtist()

        artistDetail.value = detail(AlbumsState.AVAILABLE)

        assertEquals(SectionState.EMPTY, state)
    }

    @Test
    fun anArtistTheServerNoLongerHasIsAnAnswerWithNoAlbums() {
        openArtist()

        artistDetail.value = detail(AlbumsState.REMOVED)

        assertEquals(SectionState.EMPTY, state)
    }

    @Test
    fun anotherArtistStartsANewPage() {
        openArtist()
        artistDetail.value = detail(AlbumsState.AVAILABLE, "a")

        viewModel.artist = ArtistID3(id = "r2", name = "Artist r2")
        viewModel.openList()

        assertNull("the albums of the artist before are gone at once", viewModel.albumList.value)
        assertEquals(SectionState.LOADING, state)
        artistDetail.value = detail(AlbumsState.AVAILABLE, "stale") // the old artist's flow
        assertNull(viewModel.albumList.value)
    }

    @Test
    fun aReconnectRefreshesTheArtistOnlyAfterAFailure() {
        openArtist()
        artistDetail.value = detail(AlbumsState.AVAILABLE, "a")
        viewModel.onReconnects(1)
        assertEquals("a good load is left alone", emptyList<String>(), artistRefreshes)

        artistDetail.value = detail(AlbumsState.UNAVAILABLE)
        viewModel.onReconnects(2)

        assertEquals(listOf("r1"), artistRefreshes)
    }

    // ---- a list given in the arguments, and the downloaded albums

    @Test
    fun aListGivenInTheArgumentsIsShownWithNoLoad() {
        viewModel.albums = albums("a", "b")
        open("Singles")

        assertEquals(listOf("a", "b"), shown)
        assertEquals(SectionState.DATA, state)
        assertEquals(0, calls.size)
        assertEquals(0, snapshotAsks.size)
    }

    @Test
    fun aListGivenInTheArgumentsShowsOfflineToo() {
        offline.value = true
        viewModel.albums = albums("a")
        open("Singles")

        assertEquals(SectionState.DATA, state)
    }

    @Test
    fun anEmptyListGivenInTheArgumentsIsEmpty() {
        viewModel.albums = emptyList()
        open("Singles")

        assertEquals(SectionState.EMPTY, state)
        offline.value = true
        assertEquals("a list that is given needs no connection", SectionState.EMPTY, state)
    }

    @Test
    fun aServerListAfterALocalOneIsOfflineAgain() {
        offline.value = true
        viewModel.albums = emptyList()
        open("Singles")
        assertEquals(SectionState.EMPTY, state)

        viewModel.albums = null
        open(Constants.ALBUM_MOST_PLAYED)

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state)
    }

    @Test
    fun aListGivenInTheArgumentsNeverReloadsOnReconnect() {
        viewModel.albums = albums("a")
        open("Singles")

        viewModel.onReconnects(1)

        assertEquals(0, calls.size)
        assertEquals(0, starredReloads)
        assertEquals(emptyList<String>(), artistRefreshes)
    }

    @Test
    fun aListGivenInTheArgumentsIsACopy() {
        val given = albums("b", "a")
        viewModel.albums = given
        open("Singles")

        (viewModel.albumList.value as MutableList).sortBy { it.name }

        assertEquals(listOf("b", "a"), ids(given))
    }

    @Test
    fun theDownloadedAlbumsAreLocalOnlyAndNothingFails() {
        open(Constants.ALBUM_DOWNLOADED)

        assertEquals("no failure to report: an empty list is an answer", SectionState.EMPTY, state)
        assertEquals(0, calls.size)
        assertEquals(0, snapshotAsks.size)

        offline.value = true
        assertEquals("offline too: it is local", SectionState.EMPTY, state)
    }

    // ---- the pull that reports (OUX-1.04)

    private val prepares = mutableListOf<Consumer<Boolean>>()
    private val starredPulls = mutableListOf<Consumer<SyncOutcome>>()
    private val artistPulls = mutableListOf<Consumer<SyncOutcome>>()

    private fun reporting(): AlbumListPageViewModel {
        doAnswer { starredPulls += it.arguments[0] as Consumer<SyncOutcome>; null }
            .whenever(albumRepository).reloadStarredAlbums(any<Consumer<SyncOutcome>>())
        doAnswer { artistPulls += it.arguments[1] as Consumer<SyncOutcome>; null }
            .whenever(artistLibrary).refreshArtistForcedAsync(any(), any())
        return AlbumListPageViewModel(
            mock(Application::class.java), albumRepository, { artistLibrary }, offline, 0L,
            BiConsumer { done, backOnline -> prepares += done; backOnlines += backOnline },
        )
    }

    private val backOnlines = mutableListOf<Runnable>()

    @Test
    fun anOfflinePullEndsAtOnceAndRequestsTheListQuietlyWhenTheServerAnswers() {
        val vm = reporting()
        vm.title = Constants.ALBUM_MOST_PLAYED
        vm.openList()
        vm.albumsSectionState.observeForever { }
        vm.albumList.observeForever { }
        calls.single().answer(albums("a"))
        val results = mutableListOf<RefreshResult>()

        vm.refresh { results += it }
        prepares.removeAt(0).accept(false)
        assertEquals(listOf(RefreshResult.OFFLINE), results)
        assertEquals(1, calls.size)

        backOnlines.single().run()
        assertEquals(2, calls.size)
        calls[1].answer(albums("b"))
        assertEquals(listOf(RefreshResult.OFFLINE), results)
        assertEquals(listOf("b"), ids(vm.albumList.value))
    }

    @Test
    fun aBackOnlineCallbackAfterTheModelIsClearedOrThePageChangedDoesNothing() {
        val vm = reporting()
        vm.title = Constants.ALBUM_MOST_PLAYED
        vm.openList()
        calls.single().answer(albums("a"))

        vm.refresh { }
        prepares.removeAt(0).accept(false)
        vm.title = Constants.ALBUM_RECENTLY_ADDED
        vm.openList()
        val afterPageChange = calls.size
        backOnlines.removeAt(0).run()
        assertEquals(afterPageChange, calls.size)

        vm.refresh { }
        prepares.removeAt(0).accept(false)
        vm.onCleared()
        backOnlines.removeAt(0).run()
        assertEquals(afterPageChange, calls.size)
    }

    @Test
    fun aHomeListPullProbesFirstThenRequestsTheListAgainAndReportsOnce() {
        val vm = reporting()
        vm.title = Constants.ALBUM_MOST_PLAYED
        vm.openList()
        vm.albumsSectionState.observeForever { }
        vm.albumList.observeForever { }
        calls.single().answer(albums("a"))
        val results = mutableListOf<RefreshResult>()

        vm.refresh { results += it }
        assertEquals(1, calls.size)
        prepares.removeAt(0).accept(true)
        assertEquals(2, calls.size)
        calls[1].answer(albums("b"))
        assertEquals(listOf(RefreshResult.DONE), results)
        assertEquals(listOf("b"), ids(vm.albumList.value))

        vm.refresh { results += it }
        prepares.removeAt(0).accept(true)
        calls[2].fail()
        assertEquals(listOf(RefreshResult.DONE, RefreshResult.FAILED), results)
        assertEquals(listOf("b"), ids(vm.albumList.value))
    }

    @Test
    fun aPullWithoutANetworkOrServerRequestsNothingAndReportsOffline() {
        val vm = reporting()
        vm.title = Constants.ALBUM_RECENTLY_ADDED
        vm.openList()
        vm.albumList.observeForever { }
        calls.single().answer(albums("a"))
        val results = mutableListOf<RefreshResult>()

        vm.refresh { results += it }
        prepares.removeAt(0).accept(false)

        assertEquals(listOf(RefreshResult.OFFLINE), results)
        assertEquals(1, calls.size)
    }

    @Test
    fun theStarredAndArtistPullsForceTheirSavedCopyAndMapTheOutcome() {
        val starredVm = reporting()
        starredVm.title = Constants.ALBUM_STARRED
        starredVm.openList()
        val results = mutableListOf<RefreshResult>()
        starredVm.refresh { results += it }
        prepares.removeAt(0).accept(true)
        starredPulls.single().accept(SyncOutcome.Failed(RemoteError.Network))
        assertEquals(listOf(RefreshResult.FAILED), results)

        val artistVm = reporting()
        artistVm.title = Constants.ALBUM_FROM_ARTIST
        artistVm.artist = ArtistID3(id = "ar", name = "Ar")
        artistVm.openList()
        artistVm.refresh { results += it }
        prepares.removeAt(0).accept(true)
        artistPulls.last().accept(SyncOutcome.Skipped("offline"))
        assertEquals(listOf(RefreshResult.FAILED, RefreshResult.OFFLINE), results)
    }

    @Test
    fun aGivenListHasNothingToAskAndIsDone() {
        val vm = reporting()
        vm.albums = albums("x")
        vm.title = "Singles"
        vm.openList()
        val results = mutableListOf<RefreshResult>()

        vm.refresh { results += it }
        prepares.removeAt(0).accept(true)

        assertEquals(listOf(RefreshResult.DONE), results)
        assertEquals(0, calls.size)
    }

    @Test
    fun aPullDuringAPullJoinsItAndEachCallerGetsOneResult() {
        val vm = reporting()
        vm.title = Constants.ALBUM_MOST_PLAYED
        vm.openList()
        calls.single().answer(albums("a"))
        val first = mutableListOf<RefreshResult>()
        val second = mutableListOf<RefreshResult>()

        vm.refresh { first += it }
        vm.refresh { second += it }
        assertEquals(1, prepares.size)
        prepares.removeAt(0).accept(true)
        calls[1].fail()

        assertEquals(listOf(RefreshResult.FAILED), first)
        assertEquals(listOf(RefreshResult.FAILED), second)
    }

    @Test
    fun aPageOpenedWithNoListAtAllIsEmptyAndLoadsNothing() {
        viewModel.title = null
        viewModel.openList()
        observe()

        assertEquals(SectionState.EMPTY, state)
        assertEquals(0, calls.size)
    }
}
