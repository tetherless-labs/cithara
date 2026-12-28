package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.ui.section.SectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.whenever
import java.util.function.Consumer

/**
 * The song list of the playlist page on the shared screen code (AOS-4): what it shows after each
 * outcome of the opening load, that "Playlist not found" comes only from the server's error 70,
 * that no load leaves the page loading for good, and that a pull and a reload after a reconnect
 * feed the same outcome through the guards of the other fetches. The repository is scripted: a
 * test ends each call when it wants, in the order the real repository does (the songs, then the
 * outcome).
 */
class PlaylistPageSongsStateTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    /** The opening fetch (`getPlaylistSongsOrSaved`): what it was given and the ways to end it. */
    private class OpenCall(
        val id: String,
        val onMissing: Runnable,
        val onSaved: Consumer<List<Child>>,
        val onAnswered: Consumer<Playlist>,
        val onOutcome: Consumer<Boolean>,
        val live: MutableLiveData<List<Child>>,
    ) {
        /** The saved songs were read: the repository hands them over before any answer. */
        fun saved(songs: List<Child>) = onSaved.accept(songs)

        /** The server answered with the playlist. */
        fun answer(songs: List<Child>, playlist: Playlist? = null) {
            if (playlist != null) onAnswered.accept(playlist)
            live.value = songs
            onOutcome.accept(false)
        }

        /** The server said the playlist is gone: the repository's order, onMissing, null, the outcome. */
        fun gone() {
            onMissing.run()
            live.value = null
            onOutcome.accept(false)
        }

        /** No usable answer, and there are saved songs: they come first, then the outcome, nothing is posted. */
        fun failedWithSaved(songs: List<Child>) {
            onSaved.accept(songs)
            onOutcome.accept(true)
        }

        /** No usable answer and nothing saved: nothing is posted. */
        fun failedWithNothing() = onOutcome.accept(true)
    }

    /** The pull and the reload after a reconnect (the reporting overload, which never serves the saved copy). */
    private class PullCall(
        val id: String,
        val onMissing: Runnable,
        val onAnswered: Consumer<Playlist>,
        val onOutcome: Consumer<Boolean>,
        val live: MutableLiveData<List<Child>>,
    ) {
        fun answer(songs: List<Child>) {
            onAnswered.accept(Playlist(id))
            live.value = songs
            onOutcome.accept(false)
        }

        fun gone() {
            onMissing.run()
            live.value = null
            onOutcome.accept(false)
        }

        fun fail() = onOutcome.accept(true)
    }

    /** The optional fresh read used only when a queued edit could not be saved locally. */
    private class WriteRead(val live: MutableLiveData<List<Child>>)

    private val opens = mutableListOf<OpenCall>()
    private val pulls = mutableListOf<PullCall>()
    private val writeReads = mutableListOf<WriteRead>()

    private val repository = mock(PlaylistRepository::class.java).also { repo ->
        whenever(repo.playlistUpdateTrigger).thenReturn(MutableLiveData<Boolean>())
        whenever(repo.getPlaylistSongsOrSaved(any<String>(), any<Runnable>(), any<Consumer<List<Child>>>(), any<Consumer<Playlist>>(), any<Consumer<Boolean>>())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            MutableLiveData<List<Child>>().also {
                opens += OpenCall(
                    invocation.arguments[0] as String, invocation.arguments[1] as Runnable,
                    invocation.arguments[2] as Consumer<List<Child>>, invocation.arguments[3] as Consumer<Playlist>,
                    invocation.arguments[4] as Consumer<Boolean>, it,
                )
            }
        }
        whenever(repo.getPlaylistSongs(any<String>(), any<Runnable>(), any<Consumer<Playlist>>(), any<Consumer<Boolean>>())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            MutableLiveData<List<Child>>().also {
                pulls += PullCall(
                    invocation.arguments[0] as String, invocation.arguments[1] as Runnable,
                    invocation.arguments[2] as Consumer<Playlist>, invocation.arguments[3] as Consumer<Boolean>, it,
                )
            }
        }
        whenever(repo.getPlaylistSongs(any<String>(), org.mockito.ArgumentMatchers.anyBoolean(), any<Runnable>())).thenAnswer {
            MutableLiveData<List<Child>>().also { writeReads += WriteRead(it) }
        }
        org.mockito.Mockito.doAnswer { removes += it.arguments[3] as PlaylistRepository.AddToPlaylistCallback }
            .whenever(repo).enqueueRemovePlaylistTrack(any<String>(), any<List<Child>>(), org.mockito.ArgumentMatchers.anyInt(), any<PlaylistRepository.AddToPlaylistCallback>())
        org.mockito.Mockito.doAnswer { creates += it.arguments[4] as PlaylistRepository.PlaylistActionCallback }
            .whenever(repo).enqueueTrackReplacement(any<String>(), anyOrNull<List<Child>>(), anyOrNull<List<Child>>(), any<String>(), any<PlaylistRepository.PlaylistActionCallback>())
    }

    /** The callbacks of the writes the view model sent: a test ends each as the server would. */
    private val removes = mutableListOf<PlaylistRepository.AddToPlaylistCallback>()
    private val creates = mutableListOf<PlaylistRepository.PlaylistActionCallback>()

    private val offline = MutableLiveData(false)

    private var reconnectsAtStart = 0L

    // Built on first use: the constructor observes a LiveData, which needs the instant executor rule.
    private val viewModel: PlaylistPageViewModel by lazy {
        PlaylistPageViewModel(mock(Application::class.java), repository, offline, reconnectsAtStart, pullEnvironment())
    }

    private val states = mutableListOf<SectionState?>()

    private fun songs(vararg ids: String) = ids.map { Child(it) }
    private fun ids(list: List<Child>?) = list?.map { it.id }
    private val state get() = viewModel.songsSectionState.value
    private val missingEvent get() = viewModel.playlistMissingEvent.value == true

    /** The page of [id], opened: the opening fetch is out (the first call of the list, as the fragment makes it). */
    private fun open(id: String = "p1") {
        viewModel.setPlaylist(Playlist(id, "Name of $id", 60, null))
        viewModel.songsSectionState.observeForever { states += it }
        viewModel.playlistSongLiveList.observeForever { }
    }

    // ---- opening: the server answered

    @Test
    fun theFirstLoadIsLoadingUntilItEnds() {
        open()

        assertEquals(SectionState.LOADING, state)
        assertEquals(1, opens.size)
    }

    @Test
    fun anAnswerShowsTheSongsWithNoNotice() {
        open()

        opens[0].answer(songs("a", "b"))

        assertEquals(listOf("a", "b"), ids(viewModel.songs().value))
        assertEquals(SectionState.DATA, state)
        assertFalse(missingEvent)
    }

    @Test
    fun anEmptyAnswerIsTheEmptyStateAndNotLoadingOrNotFound() {
        open()

        opens[0].answer(emptyList())

        assertEquals(SectionState.EMPTY, state)
        assertFalse("an empty playlist is not a gone one", missingEvent)
    }

    @Test
    fun theStateNeverFlashesEmptyBeforeTheOutcome() {
        open()

        opens[0].answer(emptyList())

        assertFalse("no EMPTY and no failure before the answer", states.take(states.indexOf(SectionState.EMPTY)).any { it != SectionState.LOADING })
    }

    // ---- opening: the server said the playlist is gone

    @Test
    fun error70RaisesTheMissingDialogOnce() {
        open()

        opens[0].gone()

        assertTrue(missingEvent)
        assertNull("nothing to show", viewModel.songs().value)
        // The playlist is gone and the page closes when the dialog's OK is tapped: with no list the
        // section stays in its loading appearance behind the dialog, and shows no failure.
        assertEquals(SectionState.LOADING, state)
    }

    @Test
    fun error70KeepsTheSavedSongsOnScreenUntilTheDialogIsClosed() {
        open()
        opens[0].failedWithSaved(songs("a"))
        viewModel.refreshSongs()

        opens[1].gone()

        assertTrue(missingEvent)
        assertEquals(listOf("a"), ids(viewModel.songs().value))
        assertEquals(SectionState.DATA, state)
    }

    // ---- opening: no usable answer never means "gone"

    @Test
    fun noUsableAnswerWithSavedSongsShowsThemWithCouldntUpdateAndNoDialog() {
        open()

        opens[0].failedWithSaved(songs("c1", "c2"))

        assertEquals(listOf("c1", "c2"), ids(viewModel.songs().value))
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
        assertFalse("no false \"Playlist not found\"", missingEvent)
    }

    @Test
    fun noUsableAnswerWithNothingSavedIsCouldntUpdateAndNoDialogAndNotLoading() {
        open()

        opens[0].failedWithNothing()

        assertNull(viewModel.songs().value)
        assertEquals(SectionState.NOTICE_ONLY, state)
        assertFalse("no false \"Playlist not found\"", missingEvent)
    }

    @Test
    fun aFailedLoadThatPostedNullIsStillNotMissingWhenNothingIsOnScreen() {
        // The old reading: a null with no list was taken for "gone". A null on its own is only error 70's
        // companion (the repository runs onMissing for it); the view model adds nothing.
        open()
        opens[0].live.value = null
        opens[0].onOutcome.accept(true)

        assertFalse(missingEvent)
        assertEquals(SectionState.NOTICE_ONLY, state)
    }

    @Test
    fun aFailedLoadOfAPageThatAlreadyShowsSongsKeepsThemWithCouldntUpdate() {
        open()
        opens[0].answer(songs("a", "b"))

        viewModel.refreshSongs()
        opens[1].onOutcome.accept(true)

        assertEquals(listOf("a", "b"), ids(viewModel.songs().value))
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
    }

    // ---- offline

    @Test
    fun offlineWithSavedSongsShowsThemWithNoNotice() {
        offline.value = true
        open()

        opens[0].failedWithSaved(songs("c1"))

        assertEquals(listOf("c1"), ids(viewModel.songs().value))
        assertEquals("the Offline chip already says it", SectionState.DATA, state)
    }

    @Test
    fun offlineWithNothingSavedIsNotAvailableOfflineAndNotLoading() {
        offline.value = true
        open()
        assertEquals("offline nothing can load", SectionState.UNAVAILABLE_OFFLINE, state)

        opens[0].failedWithNothing()

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state)
        assertFalse(missingEvent)
    }

    @Test
    fun leavingOfflineModeMovesTheStateByTheOutcome() {
        offline.value = true
        open()
        opens[0].failedWithSaved(songs("c1"))
        assertEquals(SectionState.DATA, state)

        offline.value = false

        assertEquals("online and the load failed: the notice", SectionState.DATA_WITH_NOTICE, state)
    }

    // ---- stale-while-revalidate: the saved songs come at once, the answer replaces them (AOS-7)

    private val doNothingOnWrite = object : PlaylistRepository.PlaylistActionCallback {
        override fun onSuccess() {}
        override fun onFailure() {}
    }

    @Test
    fun theSavedSongsAreShownAtOnceWhileTheServerHasNotAnswered() {
        open()
        assertEquals(SectionState.LOADING, state)

        opens[0].saved(songs("c1", "c2"))

        assertEquals(listOf("c1", "c2"), ids(viewModel.songs().value))
        assertEquals("saved songs on screen: data, not the loading look", SectionState.DATA, state)
        assertTrue(viewModel.isShowingSavedCopy)
        assertTrue("the load is still out", viewModel.isOpeningFetchOut)
        assertNull("the load has no outcome yet", viewModel.songsLoadFailed.value)
        assertFalse(missingEvent)
        assertEquals("the saved songs do not start a second fetch", 1, opens.size)
    }

    @Test
    fun theSavedSongsLeaveTheHeaderAsThePageWasOpened() {
        open()

        opens[0].saved(songs("c1", "c2"))

        assertEquals("Name of p1", viewModel.playlist!!.name)
        assertEquals(0, viewModel.playlist!!.songCount)
        assertEquals(60L, viewModel.playlist!!.duration)
    }

    @Test
    fun theAnswerReplacesTheSavedSongs() {
        open()
        opens[0].saved(songs("c1", "c2"))

        opens[0].answer(songs("a", "b", "c"))

        assertEquals(listOf("a", "b", "c"), ids(viewModel.songs().value))
        assertEquals(SectionState.DATA, state)
        assertFalse("the server confirmed the list", viewModel.isShowingSavedCopy)
        assertFalse(viewModel.isOpeningFetchOut)
        assertEquals(false, viewModel.songsLoadFailed.value)
    }

    @Test
    fun anEmptyAnswerReplacesTheSavedSongsWithTheEmptyState() {
        open()
        opens[0].saved(songs("c1"))

        opens[0].answer(emptyList())

        assertEquals(emptyList<String>(), ids(viewModel.songs().value))
        assertEquals(SectionState.EMPTY, state)
    }

    @Test
    fun error70AfterTheSavedSongsRaisesTheDialogAndKeepsThemUntilItIsClosed() {
        open()
        opens[0].saved(songs("c1"))

        opens[0].gone()

        assertTrue(missingEvent)
        assertEquals("the page closes with the dialog", listOf("c1"), ids(viewModel.songs().value))
        assertEquals(SectionState.DATA, state)
    }

    @Test
    fun noUsableAnswerAfterTheSavedSongsKeepsThemWithCouldntUpdateOnline() {
        open()
        opens[0].saved(songs("c1", "c2"))

        opens[0].onOutcome.accept(true)

        assertEquals(listOf("c1", "c2"), ids(viewModel.songs().value))
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
        assertFalse("no longer waiting for the server: the copy is the list now", viewModel.isShowingSavedCopy)
        assertFalse(missingEvent)
    }

    @Test
    fun noUsableAnswerAfterTheSavedSongsKeepsThemWithNoNoticeOffline() {
        offline.value = true
        open()
        opens[0].saved(songs("c1"))
        assertEquals(SectionState.DATA, state)

        opens[0].onOutcome.accept(true)

        assertEquals(listOf("c1"), ids(viewModel.songs().value))
        assertEquals("the Offline chip already says it", SectionState.DATA, state)
        assertFalse(viewModel.isShowingSavedCopy)
    }

    @Test
    fun aPullThatAnswersReplacesTheSavedSongsAndConfirmsThem() {
        open()
        opens[0].saved(songs("c1"))
        viewModel.pull.refresh(null)

        pulls[0].answer(songs("a", "b"))

        assertEquals(listOf("a", "b"), ids(viewModel.songs().value))
        assertFalse(viewModel.isShowingSavedCopy)
        assertEquals(SectionState.DATA, state)
    }

    @Test
    fun aSavedCopyThatArrivesAfterTheAnswerIsDropped() {
        open()
        opens[0].answer(songs("a", "b"))

        opens[0].saved(songs("old"))

        assertEquals(listOf("a", "b"), ids(viewModel.songs().value))
        assertFalse(viewModel.isShowingSavedCopy)
    }

    @Test
    fun aSavedCopyThatArrivesAfterAnEmptyAnswerIsDropped() {
        open()
        opens[0].answer(emptyList())

        opens[0].saved(songs("old"))

        assertEquals(emptyList<String>(), ids(viewModel.songs().value))
        assertEquals(SectionState.EMPTY, state)
    }

    @Test
    fun aSavedCopyThatArrivesAfterAPullAnsweredIsDropped() {
        open()
        viewModel.pull.refresh(null)
        pulls[0].answer(songs("a", "b"))

        opens[0].saved(songs("old"))

        assertEquals(listOf("a", "b"), ids(viewModel.songs().value))
    }

    @Test
    fun aSavedCopyThatArrivesAfterAQueuedEditIsDropped() {
        open()
        opens[0].answer(songs("a", "b"))
        viewModel.refreshSongs()
        viewModel.removeSong("p1", 0, doNothing)
        removes[0].onQueued()

        opens[1].saved(songs("old"))

        assertEquals("the durable edit remains visible", listOf("b"), ids(viewModel.songs().value))
        assertFalse(viewModel.isShowingSavedCopy)
    }

    @Test
    fun aRestoreNeedsAConfirmedBaseBeforeItCanBeQueued() {
        open()
        val result = object : PlaylistRepository.PlaylistActionCallback {
            var failed = false
            override fun onSuccess() {}
            override fun onFailure() { failed = true }
        }
        viewModel.restoreSong("p1", Child("a"), 0, result)
        assertFalse(viewModel.isWriting)
        assertTrue(result.failed)
        assertTrue(creates.isEmpty())

        opens[0].saved(songs("old"))

        assertEquals("the saved read is still eligible", listOf("old"), ids(viewModel.songs().value))
    }

    @Test
    fun aSavedCopyThatArrivesAfterQueuedRestoreIsDropped() {
        open()
        opens[0].answer(songs("b"))
        viewModel.refreshSongs()
        viewModel.restoreSong("p1", Child("a"), 0, doNothingOnWrite)
        creates[0].onQueued()
        assertEquals(listOf("a", "b"), ids(viewModel.songs().value))

        opens[1].saved(songs("old"))

        assertEquals(listOf("a", "b"), ids(viewModel.songs().value))
    }

    @Test
    fun aSavedCopyThatArrivesAfterThePageMovedToAnotherPlaylistIsDropped() {
        open("p1")
        viewModel.setPlaylist(Playlist("p2", "Name of p2", 60, null))
        viewModel.playlistSongLiveList.observeForever { }

        opens[0].saved(songs("old"))

        assertNull(viewModel.songs().value)
        assertEquals(SectionState.LOADING, state)
        assertFalse(viewModel.isShowingSavedCopy)
        opens[1].saved(songs("p2-saved"))
        assertEquals("the new page takes its own", listOf("p2-saved"), ids(viewModel.songs().value))
    }

    @Test
    fun aSavedCopyNeverReplacesAListAlreadyOnScreen() {
        open()
        opens[0].answer(songs("a", "b"))

        viewModel.refreshSongs() // the playlist changed elsewhere, or a kept playlist asks again
        opens[1].saved(songs("old"))

        assertEquals(listOf("a", "b"), ids(viewModel.songs().value))
        assertFalse(viewModel.isShowingSavedCopy)
    }

    @Test
    fun theSavedCopyOfAnOpeningThatAPullSupersededIsStillShown() {
        open()
        viewModel.pull.refresh(null)

        opens[0].saved(songs("c1"))

        assertEquals(listOf("c1"), ids(viewModel.songs().value))
        assertEquals(SectionState.DATA, state)
        pulls[0].fail()
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
    }

    // ---- an index write is never sent from the saved copy

    private class RecordedWrite : PlaylistRepository.AddToPlaylistCallback {
        var succeeded = 0
        var queued = 0
        var failed = 0
        var notConfirmed = 0
        override fun onSuccess() { succeeded++ }
        override fun onQueued() { queued++ }
        override fun onFailure() { failed++ }
        override fun onAllSkipped() {}
        override fun onListNotConfirmed() { notConfirmed++ }
    }

    @Test
    fun aRemoveFromSavedCopyIsQueuedAgainstItsObservedBase() {
        open()
        opens[0].saved(songs("c1", "c2"))
        val write = RecordedWrite()

        viewModel.removeSong("p1", 0, write)

        assertEquals(0, write.notConfirmed)
        assertEquals(0, write.failed + write.succeeded)
        assertEquals("the durable enqueue is deferred", 1, removes.size)
        assertEquals("the selected occurrence is projected locally", listOf("c2"), ids(viewModel.songs().value))
        removes[0].onQueued()
        assertEquals(1, write.queued)
        assertFalse(viewModel.isWriting)
        assertEquals(SectionState.DATA, state)
    }

    @Test
    fun aRemoveAfterTheAnswerPublishesItsDurablePendingProjection() {
        open()
        opens[0].saved(songs("c1", "c2"))
        opens[0].answer(songs("a", "b", "c"))
        val write = RecordedWrite()

        viewModel.removeSong("p1", 1, write)

        assertEquals(0, write.notConfirmed)
        assertEquals(1, removes.size)
        assertEquals(listOf("a", "c"), ids(viewModel.songs().value))
        removes[0].onQueued()
        assertEquals(1, write.queued)
        assertEquals(0, write.succeeded)
        assertEquals(listOf("a", "c"), ids(viewModel.songs().value))
    }

    @Test
    fun aRemoveWhenTheOpeningLoadFailedOnlineQueuesWithTheSavedBase() {
        open()
        opens[0].failedWithSaved(songs("c1", "c2"))
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
        val write = RecordedWrite()

        viewModel.removeSong("p1", 0, write)

        assertEquals(0, write.notConfirmed)
        assertEquals(1, removes.size)
        assertEquals(listOf("c2"), ids(viewModel.songs().value))
        removes[0].onQueued()
        assertEquals(1, write.queued)
    }

    @Test
    fun aRemoveWhileAReconnectReloadOfTheSavedCopyRunsQueuesTheObservedBase() {
        open()
        opens[0].failedWithSaved(songs("c1", "c2"))
        viewModel.onReconnects(1)
        val write = RecordedWrite()

        viewModel.removeSong("p1", 0, write)

        assertEquals(0, write.notConfirmed)
        assertEquals(1, removes.size)
        removes[0].onQueued()
        assertEquals(1, write.queued)
    }

    @Test
    fun aRemoveAfterAPullAnsweredOnTheSavedCopyWorks() {
        open()
        opens[0].failedWithSaved(songs("c1", "c2"))
        viewModel.pull.refresh(null)
        pulls[0].answer(songs("a", "b"))
        val write = RecordedWrite()

        viewModel.removeSong("p1", 0, write)

        assertEquals(0, write.notConfirmed)
        assertEquals(1, removes.size)
    }

    @Test
    fun aLegacyCallerCanReceiveDurableQueueThroughTheDefaultCallback() {
        open()
        opens[0].saved(songs("c1"))
        var failures = 0

        viewModel.removeSong("p1", 0, object : PlaylistRepository.AddToPlaylistCallback {
            override fun onSuccess() {}
            override fun onFailure() { failures++ }
            override fun onAllSkipped() {}
        })

        assertEquals(0, failures)
        assertEquals(1, removes.size)
        removes[0].onQueued()
        assertEquals(0, failures)
    }

    @Test
    fun aReopenedPageStartsWithNoSavedCopyShown() {
        open("p1")
        opens[0].saved(songs("c1"))
        assertTrue(viewModel.isShowingSavedCopy)

        viewModel.setPlaylist(Playlist("p2", "Name of p2", 60, null))

        assertFalse(viewModel.isShowingSavedCopy)
    }

    // ---- the opening fetch is made once

    @Test
    fun theFragmentAskingForTheListSeveralTimesStartsOneFetch() {
        viewModel.setPlaylist(Playlist("p1", "Name", 60, null))

        viewModel.playlistSongLiveList
        viewModel.playlistSongLiveList
        viewModel.playlistSongLiveList

        assertEquals(1, opens.size)
    }

    @Test
    fun aFailedOpeningIsAskedAgainWhenThePageIsOpenedAgain() {
        open()
        opens[0].failedWithNothing()

        viewModel.playlistSongLiveList

        assertEquals("nothing is on screen and no fetch is out", 2, opens.size)
    }

    // ---- a pull feeds the same outcome

    @Test
    fun aPullThatAnswersClearsCouldntUpdateAndReplacesTheSongs() {
        open()
        opens[0].failedWithSaved(songs("c1"))
        assertEquals(SectionState.DATA_WITH_NOTICE, state)

        viewModel.pull.refresh(null)
        pulls[0].answer(songs("a", "b"))

        assertEquals(listOf("a", "b"), ids(viewModel.songs().value))
        assertEquals(SectionState.DATA, state)
    }

    @Test
    fun aPullThatFailsKeepsTheSongsWithCouldntUpdate() {
        open()
        opens[0].answer(songs("a"))
        assertEquals(SectionState.DATA, state)

        viewModel.pull.refresh(null)
        pulls[0].fail()

        assertEquals(listOf("a"), ids(viewModel.songs().value))
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
    }

    @Test
    fun aPullThatFailsOnAPageWithNoSongsIsCouldntUpdate() {
        open()
        opens[0].failedWithNothing()
        offline.value = true
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state)

        offline.value = false
        viewModel.pull.refresh(null)
        pulls[0].fail()

        assertEquals(SectionState.NOTICE_ONLY, state)
    }

    @Test
    fun aPullThatAnswersEmptyAfterAFailureIsTheEmptyState() {
        open()
        opens[0].failedWithNothing()

        viewModel.pull.refresh(null)
        pulls[0].answer(emptyList())

        assertEquals(SectionState.EMPTY, state)
    }

    @Test
    fun aPullThatFindsThePlaylistGoneIsNotAFailure() {
        open()
        opens[0].answer(songs("a"))

        viewModel.pull.refresh(null)
        pulls[0].gone()

        assertTrue(missingEvent)
        assertEquals(SectionState.DATA, state)
    }

    // ---- reload after a reconnect

    @Test
    fun aReconnectAfterAFailedLoadAsksAgainWithNoSpinnerAndNoMessage() {
        open()
        opens[0].failedWithSaved(songs("c1"))
        var failures = 0
        val spinner = mutableListOf<Boolean?>()
        viewModel.pull.spinnerChanges().observeForever { spinner += it }

        viewModel.onReconnects(1)

        assertEquals("one reload, for the playlist on screen", listOf("p1"), pulls.map { it.id })
        assertEquals(listOf<Boolean?>(false), spinner)
        assertEquals("no spinner", false, viewModel.pull.spinning)
        assertEquals("the saved songs stay while it runs", listOf("c1"), ids(viewModel.songs().value))
        pulls[0].answer(songs("a", "b"))
        assertEquals(listOf("a", "b"), ids(viewModel.songs().value))
        assertEquals(SectionState.DATA, state)
        assertEquals(listOf<Boolean?>(false), spinner)
        assertEquals(0, failures)
    }

    @Test
    fun aReconnectReloadThatFailsAgainEndsInTheFailedState() {
        open()
        opens[0].failedWithNothing()

        viewModel.onReconnects(1)
        assertEquals("the retry is loading, not failed", SectionState.LOADING, state)
        pulls[0].fail()

        assertEquals("a state, not an endless Loading", SectionState.NOTICE_ONLY, state)
        assertFalse(missingEvent)
    }

    @Test
    fun aReconnectReloadThatFindsThePlaylistGoneRaisesTheDialog() {
        open()
        opens[0].failedWithNothing()

        viewModel.onReconnects(1)
        pulls[0].gone()

        assertTrue(missingEvent)
        assertEquals("gone, not failed: the dialog closes the page", SectionState.LOADING, state)
    }

    @Test
    fun aReconnectAfterALoadThatWentWellReloadsNothing() {
        open()
        opens[0].answer(songs("a"))

        viewModel.onReconnects(1)

        assertTrue(pulls.isEmpty())
    }

    @Test
    fun aReconnectWhileTheFirstLoadRunsReloadsNothing() {
        open()

        viewModel.onReconnects(1)

        assertTrue("no outcome yet is not a failure", pulls.isEmpty())
        assertEquals(1, opens.size)
    }

    @Test
    fun theReconnectCountIsReadWhenTheViewModelIsCreated() {
        reconnectsAtStart = 5
        open()
        opens[0].failedWithNothing()

        viewModel.onReconnects(5)
        assertTrue("the count the view model started with is not a reconnect", pulls.isEmpty())

        viewModel.onReconnects(6)
        assertEquals(1, pulls.size)
    }

    @Test
    fun oneReconnectReloadsOnce() {
        open()
        opens[0].failedWithNothing()

        viewModel.onReconnects(1)
        viewModel.onReconnects(1)

        assertEquals(1, pulls.size)
    }

    @Test
    fun aReconnectWhileAPullRunsReloadsNothing() {
        open()
        opens[0].failedWithNothing()
        viewModel.pull.refresh(null)

        viewModel.onReconnects(1)

        assertEquals("the pull's own outcome comes", 1, pulls.size)
    }

    @Test
    fun aReconnectOfAPageWithNoPlaylistDoesNothing() {
        viewModel.onReconnects(1)

        assertTrue(pulls.isEmpty() && opens.isEmpty())
    }

    // ---- the guards still hold

    @Test
    fun anAnswerDroppedBecauseAWriteIsOutDoesNotChangeTheOutcome() {
        open()
        opens[0].answer(songs("a", "b"))
        viewModel.pull.refresh(null)
        pulls[0].fail()
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
        viewModel.refreshSongs()
        viewModel.removeSong("p1", 0, object : PlaylistRepository.AddToPlaylistCallback {
            override fun onSuccess() {}
            override fun onFailure() {}
            override fun onAllSkipped() {}
        })
        assertTrue(viewModel.isWriting)
        val shorter = viewModel.songs().value

        opens[1].answer(songs("a", "b"))

        assertEquals("the older list does not replace the one the write shows", shorter, viewModel.songs().value)
        assertEquals("a dropped answer says nothing about the load", SectionState.DATA_WITH_NOTICE, state)
    }

    @Test
    fun aFailureOfAFetchThatANewerOneSupersededSaysNothing() {
        open()
        viewModel.pull.refresh(null) // newer than the opening fetch

        opens[0].failedWithNothing()

        assertEquals("the pull is still to say how the load went", SectionState.LOADING, state)
        pulls[0].answer(songs("a"))
        assertEquals(SectionState.DATA, state)
    }

    @Test
    fun aSavedListOfAnOpeningThatAPullSupersededIsStillShownButItsFailureSaysNothing() {
        open()
        viewModel.pull.refresh(null)

        opens[0].failedWithSaved(songs("c1")) // a list beats none until the newest lands

        assertEquals(listOf("c1"), ids(viewModel.songs().value))
        assertEquals("the pull is still to say how the load went", SectionState.DATA, state)
        pulls[0].answer(songs("a", "b"))
        assertEquals(SectionState.DATA, state)
    }

    @Test
    fun anOutcomeThatEndsAfterThePageMovedToAnotherPlaylistTouchesNothingThere() {
        open("p1")
        viewModel.setPlaylist(Playlist("p2", "Name of p2", 60, null))
        viewModel.playlistSongLiveList.observeForever { }
        assertEquals(SectionState.LOADING, state)

        opens[0].failedWithSaved(songs("old"))
        opens[0].onMissing.run()

        assertEquals("the old page's list and failure are not the new page's", SectionState.LOADING, state)
        assertNull(viewModel.songs().value)
        assertFalse("the old playlist's missing flow raises nothing on p2", missingEvent)
    }

    @Test
    fun aPullOfAnotherPlaylistThatEndsLateTouchesNothingEither() {
        open("p1")
        opens[0].answer(songs("a"))
        viewModel.pull.refresh(null)
        viewModel.setPlaylist(Playlist("p2", "Name of p2", 60, null))
        viewModel.playlistSongLiveList.observeForever { }

        pulls[0].fail()

        assertEquals(SectionState.LOADING, state)
    }

    @Test
    fun aNewPageStartsLoadingAndNotFailed() {
        open("p1")
        opens[0].failedWithNothing()
        assertEquals(SectionState.NOTICE_ONLY, state)

        viewModel.setPlaylist(Playlist("p2", "Name of p2", 60, null))

        assertEquals(SectionState.LOADING, state)
    }

    @Test
    fun theSamePlaylistOpenedAgainKeepsItsStateAndItsFetch() {
        open()
        opens[0].failedWithSaved(songs("c1"))

        viewModel.setPlaylist(Playlist("p1", "Name of p1", 60, null)) // a rotation

        assertEquals(SectionState.DATA_WITH_NOTICE, state)
        assertEquals(1, opens.size)
    }

    @Test
    fun freshReopenReadsRoomAndPublishesNewDetailWithoutMutatingNavigationModels() {
        open()
        opens[0].answer(songs("old"), Playlist("p1", "Earlier", 50, null).also { it.songCount = 1 })
        val nav = Playlist("p1", "Catalogue", 99, null).also { it.songCount = 2 }
        viewModel.setPlaylist(nav, true)
        assertEquals(2, opens.size)
        assertNull(viewModel.songs().value)
        opens[1].saved(songs("saved"))
        assertEquals(listOf("saved"), ids(viewModel.songs().value))
        opens[1].answer(songs("fresh", "new"), Playlist("p1", "Server", 222, null).also { it.songCount = 2 })
        assertEquals(listOf("fresh", "new"), ids(viewModel.songs().value))
        assertEquals("Server", viewModel.playlist.name)
        assertEquals(222L, viewModel.playlist.duration)
        assertEquals("Catalogue", nav.name)
        assertEquals(99L, nav.duration)
        // Recreated view receives old args but keeps the fresh owned model and does not refetch.
        viewModel.setPlaylist(nav, false)
        assertEquals("Server", viewModel.playlist.name)
        assertEquals(222L, viewModel.playlist.duration)
        assertEquals(2, opens.size)
    }

    @Test
    fun reopenWithSameCountAndDurationStillRefreshesReplacedTracks() {
        open()
        val summary = Playlist("p1", "Same", 100, null).also { it.songCount = 2 }
        opens[0].answer(songs("a", "b"), summary)
        viewModel.setPlaylist(summary, true)
        assertEquals(2, opens.size)
        opens[1].saved(songs("a", "b"))
        opens[1].answer(songs("b", "c"), summary)
        assertEquals(listOf("b", "c"), ids(viewModel.songs().value))
    }

    @Test
    fun earlierInFlightOpeningCannotWinAfterReopen() {
        open()
        opens[0].saved(songs("saved"))
        viewModel.setPlaylist(Playlist("p1", "New catalogue", 200, null).also { it.songCount = 2 }, true)
        assertEquals(2, opens.size)
        opens[1].saved(songs("saved"))
        opens[0].answer(songs("stale"), Playlist("p1", "Stale", 1, null))
        assertEquals(listOf("saved"), ids(viewModel.songs().value))
        opens[1].answer(songs("new", "newer"), Playlist("p1", "Fresh", 200, null).also { it.songCount = 2 })
        assertEquals(listOf("new", "newer"), ids(viewModel.songs().value))
        assertEquals("Fresh", viewModel.playlist.name)
    }

    // ---- a write that succeeded means the server answered

    private val doNothing = object : PlaylistRepository.AddToPlaylistCallback {
        override fun onSuccess() {}
        override fun onFailure() {}
        override fun onAllSkipped() {}
    }

    /**
     * A page whose list is the server's (an answer), with the last load failed: a pull that failed.
     * A remove is allowed from it, unlike from the saved copy.
     */
    private fun answeredListWithAFailedLoad(vararg ids: String) {
        open()
        opens[0].answer(songs(*ids))
        viewModel.pull.refresh(null)
        pulls[0].fail()
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
    }

    @Test
    fun aQueuedRemoveOfTheLastSongAfterAFailedLoadKeepsTheRefreshNoticeUntilServerConfirmation() {
        answeredListWithAFailedLoad("a")

        viewModel.removeSong("p1", 0, doNothing)
        removes[0].onQueued()

        assertEquals(emptyList<String>(), ids(viewModel.songs().value))
        assertEquals(SectionState.NOTICE_ONLY, state)
    }

    @Test
    fun aQueuedRemoveAfterAFailedLoadKeepsTheRefreshNoticeOverRemainingSongs() {
        answeredListWithAFailedLoad("a", "b")

        viewModel.removeSong("p1", 0, doNothing)
        removes[0].onQueued()

        assertEquals(listOf("b"), ids(viewModel.songs().value))
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
    }

    @Test
    fun aFailedRemoveKeepsTheFailureState() {
        answeredListWithAFailedLoad("a")

        viewModel.removeSong("p1", 0, doNothing)
        removes[0].onFailure()

        assertEquals("the row comes back", listOf("a"), ids(viewModel.songs().value))
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
    }

    @Test
    fun aFailedRemoveOfTheLastSongKeepsTheFailureStateEvenWhileTheRowIsOut() {
        answeredListWithAFailedLoad("a")

        viewModel.removeSong("p1", 0, doNothing)

        assertEquals("nothing answered yet", SectionState.NOTICE_ONLY, state)
        removes[0].onFailure()
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
    }

    @Test
    fun aQueuedRestoreAfterAFailedLoadKeepsTheRefreshNoticeUntilConfirmation() {
        open()
        opens[0].failedWithSaved(songs("b"))
        viewModel.restoreSong("p1", Child("a"), 0, object : PlaylistRepository.PlaylistActionCallback {
            override fun onSuccess() {}
            override fun onFailure() {}
        })
        creates[0].onQueued()

        assertEquals(listOf("a", "b"), ids(viewModel.songs().value))
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
    }

    @Test
    fun aQueuedWriteAfterALoadThatWentWellKeepsTheAvailableState() {
        open()
        opens[0].answer(songs("a", "b"))

        viewModel.removeSong("p1", 0, doNothing)
        removes[0].onQueued()

        assertEquals(SectionState.DATA, state)
    }

    @Test
    fun theFragmentsOtherReadsOfTheListAreNotTheOpeningFetch() {
        open()
        opens[0].answer(songs("a", "b"))

        // A write's own reads use the old call and never feed the load outcome.
        viewModel.removeSong("p1", 0, object : PlaylistRepository.AddToPlaylistCallback {
            override fun onSuccess() {}
            override fun onFailure() {}
            override fun onAllSkipped() {}
        })

        assertEquals(SectionState.DATA, state)
        assertEquals(1, opens.size)
    }

    @Test
    fun durablePendingTrackProjectionWinsOnReopenUntilAcknowledgedDetailArrives() {
        open()
        val saved = songs("a", "b")
        val pending = songs("b", "c")
        opens[0].answer(saved)

        // The fragment applies PlaylistMetadataBridge's durable projection to the ViewModel.
        viewModel.setPendingTracks(pending, true)
        viewModel.setPlaylist(Playlist("p1", "Name", 60, null), true)
        opens[1].saved(saved)
        opens[1].answer(saved)

        assertEquals(listOf("b", "c"), ids(viewModel.songs().value))

        // A fresh detail after acknowledgement replaces the projection on the next open.
        viewModel.setPendingTracks(null, false)
        viewModel.setPlaylist(Playlist("p1", "Name", 60, null), true)
        opens[2].saved(saved)
        opens[2].answer(pending)

        assertEquals(listOf("b", "c"), ids(viewModel.songs().value))
    }
    @Test
    fun resolvedEmptyServerSnapshotWaitsForPendingObserverAndRejectsOlderFetch() {
        open()
        viewModel.setPendingMetadata("Draft", true, "metadata:1")
        viewModel.setPendingTracks(songs("draft"), true, "tracks:1")
        val trackGeneration = viewModel.trackEditGeneration
        val metadataGeneration = viewModel.metadataEditGeneration
        val page = viewModel.pageGeneration
        viewModel.showResolvedServerVersion("p1", com.gesaracino.cithara.library.playlist.PlaylistResolvedSnapshot(emptyList(), "Server"),
            trackGeneration, metadataGeneration, page)
        assertEquals(listOf("draft"), ids(viewModel.songs().value))
        viewModel.setPendingMetadata(null, false, null)
        viewModel.setPendingTracks(null, false, null)
        assertEquals("Server", viewModel.playlist.name)
        assertEquals(emptyList<String>(), ids(viewModel.songs().value))
        opens[0].answer(songs("stale"), Playlist("p1", "Stale", 60, null))
        assertEquals(emptyList<String>(), ids(viewModel.songs().value))
        assertEquals("Server", viewModel.playlist.name)
    }

    @Test
    fun newerRevisionsWithIdenticalVisibleValuesRejectOldResolution() {
        open()
        val tracks = songs("draft")
        viewModel.setPendingMetadata("Draft", true, "metadata:1")
        viewModel.setPendingTracks(tracks, true, "tracks:1")
        val trackGeneration = viewModel.trackEditGeneration
        val metadataGeneration = viewModel.metadataEditGeneration
        val page = viewModel.pageGeneration
        viewModel.setPendingMetadata("Draft", true, "metadata:2")
        viewModel.setPendingTracks(tracks, true, "tracks:2")
        viewModel.showResolvedServerVersion("p1", com.gesaracino.cithara.library.playlist.PlaylistResolvedSnapshot(emptyList(), "Server"),
            trackGeneration, metadataGeneration, page)
        viewModel.setPendingMetadata(null, false, null)
        viewModel.setPendingTracks(null, false, null)
        assertEquals("Draft", viewModel.playlist.name)
        assertEquals(listOf("draft"), ids(viewModel.songs().value))
    }


    @Test
    fun anEmptyAnswerDoesNotReplaceTheListOnScreenWhileQueuedTrackChangesHaveNoProjectionYet() {
        open()
        opens[0].answer(songs("a", "b", "c"))

        // A track removal was queued offline: the page knows the change is pending, but the saved projection has not
        // emitted yet. A read that ends meanwhile answers with the list from before it (an empty flash).
        viewModel.setPendingTracks(null, true, "tracks:1")
        viewModel.refreshSongs()
        opens[1].answer(emptyList())

        assertEquals("the list stays until the projection emits", listOf("a", "b", "c"), ids(viewModel.songs().value))
        assertEquals(SectionState.DATA, state)

        viewModel.setPendingTracks(songs("b", "c"), true, "tracks:1")
        assertEquals(listOf("b", "c"), ids(viewModel.songs().value))
    }

    @Test
    fun anEmptyAnswerStillShowsWhenNoTrackChangeIsPending() {
        open()
        opens[0].answer(songs("a", "b"))
        viewModel.refreshSongs()
        opens[1].answer(emptyList())
        assertEquals(emptyList<String>(), ids(viewModel.songs().value))
        assertEquals(SectionState.EMPTY, state)
    }
}
