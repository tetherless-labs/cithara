package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.album.AlbumLibraryRepository
import com.gesaracino.cithara.repository.AlbumRepository
import com.gesaracino.cithara.repository.ArtistRepository
import com.gesaracino.cithara.repository.FavoriteRepository
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.AlbumInfo
import com.gesaracino.cithara.testutil.FakeAlbumExtrasDao
import com.gesaracino.cithara.testutil.albumExtrasStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.whenever
import java.util.function.Consumer

/**
 * The album page with the saved copy of its notes (AOS-3): the saved notes shown at once, the answer
 * that replaces them and is saved, a failure that keeps them, a copy that arrives after the answer or
 * for another album or server, the kill switch, and the reload when the app is back online (only
 * after a failure). The server's call is scripted, the saved rows are in a fake DAO whose reads a
 * test can hold back. Runs under Robolectric: notes with text are read as HTML.
 */
@RunWith(AndroidJUnit4::class)
class AlbumPageSavedNotesTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val dao = FakeAlbumExtrasDao()
    private var activeServer: String? = "srv-a"
    private val offline = MutableLiveData(false)

    // The requests of the page, in order, with the LiveData the test answers (or leaves silent) and the report of each.
    private val requests = mutableListOf<Pair<String, MutableLiveData<AlbumInfo>>>()
    private val outcomes = mutableListOf<Consumer<Boolean>?>()

    private val albums = mock(AlbumRepository::class.java).also { repo ->
        whenever(repo.getAlbumInfo(any(), anyOrNull())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            outcomes += invocation.arguments[1] as Consumer<Boolean>?
            MutableLiveData<AlbumInfo>().also { requests += (invocation.arguments[0] as String) to it }
        }
    }

    private val library = mock(AlbumLibraryRepository::class.java).also { repo ->
        whenever(repo.albumDetailLiveData(any())).thenAnswer { MutableLiveData<com.gesaracino.cithara.library.album.AlbumDetail>() }
        whenever(repo.refreshAlbumForcedAsync(any(), any())).thenAnswer { null }
    }

    private fun newViewModel(enabled: Boolean = true, reconnectsAtStart: Long = 0L) = AlbumPageViewModel(
        mock(Application::class.java), albums, mock(ArtistRepository::class.java), mock(FavoriteRepository::class.java),
        { library }, { albumExtrasStore(dao, activeServer = { activeServer }, enabled = enabled) }, offline, reconnectsAtStart, pullEnvironment(),
    )

    private val viewModel = newViewModel()

    private val owner: LifecycleOwner by lazy {
        object : LifecycleOwner {
            val registry = LifecycleRegistry(this).also { it.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) }
            override val lifecycle: Lifecycle get() = registry
        }
    }

    // ---- scripting

    private class Page(val info: LiveData<AlbumInfo>) {
        /** The notes the page was given, in order (null for a value with none). */
        val notes = mutableListOf<String?>()
    }

    /** The page shows the album and asks for its notes, as the fragment does. */
    private fun open(id: String, vm: AlbumPageViewModel = viewModel): Page {
        vm.setAlbum(owner, AlbumID3(id = id, name = "Album $id"))
        val info = vm.albumInfo
        return Page(info).also { page -> info.observeForever { page.notes += it?.notes } }
    }

    private fun info(notes: String?, lastFm: String? = null) = AlbumInfo().apply { this.notes = notes; lastFmUrl = lastFm }

    /** What an earlier visit saved for [albumId] on [serverId]. */
    private fun saved(albumId: String, info: AlbumInfo, serverId: String = "srv-a") {
        runBlocking { albumExtrasStore(dao).saveInfo(serverId, albumId, info) }
    }

    private fun answer(request: Int, answer: AlbumInfo) {
        requests[request].second.value = answer
        outcomes[request]?.accept(false)
    }

    private fun fail(request: Int) = outcomes[request]?.accept(true)

    private fun savedInfo(albumId: String, serverId: String = "srv-a") =
        runBlocking { albumExtrasStore(dao).readInfo(serverId, albumId) }

    @Test
    fun serverChangesCoalesceWhileNotesAreLoadingAndDiscardOldAnswer() {
        val page = open("a1")
        viewModel.onServerChanges("srv-a", mapOf("srv-a" to 1L))
        viewModel.onServerChanges("srv-a", mapOf("srv-a" to 2L))
        viewModel.onServerChanges("srv-a", mapOf("srv-a" to 3L))
        assertEquals(1, requests.size)
        answer(0, info("stale"))
        assertNull(page.info.value)
        assertEquals(2, requests.size)
        answer(1, info("fresh"))
        assertEquals("fresh", page.info.value!!.notes)
        viewModel.onServerChanges("srv-a", mapOf("srv-a" to 3L))
        viewModel.onServerChanges("srv-b", mapOf("srv-b" to 8L))
        assertEquals(2, requests.size)
    }

    @Test
    fun counterAdvanceBeforeFragmentEventRejectsOldNotes() {
        val counter = com.gesaracino.cithara.library.LibraryGraph.serverChangeCounter
        viewModel.onServerChanges("srv-a", counter.counts.value)
        val page = open("epoch-album")
        counter.changed("srv-a")
        answer(0, info("stale"))
        assertNull(page.info.value)
        assertNull(dao.row("srv-a", "epoch-album"))
        viewModel.onServerChanges("srv-a", counter.counts.value)
        answer(1, info("fresh"))
        assertEquals("fresh", page.info.value!!.notes)
    }

    // ---- the saved notes are shown at once

    @Test
    fun theSavedNotesAreShownAtOnceAndTheRequestIsStillSent() {
        saved("a1", info("Saved notes", "https://last.fm.test/a1"))

        val page = open("a1")

        assertEquals("Saved notes", page.info.value!!.notes)
        assertEquals("https://last.fm.test/a1", page.info.value!!.lastFmUrl)
        assertEquals("the server is asked as before", listOf("a1"), requests.map { it.first })
    }

    @Test
    fun withNothingSavedThePageHasNoNotesUntilTheAnswer() {
        val page = open("a1")

        assertNull(page.info.value)
        assertEquals(listOf<String?>(null), page.notes)
    }

    // ---- the answer and the failure

    @Test
    fun anAnswerReplacesTheSavedNotesAndIsSaved() {
        saved("a1", info("Old notes"))
        val page = open("a1")

        answer(0, info("New notes", "https://last.fm.test/new"))

        assertEquals(listOf<String?>("Old notes", "New notes"), page.notes.filterNotNull())
        assertEquals("New notes", page.info.value!!.notes)
        // The next visit starts from the new answer.
        assertEquals("New notes", savedInfo("a1")!!.notes)
        assertEquals("https://last.fm.test/new", savedInfo("a1")!!.lastFmUrl)
    }

    @Test
    fun anAnswerIsSavedWhenNothingWasSavedBefore() {
        val page = open("a1")

        answer(0, info("Notes"))

        assertEquals("Notes", page.info.value!!.notes)
        assertEquals("Notes", savedInfo("a1")!!.notes)
    }

    @Test
    fun anAnswerWithNoNotesReplacesTheSavedNotesAndIsSavedAsNothing() {
        saved("a1", info("Old notes"))
        val page = open("a1")

        answer(0, AlbumInfo())

        assertFalse("the page shows no notes now", AlbumPageViewModel.hasNotes(page.info.value))
        assertNotNull("saved as nothing, not removed", savedInfo("a1"))
        assertNull(savedInfo("a1")!!.notes)
    }

    @Test
    fun aFailedCallKeepsTheSavedNotesAndSavesNothing() {
        saved("a1", info("Saved notes"))
        val before = dao.row("srv-a", "a1")
        val writesBefore = dao.writes
        val page = open("a1")

        fail(0)

        assertEquals("Saved notes", page.info.value!!.notes)
        assertEquals(before, dao.row("srv-a", "a1"))
        assertEquals(writesBefore, dao.writes)
    }

    @Test
    fun aFailedCallWithNothingSavedLeavesThePageWithNoNotes() {
        val page = open("a1")

        fail(0)

        assertNull(page.info.value)
        assertNull(dao.row("srv-a", "a1"))
    }

    @Test
    fun theNotesAreShownWhenTheyAreNotBlankOnly() {
        assertFalse(AlbumPageViewModel.hasNotes(null))
        assertFalse(AlbumPageViewModel.hasNotes(AlbumInfo()))
        assertFalse(AlbumPageViewModel.hasNotes(info("")))
        assertFalse(AlbumPageViewModel.hasNotes(info("   \n ")))
        assertTrue(AlbumPageViewModel.hasNotes(info("A debut")))
    }

    // ---- order: the saved copy never goes over a newer answer

    @Test
    fun aSavedCopyThatArrivesAfterTheAnswerIsDropped() {
        saved("a1", info("Saved notes"))
        dao.holdReads()
        val page = open("a1")
        assertNull("the saved copy has not arrived", page.info.value)

        answer(0, info("Answer notes"))
        dao.releaseReads()

        assertEquals(listOf<String?>("Answer notes"), page.notes.filterNotNull())
        assertEquals("Answer notes", page.info.value!!.notes)
    }

    @Test
    fun aSavedCopyThatArrivesAfterAnAnswerWithNoNotesIsDropped() {
        saved("a1", info("Saved notes"))
        dao.holdReads()
        val page = open("a1")

        answer(0, AlbumInfo())
        dao.releaseReads()

        assertFalse(AlbumPageViewModel.hasNotes(page.info.value))
    }

    @Test
    fun aSavedCopyThatArrivesAfterAFailureIsStillShown() {
        saved("a1", info("Saved notes"))
        dao.holdReads()
        val page = open("a1")

        fail(0)
        dao.releaseReads()

        assertEquals("Saved notes", page.info.value!!.notes)
    }

    @Test
    fun aSavedCopyOfTheAlbumBeforeIsNeverShownOnTheNextAlbum() {
        saved("a1", info("Notes of a1"))
        dao.holdReads()
        val first = open("a1")
        val second = open("b1") // the page moved on before the read ended

        dao.releaseReads()

        assertNull("the page of a1 is gone", first.info.value)
        assertNull(second.info.value)
    }

    @Test
    fun theNextAlbumShowsItsOwnSavedNotesNotTheOnesBefore() {
        saved("a1", info("Notes of a1"))
        saved("b1", info("Notes of b1"))
        dao.holdReads()
        open("a1")
        val second = open("b1")

        dao.releaseReads()

        assertEquals("Notes of b1", second.info.value!!.notes)
    }

    @Test
    fun theSameAlbumInANewViewDropsTheReadOfTheOldView() {
        saved("a1", info("Saved notes"))
        dao.holdReads()
        val old = open("a1")
        val fresh = open("a1") // the fragment's view was created again

        dao.releaseReads()

        assertNull(old.info.value)
        assertEquals("Saved notes", fresh.info.value!!.notes)
    }

    @Test
    fun savedNotesOfAnotherServerAreNeverShown() {
        saved("a1", info("Notes on B"), serverId = "srv-b")

        val page = open("a1")

        assertNull(page.info.value)
    }

    @Test
    fun aSavedCopyThatArrivesAfterTheActiveServerChangedIsNotShown() {
        saved("a1", info("Saved notes"))
        dao.holdReads()
        val page = open("a1")

        activeServer = "srv-b"
        dao.releaseReads()

        assertNull(page.info.value)
    }

    // ---- no active server and the answer saved under the server it was asked for

    @Test
    fun withoutAnActiveServerNothingIsReadOrSaved() {
        saved("a1", info("Saved notes"))
        activeServer = null
        val readsBefore = dao.reads
        val page = open("a1")

        answer(0, info("Answer"))

        assertEquals(readsBefore, dao.reads)
        assertEquals("Answer", page.info.value!!.notes)
        assertEquals("Saved notes", savedInfo("a1")!!.notes)
    }

    @Test
    fun anAnswerThatArrivesAfterTheActiveServerChangedIsNotShownOrSaved() {
        saved("a1", info("Saved notes"))
        val page = open("a1")

        activeServer = "srv-b" // the user switched while the request was out
        answer(0, info("Answer for A"))

        assertEquals("Saved notes", savedInfo("a1")!!.notes)
        assertNull("nothing was saved under the new server", dao.row("srv-b", "a1"))
        assertEquals("the page keeps its saved copy", "Saved notes", page.info.value!!.notes)
    }

    @Test
    fun anAnswerForAnAlbumThePageLeftIsStillSavedForThatAlbum() {
        val first = open("a1")
        open("b1")

        answer(0, info("Notes of a1")) // the request of a1 ends after the page moved to b1

        assertNull("the page of a1 is gone", first.info.value)
        assertEquals("Notes of a1", savedInfo("a1")!!.notes)
        assertNull(dao.row("srv-a", "b1"))
    }

    // ---- the kill switch

    @Test
    fun withTheKillSwitchOffNothingIsReadOrSavedAndTheServerAnswersAsBefore() {
        saved("a1", info("Saved notes"))
        val before = dao.row("srv-a", "a1")
        val readsBefore = dao.reads
        val writesBefore = dao.writes

        val page = open("a1", newViewModel(enabled = false))

        assertNull("the saved copy is not shown", page.info.value)
        answer(0, info("Answer"))

        assertEquals("Answer", page.info.value!!.notes)
        assertEquals(readsBefore, dao.reads)
        assertEquals(writesBefore, dao.writes)
        assertEquals(before, dao.row("srv-a", "a1"))
    }

    // ---- pull-to-refresh

    @Test
    fun aPullToRefreshAnswerReplacesTheNotesAndIsSaved() {
        val page = open("a1")
        answer(0, info("First"))

        viewModel.pull.refresh(null)
        assertEquals("the page's request, then the reload", 2, requests.size)
        answer(1, info("Refreshed"))

        assertEquals("Refreshed", page.info.value!!.notes)
        assertEquals("Refreshed", savedInfo("a1")!!.notes)
    }

    @Test
    fun aPullToRefreshThatFailsKeepsTheSavedNotesOnScreenAndInTheTable() {
        saved("a1", info("Saved notes"))
        val page = open("a1")

        viewModel.pull.refresh(null)
        fail(1)

        assertEquals("Saved notes", page.info.value!!.notes)
        assertEquals("Saved notes", savedInfo("a1")!!.notes)
    }

    // ---- coming back online

    @Test
    fun whenTheAppIsBackOnlineNotesThatFailedAreAskedAgainAndSaved() {
        saved("a1", info("Saved notes"))
        offline.value = true
        val page = open("a1")
        fail(0)

        offline.value = false
        viewModel.onReconnects(1)
        assertEquals("the failed load is made again", 2, requests.size)
        assertEquals(listOf("a1", "a1"), requests.map { it.first })
        answer(1, info("Back online"))

        assertEquals("Back online", page.info.value!!.notes)
        assertEquals("Back online", savedInfo("a1")!!.notes)
    }

    @Test
    fun whenTheAppIsBackOnlineNotesThatLoadedAreLeftAlone() {
        open("a1")
        answer(0, info("Notes"))

        viewModel.onReconnects(1)

        assertEquals(1, requests.size)
    }

    @Test
    fun whenTheAppIsBackOnlineNotesStillLoadingAreLeftAlone() {
        open("a1")

        viewModel.onReconnects(1)

        assertEquals("the first request has not ended: no second one", 1, requests.size)
    }

    @Test
    fun aReconnectIsReloadedOnceAndAFailureCountsAgain() {
        open("a1")
        fail(0)

        viewModel.onReconnects(1)
        viewModel.onReconnects(1)
        assertEquals("the same count again is nothing", 2, requests.size)

        fail(1)
        viewModel.onReconnects(2)
        assertEquals("a new reconnect after another failure", 3, requests.size)
    }

    @Test
    fun aReconnectBeforeTheViewModelWasCreatedIsNotAReload() {
        val vm = newViewModel(reconnectsAtStart = 5)
        open("a1", vm)
        fail(0)

        vm.onReconnects(5)

        assertEquals(1, requests.size)
    }

    @Test
    fun aReconnectBeforeAnyAlbumIsShownDoesNothing() {
        viewModel.onReconnects(1)

        assertEquals(emptyList<Any>(), requests)
    }

    @Test
    fun aReconnectOfAnAlbumThePageLeftDoesNotReloadItsNotes() {
        open("a1")
        fail(0)
        open("b1") // the page moved on; b1's own request is the second

        viewModel.onReconnects(1)

        // b1's request has not failed, so nothing is asked again, and a1's failure is not carried over.
        assertEquals(listOf("a1", "b1"), requests.map { it.first })
    }
}
