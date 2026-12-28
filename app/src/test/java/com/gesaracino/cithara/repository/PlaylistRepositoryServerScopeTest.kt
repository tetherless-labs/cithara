package com.gesaracino.cithara.repository

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.library.playlist.PlaylistCatalogueGateway
import com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.database.dao.PinnedPlaylistDao
import com.gesaracino.cithara.database.dao.PlaylistDao
import com.gesaracino.cithara.database.dao.PlaylistSongDao
import com.gesaracino.cithara.database.dao.SyncedPlaylistDao
import com.gesaracino.cithara.library.remote.FakeCall
import com.gesaracino.cithara.model.PlaylistSong
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.api.playlist.PlaylistClient
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Error
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.PlaylistWithSongs
import com.gesaracino.cithara.subsonic.models.Playlists
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.util.Preferences
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Timeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.whenever
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import java.io.IOException
import java.util.function.Consumer
import java.util.function.BiConsumer

/**
 * The server scoping of playlist detail and mutation calls (P5-T3): the session-client race guard
 * (D-10), cached songs served on failure, and deletion limited to one server. The retrofit client
 * is mocked behind `App` and the DAOs are mocks;
 * the table writes run on the calling thread.
 */
class PlaylistRepositoryServerScopeTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    /** What `Preferences.getServerId()` returns right now; a test changes it to switch the server. */
    private var activeServerId: String? = SERVER
    private val queuedDeleteCallbacks = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()

    /** Answers like [FakeCall], after the active server was switched to [switchTo] (a response that arrives late). */
    private inner class SwitchingCall(private val switchTo: String?, private val inner: Call<ApiResponse>) : Call<ApiResponse> {
        override fun enqueue(callback: Callback<ApiResponse>) {
            activeServerId = switchTo
            inner.enqueue(callback)
        }

        override fun execute(): Response<ApiResponse> = throw UnsupportedOperationException()
        override fun isExecuted() = false
        override fun cancel() {}
        override fun isCanceled() = false
        override fun clone(): Call<ApiResponse> = SwitchingCall(switchTo, inner.clone())
        override fun request(): Request = Request.Builder().url("http://localhost/").build()
        override fun timeout(): Timeout = Timeout.NONE
    }

    private class Tables {
        val cachedPlaylist = Playlist("p1").also { it.lastPlayed = 999; it.serverId = SERVER }
        val playlistDao: PlaylistDao = mock(PlaylistDao::class.java).also {
            whenever(it.getAllSync(SERVER)).thenReturn(listOf(cachedPlaylist))
        }
        val songDao: PlaylistSongDao = mock(PlaylistSongDao::class.java)
        val pinnedDao: PinnedPlaylistDao = mock(PinnedPlaylistDao::class.java)
        val syncedDao: SyncedPlaylistDao = mock(SyncedPlaylistDao::class.java)
        val savedLists = mock(com.gesaracino.cithara.database.library.dao.LibrarySavedSongListDao::class.java)
        val outbox = mock(com.gesaracino.cithara.database.outbox.OutboxDao::class.java)
        val playlistClient = mock(PlaylistClient::class.java)
        val database: AppDatabase = mock(AppDatabase::class.java).also {
            whenever(it.playlistDao()).thenReturn(playlistDao)
            whenever(it.playlistSongDao()).thenReturn(songDao)
            whenever(it.pinnedPlaylistDao()).thenReturn(pinnedDao)
            whenever(it.syncedPlaylistDao()).thenReturn(syncedDao)
            whenever(it.librarySavedSongListDao()).thenReturn(savedLists)
            whenever(it.outboxDao()).thenReturn(outbox)
        }

        fun cachedSongs(vararg ids: String) {
            whenever(songDao.getSongsForPlaylistSync(SERVER, "p1")).thenReturn(
                ids.map { PlaylistSong("p1", it, "Title $it", "Artist", "Album", 1, null, 100, null, null) }
            )
        }
    }

    private fun <T> withRepository(
        tables: Tables = Tables(),
        playlistCall: Call<ApiResponse> = FakeCall(),
        deleteCall: Call<ApiResponse> = FakeCall(),
        queueMain: MutableList<Runnable>? = null,
        queueWrites: MutableList<Runnable>? = null,
        changes: com.gesaracino.cithara.library.sync.ServerChangeCounter = com.gesaracino.cithara.library.sync.ServerChangeCounter(),
        block: (PlaylistRepository) -> T,
    ): T {
        val playlistClient = tables.playlistClient
        val queuedDeleteCall = object : Call<ApiResponse> by deleteCall {
            override fun enqueue(callback: Callback<ApiResponse>) {
                queuedDeleteCallbacks += Runnable { deleteCall.enqueue(callback) }
            }
        }
        whenever(playlistClient.deletePlaylist("p1")).thenReturn(queuedDeleteCall)
        whenever(playlistClient.getPlaylist("p1")).thenReturn(playlistCall)
        whenever(playlistClient.getPlaylistForRefresh("p1")).thenReturn(playlistCall)
        val subsonic = mock(Subsonic::class.java)
        whenever(subsonic.playlistClient).thenReturn(playlistClient)
        doAnswer { invocation -> invocation.getArgument<Runnable>(0).run(); null }
            .whenever(tables.database).runInTransaction(any<Runnable>())
        val gateway = mock(PlaylistCatalogueGateway::class.java)
        whenever(gateway.writeClientBlocking(SERVER)).thenReturn(playlistClient)
        doAnswer { invocation -> invocation.getArgument<Runnable>(2).run(); true }
            .whenever(gateway).commitDetailBlocking(any(), any(), any())
        doAnswer { invocation ->
            val serverId = invocation.getArgument<String>(0)
            val epoch = invocation.getArgument<Long>(1)
            val localChange = invocation.getArgument<Runnable?>(2)
            if (activeServerId == serverId && changes.current(serverId) == epoch) localChange?.run()
            null
        }.whenever(gateway).acceptedMutation(any(), any(), org.mockito.kotlin.anyOrNull())

        mockStatic(ActiveServer::class.java).use { active ->
            active.`when`<String?> { ActiveServer.current() }.thenAnswer { activeServerId }
            mockStatic(App::class.java).use { app ->
                app.`when`<Subsonic> { App.getSubsonicClientInstance(false) }.thenReturn(subsonic)
                mockStatic(AppDatabase::class.java).use { db ->
                    db.`when`<AppDatabase> { AppDatabase.getInstance() }.thenReturn(tables.database)
                    mockStatic(Preferences::class.java).use { prefs ->
                        prefs.`when`<String?> { Preferences.getServerId() }.thenAnswer { activeServerId }
                        val repository = object : PlaylistRepository(changes) {
                            override fun catalogueGateway() = gateway
                            override fun executeCacheWrite(work: Runnable) { if (queueWrites == null) work.run() else queueWrites += work }
                            // With a queue, the main thread is busy: what it is given waits until the test runs it.
                            override fun runOnMain(work: Runnable) {
                                if (queueMain != null) queueMain += work else work.run()
                            }
                        }
                        return block(repository)
                    }
                }
            }
        }
    }

    // ---- answers

    private fun answer(status: String = ResponseStatus.OK, fill: com.gesaracino.cithara.subsonic.models.SubsonicResponse.() -> Unit = {}): Call<ApiResponse> =
        FakeCall(Response.success(ApiResponse().apply { subsonicResponse.status = status; subsonicResponse.fill() }, com.gesaracino.cithara.library.remote.rawResponse()))

    private fun httpError(code: Int): Call<ApiResponse> =
        FakeCall(Response.error(code, "".toResponseBody("application/json".toMediaType())))

    private fun playlistsAnswer(vararg playlists: Playlist) = answer { this.playlists = Playlists(playlists.toList()) }

    private fun playlistAnswer(vararg songIds: String) = answer {
        playlist = PlaylistWithSongs("p1", songIds.map { id -> Child(id) }).apply { songCount = songIds.size }
    }

    private fun <T> LiveData<T>.collect(): MutableList<T?> {
        val seen = mutableListOf<T?>()
        observeForever(Observer { seen += it })
        return seen
    }

    // ---- D-10: the answer of another server is neither written nor shown

    @Test
    fun songsThatArriveAfterAServerSwitchAreNotShownNorCached() {
        val tables = Tables()
        val live = withRepository(tables, playlistCall = SwitchingCall("s2", playlistAnswer("a", "b"))) { repo ->
            repo.getPlaylistSongs("p1", true)
        }

        assertNull(live.value)
        verify(tables.playlistDao, never()).insertIfAbsentFor(any(), any())
        verify(tables.songDao, never()).insertAllFor(any(), any())
        verify(tables.songDao, never()).getSongsForPlaylistSync(any(), any())
    }

    @Test
    fun aPlaylistNotFoundThatArrivesAfterAServerSwitchDoesNotDeleteAnything() {
        val tables = Tables()
        val live = withRepository(tables, playlistCall = SwitchingCall("s2", notFound())) { repo ->
            repo.getPlaylist("p1")
        }

        assertNull(live.value)
        verify(tables.playlistDao, never()).deleteById(any(), any())
        verify(tables.songDao, never()).deleteForPlaylist(any(), any())
    }

    // ---- two reads of one playlist that overlap

    /** A call whose answers come when the test gives them, in any order. */
    private class HeldCall : Call<ApiResponse> {
        val callbacks = mutableListOf<Callback<ApiResponse>>()
        override fun enqueue(callback: Callback<ApiResponse>) { callbacks += callback }
        override fun execute(): Response<ApiResponse> = throw UnsupportedOperationException()
        override fun isExecuted() = false
        override fun cancel() {}
        override fun isCanceled() = false
        override fun clone(): Call<ApiResponse> = this
        override fun request(): Request = Request.Builder().url("http://localhost/").build()
        override fun timeout(): Timeout = Timeout.NONE

        fun answer(read: Int, call: Call<ApiResponse>) = call.enqueue(object : Callback<ApiResponse> {
            override fun onResponse(c: Call<ApiResponse>, response: Response<ApiResponse>) = callbacks[read].onResponse(this@HeldCall, response)
            override fun onFailure(c: Call<ApiResponse>, t: Throwable) = callbacks[read].onFailure(this@HeldCall, t)
        })
    }

    @Test
    fun anOlderPlaylistAnswerThatComesLastIsNotSavedOverTheNewerOne() {
        val tables = Tables()
        val saved = mutableListOf<List<String>>()
        doAnswer { invocation -> saved += invocation.getArgument<List<PlaylistSong>>(1).map { it.id }; null }
            .whenever(tables.songDao).insertAllFor(any(), any())
        val held = HeldCall()

        withRepository(tables, playlistCall = held) { repo ->
            repo.getPlaylistSongs("p1", true)
            repo.getPlaylistSongs("p1", null, null, null)
            held.answer(1, playlistAnswer("new"))
            held.answer(0, playlistAnswer("old"))
        }

        assertEquals(listOf(listOf("new")), saved)
    }

    @Test
    fun anOlderPlaylistAnswerIsSavedWhenTheNewerReadFailed() {
        val tables = Tables()
        val saved = mutableListOf<List<String>>()
        doAnswer { invocation -> saved += invocation.getArgument<List<PlaylistSong>>(1).map { it.id }; null }
            .whenever(tables.songDao).insertAllFor(any(), any())
        val held = HeldCall()

        withRepository(tables, playlistCall = held) { repo ->
            repo.getPlaylistSongs("p1", true)
            repo.getPlaylistSongs("p1", null, null, null)
            held.answer(1, FakeCall(failure = IOException("offline")))
            held.answer(0, playlistAnswer("old"))
        }

        assertEquals(listOf(listOf("old")), saved)
    }

    // ---- D-9 and D-12: the write goes through the wrapper, and lastPlayed survives

    // ---- the fallback decision, through getPlaylistSongs

    private fun notFound() = answer(ResponseStatus.FAILED) { error = Error().apply { code = 70 } }

    private fun idsOf(live: LiveData<List<Child>>) = live.value?.map { it.id }

    @Test
    fun everyFailureServesTheCachedSongsWhenTheCacheIsAllowed() {
        val failures = mapOf<String, Call<ApiResponse>>(
            "http error" to httpError(500),
            "synthetic 504" to httpError(504),
            "subsonic error other than 70" to answer(ResponseStatus.FAILED) { error = Error().apply { code = 40 } },
            "no playlist in an ok reply" to answer(),
            "transport failure" to FakeCall(failure = IOException("offline")),
        )
        failures.forEach { (label, call) ->
            val tables = Tables().also { it.cachedSongs("c1", "c2") }
            val live = withRepository(tables, playlistCall = call) { repo -> repo.getPlaylistSongs("p1", true) }
            assertEquals(label, listOf("c1", "c2"), idsOf(live))
            verify(tables.playlistDao, never()).deleteById(any(), any())
        }
    }

    @Test
    fun withoutTheCacheEveryFailurePublishesNull() {
        val failures = listOf(
            httpError(500),
            httpError(504),
            answer(ResponseStatus.FAILED) { error = Error().apply { code = 40 } },
            FakeCall(failure = IOException("offline")),
        )
        failures.forEach { call ->
            val tables = Tables().also { it.cachedSongs("c1") }
            val seen = withRepository(tables, playlistCall = call) { repo -> repo.getPlaylistSongs("p1", false).collect() }
            assertEquals(listOf<List<Child>?>(null), seen)
            verify(tables.songDao, never()).getSongsForPlaylistSync(any(), any())
        }
    }

    @Test
    fun anAnsweredFailureWithoutACachePublishesNullButATransportFailurePublishesNothing() {
        val answered = withRepository(Tables(), playlistCall = httpError(500)) { repo -> repo.getPlaylistSongs("p1", true).collect() }
        assertEquals(listOf<List<Child>?>(null), answered)

        val transport = withRepository(Tables(), playlistCall = FakeCall(failure = IOException("offline"))) { repo ->
            repo.getPlaylistSongs("p1", true).collect()
        }
        assertTrue(transport.isEmpty())
    }

    @Test
    fun error70DeletesTheLocalRowsOfThatServerOnlyAndDoesNotServeTheCache() {
        val tables = Tables().also { it.cachedSongs("c1") }
        var missing = 0
        val seen = withRepository(tables, playlistCall = notFound()) { repo ->
            repo.getPlaylistSongs("p1", true) { missing++ }.collect()
        }

        assertEquals(listOf<List<Child>?>(null), seen)
        verify(tables.songDao).deleteForPlaylist(SERVER, "p1")
        verify(tables.pinnedDao).unpin(SERVER, "p1")
        verify(tables.syncedDao).remove("p1", SERVER)
        verify(tables.playlistDao).deleteById(SERVER, "p1")
        verify(tables.songDao, never()).getSongsForPlaylistSync(any(), any())
    }

    @Test
    fun aUsableResponseIsShownAndCachedForTheServerItWasSentFor() {
        val tables = Tables()
        val live = withRepository(tables, playlistCall = playlistAnswer("a", "b")) { repo -> repo.getPlaylistSongs("p1", true) }

        assertEquals(listOf("a", "b"), idsOf(live))
        verify(tables.playlistDao).insertIfAbsentFor(eq(SERVER), any())
        verify(tables.songDao).deleteForPlaylist(SERVER, "p1")
        verify(tables.songDao).insertAllFor(eq(SERVER), any())
    }

    @Test
    fun freshDetailWritesItsSummaryEvenWhenTrackIdsAreUnchanged() {
        val tables = Tables().also { it.cachedSongs("one") }
        val call = answer { playlist = PlaylistWithSongs("p1", listOf(Child("one"))).apply {
            songCount = 1; duration = 180; isUniversal = true
        } }
        withRepository(tables, playlistCall = call) { it.getPlaylistSongs("p1", true) }
        verify(tables.playlistDao).updateDetailSummary(SERVER, "p1", 1, 180L, true)
        verify(tables.songDao, never()).deleteForPlaylist(SERVER, "p1")
        verify(tables.songDao, never()).insertAllFor(any(), any())
    }

    @Test
    fun cacheOnlyPullReportsFailureWithoutPublishingOldSongs() {
        val tables = Tables()
        val body = ApiResponse().apply {
            subsonicResponse.status = ResponseStatus.OK
            subsonicResponse.playlist = PlaylistWithSongs("p1", listOf(Child("cached")))
        }
        val call = FakeCall(Response.success(body, com.gesaracino.cithara.library.remote.rawResponse(fromNetwork = false)))
        val outcomes = mutableListOf<Boolean>()
        val live = withRepository(tables, playlistCall = call) {
            it.getPlaylistSongs("p1", null, null) { failed -> outcomes += failed }
        }
        assertEquals(listOf(true), outcomes)
        assertNull(live.value)
        verify(tables.playlistDao, never()).updateDetailSummary(any(), any(), any(), any(), org.mockito.kotlin.anyOrNull())
    }

    @Test
    fun failedStatusWithPlaylistBodyDoesNotPublishOrSaveOnPull() {
        val tables = Tables()
        val outcomes = mutableListOf<Boolean>()
        val live = withRepository(tables, playlistCall = answer(ResponseStatus.FAILED) {
            playlist = PlaylistWithSongs("p1", listOf(Child("old")))
        }) { it.getPlaylistSongs("p1", null, null) { failed -> outcomes += failed } }
        assertEquals(listOf(true), outcomes)
        assertNull(live.value)
        verify(tables.playlistDao, never()).updateDetailSummary(any(), any(), any(), any(), org.mockito.kotlin.anyOrNull())
    }

    @Test
    fun cachedOnlyOrFailedDetailCannotOverwriteSavedSummaryOrTracks() {
        val cached = Tables()
        val body = ApiResponse().apply {
            subsonicResponse.status = ResponseStatus.OK
            subsonicResponse.playlist = PlaylistWithSongs("p1", listOf(Child("cached")))
        }
        val call = FakeCall(Response.success(body, com.gesaracino.cithara.library.remote.rawResponse(fromNetwork = false)))
        withRepository(cached, playlistCall = call) { it.getPlaylistSongs("p1", true) }
        verify(cached.playlistDao, never()).updateDetailSummary(any(), any(), any(), any(), org.mockito.kotlin.anyOrNull())
        verify(cached.songDao, never()).insertAllFor(any(), any())

        val failed = Tables()
        withRepository(failed, playlistCall = answer(ResponseStatus.FAILED) {
            playlist = PlaylistWithSongs("p1", listOf(Child("old")))
        }) { it.getPlaylistSongs("p1", true) }
        verify(failed.playlistDao, never()).updateDetailSummary(any(), any(), any(), any(), org.mockito.kotlin.anyOrNull())
        verify(failed.songDao, never()).insertAllFor(any(), any())
    }

    // ---- the reporting overload behind the pull-to-refresh of the playlist page

    private class SongsCall {
        val outcomes = mutableListOf<Boolean>()
        val answered = mutableListOf<Playlist>()
        var missing = 0
    }

    /** What the page's pull does: the call without the cache, with its three callbacks. */
    private fun pull(tables: Tables, call: Call<ApiResponse>): Pair<SongsCall, MutableList<List<Child>?>> {
        val seen = SongsCall()
        val posted = withRepository(tables, playlistCall = call) { repo ->
            repo.getPlaylistSongs("p1", { seen.missing++ }, { seen.answered += it }, { seen.outcomes += it }).collect()
        }
        return seen to posted
    }

    @Test
    fun aPullThatTheServerAnswersPostsTheSongsGivesThePlaylistAndReportsNoFailure() {
        val tables = Tables()
        val (call, posted) = pull(tables, answer {
            playlist = PlaylistWithSongs("p1", listOf(Child("a"), Child("b"))).also { it.name = "Road"; it.songCount = 2; it.duration = 300 }
        })

        assertEquals(listOf(listOf("a", "b")), posted.map { list -> list?.map { it.id } })
        assertEquals(listOf(false), call.outcomes)
        assertEquals(listOf("Road"), call.answered.map { it.name })
        assertEquals(listOf(2), call.answered.map { it.songCount })
        assertEquals(listOf(300L), call.answered.map { it.duration })
        // Cached for the server it was sent for, as the plain call does.
        verify(tables.songDao).insertAllFor(eq(SERVER), any())
    }

    @Test
    fun aPullThatTheServerAnswersWithNoSongsPostsAnEmptyListAndReportsNoFailure() {
        val tables = Tables()
        val (call, posted) = pull(tables, answer { playlist = PlaylistWithSongs("p1", null) })

        assertEquals(listOf(emptyList<String>()), posted.map { list -> list?.map { it.id } })
        assertEquals(listOf(false), call.outcomes)
    }

    @Test
    fun aPullThatFailsPostsNothingAndReportsAFailureEvenWithASavedCopy() {
        val failures = mapOf<String, Call<ApiResponse>>(
            "http error" to httpError(500),
            "synthetic 504" to httpError(504),
            "subsonic error other than 70" to answer(ResponseStatus.FAILED) { error = Error().apply { code = 40 } },
            "no playlist in an ok reply" to answer(),
            "transport failure" to FakeCall(failure = IOException("offline")),
        )
        failures.forEach { (label, failing) ->
            val tables = Tables().also { it.cachedSongs("c1", "c2") }
            val (call, posted) = pull(tables, failing)

            assertTrue(label, posted.isEmpty())
            assertEquals(label, listOf(true), call.outcomes)
            assertTrue(label, call.answered.isEmpty())
            assertEquals(label, 0, call.missing)
            // The saved copy is not read and nothing is deleted.
            verify(tables.songDao, never()).getSongsForPlaylistSync(any(), any())
            verify(tables.playlistDao, never()).deleteById(any(), any())
            verify(tables.songDao, never()).deleteForPlaylist(any(), any())
        }
    }

    @Test
    fun aPullWithoutASavedCopyAlsoPostsNothingOnAFailure() {
        val (call, posted) = pull(Tables(), httpError(500))

        assertTrue(posted.isEmpty())
        assertEquals(listOf(true), call.outcomes)
    }

    @Test
    fun aPullThatTheServerAnswersWithError70DeletesTheLocalRowsRunsOnMissingAndIsNotAFailure() {
        val tables = Tables().also { it.cachedSongs("c1") }
        val (call, posted) = pull(tables, notFound())

        assertEquals(listOf<List<Child>?>(null), posted)
        assertEquals(listOf(false), call.outcomes)
        assertTrue(call.answered.isEmpty())
        verify(tables.songDao).deleteForPlaylist(SERVER, "p1")
        verify(tables.pinnedDao).unpin(SERVER, "p1")
        verify(tables.syncedDao).remove("p1", SERVER)
        verify(tables.playlistDao).deleteById(SERVER, "p1")
        verify(tables.songDao, never()).getSongsForPlaylistSync(any(), any())
    }

    @Test
    fun aPullAnswerThatArrivesAfterAServerSwitchIsDroppedAndReportedAsAFailure() {
        val tables = Tables()
        val (call, posted) = pull(tables, SwitchingCall("s2", playlistAnswer("a", "b")))

        assertTrue(posted.isEmpty())
        assertEquals(listOf(true), call.outcomes)
        assertTrue(call.answered.isEmpty())
        verify(tables.playlistDao, never()).insertIfAbsentFor(any(), any())
        verify(tables.songDao, never()).insertAllFor(any(), any())
    }

    @Test
    fun aPullThatTheServerAnswersAfterAServerSwitchForError70DeletesNothing() {
        val tables = Tables()
        val (call, posted) = pull(tables, SwitchingCall("s2", notFound()))

        assertTrue(posted.isEmpty())
        assertEquals(listOf(true), call.outcomes)
        assertEquals(0, call.missing)
        verify(tables.playlistDao, never()).deleteById(any(), any())
        verify(tables.songDao, never()).deleteForPlaylist(any(), any())
    }

    @Test
    fun thePlainCallStillServesTheSavedCopyOnTheSameFailure() {
        // The overload above is new: the signatures the other callers use keep their behaviour.
        val tables = Tables().also { it.cachedSongs("c1") }
        val live = withRepository(tables, playlistCall = httpError(500)) { repo -> repo.getPlaylistSongs("p1", true) }

        assertEquals(listOf("c1"), idsOf(live))
    }

    // ---- the opening load of the playlist page (AOS-4, AOS-7): the saved songs first, then the answer, then the outcome

    private class OpenOutcome {
        val outcomes = mutableListOf<Boolean>()
        var missing = 0

        /**
         * What the caller saw, in order: `saved:c1,c2` (the saved songs handed over), `answer:a,b`
         * (the list posted; `answer:null` for a gone playlist) and `outcome:true` / `outcome:false`.
         */
        val events = mutableListOf<String>()

        /** The lists the caller was given by the posted LiveData, by their song ids (null for a gone playlist). */
        val answers get() = events.filter { it.startsWith("answer:") }.map { it.removePrefix("answer:") }
        val saved get() = events.filter { it.startsWith("saved:") }.map { it.removePrefix("saved:") }
    }

    /** Holds the request until the test sends the answer: [inner] answers when [release] is called. */
    private class DelayedCall(private val inner: Call<ApiResponse>) : Call<ApiResponse> {
        private var callback: Callback<ApiResponse>? = null
        fun release() = inner.enqueue(callback!!)
        override fun enqueue(callback: Callback<ApiResponse>) { this.callback = callback }
        override fun execute(): Response<ApiResponse> = throw UnsupportedOperationException()
        override fun isExecuted() = callback != null
        override fun cancel() {}
        override fun isCanceled() = false
        override fun clone(): Call<ApiResponse> = DelayedCall(inner.clone())
        override fun request(): Request = Request.Builder().url("http://localhost/").build()
        override fun timeout(): Timeout = Timeout.NONE
    }

    /**
     * What the page's opening load does: the missing callback, the saved songs and the outcome, with
     * the posted list logged in order. The request is held until [steps] releases it (by default
     * at once). With [queueMain] the main thread is busy, so the saved songs reach the caller only
     * when [steps] runs the queue: a read that is slower than the server.
     */
    private fun open(
        tables: Tables,
        call: Call<ApiResponse>,
        queueMain: MutableList<Runnable>? = null,
        seen: OpenOutcome = OpenOutcome(),
        steps: (held: DelayedCall, queue: MutableList<Runnable>?) -> Unit = { held, _ -> held.release() },
    ): OpenOutcome {
        val held = DelayedCall(call)
        withRepository(tables, playlistCall = held, queueMain = queueMain) { repo ->
            fun ids(list: List<Child>?) = list?.joinToString(",") { it.id }
            val live = repo.getPlaylistSongsOrSaved(
                "p1", { seen.missing++ },
                { seen.events += "saved:" + ids(it) },
                { seen.outcomes += it; seen.events += "outcome:$it" },
            )
            live.observeForever { seen.events += "answer:" + ids(it) }
            steps(held, queueMain)
        }
        return seen
    }

    /** Runs what the busy main thread was given. */
    private fun MutableList<Runnable>?.flush() {
        this?.toList()?.forEach { it.run() }
        this?.clear()
    }

    /** Every call that is no usable answer, by the cases of [PlaylistCacheFallback]. */
    private fun unusableAnswers(): Map<String, Call<ApiResponse>> = mapOf(
        "http error" to httpError(500),
        "synthetic 504 of the offline cache" to httpError(504),
        "empty body" to FakeCall(Response.success<ApiResponse>(null)),
        "subsonic error other than 70" to answer(ResponseStatus.FAILED) { error = Error().apply { code = 40 } },
        "subsonic failure with no code" to answer(ResponseStatus.FAILED),
        "no playlist in an ok reply" to answer(),
        "transport failure" to FakeCall(failure = IOException("offline")),
    )

    @Test
    fun theOpeningLoadHandsOverTheSavedSongsThenPostsTheAnswerThenReportsNoFailure() {
        val tables = Tables().also { it.cachedSongs("c1", "c2", "c3") }
        val seen = open(tables, playlistAnswer("a", "b"))

        assertEquals(listOf("saved:c1,c2,c3", "answer:a,b", "outcome:false"), seen.events)
        assertEquals(0, seen.missing)
        verify(tables.playlistDao).insertIfAbsentFor(eq(SERVER), any())
        verify(tables.songDao).insertAllFor(eq(SERVER), any())
    }

    @Test
    fun theOpeningLoadWithNothingSavedPostsTheAnswerAndReportsNoFailure() {
        val seen = open(Tables(), playlistAnswer("a", "b"))

        assertEquals(listOf("answer:a,b", "outcome:false"), seen.events)
    }

    @Test
    fun theOpeningLoadPostsAnEmptyListAndReportsNoFailureWhenTheServerAnswersWithNoSongs() {
        val seen = open(Tables().also { it.cachedSongs("c1") }, answer { playlist = PlaylistWithSongs("p1", null) })

        assertEquals("an empty answer replaces the saved songs", listOf("saved:c1", "answer:", "outcome:false"), seen.events)
    }

    @Test
    fun theOpeningLoadHandsOverTheSavedSongsAndThenReportsAFailureForEveryUnusableAnswer() {
        unusableAnswers().forEach { (label, failing) ->
            val tables = Tables().also { it.cachedSongs("c1", "c2") }
            val seen = open(tables, failing)

            assertEquals(label, listOf("saved:c1,c2", "outcome:true"), seen.events)
            assertTrue("$label: nothing is posted, the saved songs stay", seen.answers.isEmpty())
            assertEquals("$label: not \"gone\"", 0, seen.missing)
            verify(tables.playlistDao, never()).deleteById(any(), any())
            verify(tables.songDao, never()).deleteForPlaylist(any(), any())
        }
    }

    @Test
    fun theOpeningLoadPostsNothingNotEvenNullAndReportsAFailureForEveryUnusableAnswerWithNothingSaved() {
        unusableAnswers().forEach { (label, failing) ->
            val tables = Tables()
            val seen = open(tables, failing)

            assertEquals("$label: no null that a caller could take for \"gone\"", listOf("outcome:true"), seen.events)
            assertEquals("$label: not \"gone\"", 0, seen.missing)
            verify(tables.playlistDao, never()).deleteById(any(), any())
        }
    }

    @Test
    fun theOpeningLoadWithAnEmptySavedCopyHandsOverNothing() {
        // A saved playlist with no rows is indistinguishable from none.
        val tables = Tables().also { whenever(it.songDao.getSongsForPlaylistSync(SERVER, "p1")).thenReturn(emptyList()) }
        val seen = open(tables, httpError(500))

        assertEquals(listOf("outcome:true"), seen.events)
    }

    @Test
    fun theOpeningLoadWithError70DeletesTheLocalRowsRunsOnMissingPostsNullAndIsNotAFailure() {
        val tables = Tables().also { it.cachedSongs("c1") }
        val seen = open(tables, notFound())

        assertEquals("the saved songs came first, the answer is the gone playlist", listOf("saved:c1", "answer:null", "outcome:false"), seen.events)
        verify(tables.songDao).deleteForPlaylist(SERVER, "p1")
        verify(tables.pinnedDao).unpin(SERVER, "p1")
        verify(tables.syncedDao).remove("p1", SERVER)
        verify(tables.playlistDao).deleteById(SERVER, "p1")
    }

    // ---- the saved copy follows the server's songs, not only their count

    @Test
    fun anAnswerWithTheSameCountButOtherSongsRewritesTheSavedCopy() {
        val tables = Tables().also { it.cachedSongs("c1", "c2") }

        open(tables, playlistAnswer("a", "b"))

        verify(tables.songDao).deleteForPlaylist(SERVER, "p1")
        val captor = argumentCaptor<List<PlaylistSong>>()
        verify(tables.songDao).insertAllFor(eq(SERVER), captor.capture())
        assertEquals(listOf("a", "b"), captor.firstValue.map { it.id })
    }

    @Test
    fun anAnswerWithTheSameSongsInAnotherOrderRewritesTheSavedCopy() {
        val tables = Tables().also { it.cachedSongs("c1", "c2") }

        open(tables, playlistAnswer("c2", "c1"))

        val captor = argumentCaptor<List<PlaylistSong>>()
        verify(tables.songDao).insertAllFor(eq(SERVER), captor.capture())
        assertEquals(listOf("c2", "c1"), captor.firstValue.map { it.id })
    }

    @Test
    fun anAnswerWithTheSameSongsInTheSameOrderLeavesTheSavedCopyAlone() {
        val tables = Tables().also { it.cachedSongs("c1", "c2") }

        open(tables, playlistAnswer("c1", "c2"))

        verify(tables.songDao, never()).deleteForPlaylist(any(), any())
        verify(tables.songDao, never()).insertAllFor(any(), any())
    }

    @Test
    fun thePlainCallAndThePullRewriteTheSavedCopyTheSameWay() {
        // The plain call and the pull's overload save through the same method.
        val plain = Tables().also { it.cachedSongs("c1", "c2") }
        withRepository(plain, playlistCall = playlistAnswer("a", "b")) { repo -> repo.getPlaylistSongs("p1", true) }
        verify(plain.songDao).insertAllFor(eq(SERVER), any())

        val pulled = Tables().also { it.cachedSongs("c1", "c2") }
        pull(pulled, playlistAnswer("a", "b"))
        verify(pulled.songDao).insertAllFor(eq(SERVER), any())
    }

    @Test
    fun theSavedSongsAreReadOnceFromTheServerTheRequestWasSentFor() {
        val tables = Tables().also { it.cachedSongs("c1") }

        open(tables, httpError(500))

        verify(tables.songDao).getSongsForPlaylistSync(SERVER, "p1")
        verify(tables.songDao, never()).getSongsForPlaylistSync(eq("s2"), any())
    }

    @Test
    fun aSavedCopyReadWhileTheActiveServerChangesIsNotHandedOverEvenBeforeAnyAnswer() {
        val tables = Tables().also { it.cachedSongs("c1") }
        val queue = mutableListOf<Runnable>()
        val seen = open(tables, httpError(500), queue) { _, q ->
            activeServerId = "s2"
            q.flush()
        }
        activeServerId = SERVER

        assertTrue(seen.saved.isEmpty())
        assertTrue("no request was answered", seen.outcomes.isEmpty())
    }

    @Test
    fun theOpeningLoadReportsAFailureAfterTheSavedSongsSoACallerNeverSeesTheOutcomeFirst() {
        val tables = Tables().also { it.cachedSongs("c1") }
        val seenAtOutcome = mutableListOf<List<String>>()
        val savedSeen = mutableListOf<String>()
        withRepository(tables, playlistCall = FakeCall(failure = IOException("offline"))) { repo ->
            repo.getPlaylistSongsOrSaved("p1", null, { saved -> savedSeen += saved.map { it.id } }) { seenAtOutcome += savedSeen.toList() }
        }

        assertEquals(listOf(listOf("c1")), seenAtOutcome)
    }

    // A saved read that is slower than the server: the main thread has not got its result yet.

    @Test
    fun aSavedCopyThatIsReadAfterTheAnswerIsNeverHandedOver() {
        val tables = Tables().also { it.cachedSongs("c1") }
        val queue = mutableListOf<Runnable>()
        val seen = open(tables, playlistAnswer("a", "b"), queue) { held, q ->
            held.release()
            q.flush()
        }

        assertEquals(listOf("answer:a,b", "outcome:false"), seen.events)
    }

    @Test
    fun aSavedCopyThatIsReadAfterAnEmptyAnswerIsNeverHandedOver() {
        val queue = mutableListOf<Runnable>()
        val seen = open(Tables().also { it.cachedSongs("c1") }, answer { playlist = PlaylistWithSongs("p1", null) }, queue) { held, q ->
            held.release()
            q.flush()
        }

        assertEquals(listOf("answer:", "outcome:false"), seen.events)
    }

    @Test
    fun aSavedCopyThatIsReadAfterError70IsNeverHandedOver() {
        val tables = Tables().also { it.cachedSongs("c1") }
        val queue = mutableListOf<Runnable>()
        val seen = open(tables, notFound(), queue) { held, q ->
            held.release()
            q.flush()
        }

        assertEquals(listOf("answer:null", "outcome:false"), seen.events)
    }

    @Test
    fun aFailureThatComesBeforeTheSavedReadWaitsForItSoTheSongsStillComeFirst() {
        unusableAnswers().forEach { (label, failing) ->
            val tables = Tables().also { it.cachedSongs("c1", "c2") }
            val queue = mutableListOf<Runnable>()
            val seen = OpenOutcome()
            open(tables, failing, queue, seen) { held, q ->
                held.release()
                assertTrue("$label: the outcome waits for the saved songs", seen.events.isEmpty())
                q.flush()
            }

            assertEquals(label, listOf("saved:c1,c2", "outcome:true"), seen.events)
        }
    }

    @Test
    fun aFailureThatComesBeforeAnEmptySavedReadIsReportedWhenTheReadEnds() {
        val queue = mutableListOf<Runnable>()
        val tables = Tables().also { whenever(it.songDao.getSongsForPlaylistSync(SERVER, "p1")).thenReturn(emptyList()) }
        val seen = open(tables, httpError(500), queue) { held, q ->
            held.release()
            q.flush()
        }

        assertEquals(listOf("outcome:true"), seen.events)
    }

    // The active server changed while the request was out.

    @Test
    fun theOpeningLoadAnswerOfAnotherServerIsNeitherPostedNorCachedNorDeletesAnything() {
        listOf(SwitchingCall("s2", playlistAnswer("a")), SwitchingCall("s2", notFound()), SwitchingCall("s2", httpError(500))).forEach { call ->
            val tables = Tables().also { it.cachedSongs("c1") }
            val seen = open(tables, call)
            activeServerId = SERVER

            assertTrue("no answer is posted", seen.answers.isEmpty())
            assertEquals(listOf(true), seen.outcomes)
            assertEquals(0, seen.missing)
            verify(tables.playlistDao, never()).insertIfAbsentFor(any(), any())
            verify(tables.songDao, never()).insertAllFor(any(), any())
            verify(tables.playlistDao, never()).deleteById(any(), any())
        }
    }

    @Test
    fun aSavedCopyReadAfterTheActiveServerChangedIsNeverHandedOver() {
        listOf<Call<ApiResponse>>(
            SwitchingCall("s2", playlistAnswer("a")),
            SwitchingCall("s2", httpError(500)),
            SwitchingCall("s2", FakeCall(failure = IOException("offline"))),
        ).forEach { call ->
            val tables = Tables().also { it.cachedSongs("c1") }
            val queue = mutableListOf<Runnable>()
            val seen = open(tables, call, queue) { held, q ->
                held.release()
                q.flush()
            }
            activeServerId = SERVER

            assertTrue(seen.saved.isEmpty())
            assertEquals(listOf(true), seen.outcomes)
            assertTrue(seen.answers.isEmpty())
        }
    }

    @Test
    fun aTransportFailureOfAnotherServerIsAFailureWithNothingPosted() {
        val tables = Tables().also { it.cachedSongs("c1") }
        val seen = open(tables, SwitchingCall("s2", FakeCall(failure = IOException("offline"))))
        activeServerId = SERVER

        assertTrue(seen.answers.isEmpty())
        assertEquals(listOf(true), seen.outcomes)
    }

    @Test
    fun theCallbacksAreOptionalOnTheOpeningLoad() {
        val tables = Tables().also { it.cachedSongs("c1") }
        val live = withRepository(tables, playlistCall = httpError(500)) { repo ->
            repo.getPlaylistSongsOrSaved("p1", null, null, null)
        }

        assertNull("a failure posts nothing", live.value)
    }

    @Test
    fun theOldSignaturesKeepTheirBehaviourOnTheCasesTheOpeningLoadReports() {
        // Nothing saved: the plain call posts null for an answered failure and nothing for a transport failure.
        val answered = withRepository(Tables(), playlistCall = httpError(500)) { repo -> repo.getPlaylistSongs("p1", true).collect() }
        assertEquals(listOf<List<Child>?>(null), answered)
        val transport = withRepository(Tables(), playlistCall = FakeCall(failure = IOException("offline"))) { repo ->
            repo.getPlaylistSongs("p1", true).collect()
        }
        assertTrue(transport.isEmpty())
        // Without the cache every failure posts null, and the saved copy is never read.
        val tables = Tables().also { it.cachedSongs("c1") }
        val without = withRepository(tables, playlistCall = httpError(500)) { repo -> repo.getPlaylistSongs("p1", false).collect() }
        assertEquals(listOf<List<Child>?>(null), without)
        verify(tables.songDao, never()).getSongsForPlaylistSync(any(), any())
    }

    @Test
    fun temporaryPlaylistReadsStayOnTheSavedPartitionUntilAnAliasResolves() {
        val tables = Tables()
        val localId = "local-playlist:pending-1"
        val expected = listOf(Child("saved-song"))
        val snapshotKey = com.gesaracino.cithara.library.playlist.PlaylistDetailStore.snapshotKey(localId)
        whenever(tables.savedLists.getSync(SERVER, snapshotKey)).thenReturn(
            com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity(
                SERVER, snapshotKey, com.gesaracino.cithara.library.album.LibraryJson.gson.toJson(expected), 1L,
            ),
        )
        whenever(tables.playlistDao.getAllSync(SERVER)).thenReturn(listOf(tables.cachedPlaylist, Playlist(localId, "Pending")))
        val main = mutableListOf<Runnable>()
        withRepository(tables, queueMain = main) { repo ->
            val songs = repo.getPlaylistSongs(localId)
            val playlist = repo.getPlaylist(localId)
            val lookup = repo.lookupPlaylist(localId)
            main.toList().forEach(Runnable::run)

            assertEquals(listOf("saved-song"), songs.value?.map { it.id })
            assertEquals(localId, playlist.value?.id)
            assertEquals(AssetLookup.Status.UNREACHABLE, lookup.value?.status)
        }
        verify(tables.playlistClient, never()).getPlaylist(any())
    }

    private fun savedRead(tables: Tables): Pair<List<String>?, Int> {
        var songs: List<String>? = null
        var none = 0
        withRepository(tables) { repo ->
            repo.getSavedPlaylistSongs("local-playlist:pending-1", { songs = it.map { c -> c.id } }, { none++ })
        }
        return songs to none
    }

    @Test
    fun theSavedPlaylistReadFollowsAResolvedAliasToTheServerId() {
        val tables = Tables().also { it.cachedSongs("c1") }
        val aliasKey = com.gesaracino.cithara.library.playlist.PlaylistMetadataOutbox.aliasKey("local-playlist:pending-1")
        whenever(tables.savedLists.getSync(SERVER, aliasKey)).thenReturn(
            com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity(
                SERVER, aliasKey, com.gesaracino.cithara.library.album.LibraryJson.gson.toJson("p1"), 1L,
            ),
        )
        assertEquals(listOf("c1") to 0, savedRead(tables))
    }

    @Test
    fun theSavedPlaylistReadOfAnUnresolvedAliasReadsTheLocalId() {
        val tables = Tables().also { it.cachedSongs("c1") }
        val localId = "local-playlist:pending-1"
        val snapshotKey = com.gesaracino.cithara.library.playlist.PlaylistDetailStore.snapshotKey(localId)
        whenever(tables.savedLists.getSync(SERVER, snapshotKey)).thenReturn(
            com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity(
                SERVER, snapshotKey, com.gesaracino.cithara.library.album.LibraryJson.gson.toJson(listOf(Child("local-song"))), 1L,
            ),
        )
        assertEquals(listOf("local-song") to 0, savedRead(tables))
    }

    // ---- deleting a playlist (the last one included)

    private inner class DeleteOutcome {
        var succeeded = 0
        var failed = 0
        var queued = 0
        fun callback() = object : PlaylistRepository.PlaylistActionCallback {
            override fun onSuccess() { succeeded++ }
            override fun onFailure() { failed++ }
            override fun onQueued() { queued++ }
        }
    }

    private data class DeleteAttempt(val tables: Tables, val outcome: DeleteOutcome, val deletedIds: List<String?>)

    /** Drive the repository's durable queue result without pretending the server has confirmed it. */
    private fun deleteThroughQueue(saved: Boolean): DeleteAttempt {
        val tables = Tables()
        val outcome = DeleteOutcome()
        val deletedIds = mutableListOf<String?>()
        var queueResult: Consumer<Boolean>? = null
        mockStatic(PlaylistMetadataBridge::class.java).use { bridge ->
            bridge.`when`<Unit> { PlaylistMetadataBridge.delete(eq("p1"), any()) }.thenAnswer { invocation ->
                @Suppress("UNCHECKED_CAST")
                queueResult = invocation.arguments[1] as Consumer<Boolean>
                Unit
            }
            withRepository(tables) { repo ->
                val observer = Observer<String> { deletedIds += it }
                repo.playlistDeleted.observeForever(observer)
                deletedIds.clear()
                repo.deletePlaylist("p1", outcome.callback())
                bridge.verify { PlaylistMetadataBridge.delete(eq("p1"), any()) }
                queueResult!!.accept(saved)
                repo.playlistDeleted.removeObserver(observer)
            }
        }
        return DeleteAttempt(tables, outcome, deletedIds)
    }

    @Test
    fun anAcceptedDeleteQueueRequestDoesNotClaimServerSuccessOrRemoveLocalRows() {
        val attempt = deleteThroughQueue(saved = true)

        assertEquals(0, attempt.outcome.succeeded)
        assertEquals(0, attempt.outcome.failed)
        assertEquals(1, attempt.outcome.queued)
        assertTrue("queueing is not a confirmed deletion", attempt.deletedIds.isEmpty())
        verify(attempt.tables.playlistDao, never()).deleteById(any(), any())
        verify(attempt.tables.songDao, never()).deleteForPlaylist(any(), any())
        verify(attempt.tables.pinnedDao, never()).unpin(any(), any())
        verify(attempt.tables.syncedDao, never()).remove(any(), any())
    }

    @Test
    fun aDeleteQueueRefusalReportsFailureAndLeavesTheProjectionUntouched() {
        val attempt = deleteThroughQueue(saved = false)

        assertEquals(0, attempt.outcome.succeeded)
        assertEquals(1, attempt.outcome.failed)
        assertEquals(0, attempt.outcome.queued)
        assertTrue(attempt.deletedIds.isEmpty())
        verify(attempt.tables.playlistDao, never()).deleteById(any(), any())
        verify(attempt.tables.songDao, never()).deleteForPlaylist(any(), any())
        verify(attempt.tables.pinnedDao, never()).unpin(any(), any())
        verify(attempt.tables.syncedDao, never()).remove(any(), any())
    }

    private companion object {
        const val SERVER = "s1"
    }
}
