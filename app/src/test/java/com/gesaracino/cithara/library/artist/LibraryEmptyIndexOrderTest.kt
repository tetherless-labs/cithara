@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.artist

import android.content.Context
import android.net.ConnectivityManager
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.library.errorAnswer
import com.gesaracino.cithara.library.okAnswer
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.remote.RemoteResult
import com.gesaracino.cithara.library.scanStatusAnswer
import com.gesaracino.cithara.library.server.LibraryCacheCleaner
import com.gesaracino.cithara.library.sync.SyncOutcome
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The error-70 clearing against the HTTP cache, against a server that does not answer 70 at all,
 * and against a server removed or edited while the second answer is on its way. The production
 * purge (`ServerChangeCounter`, `LibraryCacheCleaner`) as `LibraryGraph.mutateServerAndPurge`
 * runs it; synthetic data only.
 */
@RunWith(RobolectricTestRunner::class)
class LibraryEmptyIndexOrderTest : SavedArtistIndexTest() {

    private val reached = CountDownLatch(1)
    private val release = CountDownLatch(1)

    @Before
    fun save() {
        saveTheIndexes()
        server.forget()
    }

    @Test
    fun anAlbumListFromTheHttpCacheIsNoEvidence() {
        server.on("getAlbumList2") { okAnswer(""","albumList2":{}""", cacheControl = "public, max-age=3600") }
        val primed = runBlocking { remote().getAlbumListPage("alphabeticalByName", 1, 0, "f1") }
        assertTrue("$primed", primed is RemoteResult.Success)
        server.forget()
        server.on("getArtists") { errorAnswer(70) }
        // The pass asks the server for the album list, so only a phone without a network is answered by the cache: the
        // network goes away before the album list is asked.
        server.on("getScanStatus") { deviceHasNoNetwork(); scanStatusAnswer(false) }
        val rows = artistRows()

        val outcome = sync("f1")

        assertEquals("the album list came from the cache", listOf("getArtists", "getScanStatus"), server.operations)
        assertEquals(SyncOutcome.Failed(RemoteError.Subsonic(70)), outcome)
        assertEquals(rows, artistRows())
        val stored = subsonic.client(subsonic.server()).albumSongListClient
            .getAlbumList2("alphabeticalByName", 1, 0, null, null, "f1").execute()
        assertTrue("control: the cache holds an album list for that request", stored.isSuccessful && stored.raw().cacheResponse != null)
    }

    @Test
    fun nothingIsAskedFurtherWithoutAnError70() {
        server.on("getArtists") { okAnswer(""","artists":{"index":[{"name":"A","artist":[{"id":"abba","name":"abba"}]}]}""") }
        assertEquals(SyncOutcome.Success, sync("f1"))
        assertEquals("a filled index", listOf("getArtists"), server.operations)

        for ((answer, error) in listOf<Pair<MockResponse, RemoteError>>(
            errorAnswer(50) to RemoteError.Subsonic(50),
            MockResponse.Builder().code(500).build() to RemoteError.Http(500),
        )) {
            server.forget()
            server.on("getArtists") { answer }
            assertEquals(SyncOutcome.Failed(error), sync("f1"))
            assertEquals("$error", listOf("getArtists"), server.operations)
            assertEquals("$error", listOf("abba"), listedArtists(listKey("f1")))
        }
    }

    @Test
    fun aReplyThatArrivesAfterTheServerWasRemovedClearsAndWritesNothing() {
        heldReplyOverAPurge { db.serverDao().delete(subsonic.server()) }
        assertEquals("the removed server stays removed", null, db.serverDao().getById(SERVER))
    }

    @Test
    fun aReplyThatArrivesAfterTheServerWasEditedClearsAndWritesNothing() {
        heldReplyOverAPurge { db.serverDao().update(subsonic.server().copy(username = "another-user")) }
    }

    /**
     * A change that leaves the running pass alive (the purge finds nothing to do): the answer does
     * reach the final write, and only the server's change fence can refuse it.
     */
    @Test
    fun aReplyThatArrivesAfterAChangeThatDidNotCancelThePassIsRefusedByTheFence() {
        holdTheAlbumList()
        val rows = artistRows()
        val success = indexState("f1").lastSuccessAt
        clock += 60_000
        val pass = scope.async { synchronizer().sync(SERVER, "f1", true) }
        assertTrue("the second request", reached.await(10, TimeUnit.SECONDS))

        runBlocking {
            changes.beginPurge(SERVER)
            changes.endPurge(SERVER)
        }
        release.countDown()
        val outcome = runBlocking { pass.await() }

        assertEquals(SyncOutcome.Skipped("server-changed"), outcome)
        assertEquals("no row changed", rows, artistRows())
        assertEquals("no success", success, indexState("f1").lastSuccessAt)
    }

    private fun deviceHasNoNetwork() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, ShadowNetworkCapabilities.newInstance())
    }

    private fun holdTheAlbumList() {
        server.on("getArtists") { errorAnswer(70) }
        server.on("getScanStatus") { scanStatusAnswer(false) }
        server.on("getAlbumList2") {
            reached.countDown()
            check(release.await(10, TimeUnit.SECONDS)) { "never released" }
            okAnswer(""","albumList2":{}""")
        }
    }

    private fun heldReplyOverAPurge(mutation: () -> Unit) {
        holdTheAlbumList()
        val cleaner = LibraryCacheCleaner(
            coordinator, db.libraryMaintenanceDao(), db.serverDao(), scope,
            beginPurge = { changes.beginPurge(it) },
            endPurge = { changes.endPurge(it) },
        )
        val pass = scope.async { synchronizer().sync(SERVER, "f1", true) }
        assertTrue("the second request", reached.await(10, TimeUnit.SECONDS))

        runBlocking {
            changes.beginPurge(SERVER)
            try {
                mutation()
                cleaner.purge(SERVER)
            } finally {
                changes.endPurge(SERVER)
            }
        }
        release.countDown()
        runBlocking { pass.join() }

        for (table in listOf("library_artist", "library_artist_list_entry", "library_sync_state")) {
            assertEquals("$table", emptyList<String>(), column("SELECT server_id FROM $table WHERE server_id = ?", SERVER))
        }
        assertEquals("the other server", listOf("theirs"), listedArtists(listKey("f1"), OTHER_SERVER))
    }
}
