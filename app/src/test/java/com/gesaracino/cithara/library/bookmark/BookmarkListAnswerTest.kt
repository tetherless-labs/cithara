@file:OptIn(ExperimentalOkHttpApi::class, ExperimentalCoroutinesApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.bookmark

import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.library.SavedListTest
import com.gesaracino.cithara.library.errorAnswer
import com.gesaracino.cithara.library.okAnswer
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncScopes
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Which `getBookmarks` answers may remove a saved resume point or confirm a waiting bookmark deletion. A list is whole
 * when every entry names an item. A list of entries of which none does says nothing; a list in which only some do is
 * merged, but what it does not name is not proved to be gone.
 *
 * The app's real client and parser, the resume points in the preferences, the deletion outbox over a real database.
 * Synthetic data only.
 */
@RunWith(RobolectricTestRunner::class)
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class BookmarkListAnswerTest : SavedListTest() {

    private val factory by lazy { LibraryRemoteDataSourceFactory(db.serverDao()) }
    private val outbox by lazy { OutboxStore(db, changes, clientForServer = factory::clientForServer) }
    private val deletion by lazy { BookmarkDeletionOutbox(db, outbox, changes, OutboxWriteClient(factory), factory) }

    /** When the last whole list of [seed] was read. */
    private var seeded = 0L

    // ---- a list that names nothing ------------------------------------------------------------------------------

    @Test
    fun aListOfWhichNoEntryHasAnIdIsAFailureAndChangesNothing() {
        seed()
        queueDeletion("b")
        val points = points(SERVER)
        val theirs = points(OTHER_SERVER)
        val waiting = rowsOf("outbox_entry")

        for (list in listOf(
            """{"bookmark":[{}]}""",
            """{"bookmark":{}}""",
            """{"bookmark":[null]}""",
            """{"bookmark":[{"position":5000}]}""",
            """{"bookmark":[{"entry":null,"position":5000}]}""",
            """{"bookmark":[{"entry":{"title":"no id"},"position":5000},{"entry":{"id":" "},"position":6000}]}""",
            """{"bookmark":[{"entry":{"id":""},"position":0}]}""",
        )) {
            clock += 60_000
            list(list)
            val pass = pass()
            assertEquals(list, SyncOutcome.Failed(RemoteError.Malformed), pass.outcome)
            assertEquals(list, emptyList<String>(), pass.pending.map { it.id })
            assertEquals(list, points, points(SERVER))
            assertEquals(list, theirs, points(OTHER_SERVER))
            assertEquals(list, waiting, rowsOf("outbox_entry"))
            assertEquals(list, seeded, bookmarkState().lastSuccessAt)
            assertEquals(list, seeded, bookmarkState().lastFullPassAt)
            assertEquals(list, RemoteError.Malformed.code, bookmarkState().lastError)
        }
    }

    @Test
    fun aListOrAWrapperSentAsNullStaysAFailure() {
        seed()
        val points = points(SERVER)

        for (payload in listOf(""","bookmarks":{"bookmark":null}""", ""","bookmarks":null""", "")) {
            server.on("getBookmarks") { okAnswer(payload) }
            assertEquals(payload, SyncOutcome.Failed(RemoteError.Malformed), pass().outcome)
            assertEquals(payload, points, points(SERVER))
        }
    }

    // ---- a list that names only some of its entries -------------------------------------------------------------

    @Test
    fun aListThatIsNotWholeMergesItsEntriesAndRemovesNothingItDoesNotName() {
        seed()
        val theirs = points(OTHER_SERVER)
        clock += 60_000
        list("""{"bookmark":[${entry("a", 15_000, LATER)},${entry("c", 30_000, LATER)},{},{"position":7},null]}""")

        val pass = pass()

        assertEquals(SyncOutcome.Success, pass.outcome)
        assertEquals("the local point is still sent", listOf("local"), pass.pending.map { it.id })
        assertEquals(mapOf("a" to 15_000L, "b" to 20_000L, "c" to 30_000L, "local" to 5_000L), positions(SERVER))
        assertEquals(theirs, points(OTHER_SERVER))
        assertEquals("a success", clock, bookmarkState().lastSuccessAt)
        assertEquals("not a whole pass", seeded, bookmarkState().lastFullPassAt)
        assertNull(bookmarkState().lastError)
    }

    @Test
    fun aListThatIsNotWholeStillRemovesThePointOfAnItemItNamesWithoutAPosition() {
        seed()
        list("""{"bookmark":[${entry("a", 0, LATER)},{"entry":{"id":"b"}},{}]}""")

        assertEquals(SyncOutcome.Success, pass().outcome)

        assertEquals("c was not named", mapOf("c" to 25_000L, "local" to 5_000L), positions(SERVER))
    }

    // ---- whole lists, as before ---------------------------------------------------------------------------------

    @Test
    fun aWholeListRemovesEverySyncedPointItDoesNotName() {
        for (list in listOf("{}", """{"bookmark":[]}""")) {
            seed()
            val theirs = points(OTHER_SERVER)
            clock += 60_000
            list(list)

            assertEquals(list, SyncOutcome.Success, pass().outcome)

            assertEquals(list, mapOf("local" to 5_000L), positions(SERVER))
            assertEquals(list, theirs, points(OTHER_SERVER))
            assertEquals(list, clock, bookmarkState().lastFullPassAt)
        }
    }

    @Test
    fun inAWholeListAnEntryAtPositionZeroOrWithoutOneRemovesItsPoint() {
        seed()
        clock += 60_000
        list("""{"bookmark":[${entry("a", 0, LATER)},{"entry":{"id":"b"}},${entry("c", 40_000, LATER)}]}""")

        assertEquals(SyncOutcome.Success, pass().outcome)

        assertEquals(mapOf("c" to 40_000L, "local" to 5_000L), positions(SERVER))
        assertEquals(clock, bookmarkState().lastFullPassAt)
    }

    // ---- a waiting deletion that the server answers with error 70 -----------------------------------------------

    @Test
    fun aListThatNamesNothingDoesNotConfirmADeletion() {
        assertEquals(listOf(OutboxProcessor.REFUSED), deliverDeletionOfB("""{"bookmark":[{}]}"""))
    }

    @Test
    fun aListThatIsNotWholeAndDoesNotNameTheItemDoesNotConfirmItsDeletion() {
        assertEquals(listOf(OutboxProcessor.REFUSED), deliverDeletionOfB("""{"bookmark":[${entry("a", 10_000)},{}]}"""))
    }

    @Test
    fun aListThatIsNotWholeAndNamesTheItemDoesNotConfirmItsDeletion() {
        assertEquals(listOf(OutboxProcessor.REFUSED), deliverDeletionOfB("""{"bookmark":[${entry("b", 20_000)},{}]}"""))
    }

    @Test
    fun aWholeListWithoutTheItemConfirmsItsDeletion() {
        assertEquals(emptyList<String>(), deliverDeletionOfB("""{"bookmark":[${entry("a", 10_000)}]}"""))
    }

    @Test
    fun anEmptyListConfirmsADeletion() {
        assertEquals(emptyList<String>(), deliverDeletionOfB("{}"))
    }

    /** The states of the rows left after the queued deletion of "b" was sent, refused with 70 and checked against [list]. */
    private fun deliverDeletionOfB(list: String): List<String> {
        seed()
        queueDeletion("b")
        server.forget()
        server.on("deleteBookmark") { errorAnswer(70) }
        list(list)

        runBlocking { OutboxProcessor(db.outboxDao(), outbox, changes, listOf(deletion)).run(SERVER) }

        assertEquals(listOf("deleteBookmark", "getBookmarks"), server.operations)
        return runBlocking { db.outboxDao().forServer(SERVER) }.map { it.state }
    }

    // ---- the app ------------------------------------------------------------------------------------------------

    /** Three synced points of this server from a whole list, one local point that waits, one point of another server. */
    private fun seed() {
        list("""{"bookmark":[${entry("a", 10_000)},${entry("b", 20_000)},${entry("c", 25_000)}]}""")
        assertEquals(SyncOutcome.Success, pass().outcome)
        seeded = clock
        Preferences.saveResumePointFor(SERVER, "local", 5_000, "local", null, null, null, null, "podcast", 0, null)
        Preferences.mergeServerResumePoints(OTHER_SERVER, mapOf("theirs" to Preferences.ResumePoint("theirs", 1_000,
            "theirs", null, null, null, null, "podcast", 1)))
        assertEquals(mapOf("a" to 10_000L, "b" to 20_000L, "c" to 25_000L, "local" to 5_000L), positions(SERVER))
        assertEquals(mapOf("theirs" to 1_000L), positions(OTHER_SERVER))
    }

    private fun entry(id: String, position: Long, changed: String = EARLIER) =
        """{"entry":{"id":"$id","title":"$id"},"position":$position,"changed":"$changed"}"""

    private fun list(bookmarks: String) = server.on("getBookmarks") { okAnswer(""","bookmarks":$bookmarks""") }

    private fun pass(): BookmarkPass = runBlocking {
        BookmarkSynchronizer(store, SyncPolicy(), coordinator, provider, tx, changes, { false }, { SERVER }, { clock },
            hiddenIds = deletion::hiddenBookmarkIds).syncForUpload(SERVER, true)
    }

    private fun queueDeletion(id: String) = runBlocking {
        assertEquals(true, deletion.complete(SERVER, changes.current(SERVER), id, id, null))
    }

    private fun points(server: String) = Preferences.getContinueListeningFor(server).sortedBy { it.id }

    private fun positions(server: String) = points(server).associate { it.id to it.position }

    private fun bookmarkState() = state(SyncResource.BOOKMARKS, SyncScopes.ALL)!!

    private companion object {
        const val EARLIER = "2026-12-01T10:00:00Z"
        const val LATER = "2026-12-20T10:00:00Z"
    }
}
