package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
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

    private val repository = mock(PlaylistRepository::class.java).also { repo ->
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

    // Online unless a test says otherwise: the pull goes on at once.
    private val prepare = PullPrepare.Controlled()

    // Built on first use: the constructor observes a LiveData, which needs the instant executor rule
    // (it starts after the test class is constructed).
    private val viewModel: PlaylistPageViewModel by lazy {
        PlaylistPageViewModel(mock(Application::class.java), repository, MutableLiveData(false), 0L, prepare)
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

    // ---- the pull when the server is away (ManualRefresh answers at once)

    @Test
    fun anUnreachablePullEndsAtOnceWithTheOfflineMessageOnceAndAsksNothing() {
        showPlaylist("p1", "old")
        prepare.answer = false
        var messages = 0

        viewModel.refresh { messages++ }

        assertEquals(false, viewModel.refreshing.value)
        assertEquals(1, messages)
        assertEquals(0, pulls.size)
    }

    @Test
    fun whenTheServerAnswersLaterThePlaylistIsAskedAgainQuietly() {
        showPlaylist("p1", "old")
        prepare.answer = false
        var messages = 0
        viewModel.refresh { messages++ }

        prepare.backOnline.single().run()
        assertEquals(1, pulls.size)
        assertEquals(false, viewModel.refreshing.value)
        pulls.single().answer(songs("fresh"))

        assertEquals(listOf("fresh"), ids(viewModel.playlistSongLiveList.value))
        assertEquals(false, viewModel.refreshing.value)
        assertEquals(1, messages)
    }

    @Test
    fun theQuietRefreshDoesNothingAfterTheModelIsClearedOrThePageMoved() {
        showPlaylist("p1", "old")
        prepare.answer = false
        viewModel.refresh(null)
        viewModel.setPlaylist(Playlist("p2", "Other", 60, null))
        prepare.backOnline[0].run()
        assertEquals(0, pulls.size)

        viewModel.refresh(null)
        viewModel.onCleared()
        prepare.backOnline[1].run()
        assertEquals(0, pulls.size)
    }

    @Test
    fun anOnlinePullAnswerAfterThePageMovedTouchesNothing() {
        showPlaylist("p1", "old")
        prepare.answer = null
        var messages = 0
        viewModel.refresh { messages++ }
        viewModel.setPlaylist(Playlist("p2", "Other", 60, null))

        prepare.ready.single().accept(true)

        assertEquals(0, pulls.size)
        assertEquals(0, messages)
    }

    @Test
    fun oldDetailReplyCannotOverwritePendingOrJustConfirmedRename() {
        showPlaylist("p1", "old")
        viewModel.refresh(null)
        viewModel.setPendingMetadata("New name", true)
        pulls.last().answer(songs("fresh"), Playlist("p1", "Server old"))
        assertEquals("New name", viewModel.playlist!!.name)

        viewModel.refresh(null)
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
        viewModel.refresh(null)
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

        viewModel.refresh(null)

        assertEquals(listOf("p1"), pulls.map { it.id })
        assertTrue("the pull never goes through the call that serves the saved copy", fetches.isEmpty() && opens.isEmpty())
    }

    @Test
    fun aPullOfAPageWithNoPlaylistDoesNothing() {
        var failures = 0

        viewModel.refresh { failures++ }

        assertTrue(pulls.isEmpty())
        assertEquals(false, viewModel.refreshing.value)
        assertEquals(0, failures)
    }

    // ---- answered

    @Test
    fun theSpinnerIsOnFromTheStartOfAPullUntilTheAnswer() {
        showPlaylist("p1", "a")
        val seen = mutableListOf<Boolean?>()
        viewModel.refreshing.observeForever { seen += it }
        assertEquals(listOf<Boolean?>(false), seen)

        viewModel.refresh(null)
        assertEquals(true, viewModel.refreshing.value)

        pulls[0].answer(songs("a", "b"))
        assertEquals(listOf<Boolean?>(false, true, false), seen)
    }

    @Test
    fun anAnsweredPullPublishesTheServersListAndSaysNothing() {
        showPlaylist("p1", "a")
        var failures = 0

        viewModel.refresh { failures++ }
        pulls[0].answer(songs("a", "b", "c"))

        assertEquals(listOf("a", "b", "c"), ids(viewModel.songs().value))
        assertEquals(0, failures)
        assertEquals(false, viewModel.refreshing.value)
    }

    @Test
    fun anAnsweredPullAlsoPublishesAnEmptyList() {
        showPlaylist("p1", "a", "b")

        viewModel.refresh(null)
        pulls[0].answer(emptyList())

        assertEquals(emptyList<String>(), ids(viewModel.songs().value))
    }

    @Test
    fun anAnsweredPullGivesTheHeldPlaylistTheServersNameCountAndDuration() {
        showPlaylist("p1", "a")
        val held = viewModel.playlist!!
        assertEquals("Old name", held.name)

        viewModel.refresh(null)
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

        viewModel.refresh(null)
        pulls[0].answer(songs("a"), unnamed)

        assertEquals("Old name", viewModel.playlist!!.name)
    }

    // ---- gone

    @Test
    fun aPullThatTheServerAnswersWithAGonePlaylistRunsTheMissingFlowAndIsNotAFailure() {
        showPlaylist("p1", "a")
        var failures = 0

        viewModel.refresh { failures++ }
        pulls[0].gone()

        assertEquals("the existing dialog event", true, viewModel.playlistMissingEvent.value)
        assertEquals(0, failures)
        assertEquals(false, viewModel.refreshing.value)
        assertEquals("the list stays until the dialog is closed", listOf("a"), ids(viewModel.songs().value))
    }

    // ---- no usable answer

    @Test
    fun aFailedPullKeepsTheListOpensNoDialogAndCallsOnFailedOnceAfterTheSpinnerWentOff() {
        showPlaylist("p1", "a", "b")
        val before = viewModel.songs().value
        var failures = 0
        var spinnerInOnFailed: Boolean? = null

        viewModel.refresh { failures++; spinnerInOnFailed = viewModel.refreshing.value }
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

        viewModel.refresh { failures++ }
        pulls[0].fail()

        assertNull(viewModel.songs().value)
        assertEquals(1, failures)
        assertEquals(false, viewModel.refreshing.value)
        assertTrue(viewModel.playlistMissingEvent.value != true)
    }

    @Test
    fun aFailedPullWithNoOnFailedIsFine() {
        showPlaylist("p1", "a")

        viewModel.refresh(null)
        pulls[0].fail()

        assertEquals(false, viewModel.refreshing.value)
    }

    @Test
    fun aNewPullCanStartAfterAFailedOne() {
        showPlaylist("p1", "a")

        viewModel.refresh(null)
        pulls[0].fail()
        viewModel.refresh(null)

        assertEquals(2, pulls.size)
        assertEquals(true, viewModel.refreshing.value)
    }

    // ---- one at a time

    @Test
    fun aSecondPullWhileOneRunsStartsNothing() {
        showPlaylist("p1", "a")

        viewModel.refresh(null)
        viewModel.refresh(null)

        assertEquals(1, pulls.size)
    }

    // ---- the guards of the other fetches

    @Test
    fun anAnswerDroppedBecauseAWriteIsOutStillEndsTheSpinnerWithNoMessage() {
        showPlaylist("p1", "a", "b")
        var failures = 0
        viewModel.refresh { failures++ }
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
        assertEquals(false, viewModel.refreshing.value)
        assertEquals(0, failures)
        assertEquals("a dropped answer changes nothing, the header included", "Old name", viewModel.playlist!!.name)
    }

    @Test
    fun anAnswerDroppedBecauseANewerFetchWasIssuedEndsTheSpinnerWithNoMessage() {
        showPlaylist("p1", "a")
        var failures = 0
        viewModel.refresh { failures++ }
        viewModel.refreshSongs() // newer than the pull
        val onScreen = viewModel.songs().value

        pulls[0].answer(songs("old"), Playlist("p1", "Stale name", 1, null))

        assertSame(onScreen, viewModel.songs().value)
        assertEquals(false, viewModel.refreshing.value)
        assertEquals(0, failures)
        assertEquals("Old name", viewModel.playlist!!.name)

        // The newer fetch's own answer is the one the page takes.
        opens[0].answer(songs("new"))
        assertEquals(listOf("new"), ids(viewModel.songs().value))
    }

    @Test
    fun aPullIsTheNewestFetchSoAnEarlierAnswerLandsStale() {
        showPlaylist("p1", "a")
        viewModel.refreshSongs()
        viewModel.refresh(null)

        opens[0].answer(songs("earlier"))

        assertEquals("the earlier fetch is dropped, the list on screen stays", listOf("a"), ids(viewModel.songs().value))

        pulls[0].answer(songs("a", "b"))
        assertEquals(listOf("a", "b"), ids(viewModel.songs().value))
    }

    @Test
    fun aStaleAnswerStillGivesAPageWithNoListItsFirstList() {
        showPlaylist("p1")
        viewModel.playlistSongLiveList // the first fetch, still out
        viewModel.refresh(null)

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
        viewModel.refresh { failures++ }

        showPlaylist("p2", "x")
        assertEquals("the new page starts with no spinner", false, viewModel.refreshing.value)
        pulls[0].answer(songs("a", "b"), Playlist("p1", "Other name", 1, null))

        assertEquals(listOf("x"), ids(viewModel.songs().value))
        assertEquals("Old name", viewModel.playlist!!.name)
        assertEquals(false, viewModel.refreshing.value)
        assertEquals(0, failures)
    }

    @Test
    fun aFailedPullThatEndsAfterThePageMovedOnSaysNothingAndDoesNotTouchTheSpinnerOfTheNewPage() {
        showPlaylist("p1", "a")
        var failures = 0
        viewModel.refresh { failures++ }
        showPlaylist("p2", "x")
        viewModel.refresh(null) // a pull of the new page, running

        pulls[0].fail()

        assertEquals(0, failures)
        assertEquals("the spinner is the new pull's", true, viewModel.refreshing.value)
        pulls[1].answer(songs("x", "y"))
        assertEquals(false, viewModel.refreshing.value)
    }

    @Test
    fun aGonePullThatEndsAfterThePageMovedOnRaisesNoDialogOnTheNewPage() {
        showPlaylist("p1", "a")
        viewModel.refresh(null)
        showPlaylist("p2", "x")

        pulls[0].gone()

        assertTrue("the event is only for the playlist the page holds", viewModel.playlistMissingEvent.value != true)
        assertEquals(listOf("x"), ids(viewModel.songs().value))
    }

    @Test
    fun theSamePlaylistOpenedAgainKeepsAPullRunning() {
        showPlaylist("p1", "a")
        viewModel.refresh(null)

        // The same playlist again (a rotation): the list and the pull in flight belong to it.
        viewModel.setPlaylist(Playlist("p1", "Old name", 60, null))
        assertEquals(true, viewModel.refreshing.value)

        pulls[0].answer(songs("a", "b"))

        assertEquals(listOf("a", "b"), ids(viewModel.songs().value))
        assertEquals(false, viewModel.refreshing.value)
    }

}
