@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.server

import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.library.SavedListTest
import com.gesaracino.cithara.library.album.AlbumCatalogueSynchronizer
import com.gesaracino.cithara.library.album.AlbumListSynchronizer
import com.gesaracino.cithara.library.artist.ArtistIndexSynchronizer
import com.gesaracino.cithara.library.artist.ArtistLibraryRepository
import com.gesaracino.cithara.library.okAnswer
import com.gesaracino.cithara.library.parameter
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.starred.StarredSynchronizer
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * BS-004-003 for what [PurgeRealPassTest] does not run: a Home album list, the starred items and an
 * artist page, each held while its server is removed, or edited so that it is another account; and
 * the passes over the album catalogue and the artist index that start between the cancellation of
 * the running passes and the deletion of the rows, and end after it. The purge runs as
 * `LibraryGraph.mutateServerAndPurge` runs it; the client comes from the production factory.
 * Synthetic data only.
 */
@RunWith(RobolectricTestRunner::class)
class PurgeFurtherPassTest : SavedListTest() {

    private enum class Shape(val request: String, val resource: SyncResource, val rows: List<String>) {
        ALBUM_LIST("getAlbumList2", SyncResource.ALBUM_LIST, listOf("SELECT album_id FROM library_album_list_entry WHERE server_id = ?")),
        STARRED(
            "getStarred2", SyncResource.STARRED,
            listOf(
                "SELECT id FROM library_album WHERE server_id = ?",
                "SELECT id FROM library_artist WHERE server_id = ?",
                "SELECT id FROM library_song WHERE server_id = ?",
            ),
        ),
        ARTIST_PAGE("getArtist", SyncResource.ARTIST_DETAIL, listOf("SELECT album_id FROM library_album_list_entry WHERE server_id = ?")),
        CATALOGUE("getAlbumList2", SyncResource.ALBUM_CATALOGUE, listOf("SELECT album_id FROM library_album_list_entry WHERE server_id = ?")),
        INDEX("getArtists", SyncResource.ARTIST_INDEX, listOf("SELECT artist_id FROM library_artist_list_entry WHERE server_id = ?")),
    }

    @get:Rule
    val specification = SpecificationRule()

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
                if (page.isEmpty()) """"albumList2":{}""" else """"albumList2":{"album":${albumsJsonOf(page)}}"""
            }
        }
        server.on("getArtists") { request ->
            answer(request) { account ->
                """"artists":{"lastModified":111,"index":[{"name":"A","artist":[${artists(account).joinToString(",") { """{"id":"$it","name":"$it"}""" }}]}]}"""
            }
        }
        server.on("getStarred2") { request ->
            answer(request) { account ->
                val star = """"starred":"2020-01-01T00:00:00Z""""
                """"starred2":{"album":[{"id":"$account-album1","name":"a",$star}],""" +
                    """"artist":[{"id":"$account-artist1","name":"b",$star}],"song":[{"id":"$account-song1","title":"c",$star}]}"""
            }
        }
        server.on("getArtist") { request ->
            answer(request) { account -> """"artist":{"id":"ar","name":"ar","album":${albumsJsonOf(albums(account))}}""" }
        }
    }

    @After
    fun endPasses() {
        held?.release?.countDown()
        passes.cancelAndJoinBlocking()
    }

    // The control: without a purge a pass saves its account's answer and marks it loaded.

    @Test fun albumListWithoutAPurge() = control(Shape.ALBUM_LIST)
    @Test fun starredWithoutAPurge() = control(Shape.STARRED)
    @Test fun artistPageWithoutAPurge() = control(Shape.ARTIST_PAGE)

    // A pass that is running when the purge begins.

    @Test fun albumListHeldAcrossARemoval() = heldAcrossARemoval(Shape.ALBUM_LIST)
    @Test fun starredHeldAcrossARemoval() = heldAcrossARemoval(Shape.STARRED)
    @Test fun artistPageHeldAcrossARemoval() = heldAcrossARemoval(Shape.ARTIST_PAGE)

    @Test fun albumListHeldAcrossAnEditIsReadInFullForTheNewAccount() = heldAcrossAnEdit(Shape.ALBUM_LIST)
    @Test fun starredHeldAcrossAnEditAreReadInFullForTheNewAccount() = heldAcrossAnEdit(Shape.STARRED)
    @Test fun artistPageHeldAcrossAnEditIsReadInFullForTheNewAccount() = heldAcrossAnEdit(Shape.ARTIST_PAGE)

    // A pass that starts after the running passes are cancelled and before the rows are deleted.

    @Test fun albumListStartedInTheGapOfARemoval() = startedInTheGapOfARemoval(Shape.ALBUM_LIST)
    @Test fun starredStartedInTheGapOfARemoval() = startedInTheGapOfARemoval(Shape.STARRED)
    @Test fun artistPageStartedInTheGapOfARemoval() = startedInTheGapOfARemoval(Shape.ARTIST_PAGE)

    @Test fun albumListStartedInTheGapOfAnEditAndAnsweredAfterIt() = startedInTheGapOfAnEdit(Shape.ALBUM_LIST)
    @Test fun starredStartedInTheGapOfAnEditAndAnsweredAfterIt() = startedInTheGapOfAnEdit(Shape.STARRED)
    @Test fun artistPageStartedInTheGapOfAnEditAndAnsweredAfterIt() = startedInTheGapOfAnEdit(Shape.ARTIST_PAGE)

    // A pass over several requests, or one that checks the change token, that starts in the gap of
    // an edit: what it saved before the deletion is deleted, and it still records the library as read.

    @KnownDeviation(
        "BS-004-003",
        "marked loaded expected:<\\[another-account-album1, another-account-album2, another-account-album3\\]> " +
            "but was:<\\[another-account-album3\\]>",
    )
    @Test
    fun catalogueStartedInTheGapOfAnEditIsNotMarkedLoadedWithAlbumsMissing() {
        saveTheOldLibrary(Shape.CATALOGUE)
        // The first page is answered and saved before the deletion, the rest after it.
        endsAfterTheDeletion(Shape.CATALOGUE, hold(NEW_USER, "getAlbumList2", "2"), force = true)
    }

    @KnownDeviation(
        "BS-004-003",
        "marked loaded expected:<\\[another-account-album1, another-account-album2, another-account-album3\\]> " +
            "but was:<\\[\\]>",
    )
    @Test
    fun staleCatalogueCheckedInTheGapOfAnEditIsNotMarkedLoadedWhileEmpty() {
        saveTheOldLibrary(Shape.CATALOGUE)
        clock += STALE_MILLIS
        // The pass reads the old bookkeeping and gets the same change token only after the deletion.
        endsAfterTheDeletion(Shape.CATALOGUE, hold(NEW_USER, "getScanStatus"), force = false)
    }

    @KnownDeviation(
        "BS-004-003",
        "marked loaded expected:<\\[another-account-artist1, another-account-artist2, another-account-artist3\\]> " +
            "but was:<\\[\\]>",
    )
    @Test
    fun staleIndexCheckedInTheGapOfAnEditIsNotMarkedLoadedWhileEmpty() {
        saveTheOldLibrary(Shape.INDEX)
        clock += STALE_MILLIS
        endsAfterTheDeletion(Shape.INDEX, hold(NEW_USER, "getArtists"), force = false)
    }

    private fun control(shape: Shape) {
        assertEquals(SyncOutcome.Success, run(shape, force = true))
        assertEquals(expected(shape, oldUser), saved(shape))
        assertTrue("marked loaded", markedLoaded(shape))
    }

    private fun heldAcrossARemoval(shape: Shape) {
        holdAcross(shape, ::remove)
    }

    private fun heldAcrossAnEdit(shape: Shape) {
        holdAcross(shape, ::edit)
        held = null

        assertEquals(SyncOutcome.Success, run(shape, force = false))

        assertEquals("the new account, in full", expected(shape, NEW_USER), saved(shape))
        assertTrue("marked loaded", markedLoaded(shape))
    }

    private fun holdAcross(shape: Shape, change: () -> Unit) {
        saveTheOldLibrary(shape)
        val request = hold(oldUser, shape.request)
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
        endsAfterTheDeletion(shape, hold(NEW_USER, shape.request), force = true)
    }

    /** A pass of the edited account that starts in the gap; [request] of it is answered after the deletion. */
    private fun endsAfterTheDeletion(shape: Shape, request: Held, force: Boolean) {
        var pass: Deferred<SyncOutcome>? = null

        purge(::edit) {
            pass = start(shape, force)
            await(request.reached, "the gap pass to be held")
        }
        request.release.countDown()

        assertEquals(SyncOutcome.Success, result(pass!!))
        assertEquals("only the new account", emptyList<String>(), saved(shape).filter { it.startsWith(oldUser) })
        if (markedLoaded(shape)) assertEquals("marked loaded", expected(shape, NEW_USER), saved(shape))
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
            Shape.ALBUM_LIST -> albumList().sync(SERVER, LIST, null, force)
            Shape.STARRED -> starred().sync(SERVER, force)
            Shape.ARTIST_PAGE -> artistPages().refreshArtist("ar", force)
            Shape.CATALOGUE -> catalogue().sync(SERVER, null, force)
            Shape.INDEX -> index().sync(SERVER, null, force)
        }
    }

    private fun run(shape: Shape, force: Boolean): SyncOutcome = result(start(shape, force))

    private fun result(pass: Deferred<SyncOutcome>): SyncOutcome = runBlocking { withTimeout(LIMIT_MILLIS) { pass.await() } }

    private fun await(latch: CountDownLatch, what: String) = assertTrue(what, latch.await(LIMIT_MILLIS, TimeUnit.MILLISECONDS))

    private fun hold(user: String, operation: String, offset: String? = null) = Held(user, operation, offset).also { held = it }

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

    private fun albumsJsonOf(ids: List<String>) = ids.joinToString(",", "[", "]") { """{"id":"$it","name":"$it","songCount":1}""" }

    private fun albums(account: String) = (1..3).map { "$account-album$it" }

    private fun artists(account: String) = (1..3).map { "$account-artist$it" }

    private fun expected(shape: Shape, account: String) = when (shape) {
        Shape.ALBUM_LIST, Shape.ARTIST_PAGE, Shape.CATALOGUE -> albums(account)
        Shape.INDEX -> artists(account)
        Shape.STARRED -> listOf("$account-album1", "$account-artist1", "$account-song1")
    }.sorted()

    private fun saved(shape: Shape): List<String> = shape.rows.flatMap { column(it, SERVER) }.sorted()

    private fun syncState(shape: Shape) = when (shape) {
        Shape.ALBUM_LIST -> state(shape.resource, AlbumListSynchronizer.listKey(LIST, "all"))
        Shape.STARRED -> runBlocking { store.get(StarredSynchronizer.key(SERVER)) }
        Shape.ARTIST_PAGE -> state(shape.resource, "ar")
        Shape.CATALOGUE, Shape.INDEX -> state(shape.resource, "all")
    }

    private fun markedLoaded(shape: Shape) = syncState(shape)?.lastSuccessAt != null

    private fun albumList() = AlbumListSynchronizer(
        albumDao = db.libraryAlbumDao(),
        serverDao = db.serverDao(),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = coordinator,
        remoteFactory = factory,
        tx = tx,
        folderIdFor = { null },
        clock = { clock },
    )

    private fun starred() = StarredSynchronizer(
        albumDao = db.libraryAlbumDao(),
        artistDao = db.libraryArtistDao(),
        songDao = db.librarySongDao(),
        favoriteDao = db.favoriteDao(),
        serverDao = db.serverDao(),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = coordinator,
        remoteFactory = factory,
        tx = tx,
        clock = { clock },
        currentServer = { SERVER },
        changes = changes,
    )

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

    private fun artistPages() = ArtistLibraryRepository(
        artistDao = db.libraryArtistDao(),
        albumDao = db.libraryAlbumDao(),
        songDao = db.librarySongDao(),
        serverDao = db.serverDao(),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = coordinator,
        indexSynchronizer = index(),
        remoteFactory = factory,
        tx = tx,
        activeServerId = MutableStateFlow(SERVER),
        folderIdFor = { null },
        offlineEnabled = true,
        scope = scope,
        clock = { clock },
    )

    private companion object {
        const val NEW_USER = "another-account"
        const val LIST = "newest"
        const val LIMIT_MILLIS = 10_000L
        val STALE_MILLIS = TimeUnit.HOURS.toMillis(13)
    }
}
