package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.whenever
import java.util.function.Consumer

/**
 * Pull-to-refresh of the playlist page: it asks the server through the reporting overload of the
 * repository, with the guards of the other fetches, and the spinner ends in every outcome. The
 * repository is scripted: a test ends each call when it wants, the way the server's answer would.
 */
class PlaylistPageRefreshTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    val specification = SpecificationRule()

    /** A call of the page's pull: what the repository was given, and the way to end it. */
    private class PullCall(
        val id: String,
        val onMissing: Runnable?,
        val onAnswered: Consumer<Playlist>?,
        val onOutcome: Consumer<Boolean>?,
        val live: MutableLiveData<List<Child>>,
    ) {
        /** The server answered with the playlist: the repository's order, the playlist, the songs, the outcome. */
        fun answer(songs: List<Child>, playlist: Playlist = Playlist(id)) {
            onAnswered?.accept(playlist)
            live.value = songs
            onOutcome?.accept(false)
        }

        /** The server said the playlist is gone. */
        fun gone() {
            onMissing?.run()
            live.value = null
            onOutcome?.accept(false)
        }

        /** No usable answer: nothing is posted. */
        fun fail() = onOutcome?.accept(true)
    }

    /** A call of the writes, which still use the old signature. */
    private class FetchCall(val id: String, val onMissing: Runnable?, val live: MutableLiveData<List<Child>>)

    /** A call of refreshSongs(), the opening fetch: it hands over the saved copy and reports its outcome. */
    private class OpenCall(
        val id: String,
        val onMissing: Runnable?,
        val onSaved: Consumer<List<Child>>?,
        val onAnswered: Consumer<Playlist>?,
        val onOutcome: Consumer<Boolean>?,
        val live: MutableLiveData<List<Child>>,
    ) {
        fun answer(songs: List<Child>) {
            live.value = songs
            onOutcome?.accept(false)
        }
    }

    private val pulls = mutableListOf<PullCall>()
    private val fetches = mutableListOf<FetchCall>()
    private val opens = mutableListOf<OpenCall>()

    // Moves with a change of a playlist of the server, made on any screen.
    private var revision = 0L

    private val repository = mock(PlaylistRepository::class.java).also { repo ->
        whenever(repo.playlistRevision()).thenAnswer { revision }
        whenever(repo.playlistUpdateTrigger).thenReturn(MutableLiveData<Boolean>())
        whenever(repo.getPlaylistSongs(any<String>(), any<Runnable>(), any<Consumer<Playlist>>(), any<Consumer<Boolean>>()))
            .thenAnswer { invocation ->
                val live = MutableLiveData<List<Child>>()
                @Suppress("UNCHECKED_CAST")
                pulls += PullCall(
                    invocation.arguments[0] as String, invocation.arguments[1] as Runnable?,
                    invocation.arguments[2] as Consumer<Playlist>?, invocation.arguments[3] as Consumer<Boolean>?, live,
                )
                live
            }
        whenever(repo.getPlaylistSongs(any<String>(), anyBoolean(), any<Runnable>())).thenAnswer { invocation ->
            MutableLiveData<List<Child>>().also { fetches += FetchCall(invocation.arguments[0] as String, invocation.arguments[2] as Runnable?, it) }
        }
        whenever(repo.getPlaylistSongsOrSaved(any<String>(), any<Runnable>(), any<Consumer<List<Child>>>(), any<Consumer<Playlist>>(), any<Consumer<Boolean>>())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            MutableLiveData<List<Child>>().also {
                opens += OpenCall(
                    invocation.arguments[0] as String, invocation.arguments[1] as Runnable?,
                    invocation.arguments[2] as Consumer<List<Child>>?, invocation.arguments[3] as Consumer<Playlist>?,
                    invocation.arguments[4] as Consumer<Boolean>?, it,
                )
            }
        }
    }

    // Built on first use: the constructor observes a LiveData, which needs the instant executor rule
    // (it starts after the test class is constructed).
    private val viewModel: PlaylistPageViewModel by lazy {
        PlaylistPageViewModel(mock(Application::class.java), repository, MutableLiveData(false), 0L, pullEnvironment())
    }

    private fun songs(vararg ids: String) = ids.map { Child(it) }
    private fun ids(list: List<Child>?) = list?.map { it.id }

    /** The page for [id], with [onScreen] already on it (what an earlier fetch gave). */
    private fun showPlaylist(id: String, vararg onScreen: String) {
        viewModel.setPlaylist(Playlist(id, "Old name", 60, null).also { it.songCount = onScreen.size })
        if (onScreen.isNotEmpty()) {
            viewModel.playlistSongLiveList // starts the first fetch
            opens.last().answer(songs(*onScreen))
            opens.clear()
        }
    }

    @Test
    fun oldDetailReplyCannotOverwritePendingOrJustConfirmedRename() {
        showPlaylist("p1", "old")
        viewModel.pull.refresh(null)
        viewModel.setPendingMetadata("New name", true)
        pulls.last().answer(songs("fresh"), Playlist("p1", "Server old"))
        assertEquals("New name", viewModel.playlist!!.name)

        viewModel.pull.refresh(null)
        viewModel.setPendingMetadata(null, false)
        pulls.last().answer(songs("fresh"), Playlist("p1", "Server old"))
        assertEquals("New name", viewModel.playlist!!.name)
    }

    @Test
    fun counterChangeBeforeEventDeliveryRejectsRestoreWrite() {
        showPlaylist("p1", "old")
        val counter = com.gesaracino.cithara.library.sync.ServerChangeCounter()
        viewModel.setWorkflowFence({ "srv" }, counter)
        viewModel.onServerChanges("srv", mapOf("srv" to 0L))
        var failed = false
        viewModel.restoreSong("p1", Child("restored"), 0, object : PlaylistRepository.PlaylistActionCallback {
            override fun onSuccess() { throw AssertionError("stale restore succeeded") }
            override fun onFailure() { failed = true }
        })
        counter.changed("srv")
        val queued = org.mockito.kotlin.argumentCaptor<PlaylistRepository.PlaylistActionCallback>()
        org.mockito.kotlin.verify(repository).enqueueTrackReplacement(org.mockito.kotlin.eq("p1"), any(), any(), org.mockito.kotlin.eq("undo"), queued.capture())
        queued.firstValue.onQueued()
        assertTrue(failed)
        org.mockito.kotlin.verify(repository, org.mockito.kotlin.never()).createPlaylist(any(), anyOrNull(), any(), any())
        assertEquals(listOf("old"), ids(viewModel.songs().value))
        viewModel.onServerChanges("srv", mapOf("srv" to 1L))
        assertEquals(1, pulls.size)
    }

    @Test
    fun serverChangeDuringRestoreReadDropsAnswerAndReloads() {
        showPlaylist("p1", "old")
        viewModel.onServerChanges("srv", mapOf("srv" to 1L))
        var failed = false
        viewModel.restoreSong("p1", Child("restored"), 0, object : PlaylistRepository.PlaylistActionCallback {
            override fun onSuccess() { throw AssertionError("stale restore succeeded") }
            override fun onFailure() { failed = true }
        })
        viewModel.onServerChanges("srv", mapOf("srv" to 2L))
        val queued = org.mockito.kotlin.argumentCaptor<PlaylistRepository.PlaylistActionCallback>()
        org.mockito.kotlin.verify(repository).enqueueTrackReplacement(org.mockito.kotlin.eq("p1"), any(), any(), org.mockito.kotlin.eq("undo"), queued.capture())
        queued.firstValue.onQueued()
        assertTrue(failed)
        assertEquals(listOf("old"), ids(viewModel.songs().value))
        org.mockito.kotlin.verify(repository, org.mockito.kotlin.never()).createPlaylist(any(), anyOrNull(), any(), any())
        assertEquals(1, pulls.size)
        pulls.single().answer(songs("fresh"))
        assertEquals(listOf("fresh"), ids(viewModel.songs().value))
    }

    @Test
    fun serverChangeDuringReconcileReadDropsAnswerAndReloads() {
        showPlaylist("p1", "old", "other")
        viewModel.onServerChanges("srv", mapOf("srv" to 1L))
        viewModel.removeSong("p1", 0, object : PlaylistRepository.AddToPlaylistCallback {
            override fun onSuccess() {}
            override fun onFailure() {}
            override fun onAllSkipped() {}
        })
        val callback = org.mockito.kotlin.argumentCaptor<PlaylistRepository.AddToPlaylistCallback>()
        org.mockito.kotlin.verify(repository).enqueueRemovePlaylistTrack(org.mockito.kotlin.eq("p1"), any(), org.mockito.kotlin.eq(0), callback.capture())
        callback.firstValue.onFailure()
        viewModel.onServerChanges("srv", mapOf("srv" to 2L))
        fetches.single().live.value = songs("stale")
        assertEquals(listOf("old", "other"), ids(viewModel.songs().value))
        assertEquals(1, pulls.size)
        pulls.single().answer(songs("fresh"))
        assertEquals(listOf("fresh"), ids(viewModel.songs().value))
    }

    @Test
    fun serverChangeDuringFailedRestoreReadDrainsReload() {
        showPlaylist("p1", "old")
        viewModel.onServerChanges("srv", mapOf("srv" to 1L))
        viewModel.restoreSong("p1", Child("restored"), 0, object : PlaylistRepository.PlaylistActionCallback {
            override fun onSuccess() { throw AssertionError("failed restore succeeded") }
            override fun onFailure() {}
        })
        viewModel.onServerChanges("srv", mapOf("srv" to 2L))
        val queued = org.mockito.kotlin.argumentCaptor<PlaylistRepository.PlaylistActionCallback>()
        org.mockito.kotlin.verify(repository).enqueueTrackReplacement(org.mockito.kotlin.eq("p1"), any(), any(), org.mockito.kotlin.eq("undo"), queued.capture())
        queued.firstValue.onFailure()
        assertEquals(1, pulls.size)
    }

    @Test
    fun serverChangeWaitsForOutstandingReadAndCoalesces() {
        showPlaylist("p1", "old")
        viewModel.onServerChanges("srv", mapOf("srv" to 1L))
        viewModel.pull.refresh(null)
        viewModel.onServerChanges("srv", mapOf("srv" to 2L))
        viewModel.onServerChanges("srv", mapOf("srv" to 3L))
        assertEquals(1, pulls.size)
        pulls[0].answer(songs("stale"))
        assertEquals(listOf("old"), ids(viewModel.playlistSongLiveList.value))
        assertEquals(2, pulls.size)
        pulls[1].answer(songs("fresh"))
        assertEquals(listOf("fresh"), ids(viewModel.playlistSongLiveList.value))
        viewModel.onServerChanges("srv", mapOf("srv" to 3L))
        viewModel.onServerChanges("other", mapOf("other" to 10L))
        assertEquals(2, pulls.size)
    }

    @Test
    fun serverChangeWaitsForWriteBeforeReloading() {
        showPlaylist("p1", "a", "b")
        viewModel.onServerChanges("srv", mapOf("srv" to 1L))
        viewModel.removeSong("p1", 0, object : PlaylistRepository.AddToPlaylistCallback {
            override fun onSuccess() {}
            override fun onFailure() {}
            override fun onAllSkipped() {}
        })
        viewModel.onServerChanges("srv", mapOf("srv" to 2L))
        assertTrue(pulls.isEmpty())
        val callback = org.mockito.kotlin.argumentCaptor<PlaylistRepository.AddToPlaylistCallback>()
        org.mockito.kotlin.verify(repository).enqueueRemovePlaylistTrack(org.mockito.kotlin.eq("p1"), any(), org.mockito.kotlin.eq(0), callback.capture())
        callback.firstValue.onQueued()
        assertEquals(1, pulls.size)
        pulls.single().answer(songs("b", "new"))
        assertEquals(listOf("b", "new"), ids(viewModel.playlistSongLiveList.value))
    }

    // ---- the call

    @Test
    fun aPullAsksTheServerForTheShownPlaylistThroughTheReportingOverloadOnly() {
        showPlaylist("p1", "a")

        viewModel.pull.refresh(null)

        assertEquals(listOf("p1"), pulls.map { it.id })
        assertTrue("the pull never goes through the call that serves the saved copy", fetches.isEmpty() && opens.isEmpty())
    }

    @Test
    fun aPullOfAPageWithNoPlaylistDoesNothing() {
        var failures = 0

        viewModel.pull.refresh { failures++ }

        assertTrue(pulls.isEmpty())
        assertEquals(false, viewModel.pull.spinning)
        assertEquals(0, failures)
    }

    // ---- answered

    @Test
    fun theSpinnerIsOnFromTheStartOfAPullUntilTheAnswer() {
        showPlaylist("p1", "a")
        val seen = mutableListOf<Boolean?>()
        viewModel.pull.spinnerChanges().observeForever { seen += it }
        assertEquals(listOf<Boolean?>(false), seen)

        viewModel.pull.refresh(null)
        assertEquals(true, viewModel.pull.spinning)

        pulls[0].answer(songs("a", "b"))
        assertEquals(listOf<Boolean?>(false, true, false), seen)
    }

    @Test
    fun anAnsweredPullPublishesTheServersListAndSaysNothing() {
        showPlaylist("p1", "a")
        var failures = 0

        viewModel.pull.refresh { failures++ }
        pulls[0].answer(songs("a", "b", "c"))

        assertEquals(listOf("a", "b", "c"), ids(viewModel.songs().value))
        assertEquals(0, failures)
        assertEquals(false, viewModel.pull.spinning)
    }

    @Test
    fun anAnsweredPullAlsoPublishesAnEmptyList() {
        showPlaylist("p1", "a", "b")

        viewModel.pull.refresh(null)
        pulls[0].answer(emptyList())

        assertEquals(emptyList<String>(), ids(viewModel.songs().value))
    }

    @Test
    fun anAnsweredPullGivesTheHeldPlaylistTheServersNameCountAndDuration() {
        showPlaylist("p1", "a")
        val held = viewModel.playlist!!
        assertEquals("Old name", held.name)

        viewModel.pull.refresh(null)
        pulls[0].answer(songs("a", "b"), Playlist("p1", "Road trip", 500, null).also { it.songCount = 2 })

        assertSame("the page keeps its own Playlist object", held, viewModel.playlist)
        assertEquals("Road trip", held.name)
        assertEquals(2, held.songCount)
        assertEquals(500L, held.duration)
    }

    @Test
    fun aPlaylistAnswerWithoutANameKeepsTheName() {
        showPlaylist("p1", "a")
        val unnamed = Playlist("p1", null, 500, null)

        viewModel.pull.refresh(null)
        pulls[0].answer(songs("a"), unnamed)

        assertEquals("Old name", viewModel.playlist!!.name)
    }

    // ---- gone

    @Test
    fun aPullThatTheServerAnswersWithAGonePlaylistRunsTheMissingFlowAndIsNotAFailure() {
        showPlaylist("p1", "a")
        var failures = 0

        viewModel.pull.refresh { failures++ }
        pulls[0].gone()

        assertEquals("the existing dialog event", true, viewModel.playlistMissingEvent.value)
        assertEquals(0, failures)
        assertEquals(false, viewModel.pull.spinning)
        assertEquals("the list stays until the dialog is closed", listOf("a"), ids(viewModel.songs().value))
    }

    // ---- no usable answer

    @Test
    fun aFailedPullKeepsTheListOpensNoDialogAndCallsOnFailedOnceAfterTheSpinnerWentOff() {
        showPlaylist("p1", "a", "b")
        val before = viewModel.songs().value
        var failures = 0
        var spinnerInOnFailed: Boolean? = null

        viewModel.pull.refresh { failures++; spinnerInOnFailed = viewModel.pull.spinning }
        pulls[0].fail()

        assertSame("the list on screen is the same one", before, viewModel.songs().value)
        assertNotSame(null, viewModel.songs().value)
        assertEquals(1, failures)
        assertEquals(false, spinnerInOnFailed)
        assertTrue("no dialog", viewModel.playlistMissingEvent.value != true)
        assertEquals("Old name", viewModel.playlist!!.name)
        assertTrue("no read of the saved copy", fetches.isEmpty() && opens.isEmpty())
    }

    @Test
    fun aFailedPullOfAPageWithNoListLeavesItWithNoList() {
        showPlaylist("p1")
        var failures = 0

        viewModel.pull.refresh { failures++ }
        pulls[0].fail()

        assertNull(viewModel.songs().value)
        assertEquals(1, failures)
        assertEquals(false, viewModel.pull.spinning)
        assertTrue(viewModel.playlistMissingEvent.value != true)
    }

    @Test
    fun aFailedPullWithNoOnFailedIsFine() {
        showPlaylist("p1", "a")

        viewModel.pull.refresh(null)
        pulls[0].fail()

        assertEquals(false, viewModel.pull.spinning)
    }

    @Test
    fun aNewPullCanStartAfterAFailedOne() {
        showPlaylist("p1", "a")

        viewModel.pull.refresh(null)
        pulls[0].fail()
        viewModel.pull.refresh(null)

        assertEquals(2, pulls.size)
        assertEquals(true, viewModel.pull.spinning)
    }

    // ---- one at a time

    @Test
    fun aSecondPullWhileOneRunsStartsNothing() {
        showPlaylist("p1", "a")

        viewModel.pull.refresh(null)
        viewModel.pull.refresh(null)

        assertEquals(1, pulls.size)
    }

    // ---- the guards of the other fetches

    @Test
    fun anAnswerKeptOutByAWriteStillEndsTheSpinnerAndIsSaid() {
        showPlaylist("p1", "a", "b")
        var failures = 0
        viewModel.pull.refresh { failures++ }
        // A remove starts after the pull was sent: its answer is not out yet.
        viewModel.removeSong("p1", 0, object : PlaylistRepository.AddToPlaylistCallback {
            override fun onSuccess() {}
            override fun onFailure() {}
            override fun onAllSkipped() {}
        })
        assertTrue(viewModel.isWriting)
        val shorter = viewModel.songs().value

        pulls[0].answer(songs("a", "b"), Playlist("p1", "Server name", 1, null))

        assertSame("the older list does not replace the one the write shows", shorter, viewModel.songs().value)
        assertEquals(listOf("b"), ids(viewModel.songs().value))
        assertEquals(false, viewModel.pull.spinning)
        assertEquals("the user's own edit held the answer back: said, as for any part that is missing", 1, failures)
        assertEquals("a dropped answer changes nothing, the header included", "Old name", viewModel.playlist!!.name)
    }

    @Test
    fun anAnswerDroppedBecauseANewerOneIsShownEndsTheSpinnerWithNoMessage() {
        showPlaylist("p1", "a")
        var failures = 0
        viewModel.pull.refresh { failures++ }
        viewModel.refreshSongs() // newer than the pull
        opens[0].answer(songs("new"))
        val onScreen = viewModel.songs().value

        pulls[0].answer(songs("old"), Playlist("p1", "Stale name", 1, null))

        assertSame(onScreen, viewModel.songs().value)
        assertEquals(false, viewModel.pull.spinning)
        assertEquals(0, failures)
        assertEquals("Old name", viewModel.playlist!!.name)
        assertEquals(listOf("new"), ids(viewModel.songs().value))
    }

    @Test
    fun aPullIsTheNewestFetchSoAnEarlierAnswerLandsStale() {
        showPlaylist("p1", "a")
        viewModel.refreshSongs()
        viewModel.pull.refresh(null)

        pulls[0].answer(songs("a", "b"))
        opens[0].answer(songs("earlier"))

        assertEquals("the earlier fetch is not put over the pull's answer", listOf("a", "b"), ids(viewModel.songs().value))
    }

    @Test
    fun anEarlierAnswerThatComesBeforeThePullsIsShown() {
        showPlaylist("p1", "a")
        viewModel.refreshSongs()
        viewModel.pull.refresh(null)

        opens[0].answer(songs("earlier"))
        assertEquals(listOf("earlier"), ids(viewModel.songs().value))

        pulls[0].answer(songs("a", "b"))
        assertEquals(listOf("a", "b"), ids(viewModel.songs().value))
    }

    @Test
    fun aStaleAnswerStillGivesAPageWithNoListItsFirstList() {
        showPlaylist("p1")
        viewModel.playlistSongLiveList // the first fetch, still out
        viewModel.pull.refresh(null)

        opens[0].answer(songs("early"))
        assertEquals("a list beats none until the newest fetch lands", listOf("early"), ids(viewModel.songs().value))

        pulls[0].answer(songs("a", "b"))
        assertEquals(listOf("a", "b"), ids(viewModel.songs().value))
    }

    // ---- the page moved on

    @Test
    fun aPullThatEndsAfterThePageMovedToAnotherPlaylistDoesNothingThere() {
        showPlaylist("p1", "a")
        var failures = 0
        viewModel.pull.refresh { failures++ }

        showPlaylist("p2", "x")
        assertEquals("the new page starts with no spinner", false, viewModel.pull.spinning)
        pulls[0].answer(songs("a", "b"), Playlist("p1", "Other name", 1, null))

        assertEquals(listOf("x"), ids(viewModel.songs().value))
        assertEquals("Old name", viewModel.playlist!!.name)
        assertEquals(false, viewModel.pull.spinning)
        assertEquals(0, failures)
    }

    @Test
    fun aFailedPullThatEndsAfterThePageMovedOnSaysNothingAndDoesNotTouchTheSpinnerOfTheNewPage() {
        showPlaylist("p1", "a")
        var failures = 0
        viewModel.pull.refresh { failures++ }
        showPlaylist("p2", "x")
        viewModel.pull.refresh(null) // a pull of the new page, running

        pulls[0].fail()

        assertEquals(0, failures)
        assertEquals("the spinner is the new pull's", true, viewModel.pull.spinning)
        pulls[1].answer(songs("x", "y"))
        assertEquals(false, viewModel.pull.spinning)
    }

    @Test
    fun aGonePullThatEndsAfterThePageMovedOnRaisesNoDialogOnTheNewPage() {
        showPlaylist("p1", "a")
        viewModel.pull.refresh(null)
        showPlaylist("p2", "x")

        pulls[0].gone()

        assertTrue("the event is only for the playlist the page holds", viewModel.playlistMissingEvent.value != true)
        assertEquals(listOf("x"), ids(viewModel.songs().value))
    }

    @Test
    fun theSamePlaylistOpenedAgainKeepsAPullRunning() {
        showPlaylist("p1", "a")
        viewModel.pull.refresh(null)

        // The same playlist again (a rotation): the list and the pull in flight belong to it.
        viewModel.setPlaylist(Playlist("p1", "Old name", 60, null))
        assertEquals(true, viewModel.pull.spinning)

        pulls[0].answer(songs("a", "b"))

        assertEquals(listOf("a", "b"), ids(viewModel.songs().value))
        assertEquals(false, viewModel.pull.spinning)
    }

    @Test
    fun aPullSentDuringARemovalThatFailedStillSaysSoOnThePageAfterTheReadsOfTheRemovalFailed() {
        showPlaylist("p1", "a", "b")
        viewModel.removeSong("p1", 0, object : PlaylistRepository.AddToPlaylistCallback {
            override fun onSuccess() {}
            override fun onFailure() {}
            override fun onAllSkipped() {}
        })
        var failures = 0
        viewModel.pull.refresh { failures++ }
        val callback = org.mockito.kotlin.argumentCaptor<PlaylistRepository.AddToPlaylistCallback>()
        org.mockito.kotlin.verify(repository).enqueueRemovePlaylistTrack(org.mockito.kotlin.eq("p1"), any(), org.mockito.kotlin.eq(0), callback.capture())
        callback.firstValue.onFailure()
        // The read of the list after the failed removal, and its one repeat: neither brings a list.
        fetches[0].live.value = null
        fetches[1].live.value = null
        assertEquals(false, viewModel.isWriting)

        pulls.single().fail()

        assertEquals(listOf("a", "b"), ids(viewModel.songs().value))
        assertEquals(1, failures)
        assertEquals("the page says it could not update", true, viewModel.songsLoadFailed.value)
    }

    // ---- the page opened again, or come back to, while a read is out

    private fun openedAgain() = viewModel.setPlaylist(Playlist("p1", "Old name", 60, null), true)

    @Test
    fun theReadAfterAFailedRemovalDoesNotReplaceTheListOfAReadSentAfterIt() {
        showPlaylist("p1", "a", "b")
        viewModel.removeSong("p1", 0, object : PlaylistRepository.AddToPlaylistCallback {
            override fun onSuccess() {}
            override fun onFailure() {}
            override fun onAllSkipped() {}
        })
        val callback = org.mockito.kotlin.argumentCaptor<PlaylistRepository.AddToPlaylistCallback>()
        org.mockito.kotlin.verify(repository).enqueueRemovePlaylistTrack(org.mockito.kotlin.eq("p1"), any(), org.mockito.kotlin.eq(0), callback.capture())
        callback.firstValue.onFailure()

        viewModel.setPlaylist(Playlist("p2", "Other", 60, null))
        viewModel.setPlaylist(Playlist("p1", "Old name", 60, null))
        viewModel.playlistSongLiveList
        opens.last().answer(songs("a", "b", "c"))
        fetches.single().live.value = songs("a", "b")

        assertEquals(listOf("a", "b", "c"), ids(viewModel.songs().value))
        assertEquals(false, viewModel.isWriting)
    }

    @Test
    fun openedAgainAfterAChangeWhileItsFirstReadIsOutThePageAsksAgain() {
        viewModel.setPlaylist(Playlist("p1", "Old name", 60, null))
        viewModel.playlistSongLiveList

        revision++
        openedAgain()
        assertEquals(2, opens.size)
        opens[0].answer(songs("a"))
        assertNull(viewModel.songs().value)
        opens[1].answer(songs("a", "b"))

        assertEquals(listOf("a", "b"), ids(viewModel.songs().value))
    }

    @Test
    fun openedAgainDuringAPullThePageAsksAgainOnceForEachChange() {
        showPlaylist("p1", "a")
        viewModel.pull.refresh(null)

        openedAgain()
        assertEquals("nothing changed", 0, opens.size)

        revision++
        openedAgain()
        assertEquals(1, opens.size)

        openedAgain()
        assertEquals("nothing changed since that read", 1, opens.size)
    }

    @Test
    fun aPageWithoutAListDoesNotTakeAnAnswerSentBeforeTheEditEnded() {
        viewModel.setPlaylist(Playlist("p1", "Old name", 60, null))
        viewModel.playlistSongLiveList
        viewModel.setPendingTracks(null, true, "r1")
        viewModel.setPendingTracks(null, false)
        viewModel.refreshSongs()

        opens[0].answer(songs("a"))
        assertNull("sent before the change", viewModel.songs().value)
        opens[1].answer(songs("a", "b"))
        assertEquals(listOf("a", "b"), ids(viewModel.songs().value))
    }

    @Test
    fun theReadAfterAFailedRemovalDoesNotReplaceAnEditThatStartedWaitingWhileItWasOut() {
        showPlaylist("p1", "a", "b")
        viewModel.removeSong("p1", 0, object : PlaylistRepository.AddToPlaylistCallback {
            override fun onSuccess() {}
            override fun onFailure() {}
            override fun onAllSkipped() {}
        })
        val callback = org.mockito.kotlin.argumentCaptor<PlaylistRepository.AddToPlaylistCallback>()
        org.mockito.kotlin.verify(repository).enqueueRemovePlaylistTrack(org.mockito.kotlin.eq("p1"), any(), org.mockito.kotlin.eq(0), callback.capture())
        callback.firstValue.onFailure()

        viewModel.setPendingTracks(songs("a", "b", "c"), true, "r1")
        fetches.single().live.value = songs("a", "b")

        assertTheEditStays("a", "b", "c")
        assertEquals(false, viewModel.isWriting)
    }

    // ---- a waiting edit that ends while a read is out

    /** An edit waits and the page shows it: a, b and the new c. The server does not have it yet. */
    private fun editWaits() {
        showPlaylist("p1", "a", "b")
        viewModel.setPendingTracks(songs("a", "b", "c"), true, "r1")
    }

    /** The edit is delivered, or given up: the page asks for the list again. */
    private fun editEnds() {
        viewModel.setPendingTracks(null, false)
        viewModel.refreshSongs()
    }

    private fun assertTheEditStays(vararg ids: String) = assertEquals(ids.toList(), ids(viewModel.songs().value))

    @Test
    fun aPullSentBeforeTheEditWasDeliveredDoesNotUndoItAndIsSaid() {
        editWaits()
        var failures = 0
        viewModel.pull.refresh { failures++ }
        editEnds()

        pulls[0].answer(songs("a", "b"))

        assertTheEditStays("a", "b", "c")
        assertEquals(false, viewModel.pull.spinning)
        assertEquals("never silently", 1, failures)
        opens.last().answer(songs("a", "b", "c"))
        assertTheEditStays("a", "b", "c")
    }

    @Test
    fun aPullSentBeforeTheEditWasDeliveredDoesNotUndoItWhenTheNewerReadFailsFirst() {
        editWaits()
        var failures = 0
        viewModel.pull.refresh { failures++ }
        editEnds()
        opens.last().onOutcome?.accept(true)

        pulls[0].answer(songs("a", "b"))

        assertTheEditStays("a", "b", "c")
        assertEquals(1, failures)
    }

    @Test
    fun anOpeningReadSentBeforeTheEditWasDeliveredDoesNotUndoIt() {
        editWaits()
        viewModel.refreshSongs()
        val before = opens.last()
        editEnds()

        before.answer(songs("a", "b"))

        assertTheEditStays("a", "b", "c")
    }

    @Test
    fun aPullSentBeforeTheEditWasGivenUpDoesNotPutItsAnswerOnThePage() {
        editWaits()
        var failures = 0
        viewModel.pull.refresh { failures++ }
        editEnds()

        pulls[0].answer(songs("z"))

        assertTheEditStays("a", "b", "c")
        assertEquals(1, failures)
        opens.last().answer(songs("a", "b"))
        assertTheEditStays("a", "b")
    }

    @Test
    fun aPullSentBeforeTwoEditsOfWhichTheSecondBeganBeforeTheFirstEndedDoesNotUndoThem() {
        editWaits()
        var failures = 0
        viewModel.pull.refresh { failures++ }
        viewModel.setPendingTracks(songs("a", "b", "c", "d"), true, "r2")
        editEnds()

        pulls[0].answer(songs("a", "b"))

        assertTheEditStays("a", "b", "c", "d")
        assertEquals(1, failures)
    }

    @Test
    fun aPullSentWhileAnEditWaitsKeepsTheEditAndSaysNothing() {
        editWaits()
        var failures = 0
        viewModel.pull.refresh { failures++ }

        pulls[0].answer(songs("a", "b"))

        assertTheEditStays("a", "b", "c")
        assertEquals(false, viewModel.pull.spinning)
        assertEquals(0, failures)
    }

    @Test
    fun aPullSentBeforeAnEditBeganKeepsTheEditAndSaysNothingWhileItWaits() {
        showPlaylist("p1", "a", "b")
        var failures = 0
        viewModel.pull.refresh { failures++ }
        viewModel.setPendingTracks(songs("a", "b", "c"), true, "r1")

        pulls[0].answer(songs("a", "b"))

        assertTheEditStays("a", "b", "c")
        assertEquals(0, failures)
    }

    @Test
    fun aPullSentBeforeAnEditThatBeganAndEndedDoesNotUndoItAndIsSaid() {
        showPlaylist("p1", "a", "b")
        var failures = 0
        viewModel.pull.refresh { failures++ }
        viewModel.setPendingTracks(songs("a", "b", "c"), true, "r1")
        editEnds()

        pulls[0].answer(songs("a", "b"))

        assertTheEditStays("a", "b", "c")
        assertEquals(1, failures)
    }

    @Test
    fun anOpeningReadSentBeforeAnEditThatBeganAndEndedDoesNotUndoIt() {
        showPlaylist("p1", "a", "b")
        viewModel.refreshSongs()
        val before = opens.last()
        viewModel.setPendingTracks(songs("a", "b", "c"), true, "r1")
        editEnds()

        before.answer(songs("a", "b"))

        assertTheEditStays("a", "b", "c")
    }

    @Test
    fun aPullSentAfterTheEditEndedPutsItsAnswerOnThePage() {
        editWaits()
        editEnds()
        viewModel.pull.refresh(null)

        pulls[0].answer(songs("a", "b", "c", "n"))

        assertTheEditStays("a", "b", "c", "n")
    }

    @Test
    fun anOpeningReadSentBeforeAnEditBeganKeepsTheEditWhileItWaits() {
        showPlaylist("p1", "a", "b")
        viewModel.refreshSongs()
        viewModel.setPendingTracks(songs("a", "b", "c"), true, "r1")

        opens.last().answer(songs("a", "b"))

        assertTheEditStays("a", "b", "c")
    }

    @Test
    fun aPullAskedBeforeThePageWasClosedAndTheEditEndedIsNotPutOverTheNewRead() {
        editWaits()
        viewModel.pull.refresh(null)
        // Closed, delivered, opened again: the page's read, then the first state it is told.
        viewModel.setPlaylist(Playlist("p1", "Old name", 60, null).also { it.songCount = 3 }, true)
        editEnds()
        opens.last().answer(songs("a", "b", "c", "n"))

        pulls[0].answer(songs("a", "b"))

        assertTheEditStays("a", "b", "c", "n")
    }

    // ---- while a removal is still being saved, or its read is out

    private val ignored = object : PlaylistRepository.AddToPlaylistCallback {
        override fun onSuccess() {}
        override fun onFailure() {}
        override fun onAllSkipped() {}
    }

    /** A removal of the first song of p1 whose saving has not ended: what ends it. */
    private fun removalBeingSaved(): PlaylistRepository.AddToPlaylistCallback {
        viewModel.removeSong("p1", 0, ignored)
        val callback = org.mockito.kotlin.argumentCaptor<PlaylistRepository.AddToPlaylistCallback>()
        org.mockito.kotlin.verify(repository).enqueueRemovePlaylistTrack(org.mockito.kotlin.eq("p1"), any(), org.mockito.kotlin.eq(0), callback.capture())
        return callback.firstValue
    }

    /** Another page, with nothing to show: it asks for its list. */
    private fun openWithoutAList(id: String) {
        viewModel.setPlaylist(Playlist(id, "Old name", 60, null))
        viewModel.playlistSongLiveList
    }

    private fun OpenCall.fail() = onOutcome!!.accept(true)

    @Test
    @KnownDeviation("BS-000-201",
        "BS-000-201: the older read's answer replaced the pull's, which was sent after it and answered first " +
            "expected:<\\[b, c\\]> but was:<\\[a, b\\]>")
    fun aPullAnsweredWhileTheReadAfterAFailedRemovalIsOutIsNotReplacedByThatRead() {
        showPlaylist("p1", "a", "b")
        removalBeingSaved().onFailure()
        assertEquals("the read after the failed removal is out", 1, fetches.size)
        viewModel.pull.refresh(null)
        assertEquals("the pull's read is out too", 1, pulls.size)

        pulls.single().answer(songs("b", "c"))
        fetches.single().live.value = songs("a", "b")

        assertEquals("the removal's reads have ended", false, viewModel.isWriting)
        assertEquals("BS-000-201: the older read's answer replaced the pull's, which was sent after it and answered first",
            listOf("b", "c"), ids(viewModel.songs().value))
    }

    @Test
    fun aFailedReadOfAnotherPlaylistIsSaidWhileARemovalIsBeingSaved() {
        showPlaylist("p1", "a", "b")
        removalBeingSaved()
        openWithoutAList("p2")
        assertEquals("the other page asks for its list", 1, opens.size)

        opens.single().fail()

        assertEquals(true, viewModel.songsLoadFailed.value)
    }

    @Test
    @KnownDeviation("BS-001-004",
        "BS-001-004: the read of a page with nothing to show failed and the page does not say it " +
            "expected:<true> but was:<null>")
    fun aFailedReadIsSaidOnAPageComeBackToWhileItsRemovalIsBeingSaved() {
        showPlaylist("p1", "a", "b")
        removalBeingSaved()
        openWithoutAList("p2")
        openWithoutAList("p1")
        assertEquals("each page asks for its list", 2, opens.size)
        assertNull("the page has nothing to show", viewModel.songs().value)

        opens.last().fail()

        assertEquals("BS-001-004: the read of a page with nothing to show failed and the page does not say it",
            true, viewModel.songsLoadFailed.value)
    }

    @Test
    @KnownDeviation("BS-000-203",
        "BS-000-203: the page shows the answer of a read sent before a change of its playlist " +
            "expected null, but was:<\\[before the change\\]>")
    fun openedAgainAfterAChangeWhileARemovalIsBeingSavedThePageDoesNotShowTheOlderAnswer() {
        showPlaylist("p1", "a", "b")
        removalBeingSaved()
        openWithoutAList("p2")
        assertEquals("the other page's read is out", 1, opens.size)

        revision++ // the other playlist is changed from another screen, and the change is delivered
        viewModel.setPlaylist(Playlist("p2", "Old name", 60, null), true)
        opens.first().answer(songs("before the change"))

        assertNull("BS-000-203: the page shows the answer of a read sent before a change of its playlist",
            ids(viewModel.songs().value))
    }
}
