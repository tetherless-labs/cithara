@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.album

import com.gesaracino.cithara.library.SavedListTest
import com.gesaracino.cithara.library.albumsJson
import com.gesaracino.cithara.library.okAnswer
import com.gesaracino.cithara.library.operation
import com.gesaracino.cithara.library.parameter
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.scanStatusAnswer
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncScopes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.atomic.AtomicInteger

/**
 * The pages of the album catalogue: only an empty page ends the list, the next one starts
 * after what was received, a page with nothing new fails the pass, and a list that changed while it
 * was read, or a scan that ran, sweeps nothing. The saved catalogue with the real synchronizer,
 * client and database, and the network-only list of the repository; synthetic data only.
 */
@RunWith(RobolectricTestRunner::class)
class CataloguePageRuleTest : SavedListTest() {

    private val listKey = AlbumCatalogueSynchronizer.listKey(SyncScopes.folder(FOLDER))
    private val otherKey = AlbumCatalogueSynchronizer.listKey(SyncScopes.folder(OTHER_FOLDER))

    private fun synchronizer(pageSize: Int = 500) = AlbumCatalogueSynchronizer(
        albumDao = db.libraryAlbumDao(),
        serverDao = db.serverDao(),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = coordinator,
        remoteFactory = provider,
        tx = tx,
        folderIdFor = { null },
        clock = { clock },
        pageSize = pageSize,
    )

    private fun sync(pageSize: Int = 500, folder: String = FOLDER) = runBlocking { synchronizer(pageSize).sync(SERVER, folder, true) }

    private fun saved() = listedAlbums(listKey)

    private fun savedRows() = column("SELECT id FROM library_album WHERE server_id = ? ORDER BY id", SERVER)

    private fun catalogueState() = state(SyncResource.ALBUM_CATALOGUE, SyncScopes.folder(FOLDER))!!

    private fun offsets() = server.requests.filter { it.operation() == "getAlbumList2" }.map { it.parameter("offset")!!.toInt() }

    private fun names(range: IntRange) = range.map { "a$it" }

    /** `getAlbumList2` of a server that never answers more than [cap] albums, whatever is asked. */
    private fun capped(ids: List<String>, cap: Int): (RecordedRequest) -> MockResponse = { request ->
        page(ids.drop(request.parameter("offset")!!.toInt()).take(minOf(cap, request.parameter("size")!!.toInt())))
    }

    private fun page(ids: List<String>): MockResponse =
        okAnswer(if (ids.isEmpty()) ""","albumList2":{}""" else ""","albumList2":{"album":${albumsJson(ids)}}""")

    /** The pages of [pages] by offset, and `{}` at any other one. */
    private fun scripted(vararg pages: Pair<Int, List<String>>): (RecordedRequest) -> MockResponse = { request ->
        page(pages.toMap()[request.parameter("offset")!!.toInt()].orEmpty())
    }

    private class Untouched(val folder: List<String>, val server: List<String>, val likes: Map<String, List<String>>, val success: Long?)

    /**
     * [ids] saved for the folder that is read again, a second folder, another server's list and a
     * waiting like; then the clock moves on and the requests are forgotten.
     */
    private fun save(ids: List<String>): Untouched {
        server.on("getScanStatus") { scanStatusAnswer(false) }
        server.on("getAlbumList2") { capped(if (it.parameter("musicFolderId") == OTHER_FOLDER) listOf("o1", "o2") else ids, 500)(it) }
        assertEquals(SyncOutcome.Success, sync())
        assertEquals(SyncOutcome.Success, sync(folder = OTHER_FOLDER))
        assertEquals(ids, saved())
        albumListOfAnotherServer(listKey)
        waitingLike(albumId = ids.first())
        val before = Untouched(listedAlbums(otherKey), listedAlbums(listKey, OTHER_SERVER), rowsOf("favorite"), catalogueState().lastSuccessAt)
        clock += 60_000
        server.forget()
        return before
    }

    private fun assertOthersUntouched(before: Untouched) {
        assertEquals("the other folder", before.folder, listedAlbums(otherKey))
        assertEquals("the other server", before.server, listedAlbums(listKey, OTHER_SERVER))
        assertEquals("the waiting like", before.likes, rowsOf("favorite"))
    }

    private fun assertSucceeded(outcome: SyncOutcome) {
        assertEquals(SyncOutcome.Success, outcome)
        assertEquals("the success time", clock, catalogueState().lastSuccessAt)
        assertNull(catalogueState().lastError)
    }

    private fun assertFailed(error: RemoteError, outcome: SyncOutcome, before: Untouched) {
        assertEquals(SyncOutcome.Failed(error), outcome)
        assertEquals("the success time", before.success, catalogueState().lastSuccessAt)
        assertEquals(error.code, catalogueState().lastError)
    }

    // ---- the end of the list and the next offset

    @Test
    fun aServerThatCapsAPageAt100IsReadToTheEndAndOnlyItsVanishedAlbumsAreSwept() {
        val before = save(names(0..1204))
        val gone = setOf("a0", "a99", "a100", "a1100", "a1204")
        val now = names(0..1204).filterNot { it in gone }
        server.on("getAlbumList2") { capped(now, 100)(it) }

        val outcome = sync()

        assertEquals("kept, in server order", now, saved())
        assertEquals("the vanished albums are swept", (now + before.folder).sorted(), savedRows())
        assertSucceeded(outcome)
        assertEquals((0..1200 step 100).toList(), offsets())
        assertEquals(13, offsets().size)
        assertOthersUntouched(before)
    }

    @Test
    fun aServerThatHonoursThePageSizeKeepsAndSweepsAsBefore() {
        val before = save(names(0..1204))
        val now = names(0..1199)
        server.on("getAlbumList2") { capped(now, 500)(it) }

        val outcome = sync()

        assertEquals(now, saved())
        assertEquals((now + before.folder).sorted(), savedRows())
        assertSucceeded(outcome)
        assertOthersUntouched(before)
    }

    @Test
    fun theEmptyPageAfterTheLastAlbumsIsAskedFor() {
        save(names(0..1199))
        server.on("getAlbumList2") { capped(names(0..1199), 500)(it) }

        sync()

        assertEquals(listOf(0, 500, 1000, 1200), offsets())
    }

    @Test
    fun anEntryWithoutAnIdCountsForTheNextOffsetAndKeepsItsPlace() {
        val before = save(listOf("a", "b", "c", "x"))
        server.on("getAlbumList2") { request ->
            when (request.parameter("offset")) {
                "0" -> okAnswer(""","albumList2":{"album":[{"id":"a","name":"A"},{"name":"no id"},{"id":"b","name":"B"}]}""")
                "3" -> page(listOf("c"))
                else -> page(emptyList())
            }
        }

        assertSucceeded(sync(pageSize = 3))

        assertEquals(listOf(0, 3, 4), offsets())
        // Not whole: the album it does not name stays at its old place.
        assertEquals(listOf("a", "b", "c", "x"), saved().sorted())
        assertEquals(
            listOf("0", "2", "3", "3"),
            column("SELECT position FROM library_album_list_entry WHERE server_id = ? AND list_key = ? ORDER BY position", SERVER, listKey),
        )
        assertOthersUntouched(before)
    }

    // ---- pages that do not add up

    @Test
    fun aPageWithNothingNewFailsThePassAfterTheSecondRequestAndSweepsNothing() {
        val before = save(listOf("a", "b", "c", "x", "y"))
        // A server that ignores the offset; it stops after five answers, so that no client can ask for ever.
        val answered = AtomicInteger()
        server.on("getAlbumList2") { page(if (answered.incrementAndGet() <= 5) listOf("a", "b", "c") else emptyList()) }

        val outcome = sync(pageSize = 3)

        assertFailed(RemoteError.Malformed, outcome, before)
        assertEquals(listOf(0, 3), offsets())
        assertEquals("nothing is swept", listOf("a", "b", "c", "x", "y"), saved().sorted())
        assertOthersUntouched(before)
    }

    @Test
    fun aPageThatRepeatsAnEarlierAlbumAndBringsNewOnesSweepsNothingAndIsNoSuccess() {
        val before = save(listOf("a", "b", "c", "x"))
        server.on("getAlbumList2", scripted(0 to listOf("a", "b", "c"), 3 to listOf("c", "d", "e")))

        val outcome = sync(pageSize = 3)

        assertEquals(SyncOutcome.Skipped("changed-while-reading"), outcome)
        assertEquals(listOf(0, 3, 6), offsets())
        assertEquals("the rows are updated and none goes", listOf("a", "b", "c", "d", "e", "x"), saved().sorted())
        assertEquals("the success time", before.success, catalogueState().lastSuccessAt)
        assertOthersUntouched(before)
    }

    /** A server with a change token, as Navidrome: the same one before and after the pages. */
    @Test
    fun anOverlapUnderAnUnchangedChangeTokenSweepsNothingAndStoresNoToken() {
        val before = save(listOf("a", "b", "c", "x"))
        server.on("getScanStatus") {
            okAnswer(""","scanStatus":{"scanning":false,"count":1,"lastScan":"2026-12-25T10:00:00Z"}""")
        }
        server.on("getAlbumList2", scripted(0 to listOf("a", "b", "c"), 3 to listOf("c", "d", "e")))

        val outcome = sync(pageSize = 3)

        assertEquals(SyncOutcome.Skipped("changed-while-reading"), outcome)
        assertEquals("asked before and after the pages", 2, server.operations.count { it == "getScanStatus" })
        assertEquals("the rows are updated and none goes", listOf("a", "b", "c", "d", "e", "x"), saved().sorted())
        assertEquals("the success time", before.success, catalogueState().lastSuccessAt)
        assertNull("no token stored", catalogueState().changeToken)
        assertOthersUntouched(before)
    }

    @Test
    fun anAlbumTwiceInOnePageIsNoOverlap() {
        val before = save(listOf("a", "b", "x"))
        server.on("getAlbumList2", scripted(0 to listOf("a", "a", "b")))

        assertSucceeded(sync(pageSize = 3))

        assertEquals(listOf(0, 3), offsets())
        assertEquals(listOf("a", "b"), saved().sorted())
        assertOthersUntouched(before)
    }

    // ---- a pass that is cut

    private fun aPassCutAtOffsetSweepsNothing(cutAt: Int, expected: List<Int>) {
        val all = listOf("a", "b", "c", "d", "e", "f", "x")
        val before = save(all)
        server.on("getAlbumList2") { request ->
            if (request.parameter("offset") == "$cutAt") MockResponse.Builder().code(500).build()
            else capped(all.dropLast(1), 3)(request)
        }

        val outcome = sync()

        assertFailed(RemoteError.Http(500), outcome, before)
        assertEquals(expected, offsets())
        assertEquals("nothing is swept", all, saved().sorted())
        assertOthersUntouched(before)
    }

    @Test
    fun aFailureOnAMiddlePageSweepsNothing() = aPassCutAtOffsetSweepsNothing(3, listOf(0, 3))

    @Test
    fun aFailureOnTheLastEmptyPageSweepsNothing() = aPassCutAtOffsetSweepsNothing(6, listOf(0, 3, 6))

    // ---- a scan

    @Test
    fun whileAScanWithoutAChangeTokenRunsNothingIsSwept() {
        for (now in listOf(emptyList(), listOf("a", "b"))) {
            val before = save(listOf("a", "b", "c", "d"))
            server.on("getScanStatus") { scanStatusAnswer(true) }
            server.on("getAlbumList2") { capped(now, 500)(it) }

            val outcome = sync()

            assertEquals("$now", SyncOutcome.Skipped("scan-in-progress"), outcome)
            assertEquals("$now: kept", listOf("a", "b", "c", "d"), saved().sorted())
            assertEquals("$now: the success time", before.success, catalogueState().lastSuccessAt)
            assertOthersUntouched(before)
            startOver()
        }
    }

    @Test
    fun withNoScanAnEmptyCatalogueClearsThisFolderOnly() {
        val before = save(listOf("a", "b", "c", "d"))
        server.on("getAlbumList2") { page(emptyList()) }

        assertSucceeded(sync())

        assertEquals(listOf(0), offsets())
        assertEquals(emptyList<String>(), saved())
        assertOthersUntouched(before)
    }

    private fun startOver() {
        db.openHelper.writableDatabase.execSQL("DELETE FROM favorite")
        clock += 60_000
    }

    // ---- the network-only list

    private fun networkOnly(): AlbumCatalogueUiState = runBlocking {
        val folders = { _: String -> FOLDER }
        val repository = AlbumLibraryRepository(
            albumDao = db.libraryAlbumDao(),
            songDao = db.librarySongDao(),
            serverDao = db.serverDao(),
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = coordinator,
            synchronizer = synchronizer(),
            listSynchronizer = AlbumListSynchronizer(
                albumDao = db.libraryAlbumDao(),
                serverDao = db.serverDao(),
                stateStore = store,
                policy = SyncPolicy(),
                coordinator = coordinator,
                remoteFactory = provider,
                tx = tx,
                folderIdFor = folders,
                clock = { clock },
            ),
            remoteFactory = provider,
            tx = tx,
            activeServerId = MutableStateFlow(SERVER),
            folderIdFor = folders,
            sessionRemote = { remote() },
            currentServerId = { SERVER },
            offlineEnabled = false,
            scope = scope,
            clock = { clock },
        )
        withTimeout(30_000) { repository.observeCatalogue(flowOf(Unit)).first { !it.isRefreshing } }
    }

    @Test
    fun theNetworkOnlyListReadsACappedServerToTheEnd() {
        server.on("getAlbumList2") { capped(names(0..249), 100)(it) }

        val state = networkOnly()

        assertEquals(names(0..249), state.albums.map { it.id })
        assertNull(state.lastErrorCode)
        assertEquals(listOf(0, 100, 200, 250), offsets())
        assertEquals("nothing is saved", emptyList<String>(), savedRows())
    }

    @Test
    fun theNetworkOnlyListFailsOnAPageWithNothingNew() {
        val answered = AtomicInteger()
        server.on("getAlbumList2") { page(if (answered.incrementAndGet() <= 5) names(0..499) else emptyList()) }

        val state = networkOnly()

        assertEquals(RemoteError.Malformed.code, state.lastErrorCode)
        assertEquals(listOf(0, 500), offsets())
    }

    @Test
    fun theNetworkOnlyListHasAnOverlappingAlbumOnce() {
        server.on("getAlbumList2", scripted(0 to listOf("a", "b", "c"), 3 to listOf("c", "d")))

        val state = networkOnly()

        assertEquals(listOf("a", "b", "c", "d"), state.albums.map { it.id })
        assertNull(state.lastErrorCode)
        assertNotNull(state.lastSuccessAt)
        assertEquals(listOf(0, 3, 5), offsets())
    }

    private companion object {
        const val FOLDER = "f1"
        const val OTHER_FOLDER = "f2"
    }
}
