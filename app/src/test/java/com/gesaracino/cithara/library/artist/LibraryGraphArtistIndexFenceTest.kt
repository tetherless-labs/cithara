@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.artist

import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.ScriptedSubsonicServer
import com.gesaracino.cithara.library.errorAnswer
import com.gesaracino.cithara.library.okAnswer
import com.gesaracino.cithara.library.scanStatusAnswer
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncScopes
import com.gesaracino.cithara.testutil.library.LibraryWork
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The artist synchronizer as the app builds it (`LibraryGraph`) shares the change fence of the server changes: an
 * inferred empty index whose last answer arrives while the server entry is being changed clears nothing.
 *
 * The answer is released inside `LibraryGraph.mutateServerAndPurge`, after the change of the entry is committed and
 * before the purge cancels the running passes. There only the fence can refuse it.
 *
 * The process-wide graph, its database and its client factory are used as they are, under a server id of the test's
 * own; the database is emptied afterwards. Synthetic data only.
 */
@RunWith(RobolectricTestRunner::class)
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class LibraryGraphArtistIndexFenceTest {

    private val serverId = "artist-fence-" + UUID.randomUUID()
    private val mock = MockWebServer()
    private val server = ScriptedSubsonicServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = serverId)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val reached = CountDownLatch(1)
    private val release = CountDownLatch(1)

    @Before
    fun saveTwoIndexes() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        mock.dispatcher = server
        io { LibraryGraph.database.serverDao().insertNew(subsonic.server()) }
        server.on("getArtists") { okAnswer(""","artists":{"index":[{"name":"A","artist":[{"id":"abba","name":"abba"}]}]}""") }
        for (folder in listOf("f1", "f2")) assertEquals(SyncOutcome.Success, io { sync(folder) })
    }

    @After
    fun endTheWork() {
        release.countDown()
        scope.cancel()
        runBlocking { withTimeout(LIMIT_MILLIS) { scope.coroutineContext.job.join() } }
        runBlocking { withTimeout(LIMIT_MILLIS) { LibraryGraph.syncCoordinator.cancelServer(serverId) } }
        LibraryWork.emptyDatabase(serverId)
        mock.shutdown()
    }

    @Test
    fun anEmptyIndexThatArrivesWhileTheEntryIsChangedClearsNothing() {
        val pass = passHeldAtTheAlbumList("f1")
        var outcome: SyncOutcome? = null
        var whenAnswered = emptyList<String>()

        io {
            LibraryGraph.mutateServerAndPurge(serverId) {
                val changed = LibraryGraph.database.serverMutationDao()
                    .updateAndInvalidate(subsonic.server().copy(username = "another-user"))
                release.countDown()
                outcome = runBlocking { withTimeout(LIMIT_MILLIS) { pass.await() } }
                whenAnswered = artists("f1")
                changed
            }
        }

        assertEquals(SyncOutcome.Skipped("server-changed"), outcome)
        assertEquals("the old answer wrote nothing", listOf("abba"), whenAnswered)
        assertEquals("the change was a change of library", emptyList<String>(), artists("f1"))
    }

    @Test
    fun theSameEmptyIndexWithoutAChangeClearsItsOwnFolderOnly() {
        val pass = passHeldAtTheAlbumList("f1")

        release.countDown()

        assertEquals(SyncOutcome.Success, runBlocking { withTimeout(LIMIT_MILLIS) { pass.await() } })
        assertEquals(emptyList<String>(), artists("f1"))
        assertEquals(listOf("abba"), artists("f2"))
    }

    /** `getArtists` answers 70, no scan runs, and the album list that would confirm the empty library is held. */
    private fun passHeldAtTheAlbumList(folder: String): Deferred<SyncOutcome> {
        server.on("getArtists") { errorAnswer(70) }
        server.on("getScanStatus") { scanStatusAnswer(false) }
        server.on("getAlbumList2") {
            reached.countDown()
            check(release.await(LIMIT_MILLIS, TimeUnit.MILLISECONDS)) { "never released" }
            okAnswer(""","albumList2":{}""")
        }
        val pass = scope.async { sync(folder) }
        assertTrue("the second request", reached.await(LIMIT_MILLIS, TimeUnit.MILLISECONDS))
        return pass
    }

    private suspend fun sync(folder: String) = LibraryGraph.artistIndexSynchronizer.sync(serverId, folder, true)

    private fun artists(folder: String): List<String> = io {
        LibraryGraph.database.query(
            "SELECT artist_id FROM library_artist_list_entry WHERE server_id = ? AND list_key = ? ORDER BY position",
            arrayOf<Any>(serverId, ArtistIndexSynchronizer.listKey(SyncScopes.folder(folder))),
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
    }

    private fun <T> io(body: suspend () -> T): T = runBlocking(Dispatchers.IO) { withTimeout(LIMIT_MILLIS) { body() } }

    private companion object {
        const val LIMIT_MILLIS = 20_000L
    }
}
