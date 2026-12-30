@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.server

import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.library.SavedListTest
import com.gesaracino.cithara.library.bookmark.BookmarkSynchronizer
import com.gesaracino.cithara.library.genre.GenreIndexSynchronizer
import com.gesaracino.cithara.library.genre.GenreStore
import com.gesaracino.cithara.library.okAnswer
import com.gesaracino.cithara.library.parameter
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * BS-004-003 for the saved listening positions (bookmarks) and the saved genre index: a real read is held, the server
 * entry is deleted or edited to another account, and then the answer is let go. Nothing of the old library is saved; the
 * new account is read in full. The real passes, client, database and preferences.
 *
 * The other kinds of this rule have their tests elsewhere: `PodcastRefreshHoldsLockTest` (podcasts),
 * `RadioReportingLoadTest` and `CarCapabilityAndCoverTest` (radio stations).
 */
@RunWith(RobolectricTestRunner::class)
class PurgeBookmarkAndGenreReadTest : SavedListTest() {
    private class Held(val operation: String) {
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
    }

    private lateinit var passes: CoroutineScope
    private lateinit var factory: LibraryRemoteDataSourceFactory
    @Volatile private var held: Held? = null
    private var resumeStateBefore = emptyMap<String, String?>()

    @Before
    fun setUpServer() {
        resumeStateBefore = RESUME_KEYS.associateWith { App.getInstance().preferences.getString(it, null) }
        factory = LibraryRemoteDataSourceFactory(db.serverDao())
        passes = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        server.on("getBookmarks") { request ->
            answer(request) { account -> """"bookmarks":{"bookmark":[{"position":5000,"entry":{"id":"$account-episode","title":"t"}}]}""" }
        }
        server.on("getGenres") { request ->
            answer(request) { account -> """"genres":{"genre":[{"value":"$account-genre","songCount":1,"albumCount":1}]}""" }
        }
    }

    @After
    fun endPasses() {
        held?.release?.countDown()
        passes.cancelAndJoinBlocking()
        App.getInstance().preferences.edit().apply {
            resumeStateBefore.forEach { (key, value) -> if (value == null) remove(key) else putString(key, value) }
        }.commit()
    }

    private enum class Kind(val operation: String, val resource: SyncResource, val suffix: String) {
        BOOKMARKS("getBookmarks", SyncResource.BOOKMARKS, "episode"),
        GENRES("getGenres", SyncResource.GENRE_INDEX, "genre"),
    }

    @Test fun bookmarksHeldAcrossARemovalAreNotSaved() = heldAcrossARemoval(Kind.BOOKMARKS)
    @Test fun genresHeldAcrossARemovalAreNotSaved() = heldAcrossARemoval(Kind.GENRES)
    @Test fun bookmarksHeldAcrossAnEditAreReadInFullForTheNewAccount() = heldAcrossAnEdit(Kind.BOOKMARKS)
    @Test fun genresHeldAcrossAnEditAreReadInFullForTheNewAccount() = heldAcrossAnEdit(Kind.GENRES)

    private fun heldAcrossARemoval(kind: Kind) {
        holdAcross(kind) { db.serverMutationDao().deleteAndInvalidate(subsonic.server()) }
    }

    private fun heldAcrossAnEdit(kind: Kind) {
        holdAcross(kind) {
            assertTrue("another library", db.serverMutationDao().updateAndInvalidate(subsonic.server().copy(username = NEW_USER)))
        }
        held = null

        assertEquals(SyncOutcome.Success, result(start(kind, force = false)))

        assertEquals("the new account", listOf("$NEW_USER-${kind.suffix}"), saved(kind))
        assertTrue("marked loaded", markedLoaded(kind))
    }

    private fun holdAcross(kind: Kind, change: () -> Unit) {
        // Without a change the pass saves its account's answer.
        assertEquals(SyncOutcome.Success, result(start(kind, force = true)))
        assertEquals(listOf("${subsonic.user}-${kind.suffix}"), saved(kind))
        val request = Held(kind.operation).also { held = it }
        clock += 60_000
        val pass = start(kind, force = true)
        assertTrue("the pass to be held", request.reached.await(LIMIT_MILLIS, TimeUnit.MILLISECONDS))

        purge(change)
        request.release.countDown()

        val outcome = result(pass)
        assertTrue("the pass did not succeed: $outcome", outcome is SyncOutcome.Skipped)
        assertEquals("nothing of the old account is left", emptyList<String>(), saved(kind))
        assertNull("nothing is marked", state(kind.resource, "all"))
    }

    /** As the removal and the edit of a server do it: `ServerRepository` and `LibraryGraph.mutateServerAndPurge`. */
    private fun purge(change: () -> Unit) {
        val cleaner = LibraryCacheCleaner(
            coordinator, db.libraryMaintenanceDao(), db.serverDao(), scope,
            onPurged = { },
            beginPurge = { changes.beginPurge(it) },
            endPurge = { changes.endPurge(it) },
        )
        val old = subsonic.server()
        runBlocking {
            changes.beginPurge(SERVER)
            try {
                Preferences.beginResumeServerChange(SERVER, ServerIdentity.fingerprint(old))
                change()
                cleaner.purge(SERVER)
            } finally {
                changes.endPurge(SERVER)
                val current = db.serverDao().getById(SERVER)
                Preferences.finishResumeServerChange(SERVER, current?.let { ServerIdentity.fingerprint(it) })
            }
        }
    }

    private fun start(kind: Kind, force: Boolean): Deferred<SyncOutcome> = passes.async {
        when (kind) {
            Kind.BOOKMARKS -> bookmarks().sync(SERVER, force)
            Kind.GENRES -> genres().sync(SERVER, force)
        }
    }

    private fun result(pass: Deferred<SyncOutcome>): SyncOutcome = runBlocking { withTimeout(LIMIT_MILLIS) { pass.await() } }

    /** What is saved for this server: what the screens show, and for the positions also what is kept but hidden. */
    private fun saved(kind: Kind): List<String> = when (kind) {
        Kind.BOOKMARKS -> {
            val shown = Preferences.getContinueListeningFor(SERVER).map { it.id }
            val kept = App.getInstance().preferences.getString("resume_points", null).orEmpty()
            shown + listOf("${subsonic.user}-episode", "$NEW_USER-episode").filter { it in kept && it !in shown }
        }
        Kind.GENRES -> db.libraryGenreDao().let { dao -> runBlocking { dao.getAll(SERVER).map { it.value } } }
    }

    private fun markedLoaded(kind: Kind) = state(kind.resource, "all")?.lastSuccessAt != null

    private fun bookmarks() = BookmarkSynchronizer(
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = coordinator,
        remoteFactory = factory,
        tx = tx,
        changes = changes,
        isOffline = { false },
        activeServerId = { SERVER },
        clock = { clock },
    )

    private fun genres() = GenreIndexSynchronizer(
        store = GenreStore(db.libraryGenreDao(), MutableStateFlow(SERVER)),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = coordinator,
        remoteFactory = factory,
        tx = tx,
        changes = changes,
        isOffline = { false },
        activeServerId = { SERVER },
        clock = { clock },
    )

    private fun answer(request: RecordedRequest, payload: (account: String) -> String): MockResponse {
        val account = request.parameter("u")!!
        held?.let {
            if (account == subsonic.user && request.requestUrl!!.encodedPath.endsWith("/${it.operation}")) {
                it.reached.countDown()
                it.release.await(LIMIT_MILLIS, TimeUnit.MILLISECONDS)
            }
        }
        return okAnswer("," + payload(account))
    }

    private companion object {
        const val NEW_USER = "another-account"
        const val LIMIT_MILLIS = 10_000L
        val RESUME_KEYS = listOf("resume_points", "resume_server_changes", "resume_library_identities")
    }
}
