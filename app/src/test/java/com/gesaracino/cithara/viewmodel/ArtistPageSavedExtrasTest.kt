package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.artist.ArtistLibraryRepository
import com.gesaracino.cithara.repository.AlbumRepository
import com.gesaracino.cithara.repository.ArtistRepository
import com.gesaracino.cithara.repository.FavoriteRepository
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.ArtistInfo2
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.SimilarArtistID3
import com.gesaracino.cithara.testutil.FakeArtistExtrasDao
import com.gesaracino.cithara.testutil.artistExtrasStore
import com.gesaracino.cithara.ui.section.SectionState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever
import java.util.function.Consumer

/**
 * The artist page with the saved copy of its Top songs, More like this and About (AOS-2): the saved
 * parts shown at once, the answer that replaces them and is saved, a failure that keeps them, a copy
 * that arrives after the answer or for another artist or server, the kill switch, and the sections'
 * states with a saved copy. The server's calls are scripted, the saved rows are in a fake DAO whose
 * reads a test can hold back. Runs under Robolectric: a biography with text is read as HTML.
 */
@RunWith(AndroidJUnit4::class)
class ArtistPageSavedExtrasTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val dao = FakeArtistExtrasDao()
    private var activeServer: String? = "srv-a"
    private val offline = MutableLiveData(false)

    // The requests of the page, in order, with the LiveData the test answers (or leaves silent).
    private val infoRequests = mutableListOf<Pair<String, MutableLiveData<ArtistInfo2>>>()
    private val infoOutcomes = mutableListOf<Consumer<Boolean>?>()
    private val topSongsRequests = mutableListOf<Pair<String, MutableLiveData<List<Child>>>>()
    private val topSongsOutcomes = mutableListOf<Consumer<Boolean>?>()

    private val artists = mock(ArtistRepository::class.java).also { repo ->
        whenever(repo.getArtistFullInfo(any(), anyOrNull())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            infoOutcomes += invocation.arguments[1] as Consumer<Boolean>?
            MutableLiveData<ArtistInfo2>(null).also { infoRequests += (invocation.arguments[0] as String) to it }
        }
        whenever(repo.getTopSongs(anyOrNull(), any(), eq(20), anyOrNull())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            topSongsOutcomes += invocation.arguments[3] as Consumer<Boolean>?
            MutableLiveData<List<Child>>().also { topSongsRequests += (invocation.arguments[0] as String) to it }
        }
    }

    private val library = mock(ArtistLibraryRepository::class.java).also { repo ->
        whenever(repo.refreshArtistForcedAsync(any(), any())).thenAnswer { null }
    }

    private fun newViewModel(enabled: Boolean = true) = ArtistPageViewModel(
        ApplicationProvider.getApplicationContext<Application>(), mock(AlbumRepository::class.java), artists,
        mock(FavoriteRepository::class.java), { library },
        { artistExtrasStore(dao, activeServer = { activeServer }, enabled = enabled) }, offline, 0L, pullEnvironment(),
    )

    private val viewModel = newViewModel()

    @Test
    fun serverChangeReloadsBothInitializedExtrasAfterTheirOutstandingRequests() {
        val page = open("a1")
        viewModel.onServerChanges("srv-a", mapOf("srv-a" to 1L))
        viewModel.onServerChanges("srv-a", mapOf("srv-a" to 2L))
        viewModel.onServerChanges("srv-a", mapOf("srv-a" to 3L))
        infoRequests[0].second.value = info("stale")
        infoOutcomes[0]?.accept(false)
        topSongsRequests[0].second.value = listOf(song("stale"))
        topSongsOutcomes[0]?.accept(false)
        assertNull(page.info.value)
        assertNull(page.songs.value)
        assertEquals(2, infoRequests.size)
        assertEquals(2, topSongsRequests.size)
        infoRequests[1].second.value = info("fresh")
        infoOutcomes[1]?.accept(false)
        topSongsRequests[1].second.value = listOf(song("fresh"))
        topSongsOutcomes[1]?.accept(false)
        assertEquals("fresh", page.info.value!!.biography)
        assertEquals(listOf("fresh"), page.songs.value!!.map(Child::id))
    }

    // ---- scripting

    private class Page(val info: LiveData<ArtistInfo2>, val songs: LiveData<List<Child>>) {
        val top = mutableListOf<SectionState>()
        val similar = mutableListOf<SectionState>()
        val bio = mutableListOf<SectionState>()
        val bios = mutableListOf<String?>()
        val songIds = mutableListOf<List<String>?>()
    }

    /** The page asks for its extras and observes what it shows: the two LiveData and the three states. */
    private fun open(id: String, vm: ArtistPageViewModel = viewModel): Page {
        vm.setArtist(ArtistID3(id = id, name = "Artist $id"))
        val songs = vm.artistTopSongList
        val info = vm.getArtistInfo(id)
        return Page(info, songs).also { page ->
            info.observeForever { page.bios += it?.biography }
            songs.observeForever { page.songIds += it?.map(Child::id) }
            vm.topSongsState.observeForever { page.top += it }
            vm.similarArtistsState.observeForever { page.similar += it }
            vm.biographyState.observeForever { page.bio += it }
        }
    }

    private fun song(id: String) = Child(id)

    private fun info(bio: String?, vararg similar: String) = ArtistInfo2().apply {
        biography = bio
        similarArtists = similar.map { name -> SimilarArtistID3().apply { id = "id-$name"; this.name = name } }
    }

    /** What an earlier visit saved for [artistId] on [serverId]: each part is saved only when given. */
    private fun saved(artistId: String, info: ArtistInfo2? = null, songs: List<Child>? = null, serverId: String = "srv-a") {
        val store = artistExtrasStore(dao)
        runBlocking {
            if (info != null) store.saveInfo(serverId, artistId, info)
            if (songs != null) store.saveTopSongs(serverId, artistId, songs)
        }
    }

    private fun answerInfo(request: Int, answer: ArtistInfo2) {
        infoRequests[request].second.value = answer
        infoOutcomes[request]?.accept(false)
    }

    private fun answerTopSongs(request: Int, songs: List<Child>) {
        topSongsRequests[request].second.value = songs
        topSongsOutcomes[request]?.accept(false)
    }

    private fun failInfo(request: Int) = infoOutcomes[request]?.accept(true)

    private fun failTopSongs(request: Int) = topSongsOutcomes[request]?.accept(true)

    /** The saved info read back through a store, so a test checks what a later visit would show. */
    private fun savedInfo(artistId: String, serverId: String = "srv-a") =
        runBlocking { artistExtrasStore(dao).readInfo(serverId, artistId) }

    private fun savedSongs(artistId: String, serverId: String = "srv-a") =
        runBlocking { artistExtrasStore(dao).readTopSongs(serverId, artistId) }

    // ---- the saved copy is shown at once

    @Test
    fun theSavedPartsAreShownAtOnceAndTheRequestsAreStillSent() {
        saved("r1", info("Saved bio", "Alike"), listOf(song("s1"), song("s2")))

        val page = open("r1")

        assertEquals("Saved bio", page.info.value!!.biography)
        assertEquals(listOf("Alike"), page.info.value!!.similarArtists!!.map { it.name })
        assertEquals(listOf("s1", "s2"), page.songs.value!!.map { it.id })
        assertEquals("the server is asked as before", listOf("r1"), infoRequests.map { it.first })
        assertEquals(listOf("r1"), topSongsRequests.map { it.first })
        // Online and the load not finished: the saved content, with no notice.
        assertEquals(SectionState.DATA, page.top.last())
        assertEquals(SectionState.DATA, page.similar.last())
        assertEquals(SectionState.DATA, page.bio.last())
    }

    @Test
    fun aPartThatIsNotSavedStaysLoadingWhileTheOtherIsShown() {
        saved("r1", songs = listOf(song("s1")))

        val page = open("r1")

        assertEquals(SectionState.DATA, page.top.last())
        assertNull(page.info.value)
        assertEquals(SectionState.LOADING, page.similar.last())
        assertEquals(SectionState.LOADING, page.bio.last())
    }

    // ---- offline: the section rule with a saved copy

    @Test
    fun offlineWithSavedPartsIsDataWithNoNotice() {
        saved("r1", info("Saved bio", "Alike"), listOf(song("s1")))
        offline.value = true

        val page = open("r1")
        failInfo(0)
        failTopSongs(0) // the requests of an offline app fail

        assertEquals(SectionState.DATA, page.top.last())
        assertEquals(SectionState.DATA, page.similar.last())
        assertEquals(SectionState.DATA, page.bio.last())
        assertFalse(SectionState.DATA_WITH_NOTICE in page.top + page.similar + page.bio)
        assertEquals("Saved bio", page.info.value!!.biography)
    }

    @Test
    fun offlineWithNothingSavedIsUnavailableOffline() {
        offline.value = true

        val page = open("r1")
        failInfo(0)
        failTopSongs(0)

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, page.top.last())
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, page.similar.last())
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, page.bio.last())
    }

    @Test
    fun offlineWithASavedEmptyAnswerIsUnavailableOfflineToo() {
        // The server once answered "nothing": there is nothing to show offline either.
        saved("r1", ArtistInfo2(), emptyList())
        offline.value = true

        val page = open("r1")
        failInfo(0)
        failTopSongs(0)

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, page.top.last())
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, page.similar.last())
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, page.bio.last())
    }

    @Test
    fun offlineWithOnlyOnePartSavedShowsThatPartAndOfflineForTheOthers() {
        saved("r1", info("Saved bio"))
        offline.value = true

        val page = open("r1")

        assertEquals(SectionState.DATA, page.bio.last())
        assertEquals("a saved info without similar artists has none to show", SectionState.UNAVAILABLE_OFFLINE, page.similar.last())
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, page.top.last())
    }

    @Test
    fun goingOfflineWhileTheSavedCopyIsShownKeepsIt() {
        saved("r1", info("Saved bio", "Alike"), listOf(song("s1")))
        val page = open("r1")

        offline.value = true

        assertEquals(SectionState.DATA, page.top.last())
        assertEquals(SectionState.DATA, page.similar.last())
        assertEquals(SectionState.DATA, page.bio.last())
    }

    // ---- online: the answer and the failure

    @Test
    fun onlineWithASavedPartAndAFailureIsDataWithNoticeOverTheSavedContent() {
        saved("r1", info("Saved bio", "Alike"), listOf(song("s1")))
        val page = open("r1")

        failInfo(0)
        failTopSongs(0)

        assertEquals(SectionState.DATA_WITH_NOTICE, page.top.last())
        assertEquals(SectionState.DATA_WITH_NOTICE, page.similar.last())
        assertEquals(SectionState.DATA_WITH_NOTICE, page.bio.last())
        assertEquals("the failure keeps what is shown", "Saved bio", page.info.value!!.biography)
        assertEquals(listOf("s1"), page.songs.value!!.map { it.id })
    }

    @Test
    fun onlineWithNothingSavedAndAFailureIsNoticeOnly() {
        val page = open("r1")

        failInfo(0)
        failTopSongs(0)

        assertEquals(SectionState.NOTICE_ONLY, page.top.last())
        assertEquals(SectionState.NOTICE_ONLY, page.similar.last())
        assertEquals(SectionState.NOTICE_ONLY, page.bio.last())
    }

    @Test
    fun aFailedCallSavesNothingAndChangesNothing() {
        saved("r1", info("Saved bio", "Alike"), listOf(song("s1")))
        val before = dao.row("srv-a", "r1")
        val writesBefore = dao.writes
        open("r1")

        failInfo(0)
        failTopSongs(0)

        assertEquals(before, dao.row("srv-a", "r1"))
        assertEquals(writesBefore, dao.writes)
    }

    @Test
    fun anAnswerReplacesTheSavedCopyAndIsSaved() {
        saved("r1", info("Old bio", "Old alike"), listOf(song("old")))
        val page = open("r1")

        answerInfo(0, info("New bio", "New alike"))
        answerTopSongs(0, listOf(song("n1"), song("n2")))

        assertEquals("New bio", page.info.value!!.biography)
        assertEquals(listOf("New alike"), page.info.value!!.similarArtists!!.map { it.name })
        assertEquals(listOf("n1", "n2"), page.songs.value!!.map { it.id })
        assertEquals(SectionState.DATA, page.top.last())
        assertEquals(SectionState.DATA, page.bio.last())
        // The next visit starts from the new answer.
        assertEquals("New bio", savedInfo("r1")!!.biography)
        assertEquals(listOf("New alike"), savedInfo("r1")!!.similarArtists!!.map { it.name })
        assertEquals(listOf("n1", "n2"), savedSongs("r1")!!.map { it.id })
    }

    @Test
    fun anAnswerWithNothingReplacesTheSavedCopyAndIsSavedAsNothing() {
        saved("r1", info("Old bio", "Old alike"), listOf(song("old")))
        val page = open("r1")

        answerInfo(0, ArtistInfo2())
        answerTopSongs(0, emptyList())

        assertEquals(SectionState.EMPTY, page.top.last())
        assertEquals(SectionState.EMPTY, page.similar.last())
        assertEquals(SectionState.EMPTY, page.bio.last())
        assertNotNull("saved as nothing, not removed", savedInfo("r1"))
        assertNull(savedInfo("r1")!!.biography)
        assertEquals(emptyList<Child>(), savedSongs("r1"))
    }

    @Test
    fun anAnswerIsSavedWhenNothingWasSavedBefore() {
        val page = open("r1")

        answerTopSongs(0, listOf(song("s1")))

        assertEquals(listOf("s1"), savedSongs("r1")!!.map { it.id })
        assertNull("the info was not answered yet", savedInfo("r1"))
        answerInfo(0, info("Bio"))
        assertEquals("Bio", savedInfo("r1")!!.biography)
        assertEquals(listOf("s1"), savedSongs("r1")!!.map { it.id })
        assertEquals(SectionState.DATA, page.top.last())
    }

    // ---- order: the saved copy never goes over a newer answer

    @Test
    fun aSavedCopyThatArrivesAfterTheAnswerIsDropped() {
        saved("r1", info("Saved bio"), listOf(song("saved")))
        dao.holdReads()
        val page = open("r1")
        assertNull("the saved copy has not arrived", page.info.value)

        answerInfo(0, info("Answer bio"))
        answerTopSongs(0, listOf(song("answer")))
        dao.releaseReads()

        assertEquals(listOf<String?>("Answer bio"), page.bios.filterNotNull())
        assertEquals("Answer bio", page.info.value!!.biography)
        assertEquals(listOf("answer"), page.songs.value!!.map { it.id })
        assertEquals(listOf(listOf("answer")), page.songIds.filterNotNull())
    }

    @Test
    fun aSavedCopyThatArrivesAfterAFailureIsStillShown() {
        saved("r1", info("Saved bio"), listOf(song("saved")))
        dao.holdReads()
        val page = open("r1")

        failInfo(0)
        failTopSongs(0)
        dao.releaseReads()

        assertEquals("Saved bio", page.info.value!!.biography)
        assertEquals(listOf("saved"), page.songs.value!!.map { it.id })
        assertEquals(SectionState.DATA_WITH_NOTICE, page.top.last())
    }

    @Test
    fun aSavedCopyOfTheArtistBeforeIsNeverShownOnTheNextArtist() {
        saved("a1", info("Bio of a1"), listOf(song("a1-song")))
        dao.holdReads()
        val first = open("a1")
        val second = open("b1") // the page moved on before the read ended

        dao.releaseReads()

        assertNull("the page of a1 is gone", first.info.value)
        assertNull(first.songs.value)
        assertNull(second.info.value)
        assertNull(second.songs.value)
        assertEquals(SectionState.LOADING, second.top.last())
        assertEquals(SectionState.LOADING, second.bio.last())
    }

    @Test
    fun theNextArtistShowsItsOwnSavedCopyNotTheOneBefore() {
        saved("a1", info("Bio of a1"), listOf(song("a1-song")))
        saved("b1", info("Bio of b1"), listOf(song("b1-song")))
        dao.holdReads()
        open("a1")
        val second = open("b1")

        dao.releaseReads()

        assertEquals("Bio of b1", second.info.value!!.biography)
        assertEquals(listOf("b1-song"), second.songs.value!!.map { it.id })
    }

    @Test
    fun theSameArtistInANewViewDropsTheReadOfTheOldView() {
        saved("r1", info("Saved bio"), listOf(song("saved")))
        dao.holdReads()
        val old = open("r1")
        val fresh = open("r1") // the fragment's view was created again

        dao.releaseReads()

        assertNull(old.info.value)
        assertEquals("Saved bio", fresh.info.value!!.biography)
    }

    @Test
    fun aSavedCopyOfAnotherServerIsNeverShown() {
        saved("r1", info("Bio on B"), listOf(song("b-song")), serverId = "srv-b")

        val page = open("r1")

        assertNull(page.info.value)
        assertNull(page.songs.value)
        assertEquals(SectionState.LOADING, page.top.last())
    }

    @Test
    fun aSavedCopyThatArrivesAfterTheActiveServerChangedIsNotShown() {
        saved("r1", info("Saved bio"), listOf(song("saved")))
        dao.holdReads()
        val page = open("r1")

        activeServer = "srv-b"
        dao.releaseReads()

        assertNull(page.info.value)
        assertNull(page.songs.value)
    }

    // ---- no active server

    @Test
    fun withoutAnActiveServerNothingIsReadOrSaved() {
        saved("r1", info("Saved bio"), listOf(song("saved")))
        activeServer = null
        val readsBefore = dao.reads
        val page = open("r1")

        answerInfo(0, info("Answer"))
        answerTopSongs(0, listOf(song("answer")))

        assertEquals(readsBefore, dao.reads)
        assertEquals("Answer", page.info.value!!.biography)
        assertEquals("Saved bio", savedInfo("r1")!!.biography)
    }

    @Test
    fun counterAdvanceBeforeFragmentEventRejectsOldArtistAnswers() {
        val counter = com.gesaracino.cithara.library.LibraryGraph.serverChangeCounter
        viewModel.onServerChanges("srv-a", counter.counts.value)
        val page = open("epoch-artist")
        counter.changed("srv-a")
        answerInfo(0, info("stale"))
        answerTopSongs(0, listOf(song("stale")))
        assertNull(page.info.value)
        assertNull(dao.row("srv-a", "epoch-artist"))
        viewModel.onServerChanges("srv-a", counter.counts.value)
        answerInfo(1, info("fresh"))
        answerTopSongs(1, listOf(song("fresh")))
        assertEquals("fresh", page.info.value!!.biography)
        assertEquals(listOf("fresh"), savedSongs("epoch-artist")!!.map { it.id })
    }

    // ---- the answer is saved under the server the request was sent for

    @Test
    fun anAnswerThatArrivesAfterTheActiveServerChangedIsNotShownOrSaved() {
        saved("r1", info("Saved bio"), listOf(song("saved")))
        val page = open("r1")

        activeServer = "srv-b" // the user switched while the request was out
        answerInfo(0, info("Answer for A"))
        answerTopSongs(0, listOf(song("answer")))

        assertEquals("Saved bio", savedInfo("r1")!!.biography)
        assertEquals(listOf("saved"), savedSongs("r1")!!.map { it.id })
        assertNull("nothing was saved under the new server", dao.row("srv-b", "r1"))
        assertEquals("the page keeps its saved copy", "Saved bio", page.info.value!!.biography)
    }

    @Test
    fun anAnswerForAnArtistThePageLeftIsStillSavedForThatArtist() {
        val first = open("a1")
        open("b1")

        answerInfo(0, info("Bio of a1")) // the request of a1 ends after the page moved to b1
        answerTopSongs(0, listOf(song("a1-song")))

        assertNull("the page of a1 is gone", first.info.value)
        assertEquals("Bio of a1", savedInfo("a1")!!.biography)
        assertEquals(listOf("a1-song"), savedSongs("a1")!!.map { it.id })
        assertNull(dao.row("srv-a", "b1"))
    }

    // ---- the kill switch

    @Test
    fun withTheKillSwitchOffNothingIsReadOrSavedAndTheServerAnswersAsBefore() {
        saved("r1", info("Saved bio", "Alike"), listOf(song("saved")))
        val before = dao.row("srv-a", "r1")
        val readsBefore = dao.reads
        val writesBefore = dao.writes
        val off = newViewModel(enabled = false)

        val page = open("r1", off)

        assertNull("the saved copy is not shown", page.info.value)
        assertNull(page.songs.value)
        assertEquals(SectionState.LOADING, page.top.last())
        answerInfo(0, info("Answer"))
        answerTopSongs(0, listOf(song("answer")))

        assertEquals("Answer", page.info.value!!.biography)
        assertEquals(listOf("answer"), page.songs.value!!.map { it.id })
        assertEquals(readsBefore, dao.reads)
        assertEquals(writesBefore, dao.writes)
        assertEquals(before, dao.row("srv-a", "r1"))
    }

    @Test
    fun withTheKillSwitchOffOfflineWithASavedRowIsUnavailableOffline() {
        saved("r1", info("Saved bio", "Alike"), listOf(song("saved")))
        offline.value = true

        val page = open("r1", newViewModel(enabled = false))

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, page.top.last())
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, page.bio.last())
    }

    // ---- pull-to-refresh and reconnect

    @Test
    fun aPullToRefreshAnswerReplacesWhatIsShownAndIsSaved() {
        val page = open("r1")
        answerInfo(0, info("First"))
        answerTopSongs(0, listOf(song("first")))

        viewModel.pull.refresh(null)
        assertEquals("the page's request, then the reload", 2, infoRequests.size)
        answerInfo(1, info("Refreshed", "Alike"))
        answerTopSongs(1, listOf(song("r1"), song("r2")))

        assertEquals("Refreshed", page.info.value!!.biography)
        assertEquals(listOf("r1", "r2"), page.songs.value!!.map { it.id })
        assertEquals("Refreshed", savedInfo("r1")!!.biography)
        assertEquals(listOf("r1", "r2"), savedSongs("r1")!!.map { it.id })
    }

    @Test
    fun aPullToRefreshThatFailsKeepsTheSavedCopyOnScreenAndInTheTable() {
        saved("r1", info("Saved bio"), listOf(song("saved")))
        val page = open("r1")

        viewModel.pull.refresh(null)
        failInfo(1)
        failTopSongs(1)

        assertEquals("Saved bio", page.info.value!!.biography)
        assertEquals(listOf("saved"), page.songs.value!!.map { it.id })
        assertEquals(SectionState.DATA_WITH_NOTICE, page.bio.last())
        assertEquals("Saved bio", savedInfo("r1")!!.biography)
    }

    @Test
    fun aReconnectAnswerIsSavedAndReplacesTheSavedCopy() {
        saved("r1", info("Saved bio"), listOf(song("saved")))
        offline.value = true
        val page = open("r1")
        failInfo(0)
        failTopSongs(0)
        assertEquals(SectionState.DATA, page.bio.last())

        offline.value = false
        viewModel.onReconnects(1)
        assertEquals("the failed loads are made again", 2, infoRequests.size)
        answerInfo(1, info("Back online", "Alike"))
        answerTopSongs(1, listOf(song("fresh")))

        assertEquals("Back online", page.info.value!!.biography)
        assertEquals(listOf("fresh"), page.songs.value!!.map { it.id })
        assertEquals("Back online", savedInfo("r1")!!.biography)
        assertEquals(listOf("fresh"), savedSongs("r1")!!.map { it.id })
        assertEquals(SectionState.DATA, page.bio.last())
    }

    @Test
    fun aRowSavedForAnotherArtistIsLeftAloneByTheAnswers() {
        saved("other", info("Other bio"), listOf(song("other")))
        val page = open("r1")

        answerInfo(0, info("Bio of r1"))
        answerTopSongs(0, listOf(song("s1")))

        assertEquals("Other bio", savedInfo("other")!!.biography)
        assertEquals(listOf("other"), savedSongs("other")!!.map { it.id })
        assertEquals(SectionState.DATA, page.bio.last())
        assertNotNull(dao.row("srv-a", "r1"))
    }
}
