@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.server

import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.library.SavedListTest
import com.gesaracino.cithara.library.album.AlbumCatalogueSynchronizer
import com.gesaracino.cithara.library.album.AlbumLibraryRepository
import com.gesaracino.cithara.library.album.AlbumListSynchronizer
import com.gesaracino.cithara.library.artist.ArtistIndexSynchronizer
import com.gesaracino.cithara.library.okAnswer
import com.gesaracino.cithara.library.parameter
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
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
 * Real library passes across the purge of a server: the removal of the entry and the edit that
 * makes it another account. Three shapes of a pass: several pages (the album catalogue), one
 * request (the artist index) and a detail page (an album). The purge runs as
 * `LibraryGraph.mutateServerAndPurge` runs it; the client comes from the production factory, so a
 * request carries the account of the row it was built from. The "gap" is the time after the
 * running passes are cancelled and before the rows are deleted. Synthetic data only.
 */
@RunWith(RobolectricTestRunner::class)
class PurgeRealPassTest : SavedListTest() {

    private enum class Shape(val request: String, val rows: List<String>) {
        CATALOGUE("getAlbumList2", listOf("SELECT album_id FROM library_album_list_entry WHERE server_id = ?")),
        INDEX("getArtists", listOf("SELECT artist_id FROM library_artist_list_entry WHERE server_id = ?")),
        DETAIL("getAlbum", listOf("SELECT id FROM library_song WHERE server_id = ?")),
    }

    /** A request of one account that waits until the test lets it go. */
    private class Held(val user: String, val operation: String, val offset: String?) {
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
    }

    private lateinit var factory: LibraryRemoteDataSourceFactory
    private lateinit var passes: CoroutineScope
    @Volatile private var held: Held? = null

    private val oldUser get() = subsonic.user

    @Before
    fun setUpServer() {
        factory = LibraryRemoteDataSourceFactory(db.serverDao())
        passes = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        server.on("getScanStatus") { answer(it) { """"scanStatus":{"scanning":false,"count":6,"lastScan":"T1"}""" } }
        server.on("getAlbumList2") { request ->
            answer(request) { account ->
                val page = albums(account).drop(request.parameter("offset")!!.toInt()).take(request.parameter("size")!!.toInt())
                if (page.isEmpty()) """"albumList2":{}"""
                else """"albumList2":{"album":${page.joinToString(",", "[", "]") { """{"id":"$it","name":"$it","songCount":1}""" }}}"""
            }
        }
        server.on("getArtists") { request ->
            answer(request) { account ->
                """"artists":{"lastModified":111,"index":[{"name":"A","artist":[${artists(account).joinToString(",") { """{"id":"$it","name":"$it"}""" }}]}]}"""
            }
        }
        server.on("getAlbum") { request ->
            answer(request) { account ->
                val songs = songs(account).joinToString(",") { """{"id":"$it","title":"$it"}""" }
                """"album":{"id":"al","name":"al","songCount":2,"song":[$songs]}"""
            }
        }
    }

    @After
    fun endPasses() {
        held?.release?.countDown()
        passes.cancelAndJoinBlocking()
    }

    // The control: without a purge a pass saves its account's library and marks it complete.

    @Test fun catalogueWithoutAPurge() = control(Shape.CATALOGUE)
    @Test fun indexWithoutAPurge() = control(Shape.INDEX)
    @Test fun detailWithoutAPurge() = control(Shape.DETAIL)

    // A pass that is running when the purge begins.

    @Test fun catalogueHeldAcrossARemoval() = heldAcross(Shape.CATALOGUE, ::remove)
    @Test fun indexHeldAcrossARemoval() = heldAcross(Shape.INDEX, ::remove)
    @Test fun detailHeldAcrossARemoval() = heldAcross(Shape.DETAIL, ::remove)
    @Test fun catalogueHeldAcrossAnEdit() = heldAcross(Shape.CATALOGUE, ::edit)
    @Test fun indexHeldAcrossAnEdit() = heldAcross(Shape.INDEX, ::edit)
    @Test fun detailHeldAcrossAnEdit() = heldAcross(Shape.DETAIL, ::edit)

    // A pass that starts in the gap: after a removal, or one request answered after the edit.

    @Test fun catalogueStartedInTheGapOfARemoval() = startedInTheGapOfARemoval(Shape.CATALOGUE)
    @Test fun indexStartedInTheGapOfARemoval() = startedInTheGapOfARemoval(Shape.INDEX)
    @Test fun detailStartedInTheGapOfARemoval() = startedInTheGapOfARemoval(Shape.DETAIL)

    @Test fun indexStartedInTheGapOfAnEditAndAnsweredAfterIt() = startedInTheGapOfAnEdit(Shape.INDEX)
    @Test fun detailStartedInTheGapOfAnEditAndAnsweredAfterIt() = startedInTheGapOfAnEdit(Shape.DETAIL)

    private fun control(shape: Shape) {
        assertEquals(SyncOutcome.Success, run(shape, force = true))
        assertEquals(expected(shape, oldUser), saved(shape))
        assertTrue("marked complete", markedComplete(shape))
    }

    private fun heldAcross(shape: Shape, change: () -> Unit) {
        saveTheOldLibrary(shape)
        // Several pages: the pass is held with a first page already saved.
        val request = hold(oldUser, shape.request, if (shape == Shape.CATALOGUE) "2" else null)
        clock += 60_000
        val pass = start(shape, force = true)
        await(request.reached, "the pass to be held")

        purge(change)
        request.release.countDown()

        val outcome = result(pass)
        assertEquals("nothing of the old account is left", emptyList<String>(), saved(shape))
        assertNull("nothing is marked", syncState(shape))
        assertEquals("cancelled with the purge", SyncOutcome.Skipped("cancelled"), outcome)
    }

    private fun startedInTheGapOfARemoval(shape: Shape) {
        saveTheOldLibrary(shape)
        server.forget()
        var outcome: SyncOutcome? = null

        purge(::remove) { outcome = result(start(shape, force = true)) }

        assertEquals("nothing is written", emptyList<String>(), saved(shape))
        assertNull("nothing is marked", syncState(shape))
        assertEquals("no request", emptyList<String>(), server.operations)
        assertEquals(SyncOutcome.Skipped("no-server"), outcome)
    }

    private fun startedInTheGapOfAnEdit(shape: Shape) {
        saveTheOldLibrary(shape)
        val request = hold(NEW_USER, shape.request, null)
        var pass: Deferred<SyncOutcome>? = null

        purge(::edit) {
            pass = start(shape, force = true)
            await(request.reached, "the gap pass to be held")
        }
        request.release.countDown()

        assertEquals(SyncOutcome.Success, result(pass!!))
        assertEquals("only the new account", emptyList<String>(), saved(shape).filter { it.startsWith(oldUser) })
        assertWholeIfMarked(shape)
    }

    private fun assertWholeIfMarked(shape: Shape) {
        if (markedComplete(shape)) assertEquals("marked complete", expected(shape, NEW_USER), saved(shape))
        else assertEquals("not marked, nothing saved", emptyList<String>(), saved(shape))
    }

    private fun saveTheOldLibrary(shape: Shape) {
        assertEquals(SyncOutcome.Success, run(shape, force = true))
        assertEquals(expected(shape, oldUser), saved(shape))
    }

    private fun remove() {
        db.serverMutationDao().deleteAndInvalidate(subsonic.server())
    }

    private fun edit() {
        assertTrue("another library", db.serverMutationDao().updateAndInvalidate(subsonic.server().copy(username = NEW_USER)))
    }

    /** As `LibraryGraph.mutateServerAndPurge`; [inTheGap] runs between the cancellation and the deletion. */
    private fun purge(change: () -> Unit, inTheGap: () -> Unit = {}) {
        val cleaner = LibraryCacheCleaner(
            coordinator, db.libraryMaintenanceDao(), db.serverDao(), scope,
            onPurged = { inTheGap() },
            beginPurge = { changes.beginPurge(it) },
            endPurge = { changes.endPurge(it) },
        )
        runBlocking {
            changes.beginPurge(SERVER)
            try {
                change()
                cleaner.purge(SERVER)
            } finally {
                changes.endPurge(SERVER)
            }
        }
    }

    private fun start(shape: Shape, force: Boolean): Deferred<SyncOutcome> = passes.async {
        when (shape) {
            Shape.CATALOGUE -> catalogue().sync(SERVER, null, force)
            Shape.INDEX -> index().sync(SERVER, null, force)
            Shape.DETAIL -> albums().refreshAlbum("al", force)
        }
    }

    private fun run(shape: Shape, force: Boolean): SyncOutcome = result(start(shape, force))

    private fun result(pass: Deferred<SyncOutcome>): SyncOutcome = runBlocking { withTimeout(LIMIT_MILLIS) { pass.await() } }

    private fun await(latch: CountDownLatch, what: String) = assertTrue(what, latch.await(LIMIT_MILLIS, TimeUnit.MILLISECONDS))

    private fun hold(user: String, operation: String, offset: String?) = Held(user, operation, offset).also { held = it }

    private fun answer(request: RecordedRequest, payload: (account: String) -> String): MockResponse {
        val account = request.parameter("u")!!
        held?.let {
            if (it.user == account && request.requestUrl!!.encodedPath.endsWith("/${it.operation}") &&
                (it.offset == null || it.offset == request.parameter("offset"))
            ) {
                it.reached.countDown()
                it.release.await(LIMIT_MILLIS, TimeUnit.MILLISECONDS)
            }
        }
        return okAnswer("," + payload(account))
    }

    private fun albums(account: String) = (1..3).map { "$account-album$it" }
    private fun artists(account: String) = (1..3).map { "$account-artist$it" }
    private fun songs(account: String) = (1..2).map { "$account-song$it" }

    private fun expected(shape: Shape, account: String) = when (shape) {
        Shape.CATALOGUE -> albums(account)
        Shape.INDEX -> artists(account)
        Shape.DETAIL -> songs(account)
    }

    private fun saved(shape: Shape): List<String> = shape.rows.flatMap { column(it, SERVER) }.sorted()

    private fun syncState(shape: Shape) = when (shape) {
        Shape.CATALOGUE -> state(SyncResource.ALBUM_CATALOGUE, "all")
        Shape.INDEX -> state(SyncResource.ARTIST_INDEX, "all")
        Shape.DETAIL -> state(SyncResource.ALBUM_DETAIL, "al")
    }

    private fun markedComplete(shape: Shape) = syncState(shape)?.lastSuccessAt != null

    private fun catalogue() = AlbumCatalogueSynchronizer(
        albumDao = db.libraryAlbumDao(),
        serverDao = db.serverDao(),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = coordinator,
        remoteFactory = factory,
        tx = tx,
        folderIdFor = { null },
        clock = { clock },
        pageSize = 2,
    )

    private fun index() = ArtistIndexSynchronizer(
        artistDao = db.libraryArtistDao(),
        serverDao = db.serverDao(),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = coordinator,
        remoteFactory = factory,
        tx = tx,
        changes = changes,
        folderIdFor = { null },
        clock = { clock },
    )

    private fun albums(): AlbumLibraryRepository = AlbumLibraryRepository(
        albumDao = db.libraryAlbumDao(),
        songDao = db.librarySongDao(),
        serverDao = db.serverDao(),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = coordinator,
        synchronizer = catalogue(),
        listSynchronizer = AlbumListSynchronizer(
            albumDao = db.libraryAlbumDao(),
            serverDao = db.serverDao(),
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = coordinator,
            remoteFactory = factory,
            tx = tx,
        ),
        remoteFactory = factory,
        tx = tx,
        activeServerId = MutableStateFlow(SERVER),
        folderIdFor = { null },
        currentServerId = { SERVER },
        offlineEnabled = true,
        scope = scope,
        clock = { clock },
    )

    private companion object {
        const val NEW_USER = "another-account"
        const val LIMIT_MILLIS = 10_000L
    }
}
