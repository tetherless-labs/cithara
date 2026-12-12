package com.gesaracino.cithara.library.playlist

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.library.remote.*
import com.gesaracino.cithara.library.sync.*
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.Playlists
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@OptIn(markerClass = [UnstableApi::class])
class PlaylistCatalogueSynchronizerTest {
    private lateinit var db: AppDatabase
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val changes = ServerChangeCounter(scope)
    private val revision = PlaylistRevision()
    @Volatile private var active = "a"
    @Volatile private var offline = false
    private val calls = LinkedBlockingQueue<Pair<Call<ApiResponse>, Callback<ApiResponse>>>()
    private val api = object : LibraryApi by FakeLibraryApi(FakeCall()) {
        override fun playlistsForSync(): Call<ApiResponse> {
            val delegate = FakeCall()
            return object : Call<ApiResponse> by delegate {
                override fun enqueue(callback: Callback<ApiResponse>) { calls.put(this to callback) }
            }
        }
    }
    private lateinit var state: SyncStateStore
    private lateinit var sync: PlaylistCatalogueSynchronizer
    private lateinit var gateway: PlaylistCatalogueGateway
    private val key = SyncKey("a", SyncResource.PLAYLIST_CATALOGUE, SyncScopes.ALL)

    @Before fun setup() {
        db = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        val provider = object : LibraryRemoteProvider { override suspend fun forServer(serverId: String) = LibraryRemoteDataSource(api) }
        val tx = RoomTransactionRunner(db)
        state = SyncStateStore(db.librarySyncStateDao())
        val store = PlaylistCatalogueStore(db)
        sync = PlaylistCatalogueSynchronizer(store, state, SyncPolicy(), SyncCoordinator(scope), provider, tx, changes, revision, { offline }, { active })
        gateway = PlaylistCatalogueGateway(sync, revision, changes, state, tx, provider, scope)
        db.playlistDao().insertFor("a", Playlist("p", "Original"))
    }
    @After fun close() { scope.cancelAndJoinBlocking(); db.close() }

    private fun nextCall(): Pair<Call<ApiResponse>, Callback<ApiResponse>> = checkNotNull(calls.poll(5, TimeUnit.SECONDS))
    private fun answer(pair: Pair<Call<ApiResponse>, Callback<ApiResponse>>, name: String) {
        val response = okApiResponse { playlists = Playlists(listOf(Playlist("p", name))) }
        pair.second.onResponse(pair.first, Response.success(response, rawResponse()))
    }

    @Test fun mutationRejectsHeldForcedResponseAndStartsPostEditPass() = runBlocking {
        val old = async(Dispatchers.IO) { sync.sync("a", true) }
        val held = nextCall()
        val mutation = gateway.acceptedMutation("a", changes.current("a"), Runnable { db.playlistDao().updateName("a", "p", "Edited") })
        withTimeout(5_000) { while (revision.current("a") == 0L) yield() }
        answer(held, "Stale")
        assertEquals(SyncOutcome.Skipped("playlist-changed"), old.await())
        val fresh = nextCall()
        assertEquals("Edited", db.playlistDao().getAllSync("a").single().name)
        assertNull(state.get(key)?.lastSuccessAt)
        answer(fresh, "Edited")
        withTimeout(5_000) { mutation.join() }
        assertEquals("Edited", db.playlistDao().getAllSync("a").single().name)
        assertNotNull(state.get(key)?.lastSuccessAt)
    }

    @Test fun heldResponseCannotResurrectDeletedPlaylist() = runBlocking {
        val old = async(Dispatchers.IO) { sync.sync("a", true) }
        val held = nextCall()
        val mutation = gateway.acceptedMutation("a", changes.current("a"), Runnable { db.playlistDao().deleteById("a", "p") })
        withTimeout(5_000) { while (revision.current("a") == 0L) yield() }
        answer(held, "Stale")
        assertEquals(SyncOutcome.Skipped("playlist-changed"), old.await())
        val fresh = nextCall()
        assertTrue(db.playlistDao().getAllSync("a").isEmpty())
        assertNull(state.get(key)?.lastSuccessAt)
        fresh.second.onResponse(fresh.first, Response.success(okApiResponse { playlists = Playlists(emptyList()) }, rawResponse()))
        withTimeout(5_000) { mutation.join() }
        assertTrue(db.playlistDao().getAllSync("a").isEmpty())
    }

    @Test fun purgeRejectsHeldResponseWithoutRetrying() = runBlocking<Unit> {
        val pending = async(Dispatchers.IO) { sync.sync("a", true) }
        val held = nextCall()
        changes.beginPurge("a")
        answer(held, "Stale")
        assertEquals(SyncOutcome.Skipped("server-changed"), withTimeout(5_000) { pending.await() })
        assertEquals("Original", db.playlistDao().getAllSync("a").single().name)
        assertNull(state.get(key))
        changes.endPurge("a")
    }

    @Test fun exceptionInPostMutationPassDoesNotRetryForever() = runBlocking<Unit> {
        val provider = object : LibraryRemoteProvider {
            override suspend fun forServer(serverId: String): LibraryRemoteDataSource = error("controlled failure")
        }
        val failing = PlaylistCatalogueSynchronizer(
            PlaylistCatalogueStore(db), state, SyncPolicy(), SyncCoordinator(scope), provider,
            RoomTransactionRunner(db), changes, revision, { false }, { active },
        )
        revision.mutate("a") { }
        val result = withTimeout(5_000) { failing.syncAfterMutation("a", revision.current("a")) }
        assertTrue(result is SyncOutcome.Failed)
    }

    @Test fun acceptedMutationPreventsAnOlderDetailCommit() = runBlocking<Unit> {
        val captured = gateway.detailRevision("a")
        revision.mutate("a") { db.playlistDao().updateName("a", "p", "Edited") }
        var ran = false
        assertFalse(gateway.commitDetailBlocking("a", captured, Runnable { ran = true }))
        assertFalse(ran)
        assertEquals("Edited", db.playlistDao().getAllSync("a").single().name)
    }

    @Test fun switchedAwayMutationInvalidatesFreshnessForReturn() = runBlocking {
        val first = async(Dispatchers.IO) { sync.sync("a", true) }
        answer(nextCall(), "Original")
        assertEquals(SyncOutcome.Success, first.await())
        active = "b"
        gateway.acceptedMutation("a", changes.current("a"), Runnable { db.playlistDao().updateName("a", "p", "Edited") }).join()
        assertNull(state.get(key)?.lastSuccessAt)
        active = "a"
        val again = async(Dispatchers.IO) { sync.sync("a", false) }
        answer(nextCall(), "Edited")
        assertEquals(SyncOutcome.Success, again.await())
        assertEquals("Edited", db.playlistDao().getAllSync("a").single().name)
    }
}
