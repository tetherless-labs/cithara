package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.album.AlbumDetail
import com.gesaracino.cithara.library.album.AlbumLibraryRepository
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.repository.AlbumRepository
import com.gesaracino.cithara.repository.ArtistRepository
import com.gesaracino.cithara.repository.FavoriteRepository
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.AlbumInfo
import com.gesaracino.cithara.testutil.FakeAlbumExtrasDao
import com.gesaracino.cithara.testutil.albumExtrasStore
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
 * Pull-to-refresh of the album page: the forced refresh, its outcome, the spinner, and the notes
 * asked again. The library repository and the notes request are scripted: a test ends each call
 * when it wants.
 */
class AlbumPageViewModelTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private class PendingRefresh(val albumId: String, val callback: Consumer<SyncOutcome>) {
        fun end(outcome: SyncOutcome) = callback.accept(outcome)
    }

    private val refreshes = mutableListOf<PendingRefresh>()
    private val library = mock(AlbumLibraryRepository::class.java).also { repo ->
        whenever(repo.albumDetailLiveData(any())).thenAnswer { MutableLiveData<AlbumDetail>() }
        whenever(repo.refreshAlbumForcedAsync(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            refreshes += PendingRefresh(invocation.arguments[0] as String, invocation.arguments[1] as Consumer<SyncOutcome>)
            null
        }
    }

    /** The notes requests made, in order, each with the LiveData the test answers (or leaves silent). */
    private val infoRequests = mutableListOf<Pair<String, MutableLiveData<AlbumInfo>>>()
    private val albums = mock(AlbumRepository::class.java).also { repo ->
        whenever(repo.getAlbumInfo(any(), anyOrNull())).thenAnswer { invocation ->
            MutableLiveData<AlbumInfo>().also { infoRequests += (invocation.arguments[0] as String) to it }
        }
    }

    private val favorites = mock(FavoriteRepository::class.java)

    // Online unless a test says otherwise: the pull goes on at once.
    private val prepare = PullPrepare.Controlled()

    private val viewModel = AlbumPageViewModel(
        mock(Application::class.java), albums, mock(ArtistRepository::class.java),
        favorites, { library },
        { albumExtrasStore(FakeAlbumExtrasDao()) }, MutableLiveData(false), 0L, prepare,
    )

    // Built on first use: a LifecycleRegistry needs the instant executor rule, which starts after construction.
    private val owner: LifecycleOwner by lazy {
        object : LifecycleOwner {
            val registry = LifecycleRegistry(this).also { it.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) }
            override val lifecycle: Lifecycle get() = registry
        }
    }

    private fun showAlbum(id: String) = viewModel.setAlbum(owner, AlbumID3(id = id, name = "Album $id"))

    private fun notes(text: String) = AlbumInfo().apply { notes = text }

    private val network = SyncOutcome.Failed(RemoteError.Network)

    @Test
    fun failedFavoriteSaveRestoresTheAlbumButAnOlderFailureDoesNotUndoANewerTap() {
        showAlbum("a1")
        val album = viewModel.album.value!!
        val callbacks = mutableListOf<Consumer<com.gesaracino.cithara.library.favorites.FavoriteSaveResult>>()
        org.mockito.Mockito.doAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            callbacks += invocation.arguments[4] as Consumer<com.gesaracino.cithara.library.favorites.FavoriteSaveResult>
            null
        }.`when`(favorites).enqueueWithStatus(anyOrNull(), anyOrNull(), anyOrNull(), org.mockito.kotlin.any(), any())
        val method = AlbumPageViewModel::class.java.getDeclaredMethod("setFavoriteOffline", AlbumID3::class.java, Runnable::class.java)
        method.isAccessible = true
        method.invoke(viewModel, album, null)
        org.junit.Assert.assertNotNull(album.starred)
        callbacks[0].accept(com.gesaracino.cithara.library.favorites.FavoriteSaveResult(false, true))
        assertNull(album.starred)
        method.invoke(viewModel, album, null)
        val newer = album.starred
        callbacks[0].accept(com.gesaracino.cithara.library.favorites.FavoriteSaveResult(false, false))
        assertEquals(newer, album.starred)
    }

    // ---- the pull when the server is away (ManualRefresh answers at once)

    @Test
    fun anUnreachablePullEndsAtOnceWithTheOfflineMessageOnceAndAsksNothing() {
        showAlbum("a1")
        prepare.answer = false
        var messages = 0

        viewModel.refresh { messages++ }

        assertEquals(false, viewModel.refreshing.value)
        assertEquals(1, messages)
        assertEquals(emptyList<String>(), refreshes.map { it.albumId })
    }

    @Test
    fun whenTheServerAnswersLaterTheAlbumIsAskedAgainQuietly() {
        showAlbum("a1")
        prepare.answer = false
        var messages = 0
        viewModel.refresh { messages++ }
        val spinner = mutableListOf<Boolean?>()
        viewModel.refreshing.observeForever { spinner += it }

        prepare.backOnline.single().run()
        assertEquals(listOf("a1"), refreshes.map { it.albumId })
        refreshes[0].end(network)

        assertEquals(listOf<Boolean?>(false), spinner)
        assertEquals(1, messages)
    }

    @Test
    fun theQuietRefreshDoesNothingAfterTheModelIsClearedOrThePageMoved() {
        showAlbum("a1")
        prepare.answer = false
        viewModel.refresh(null)
        viewModel.refresh(null)
        showAlbum("a2")
        prepare.backOnline[0].run()
        assertEquals(emptyList<String>(), refreshes.map { it.albumId })

        viewModel.refresh(null)
        viewModel.onCleared()
        prepare.backOnline[2].run()
        assertEquals(emptyList<String>(), refreshes.map { it.albumId })
    }

    @Test
    fun anOnlinePullAnswerAfterThePageMovedTouchesNothing() {
        showAlbum("a1")
        prepare.answer = null
        var messages = 0
        viewModel.refresh { messages++ }
        showAlbum("a2")

        prepare.ready.single().accept(true)

        assertEquals(emptyList<String>(), refreshes.map { it.albumId })
        assertEquals(0, messages)
    }

    // ---- the refresh and the spinner

    @Test
    fun aRefreshAsksTheServerForTheShownAlbumWithTheForcedBridge() {
        showAlbum("a1")

        viewModel.refresh(null)

        assertEquals(listOf("a1"), refreshes.map { it.albumId })
    }

    @Test
    fun theSpinnerIsOnFromTheStartOfARefreshUntilItsOutcome() {
        showAlbum("a1")
        val seen = mutableListOf<Boolean?>()
        viewModel.refreshing.observeForever { seen += it }
        assertEquals(listOf<Boolean?>(false), seen)

        viewModel.refresh(null)
        assertEquals(true, viewModel.refreshing.value)

        refreshes[0].end(SyncOutcome.Success)
        assertEquals(listOf<Boolean?>(false, true, false), seen)
    }

    @Test
    fun aSuccessfulRefreshSaysNothing() {
        showAlbum("a1")
        var failures = 0

        viewModel.refresh { failures++ }
        refreshes[0].end(SyncOutcome.Success)

        assertEquals(0, failures)
        assertEquals(false, viewModel.refreshing.value)
    }

    @Test
    fun aFailedRefreshCallsOnFailedOnceAfterTheSpinnerWentOff() {
        showAlbum("a1")
        var failures = 0
        var spinnerInOnFailed: Boolean? = null

        viewModel.refresh { failures++; spinnerInOnFailed = viewModel.refreshing.value }
        refreshes[0].end(network)

        assertEquals(1, failures)
        assertEquals(false, spinnerInOnFailed)
    }

    @Test
    fun aSubsonicErrorOtherThanNotFoundIsAFailure() {
        showAlbum("a1")
        var failures = 0

        viewModel.refresh { failures++ }
        refreshes[0].end(SyncOutcome.Failed(RemoteError.Subsonic(40)))

        assertEquals(1, failures)
    }

    @Test
    fun anAlbumTheServerSaysIsGoneIsNotAFailureToAnnounce() {
        showAlbum("a1")
        var failures = 0

        viewModel.refresh { failures++ }
        refreshes[0].end(SyncOutcome.Failed(RemoteError.Subsonic(70)))

        // The repository flagged the album as removed and the page closes itself on TracksState.REMOVED.
        assertEquals(0, failures)
        assertEquals(false, viewModel.refreshing.value)
    }

    @Test
    fun aSkippedRefreshIsNeverAFailureButEndsTheSpinner() {
        showAlbum("a1")
        var failures = 0

        for (reason in listOf("network-only", "no-session", "no-server", "cancelled")) {
            viewModel.refresh { failures++ }
            assertEquals(true, viewModel.refreshing.value)
            refreshes.last().end(SyncOutcome.Skipped(reason))
            assertEquals("the spinner stays on after Skipped($reason)", false, viewModel.refreshing.value)
        }

        assertEquals(0, failures)
    }

    @Test
    fun aRefreshWithoutOnFailedIsFine() {
        showAlbum("a1")

        viewModel.refresh(null)
        refreshes[0].end(network)

        assertEquals(false, viewModel.refreshing.value)
    }

    @Test
    fun aSecondRefreshWhileOneRunsStartsNothing() {
        showAlbum("a1")
        var failures = 0

        viewModel.refresh { failures++ }
        viewModel.refresh { failures++ }

        assertEquals(1, refreshes.size)
        refreshes[0].end(network)
        // Only the refresh that ran reports.
        assertEquals(1, failures)
    }

    @Test
    fun aRefreshCanStartAgainOnceTheLastOneEnded() {
        showAlbum("a1")
        viewModel.refresh(null)
        refreshes[0].end(network)

        viewModel.refresh(null)

        assertEquals(2, refreshes.size)
        assertEquals(true, viewModel.refreshing.value)
    }

    @Test
    fun aRefreshBeforeAnAlbumIsShownDoesNothing() {
        viewModel.refresh(null)

        assertEquals(emptyList<PendingRefresh>(), refreshes)
        assertEquals(false, viewModel.refreshing.value)
    }

    @Test
    fun aBridgeThatAnswersAtOnceStillEndsTheSpinner() {
        showAlbum("a1")
        whenever(library.refreshAlbumForcedAsync(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            (invocation.arguments[1] as Consumer<SyncOutcome>).accept(network)
            null
        }
        var failures = 0

        viewModel.refresh { failures++ }

        assertEquals(false, viewModel.refreshing.value)
        assertEquals(1, failures)
    }

    // ---- the page moved on

    @Test
    fun aRefreshThatEndsAfterTheNextAlbumWasShownDoesNothing() {
        showAlbum("a1")
        var failures = 0
        viewModel.refresh { failures++ }

        showAlbum("a2")
        assertEquals("the new page starts without a spinner", false, viewModel.refreshing.value)
        refreshes[0].end(network)

        assertEquals("no message for the page that is gone", 0, failures)
        assertEquals(false, viewModel.refreshing.value)
    }

    @Test
    fun aRefreshOfThePreviousAlbumDoesNotEndTheSpinnerOfTheNewOne() {
        showAlbum("a1")
        viewModel.refresh(null)
        showAlbum("a2")
        viewModel.refresh(null)
        assertEquals(listOf("a1", "a2"), refreshes.map { it.albumId })

        refreshes[0].end(SyncOutcome.Success)
        assertEquals("the second album's refresh is still running", true, viewModel.refreshing.value)

        refreshes[1].end(SyncOutcome.Success)
        assertEquals(false, viewModel.refreshing.value)
    }

    @Test
    fun theSameAlbumInANewViewIsANewPageToo() {
        showAlbum("a1")
        var failures = 0
        viewModel.refresh { failures++ }

        showAlbum("a1") // the fragment's view was created again
        refreshes[0].end(network)

        assertEquals(0, failures)
        assertEquals(false, viewModel.refreshing.value)
    }

    // ---- the notes

    @Test
    fun aRefreshAsksTheNotesAgainAndTheNewOnesReplaceTheOldOnes() {
        showAlbum("a1")
        val shown = viewModel.albumInfo
        infoRequests[0].second.value = notes("old")
        val seen = mutableListOf<String?>()
        shown.observeForever { seen += it.notes }

        viewModel.refresh(null)
        assertEquals(listOf("a1", "a1"), infoRequests.map { it.first })
        infoRequests[1].second.value = notes("new")

        // The LiveData the page observes got the new notes: it needs no new observer.
        assertEquals(listOf<String?>("old", "new"), seen)
    }

    @Test
    fun aFailedReloadOfTheNotesKeepsTheNotesThatAreShown() {
        showAlbum("a1")
        val shown = viewModel.albumInfo
        infoRequests[0].second.value = notes("old")

        viewModel.refresh(null)
        // The request failed: the repository posts nothing.

        assertEquals("old", shown.value!!.notes)
    }

    @Test
    fun theNotesDoNotHoldTheSpinner() {
        showAlbum("a1")
        viewModel.albumInfo

        viewModel.refresh(null)
        refreshes[0].end(SyncOutcome.Success)

        // The notes request never answered: the spinner follows the album refresh only.
        assertEquals(false, viewModel.refreshing.value)
    }

    @Test
    fun aFailedNotesReloadSaysNothing() {
        showAlbum("a1")
        viewModel.albumInfo
        var failures = 0

        viewModel.refresh { failures++ }
        refreshes[0].end(SyncOutcome.Success)

        assertEquals(0, failures)
    }

    @Test
    fun notesThatArriveAfterTheNextAlbumWasShownAreDropped() {
        showAlbum("a1")
        viewModel.albumInfo
        viewModel.refresh(null)

        showAlbum("a2")
        val next = viewModel.albumInfo
        infoRequests[1].second.value = notes("of the first album")

        assertNull(next.value)
    }

    @Test
    fun aRefreshDoesNotAskTheNotesWhenThePageNeverAskedForThem() {
        showAlbum("a1")

        viewModel.refresh(null)

        assertEquals(emptyList<Any>(), infoRequests)
    }
}
