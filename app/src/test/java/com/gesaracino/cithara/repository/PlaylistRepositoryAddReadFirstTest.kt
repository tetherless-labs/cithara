package com.gesaracino.cithara.repository

import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.dao.PinnedPlaylistDao
import com.gesaracino.cithara.database.dao.PlaylistDao
import com.gesaracino.cithara.database.dao.PlaylistSongDao
import com.gesaracino.cithara.database.dao.SyncedPlaylistDao
import com.gesaracino.cithara.library.playlist.PlaylistCatalogueGateway
import com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge
import com.gesaracino.cithara.library.remote.FakeCall
import com.gesaracino.cithara.library.remote.rawResponse
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.api.playlist.PlaylistClient
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Error
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.PlaylistWithSongs
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.ui.feedback.OfflineNotice
import com.gesaracino.cithara.util.Preferences
import okhttp3.Request
import okio.Timeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.whenever
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import java.io.IOException
import java.util.function.BiConsumer
import java.util.function.Consumer

/**
 * An add with duplicates off to a playlist the phone holds no copy of reads the playlist first (one call, 5 s), saves
 * the answer and only then queues the add, so the message is true. The server client, the outbox bridge and the
 * outbox's own duplicate filter are fakes; the timeout is run by the test.
 */
class PlaylistRepositoryAddReadFirstTest {
    @get:org.junit.Rule val instantTaskExecutorRule = androidx.arch.core.executor.testing.InstantTaskExecutorRule()

    private val realOffline = OfflineNotice.offlineSource
    private val realSignIn = OfflineNotice.signInNeededSource
    private val realProblem = OfflineNotice.serverProblemSource

    @Before fun online() {
        OfflineNotice.offlineSource = { false }
        OfflineNotice.signInNeededSource = { false }
        OfflineNotice.serverProblemSource = { null }
    }

    @After fun restore() {
        OfflineNotice.offlineSource = realOffline
        OfflineNotice.signInNeededSource = realSignIn
        OfflineNotice.serverProblemSource = realProblem
    }

    /** A call that answers when the test says so. */
    private class Held : Call<ApiResponse> {
        var callback: Callback<ApiResponse>? = null
        override fun enqueue(callback: Callback<ApiResponse>) { this.callback = callback }
        override fun execute(): Response<ApiResponse> = throw UnsupportedOperationException()
        override fun isExecuted() = callback != null
        override fun cancel() {}
        override fun isCanceled() = false
        override fun clone(): Call<ApiResponse> = this
        override fun request(): Request = Request.Builder().url("http://localhost/").build()
        override fun timeout(): Timeout = Timeout.NONE
    }

    private class Recorder : PlaylistRepository.AddToPlaylistCallback {
        val calls = mutableListOf<String>()
        override fun onSuccess() { calls += "success" }
        override fun onFailure() { calls += "failure" }
        override fun onAllSkipped() { calls += "allSkipped" }
        override fun onQueued() { calls += "queued" }
        override fun onQueuedUnchecked() { calls += "unchecked" }
        override fun onPartlySkipped(added: Int, asked: Int) { calls += "partly $added/$asked" }
    }

    private fun answer(vararg ids: String): Response<ApiResponse> = Response.success(ApiResponse().apply {
        subsonicResponse.status = ResponseStatus.OK
        subsonicResponse.playlist = PlaylistWithSongs("p1", ids.map { Child(it) }).apply { songCount = ids.size }
    }, rawResponse())

    private fun notFound(): Response<ApiResponse> = Response.success(ApiResponse().apply {
        subsonicResponse.status = ResponseStatus.FAILED
        subsonicResponse.error = Error().apply { code = 70 }
    }, rawResponse())

    private fun deliver(call: Held, response: Response<ApiResponse>) = call.callback!!.onResponse(call, response)

    /** What one run did: the add's answers, the rows the fake outbox holds, the copies saved, the calls made. */
    private class Run(val recorder: Recorder = Recorder()) {
        val rows = mutableListOf<List<String>>()
        val savedCopies = mutableListOf<List<String>>()
        val timeouts = mutableListOf<Runnable>()
        var hasBaseCalls = 0
        var enqueues = 0
        lateinit var playlistDao: PlaylistDao
    }

    private var activeServerId: String? = "s1"

    private fun <T> withAdd(
        hasBase: Boolean = false,
        allowDuplicates: Boolean = false,
        call: Call<ApiResponse>,
        pageRead: Call<ApiResponse> = FakeCall(),
        block: (PlaylistRepository, Run) -> T,
    ): T {
        val run = Run()
        val playlistDao = mock(PlaylistDao::class.java).also { run.playlistDao = it }
        val database = mock(AppDatabase::class.java).also {
            whenever(it.playlistDao()).thenReturn(playlistDao)
            whenever(it.playlistSongDao()).thenReturn(mock(PlaylistSongDao::class.java))
            whenever(it.pinnedPlaylistDao()).thenReturn(mock(PinnedPlaylistDao::class.java))
            whenever(it.syncedPlaylistDao()).thenReturn(mock(SyncedPlaylistDao::class.java))
            whenever(it.librarySavedSongListDao()).thenReturn(mock(com.gesaracino.cithara.database.library.dao.LibrarySavedSongListDao::class.java))
            whenever(it.outboxDao()).thenReturn(mock(com.gesaracino.cithara.database.outbox.OutboxDao::class.java))
        }
        val playlistClient = mock(PlaylistClient::class.java)
        whenever(playlistClient.getPlaylistFresh("p1")).thenReturn(call)
        whenever(playlistClient.getPlaylist("p1")).thenReturn(pageRead)
        val subsonic = mock(Subsonic::class.java)
        whenever(subsonic.playlistClient).thenReturn(playlistClient)
        val changes = com.gesaracino.cithara.library.sync.ServerChangeCounter()
        val gateway = mock(PlaylistCatalogueGateway::class.java)
        doAnswer { invocation -> invocation.getArgument<Runnable>(2).run(); true }
            .whenever(gateway).commitDetailBlocking(any(), any(), any())
        doAnswer { invocation -> invocation.getArgument<Runnable?>(2)?.run(); null }
            .whenever(gateway).acceptedMutation(any(), any(), anyOrNull())

        mockStatic(App::class.java).use { app ->
            app.`when`<Subsonic> { App.getSubsonicClientInstance(false) }.thenReturn(subsonic)
            mockStatic(AppDatabase::class.java).use { db ->
                db.`when`<AppDatabase> { AppDatabase.getInstance() }.thenReturn(database)
                mockStatic(Preferences::class.java).use { prefs ->
                    prefs.`when`<String?> { Preferences.getServerId() }.thenAnswer { activeServerId }
                    prefs.`when`<Boolean> { Preferences.allowPlaylistDuplicates() }.thenReturn(allowDuplicates)
                    mockStatic(PlaylistMetadataBridge::class.java).use { bridge ->
                        bridge.`when`<Unit> { PlaylistMetadataBridge.hasBase(any(), any()) }.thenAnswer {
                            run.hasBaseCalls++
                            (it.arguments[1] as Consumer<Boolean>).accept(hasBase)
                        }
                        // The outbox's own filter: songs the saved copy holds are dropped; nothing queued is no row.
                        bridge.`when`<Unit> {
                            PlaylistMetadataBridge.enqueueTracks(any(), any(), anyOrNull(), anyOrNull(), any(), anyOrNull(), any(),
                                any(), any(), any<BiConsumer<Boolean, Int>>())
                        }.thenAnswer {
                            run.enqueues++
                            @Suppress("UNCHECKED_CAST") val additions = (it.arguments[4] as List<Child>).map { c -> c.id }
                            val allowDup = it.arguments[8] as Boolean
                            val copy = run.savedCopies.lastOrNull()
                            val queued = if (allowDup || copy == null) additions else additions.filter { id -> id !in copy }
                            if (queued.isNotEmpty()) run.rows += queued
                            @Suppress("UNCHECKED_CAST")
                            (it.arguments[9] as BiConsumer<Boolean, Int>).accept(true, queued.size)
                        }
                        val repository = object : PlaylistRepository(changes) {
                            override fun catalogueGateway() = gateway
                            override fun executeCacheWrite(work: Runnable) = work.run()
                            override fun runOnMain(work: Runnable) = work.run()
                            override fun postDelayedOnMain(work: Runnable, delayMillis: Long) {
                                assertEquals(AddToPlaylistRead.WAIT_MILLIS, delayMillis)
                                run.timeouts += work
                            }
                            override fun savePlaylistDetail(serverId: String, playlist: Playlist, songs: List<Child>) {
                                run.savedCopies += songs.map { it.id }
                            }
                        }
                        return block(repository, run)
                    }
                }
            }
        }
    }

    private fun add(repository: PlaylistRepository, run: Run, vararg ids: String) =
        repository.addSongsToPlaylistModels("p1", ids.map { Child(it) }, null, run.recorder)

    @Test fun theReadOfAnAddOvertakenByALaterReadDoesNotSaveOverItsList() {
        val call = Held()
        val pageRead = Held()
        withAdd(call = call, pageRead = pageRead) { repo, run ->
            add(repo, run, "b")
            repo.getPlaylistSongs("p1", true)
            deliver(pageRead, answer("a", "b"))
            deliver(call, answer("a"))

            assertEquals(listOf(listOf("a", "b")), run.savedCopies)
            assertEquals("the add sees the newer list", listOf("allSkipped"), run.recorder.calls)
        }
    }

    @Test fun noCopyAndTheAnswerHoldsTheSongIsAllSkippedAndNoRowIsQueued() {
        val call = Held()
        withAdd(call = call) { repo, run ->
            add(repo, run, "b")
            assertEquals("nothing is queued before the answer", 0, run.enqueues)
            deliver(call, answer("a", "b"))
            assertEquals(listOf("allSkipped"), run.recorder.calls)
            assertEquals(listOf(listOf("a", "b")), run.savedCopies)
            assertTrue(run.rows.isEmpty())
        }
    }

    @Test fun noCopyAndTheAnswerLacksTheSongIsQueuedOnceAndSaysSo() {
        val call = Held()
        withAdd(call = call) { repo, run ->
            add(repo, run, "b")
            deliver(call, answer("a"))
            assertEquals(listOf("queued"), run.recorder.calls)
            assertEquals(listOf(listOf("b")), run.rows)
        }
    }

    @Test fun aMixedAddIsQueuedWithTheNewSongsOnlyAndReportsTheCounts() {
        val call = Held()
        withAdd(call = call) { repo, run ->
            add(repo, run, "a", "b")
            deliver(call, answer("a"))
            assertEquals(listOf("partly 1/2"), run.recorder.calls)
            assertEquals(listOf(listOf("b")), run.rows)
        }
    }

    @Test fun noAnswerInFiveSecondsQueuesUncheckedAndALateAnswerIsOnlyCached() {
        val call = Held()
        withAdd(call = call) { repo, run ->
            add(repo, run, "b")
            assertEquals(1, run.timeouts.size)
            run.timeouts.single().run()
            assertEquals(listOf("unchecked"), run.recorder.calls)
            assertEquals(1, run.enqueues)
            deliver(call, answer("a", "b"))
            assertEquals("no second message", listOf("unchecked"), run.recorder.calls)
            assertEquals("no second enqueue", 1, run.enqueues)
            assertEquals("the late answer is still cached", listOf(listOf("a", "b")), run.savedCopies)
        }
    }

    @Test fun theTimeoutAfterTheAnswerDoesNothing() {
        val call = Held()
        withAdd(call = call) { repo, run ->
            add(repo, run, "b")
            deliver(call, answer("a"))
            run.timeouts.single().run()
            assertEquals(listOf("queued"), run.recorder.calls)
            assertEquals(1, run.enqueues)
        }
    }

    @Test fun aTransportFailureQueuesUnchecked() {
        withAdd(call = FakeCall(failure = IOException("offline"))) { repo, run ->
            add(repo, run, "b")
            assertEquals(listOf("unchecked"), run.recorder.calls)
            assertEquals(listOf(listOf("b")), run.rows)
        }
    }

    @Test fun aSubsonicErrorOtherThan70QueuesUnchecked() {
        val failed = Response.success(ApiResponse().apply {
            subsonicResponse.status = ResponseStatus.FAILED
            subsonicResponse.error = Error().apply { code = 40 }
        }, rawResponse())
        withAdd(call = FakeCall(failed)) { repo, run ->
            add(repo, run, "b")
            assertEquals(listOf("unchecked"), run.recorder.calls)
        }
    }

    @Test fun anAnswerForAnotherServerQueuesUncheckedAndIsNotCached() {
        val call = Held()
        activeServerId = "s1"
        try {
            withAdd(call = call) { repo, run ->
                add(repo, run, "b")
                activeServerId = "s2"
                deliver(call, answer("a", "b"))
                assertEquals(listOf("unchecked"), run.recorder.calls)
                assertTrue(run.savedCopies.isEmpty())
            }
        } finally { activeServerId = "s1" }
    }

    @Test fun error70QueuesNothingAndFailsAndRemovesThePlaylistLocally() {
        withAdd(call = FakeCall(notFound())) { repo, run ->
            add(repo, run, "b")
            assertEquals(listOf("failure"), run.recorder.calls)
            assertEquals(0, run.enqueues)
            verify(run.playlistDao).deleteById("s1", "p1")
        }
    }

    @Test fun aPlaylistTheOutboxHoldsACopyOfIsNotReadAndIsQueuedAsBefore() {
        val call = Held()
        withAdd(hasBase = true, call = call) { repo, run ->
            add(repo, run, "b")
            assertEquals(null, call.callback)
            assertEquals(listOf("queued"), run.recorder.calls)
        }
    }

    @Test fun withDuplicatesAllowedThereIsNoReadAndNoQuestionToTheOutbox() {
        val call = Held()
        withAdd(allowDuplicates = true, call = call) { repo, run ->
            add(repo, run, "b")
            assertEquals(null, call.callback)
            assertEquals(0, run.hasBaseCalls)
            assertEquals(listOf("queued"), run.recorder.calls)
        }
    }

    @Test fun offlineThereIsNoReadAndTheAddIsQueuedAsBefore() {
        OfflineNotice.offlineSource = { true }
        val call = Held()
        withAdd(call = call) { repo, run ->
            add(repo, run, "b")
            assertEquals(null, call.callback)
            assertEquals(0, run.hasBaseCalls)
            assertEquals(listOf("queued"), run.recorder.calls)
        }
    }

    @Test fun whileASignInIsNeededThereIsNoRead() {
        OfflineNotice.signInNeededSource = { true }
        val call = Held()
        withAdd(call = call) { repo, run ->
            add(repo, run, "b")
            assertEquals(null, call.callback)
            assertEquals(listOf("queued"), run.recorder.calls)
        }
    }

    @Test fun aLocalPlaylistIsNeverRead() {
        val call = Held()
        withAdd(call = call) { repo, run ->
            repo.addSongsToPlaylistModels("local-playlist:1", listOf(Child("b")), null, run.recorder)
            assertEquals(null, call.callback)
            assertEquals(0, run.hasBaseCalls)
            assertEquals(listOf("queued"), run.recorder.calls)
        }
    }

    @Test fun classifyReadTellsAnswerNotFoundAndFailureApart() {
        assertEquals(AddToPlaylistRead.Fetch.ANSWER, PlaylistRepository.classifyRead(answer("a"), "p1", true))
        assertEquals(AddToPlaylistRead.Fetch.FAILURE, PlaylistRepository.classifyRead(answer("a"), "p1", false))
        assertEquals(AddToPlaylistRead.Fetch.FAILURE, PlaylistRepository.classifyRead(answer("a"), "other", true))
        assertEquals(AddToPlaylistRead.Fetch.NOT_FOUND, PlaylistRepository.classifyRead(notFound(), "p1", true))
        val cached = Response.success(answer("a").body(), rawResponse(fromNetwork = false))
        assertEquals(AddToPlaylistRead.Fetch.FAILURE, PlaylistRepository.classifyRead(cached, "p1", true))
        assertEquals(AddToPlaylistRead.Fetch.FAILURE, PlaylistRepository.classifyRead(null, "p1", true))
    }
}
