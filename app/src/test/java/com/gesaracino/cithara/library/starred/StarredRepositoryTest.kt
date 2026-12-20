package com.gesaracino.cithara.library.starred

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.core.network.ReconnectCounter
import com.gesaracino.cithara.database.dao.FavoriteDao
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import com.gesaracino.cithara.library.album.toEntity
import com.gesaracino.cithara.library.album.toSongEntity
import com.gesaracino.cithara.library.artist.toEntity
import com.gesaracino.cithara.library.fakes.FakeLibraryAlbumDao
import com.gesaracino.cithara.library.fakes.FakeLibraryArtistDao
import com.gesaracino.cithara.library.fakes.FakeLibrarySongDao
import com.gesaracino.cithara.library.fakes.FakeLibrarySyncStateDao
import com.gesaracino.cithara.library.fakes.FakeRemoteProvider
import com.gesaracino.cithara.library.fakes.FakeServerDao
import com.gesaracino.cithara.library.fakes.PassThroughTransactionRunner
import com.gesaracino.cithara.library.fakes.ScriptedLibraryApi
import com.gesaracino.cithara.library.fakes.starredCall
import com.gesaracino.cithara.library.remote.FakeCall
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.testutil.MainDispatcherRule
import java.io.IOException
import java.util.Date
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import okhttp3.Request
import okio.Timeout
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

/**
 * [StarredRepository] over fake DAOs and a scripted API, on virtual time. The real SQL and the
 * synchronizer's atomicity are covered by the instrumented tests in `library/starred`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StarredRepositoryTest {
    @get:Rule(order = 0) val instantTaskRule = InstantTaskExecutorRule()
    @get:Rule(order = 1) val mainRule = MainDispatcherRule()

    private val base = 10_000_000_000L
    private val hour = TimeUnit.HOURS.toMillis(1)
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    private class EmptyFavoriteDao : FavoriteDao {
        override fun markRefused(serverId: String, timestamp: Long, code: String): Int = 0
        override fun clearRefusal(serverId: String, timestamp: Long): Int = 0
        override fun maxTimestamp(): Long = getAll().maxOfOrNull { it.timestamp } ?: 0L
        override fun getAll(): List<Favorite> = emptyList()
        override fun getForServer(serverId: String): List<Favorite> = emptyList()
        override fun insert(favorite: Favorite) = Unit
        override fun delete(favorite: Favorite) = Unit
        override fun deleteAll() = Unit
    }

    private inner class Harness(
        val testScope: TestScope,
        serverIds: Set<String> = setOf("A"),
        activeId: String? = "A",
        offlineEnabled: Boolean = true,
    ) {
        val dispatcher: CoroutineDispatcher = StandardTestDispatcher(testScope.testScheduler)
        val dispatchers = object : DispatcherProvider {
            override val main = dispatcher
            override val default = dispatcher
            override val io = dispatcher
        }

        /** The server-bound API behind the sync (cached mode). */
        val api = ScriptedLibraryApi()

        /** The session API (network-only mode). */
        val sessionApi = ScriptedLibraryApi()
        val albumDao = FakeLibraryAlbumDao()
        val artistDao = FakeLibraryArtistDao()
        val songDao = FakeLibrarySongDao()
        val serverDao = FakeServerDao(*serverIds.toTypedArray())
        val stateDao = FakeLibrarySyncStateDao()
        val tx = PassThroughTransactionRunner()
        val provider = FakeRemoteProvider(api, serverIds)
        val clock: () -> Long = { base + testScope.testScheduler.currentTime }
        val store = SyncStateStore(stateDao, clock)
        val active = MutableStateFlow(activeId)
        val appScope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes += it }
        private val collectScope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes += it }
        val coordinator = SyncCoordinator(appScope)
        val synchronizer = StarredSynchronizer(
            albumDao = albumDao,
            artistDao = artistDao,
            songDao = songDao,
            favoriteDao = EmptyFavoriteDao(),
            serverDao = serverDao,
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = coordinator,
            remoteFactory = provider,
            tx = tx,
            dispatchers = dispatchers,
            clock = clock,
        )
        val offline = ReconnectCounter()
        val repo = StarredRepository(
            albumDao = albumDao,
            artistDao = artistDao,
            songDao = songDao,
            serverDao = serverDao,
            stateStore = store,
            coordinator = coordinator,
            synchronizer = synchronizer,
            activeServerId = active,
            sessionRemote = { LibraryRemoteDataSource(sessionApi) },
            offlineEnabled = offlineEnabled,
            scope = appScope,
            dispatchers = dispatchers,
            reconnects = offline.count,
        )

        fun <T> collect(flow: Flow<T>): MutableList<T> {
            val out = mutableListOf<T>()
            // Not backgroundScope: advanceUntilIdle() does not run background-only work.
            collectScope.launch { flow.collect { out += it } }
            return out
        }

        suspend fun seedState(lastSuccessAgo: Long? = null, lastAttemptAgo: Long? = lastSuccessAgo, error: String? = null, server: String = "A") {
            val now = clock()
            stateDao.upsert(
                LibrarySyncStateEntity(
                    serverId = server,
                    resource = SyncResource.STARRED.name,
                    scope = "all",
                    lastAttemptAt = lastAttemptAgo?.let { now - it },
                    lastSuccessAt = lastSuccessAgo?.let { now - it },
                    lastFullPassAt = lastSuccessAgo?.let { now - it },
                    lastError = error,
                    generation = 1L,
                    changeToken = null,
                ),
            )
        }

        /** Starred rows of [server]; [ids] get decreasing timestamps, so the first is the newest. */
        suspend fun seedAlbums(vararg ids: String, server: String = "A", label: String = server) {
            albumDao.upsertAlbums(ids.mapIndexed { i, id ->
                AlbumID3(id = id, name = "$label-$id", starred = Date(10_000L - i)).toEntity(server, 1L)
            })
        }

        suspend fun seedArtists(vararg ids: String, server: String = "A", label: String = server) {
            artistDao.upsertArtists(ids.mapIndexed { i, id ->
                ArtistID3(id = id, name = "$label-$id", starred = Date(10_000L - i)).toEntity(server, 1L)
            })
        }

        suspend fun seedSongs(vararg ids: String, server: String = "A", label: String = server) {
            songDao.upsertSongs(ids.mapIndexed { i, id ->
                Child(id = id, title = "$label-$id", albumId = "al", starred = Date(10_000L - i)).toSongEntity(server, "al", 1L)
            })
        }

        /** Rewrites the row of [id] without touching its star (a rename). */
        suspend fun renameAlbum(id: String, name: String, server: String = "A") {
            val row = albumDao.albums.getValue(server to id)
            albumDao.upsertAlbums(listOf(row.copy(name = name)))
        }
    }

    private fun album(id: String, starredAt: Long = 1L) = AlbumID3(id = id, name = "Album $id", starred = Date(starredAt))
    private fun artist(id: String, starredAt: Long = 1L) = ArtistID3(id = id, name = "Artist $id", starred = Date(starredAt))
    private fun song(id: String, starredAt: Long = 1L) = Child(id = id, title = "Song $id", albumId = "al", starred = Date(starredAt))

    private fun networkFailure() = FakeCall(failure = IOException("offline"))

    private val many = (1..40).map { "id%02d".format(it) }.toTypedArray()

    // ------------------------------------------------------------------------------------- lists

    @Test
    fun cachedListsAreServedNewestStarFirstForEveryKind() = runTest {
        val h = Harness(this)
        h.seedAlbums("a1", "a2", "a3")
        h.seedArtists("ar1", "ar2")
        h.seedSongs("s1", "s2", "s3")
        h.seedState(lastSuccessAgo = hour / 2)

        val albums = h.collect(h.repo.observeStarredAlbums())
        val artists = h.collect(h.repo.observeStarredArtists())
        val songs = h.collect(h.repo.observeStarredSongs())
        advanceUntilIdle()

        assertEquals(listOf("a1", "a2", "a3"), albums.last().map { it.id })
        assertEquals(listOf("ar1", "ar2"), artists.last().map { it.id })
        assertEquals(listOf("s1", "s2", "s3"), songs.last().map { it.id })
        assertEquals("fresh: no request", 0, h.api.starredCalls)
    }

    @Test
    fun unstarredRowsAreNotListed() = runTest {
        val h = Harness(this)
        h.seedAlbums("a1")
        h.albumDao.upsertAlbums(listOf(AlbumID3(id = "plain", name = "Plain").toEntity("A", 1L)))
        h.seedState(lastSuccessAgo = hour / 2)

        val albums = h.collect(h.repo.observeStarredAlbums())
        advanceUntilIdle()

        assertEquals(listOf("a1"), albums.last().map { it.id })
    }

    @Test
    fun collectingStartsOneRevalidationSharedByAllKindsAndTheListUpdatesItself() = runTest {
        val h = Harness(this)
        h.seedAlbums("old")
        h.seedState(lastSuccessAgo = 2 * hour)
        h.api.starredHandler = {
            starredCall(albums = listOf(album("new", 9_999)), artists = listOf(artist("ar1")), songs = listOf(song("s1")))
        }

        val albums = h.collect(h.repo.observeStarredAlbums())
        val artists = h.collect(h.repo.observeStarredArtists())
        val songs = h.collect(h.repo.observeStarredSongs())
        val sample = h.collect(h.repo.observeStarredSongsSample(5, 1L))
        advanceUntilIdle()

        assertEquals("single flight across the kinds", 1, h.api.starredCalls)
        assertEquals(listOf("new"), albums.last().map { it.id })
        assertEquals(listOf("ar1"), artists.last().map { it.id })
        assertEquals(listOf("s1"), songs.last().map { it.id })
        assertEquals(listOf("s1"), sample.last().items.map { it.id })
    }

    @Test
    fun theCachedRowsAreEmittedWhileTheServerIsStillSilent() = runTest {
        val h = Harness(this)
        h.seedAlbums("a1")
        h.seedState(lastSuccessAgo = 2 * hour)
        h.api.starredHandler = { FakeCall() } // never answers

        val albums = h.collect(h.repo.observeStarredAlbums())
        runCurrent()

        assertEquals(listOf("a1"), albums.last().map { it.id })
        assertEquals(1, h.api.starredCalls)
    }

    @Test
    fun anInvalidationWithoutAChangeCausesNoEmission() = runTest {
        val h = Harness(this)
        h.seedAlbums("a1", "a2")
        h.seedState(lastSuccessAgo = hour / 2)

        val albums = h.collect(h.repo.observeStarredAlbums())
        advanceUntilIdle()
        assertEquals(1, albums.size)

        h.albumDao.invalidate()
        h.albumDao.invalidate()
        advanceUntilIdle()

        assertEquals("entity-level distinctUntilChanged (D-2)", 1, albums.size)
    }

    @Test
    fun albumRowsAreMappedWithoutExtras() = runTest {
        val h = Harness(this)
        h.albumDao.upsertAlbums(
            listOf(AlbumID3(id = "a1", name = "A", starred = Date(5), releaseTypes = listOf("Album")).toEntity("A", 1L)),
        )
        h.seedState(lastSuccessAgo = hour / 2)

        val albums = h.collect(h.repo.observeStarredAlbums())
        advanceUntilIdle()

        assertEquals(null, albums.last().single().releaseTypes)
        assertEquals(Date(5), albums.last().single().starred)
    }

    @Test
    fun noSessionIsOneEmptyList() = runTest {
        val h = Harness(this, activeId = null)

        val albums = h.collect(h.repo.observeStarredAlbums())
        advanceUntilIdle()

        assertEquals(listOf(emptyList<AlbumID3>()), albums)
        assertEquals(0, h.api.starredCalls)
    }

    // -------------------------------------------------------------------------------- server switch

    @Test
    fun switchingServerNeverEmitsAnotherServersRowsAndRevalidatesTheNewPartition() = runTest {
        val h = Harness(this, serverIds = setOf("A", "B"))
        h.seedAlbums("a1", server = "A")
        h.seedAlbums("b1", "b2", server = "B")
        h.seedState(lastSuccessAgo = hour / 2, server = "A")
        h.seedState(lastSuccessAgo = 2 * hour, server = "B")
        h.api.starredHandler = { starredCall(albums = listOf(album("b1", 20), album("b2", 10), album("b3", 5))) }

        val albums = h.collect(h.repo.observeStarredAlbums())
        advanceUntilIdle()
        assertEquals(listOf("a1"), albums.last().map { it.id })
        assertEquals(0, h.api.starredCalls)

        val seenBefore = albums.size
        h.active.value = "B"
        advanceUntilIdle()

        assertEquals(listOf("b1", "b2", "b3"), albums.last().map { it.id })
        assertEquals(1, h.api.starredCalls)
        assertTrue(
            "no emission after the switch shows server A",
            albums.drop(seenBefore).none { list -> list.any { it.id == "a1" } },
        )
        assertEquals(listOf("a1"), h.albumDao.albums.values.filter { it.serverId == "A" }.map { it.id })

        h.active.value = null
        advanceUntilIdle()
        assertTrue(albums.last().isEmpty())
    }

    @Test
    fun starredListsAreIsolatedPerServer() = runTest {
        val h = Harness(this, serverIds = setOf("A", "B"), activeId = "B")
        h.seedAlbums("x", server = "A", label = "fromA")
        h.seedArtists("x", server = "A", label = "fromA")
        h.seedSongs("x", server = "A", label = "fromA")
        h.seedState(lastSuccessAgo = hour / 2, server = "B")

        val albums = h.collect(h.repo.observeStarredAlbums())
        val artists = h.collect(h.repo.observeStarredArtists())
        val songs = h.collect(h.repo.observeStarredSongs())
        advanceUntilIdle()

        assertTrue(albums.last().isEmpty())
        assertTrue(artists.last().isEmpty())
        assertTrue(songs.last().isEmpty())
    }

    // --------------------------------------------------------------------------------------- state

    @Test
    fun anEmptyCacheIsNotSettledWhileTheFirstLoadRuns() = runTest {
        val h = Harness(this)
        h.api.starredHandler = { FakeCall() } // never answers

        val states = h.collect(h.repo.observeStarredAlbumsState())
        runCurrent()

        assertEquals(StarredState<AlbumID3>(emptyList(), loadFailed = false, settled = false), states.last())
    }

    @Test
    fun anEmptyStarred2TheServerAnsweredIsSettledWithoutFailure() = runTest {
        val h = Harness(this)
        h.api.starredHandler = { starredCall() }

        val states = h.collect(h.repo.observeStarredSongsState())
        advanceUntilIdle()

        assertEquals(StarredState<Child>(emptyList(), loadFailed = false, settled = true), states.last())
    }

    @Test
    fun anEmptyCacheWithAnErrorIsSettledAndFailed() = runTest {
        val h = Harness(this)
        h.api.starredHandler = { networkFailure() }

        val states = h.collect(h.repo.observeStarredArtistsState())
        advanceUntilIdle()

        assertEquals(StarredState<ArtistID3>(emptyList(), loadFailed = true, settled = true), states.last())
    }

    @Test
    fun aFailedRevalidationKeepsTheCachedItemsAndReportsTheFailure() = runTest {
        val h = Harness(this)
        h.seedAlbums("a1", "a2")
        h.seedState(lastSuccessAgo = 2 * hour)
        h.api.starredHandler = { networkFailure() }

        val states = h.collect(h.repo.observeStarredAlbumsState())
        advanceUntilIdle()

        assertEquals(listOf("a1", "a2"), states.last().items.map { it.id })
        assertTrue(states.last().loadFailed)
        assertTrue(states.last().settled)
        assertTrue("never emptied by the error", states.all { it.items.size == 2 })
    }

    @Test
    fun aPersistedErrorIsNotAFailureWhileASyncIsRunning() = runTest {
        val h = Harness(this)
        h.seedAlbums("a1")
        h.seedState(lastSuccessAgo = 2 * hour, error = "NETWORK")
        h.api.starredHandler = { FakeCall() } // never answers: the sync stays in flight

        val states = h.collect(h.repo.observeStarredAlbumsState())
        runCurrent()

        assertEquals(1, h.api.starredCalls)
        assertFalse("the error is from an earlier attempt", states.last().loadFailed)
        assertEquals(listOf("a1"), states.last().items.map { it.id })
    }

    @Test
    fun theErrorComesBackWhenTheRefreshFailsAgainAndIsGoneWhenItSucceeds() = runTest {
        val h = Harness(this)
        h.seedAlbums("a1")
        h.seedState(lastSuccessAgo = 2 * hour, error = "NETWORK")
        h.api.starredHandler = { networkFailure() }

        val states = h.collect(h.repo.observeStarredAlbumsState())
        advanceUntilIdle()
        assertTrue(states.last().loadFailed)

        h.api.starredHandler = { starredCall(albums = listOf(album("a1", 5), album("a9", 4))) }
        h.repo.refresh(force = true)
        advanceUntilIdle()

        assertFalse(states.last().loadFailed)
        assertEquals(listOf("a1", "a9"), states.last().items.map { it.id })
    }

    @Test
    fun anAuthErrorCountsAsAFailureToo() = runTest {
        val h = Harness(this)
        h.seedAlbums("a1")
        h.seedState(lastSuccessAgo = 1_000L, error = "AUTH")

        val states = h.collect(h.repo.observeStarredAlbumsState())
        advanceUntilIdle()

        assertTrue(states.last().loadFailed)
    }

    @Test
    fun noSessionStateIsSettledAndEmpty() = runTest {
        val h = Harness(this, activeId = null)

        val states = h.collect(h.repo.observeStarredAlbumsState())
        advanceUntilIdle()

        assertEquals(listOf(StarredState<AlbumID3>(emptyList(), loadFailed = false, settled = true)), states)
    }

    @Test
    fun anItemMakesTheStateSettledEvenWithoutASuccess() = runTest {
        val h = Harness(this)
        h.seedAlbums("a1")
        h.api.starredHandler = { FakeCall() }

        val states = h.collect(h.repo.observeStarredAlbumsState())
        runCurrent()

        assertEquals(StarredState(states.last().items, loadFailed = false, settled = true), states.last())
        assertEquals(1, states.last().items.size)
    }

    // --------------------------------------------------------------------------------------- sample

    @Test
    fun theSampleIsCappedAtTheRequestedSize() = runTest {
        val h = Harness(this)
        h.seedAlbums(*many)
        h.seedState(lastSuccessAgo = hour / 2)

        val samples = h.collect(h.repo.observeStarredAlbumsSample(10, seed = 1L))
        advanceUntilIdle()

        assertEquals(10, samples.last().items.size)
        assertEquals(10, samples.last().items.map { it.id }.toSet().size)
        assertTrue(samples.last().settled)
    }

    @Test
    fun aSmallSetIsReturnedWholeAndASizeOfZeroIsEmpty() = runTest {
        val h = Harness(this)
        h.seedSongs("s1", "s2", "s3")
        h.seedState(lastSuccessAgo = hour / 2)

        val whole = h.collect(h.repo.observeStarredSongsSample(10, seed = 1L))
        val none = h.collect(h.repo.observeStarredSongsSample(0, seed = 1L))
        advanceUntilIdle()

        assertEquals(setOf("s1", "s2", "s3"), whole.last().items.map { it.id }.toSet())
        assertTrue(none.last().items.isEmpty())
    }

    @Test
    fun theSampleIsADeterministicFunctionOfTheSeedAndTheIdSet() = runTest {
        val first = Harness(this)
        first.seedAlbums(*many)
        first.seedState(lastSuccessAgo = hour / 2)
        // The same ids starred in another order (other timestamps): the same set.
        val second = Harness(this)
        second.seedAlbums(*many.reversedArray())
        second.seedState(lastSuccessAgo = hour / 2)

        val a = first.collect(first.repo.observeStarredAlbumsSample(8, seed = 42L))
        val b = second.collect(second.repo.observeStarredAlbumsSample(8, seed = 42L))
        val c = first.collect(first.repo.observeStarredAlbumsSample(8, seed = 43L))
        advanceUntilIdle()

        assertEquals(a.last().items.map { it.id }, b.last().items.map { it.id })
        assertNotEquals("another seed reshuffles", a.last().items.map { it.id }, c.last().items.map { it.id })
    }

    @Test
    fun theSamePickIsKeptWhenARowIsRewrittenOrTheSyncStateChanges() = runTest {
        val h = Harness(this)
        h.seedAlbums(*many)
        h.seedState(lastSuccessAgo = 2 * hour)
        h.api.starredHandler = { networkFailure() }

        val samples = h.collect(h.repo.observeStarredAlbumsSample(10, seed = 3L))
        advanceUntilIdle()
        val picked = samples.last().items.map { it.id!! }
        assertEquals(10, picked.size)

        // Unrelated rewrites: a picked row and an unpicked row change, the set of ids does not.
        h.renameAlbum(picked.first(), "renamed")
        h.renameAlbum(many.first { it !in picked }, "renamed too")
        h.albumDao.invalidate()
        advanceUntilIdle()

        assertEquals("same ids in the same order", picked, samples.last().items.map { it.id })
        assertTrue("the picked row shows its new content", samples.last().items.first().name == "renamed")
        assertEquals(
            "every emission is the same pick",
            1,
            samples.map { s -> s.items.map { it.id } }.toSet().size,
        )
        assertTrue(samples.last().loadFailed)
    }

    @Test
    fun theSampleIsPickedAgainWhenTheIdSetChanges() = runTest {
        val h = Harness(this)
        h.seedAlbums(*many)
        h.seedState(lastSuccessAgo = hour / 2)

        val samples = h.collect(h.repo.observeStarredAlbumsSample(10, seed = 3L))
        advanceUntilIdle()
        val before = samples.last().items.map { it.id }

        // One more starred album: the pool is another one, the pick is made again.
        h.albumDao.upsertAlbums(listOf(AlbumID3(id = "zz", name = "zz", starred = Date(1)).toEntity("A", 1L)))
        advanceUntilIdle()
        val afterAdd = samples.last().items.map { it.id!! }
        assertEquals(10, afterAdd.size)
        assertNotEquals(before, afterAdd)

        // An id that is no longer starred leaves the sample on the next pick.
        val dropped = afterAdd.first()
        h.albumDao.setStarred("A", dropped, null)
        advanceUntilIdle()
        assertFalse(dropped in samples.last().items.map { it.id })
    }

    @Test
    fun theSamePickIsKeptWhenTheFlowIsCollectedAgain() = runTest {
        val h = Harness(this)
        h.seedArtists(*many)
        h.seedState(lastSuccessAgo = hour / 2)

        val first = h.collect(h.repo.observeStarredArtistsSample(10, seed = 5L))
        advanceUntilIdle()
        val second = h.collect(h.repo.observeStarredArtistsSample(10, seed = 5L))
        advanceUntilIdle()

        assertEquals(first.last().items.map { it.id }, second.last().items.map { it.id })
    }

    // ----------------------------------------------------------------------------- network-only

    @Test
    fun withoutAServerRowEveryShapeComesFromOneSessionRequestAndNothingIsPersisted() = runTest {
        val h = Harness(this, serverIds = emptySet(), activeId = "A")
        h.sessionApi.starredHandler = {
            starredCall(
                albums = listOf(album("a1"), album("a2")),
                artists = listOf(artist("ar1")),
                songs = listOf(song("s1"), song("s2"), song("s3")),
            )
        }

        val albums = h.collect(h.repo.observeStarredAlbums())
        val artistStates = h.collect(h.repo.observeStarredArtistsState())
        val songSamples = h.collect(h.repo.observeStarredSongsSample(2, seed = 1L))
        advanceUntilIdle()

        assertEquals(listOf("a1", "a2"), albums.last().map { it.id })
        assertEquals(StarredState(artistStates.last().items, loadFailed = false, settled = true), artistStates.last())
        assertEquals(listOf("ar1"), artistStates.last().items.map { it.id })
        assertEquals(2, songSamples.last().items.size)
        assertTrue(songSamples.last().settled)
        assertEquals("the three readers share one request", 1, h.sessionApi.starredCalls)
        assertEquals(0, h.api.starredCalls)
        assertEquals(0, h.albumDao.writeCalls + h.artistDao.writeCalls + h.songDao.writeCalls)
        assertEquals(0, h.tx.runs)
        assertEquals(null, h.store.get(SyncKey("A", SyncResource.STARRED, "all")))
    }

    @Test
    fun theKillSwitchOffIsNetworkOnlyEvenWithAServerRow() = runTest {
        val h = Harness(this, offlineEnabled = false)
        h.seedAlbums("cached")
        h.sessionApi.starredHandler = { starredCall(albums = listOf(album("live"))) }

        val albums = h.collect(h.repo.observeStarredAlbums())
        advanceUntilIdle()

        assertEquals(listOf("live"), albums.last().map { it.id })
        assertEquals(0, h.api.starredCalls)
    }

    @Test
    fun networkOnlyFailureIsFailedAndSettledAndTheNextAttemptClearsIt() = runTest {
        val h = Harness(this, offlineEnabled = false)
        h.sessionApi.starredHandler = { networkFailure() }

        val states = h.collect(h.repo.observeStarredAlbumsState())
        advanceUntilIdle()

        assertEquals(listOf(StarredState<AlbumID3>(emptyList(), loadFailed = true, settled = true)), states)

        h.sessionApi.starredHandler = { starredCall(albums = listOf(album("a1"))) }
        assertEquals(SyncOutcome.Skipped("network-only"), h.repo.refresh(force = true))
        advanceUntilIdle()

        // The failure of the attempt before is stale as soon as a new one starts.
        assertEquals(
            listOf(
                StarredState<AlbumID3>(emptyList(), loadFailed = true, settled = true),
                StarredState<AlbumID3>(emptyList(), loadFailed = false, settled = true),
            ),
            states.take(2),
        )
        assertEquals(listOf("a1"), states.last().items.map { it.id })
        assertFalse(states.last().loadFailed)
        assertEquals(2, h.sessionApi.starredCalls)
    }

    @Test
    fun aNetworkOnlyListIsEmptyWhenTheRequestFails() = runTest {
        val h = Harness(this, serverIds = emptySet())
        h.sessionApi.starredHandler = { networkFailure() }

        val songs = h.collect(h.repo.observeStarredSongs())
        advanceUntilIdle()

        assertEquals(listOf(emptyList<Child>()), songs)
    }

    // ------------------------------------------------------------------------------------ refresh

    @Test
    fun refreshWithoutASessionIsSkipped() = runTest {
        val h = Harness(this, activeId = null)

        assertEquals(SyncOutcome.Skipped("no-session"), h.repo.refresh(force = true))
        assertEquals(0, h.api.starredCalls)
    }

    @Test
    fun refreshForceBypassesFreshnessAndNormalRefreshHonoursIt() = runTest {
        val h = Harness(this)
        h.seedState(lastSuccessAgo = hour / 2)
        h.api.starredHandler = { starredCall(albums = listOf(album("a1", 4))) }

        assertEquals(SyncOutcome.Skipped("fresh"), h.repo.refresh(force = false))
        assertEquals(0, h.api.starredCalls)

        assertEquals(SyncOutcome.Success, h.repo.refresh(force = true))
        assertEquals(1, h.api.starredCalls)
        assertEquals(4L, h.albumDao.albums["A" to "a1"]!!.starred)
    }

    /** A `getStarred2` that stays pending until [release], so the pass that sent it stays in flight. */
    private class HeldCall(private val answer: FakeCall) : Call<ApiResponse> {
        private var pending: Callback<ApiResponse>? = null

        override fun enqueue(callback: Callback<ApiResponse>) {
            pending = callback
        }

        fun release() {
            pending?.let { answer.enqueue(it) }
            pending = null
        }

        override fun execute(): Response<ApiResponse> = throw UnsupportedOperationException()
        override fun isExecuted(): Boolean = pending != null
        override fun cancel() = answer.cancel()
        override fun isCanceled(): Boolean = answer.isCanceled
        override fun clone(): Call<ApiResponse> = HeldCall(answer)
        override fun request(): Request = answer.request()
        override fun timeout(): Timeout = Timeout.NONE
    }

    @Test
    fun refreshAfterFlushWithNoPassInFlightMakesExactlyOneRequest() = runTest {
        val h = Harness(this)
        h.seedState(lastSuccessAgo = hour / 2)
        h.api.starredHandler = { starredCall(songs = listOf(song("s1", 7))) }

        h.repo.refreshAfterFlush()
        advanceUntilIdle()

        assertEquals(1, h.api.starredCalls)
        assertEquals(7L, h.songDao.songs["A" to "s1"]!!.starred)
    }

    @Test
    fun refreshAfterFlushDuringAPassInFlightRunsASecondPassAfterItCompletes() = runTest {
        val h = Harness(this)
        // The first request (the screen's pass, sent before the star reached the server) is held.
        val held = HeldCall(starredCall())
        h.api.starredHandler = { if (h.api.starredCalls == 1) held else starredCall(songs = listOf(song("s1", 7))) }
        h.appScope.launch { h.synchronizer.sync("A", force = false) }
        runCurrent()
        assertEquals(1, h.api.starredCalls)

        h.repo.refreshAfterFlush()
        runCurrent()
        // It waits: it did not join the running pass, and sent nothing yet.
        assertEquals(1, h.api.starredCalls)

        held.release()
        advanceUntilIdle()

        assertEquals(2, h.api.starredCalls)
        assertEquals(7L, h.songDao.songs["A" to "s1"]!!.starred)
    }

    @Test
    fun refreshAfterFlushDoesNothingWhenTheServerChangesWhileItWaits() = runTest {
        val h = Harness(this, serverIds = setOf("A", "B"))
        val held = HeldCall(starredCall())
        h.api.starredHandler = { if (h.api.starredCalls == 1) held else starredCall(songs = listOf(song("s1", 7))) }
        h.appScope.launch { h.synchronizer.sync("A", force = false) }
        runCurrent()
        assertEquals(1, h.api.starredCalls)

        h.repo.refreshAfterFlush()
        runCurrent()
        h.active.value = "B"
        runCurrent()
        held.release()
        advanceUntilIdle()

        // Only the held pass of A: no request for A after the flush, none for B.
        assertEquals(1, h.api.starredCalls)
        assertEquals(null, h.songDao.songs["A" to "s1"])
        assertEquals(null, h.songDao.songs["B" to "s1"])
    }

    @Test
    fun refreshAfterFlushWithoutASessionDoesNothing() = runTest {
        val h = Harness(this, activeId = null)

        h.repo.refreshAfterFlush()
        advanceUntilIdle()

        assertEquals(0, h.api.starredCalls)
    }

    // ------------------------------------------------------------------------------ Java bridges

    @Test
    fun theBridgesDeliverListsStatesAndSamplesAndRefreshAsyncForcesASync() = runTest {
        val h = Harness(this)
        h.seedAlbums("a1")
        h.seedArtists("ar1")
        h.seedSongs("s1")
        h.seedState(lastSuccessAgo = hour / 2)
        h.api.starredHandler = {
            starredCall(albums = listOf(album("a7", 9), album("a1", 8)), artists = listOf(artist("ar1")), songs = listOf(song("s1")))
        }

        val albums = mutableListOf<List<AlbumID3>>()
        val artistStates = mutableListOf<StarredState<ArtistID3>>()
        val songSamples = mutableListOf<StarredState<Child>>()
        val albumSamples = mutableListOf<StarredState<AlbumID3>>()
        val artistLists = mutableListOf<List<ArtistID3>>()
        val songLists = mutableListOf<List<Child>>()
        val albumStates = mutableListOf<StarredState<AlbumID3>>()
        val songStates = mutableListOf<StarredState<Child>>()
        val artistSamples = mutableListOf<StarredState<ArtistID3>>()
        h.repo.starredAlbumsLiveData().observeForever { albums += it }
        h.repo.starredArtistsLiveData().observeForever { artistLists += it }
        h.repo.starredSongsLiveData().observeForever { songLists += it }
        h.repo.starredAlbumsStateLiveData().observeForever { albumStates += it }
        h.repo.starredArtistsStateLiveData().observeForever { artistStates += it }
        h.repo.starredSongsStateLiveData().observeForever { songStates += it }
        h.repo.starredAlbumsSampleLiveData(5, 1L).observeForever { albumSamples += it }
        h.repo.starredArtistsSampleLiveData(5, 1L).observeForever { artistSamples += it }
        h.repo.starredSongsSampleLiveData(5, 1L).observeForever { songSamples += it }
        advanceUntilIdle()
        assertEquals(listOf("a1"), albums.last().map { it.id })
        assertEquals(0, h.api.starredCalls)

        h.repo.refreshAsync(force = true)
        advanceUntilIdle()

        assertEquals(1, h.api.starredCalls)
        assertEquals(listOf("a7", "a1"), albums.last().map { it.id })
        assertEquals(listOf("a7", "a1"), albumStates.last().items.map { it.id })
        assertEquals(setOf("a7", "a1"), albumSamples.last().items.map { it.id }.toSet())
        assertEquals(listOf("ar1"), artistLists.last().map { it.id })
        assertEquals(listOf("ar1"), artistStates.last().items.map { it.id })
        assertEquals(listOf("ar1"), artistSamples.last().items.map { it.id })
        assertEquals(listOf("s1"), songLists.last().map { it.id })
        assertEquals(listOf("s1"), songStates.last().items.map { it.id })
        assertEquals(listOf("s1"), songSamples.last().items.map { it.id })
        assertNotNull(albumStates.last())
        assertFalse(albumStates.last().loadFailed)
    }

    // ------------------------------------------------------------------------------- forced refresh (pull)

    @Test
    fun refreshForcedAsyncIgnoresFreshnessAndReportsTheOutcomeOnTheMainDispatcher() = runTest {
        val h = Harness(this)
        h.seedState(lastSuccessAgo = hour / 2) // fresh: a normal refresh is skipped
        h.api.starredHandler = { starredCall(songs = listOf(song("s1"))) }
        val outcomes = mutableListOf<SyncOutcome>()

        h.repo.refreshForcedAsync { outcomes += it }
        assertEquals("nothing runs before the scope gets to run", 0, h.api.starredCalls)
        advanceUntilIdle()

        assertEquals("a forced refresh asks the server although the copy is fresh", 1, h.api.starredCalls)
        assertEquals(listOf<SyncOutcome>(SyncOutcome.Success), outcomes)
    }

    @Test
    fun refreshForcedAsyncReportsAFailureAndKeepsTheSavedRows() = runTest {
        val h = Harness(this)
        h.seedSongs("s1")
        h.seedState(lastSuccessAgo = hour / 2)
        h.api.starredHandler = { networkFailure() }
        val outcomes = mutableListOf<SyncOutcome>()

        h.repo.refreshForcedAsync { outcomes += it }
        advanceUntilIdle()

        assertEquals(1, outcomes.size)
        assertTrue(outcomes.single() is SyncOutcome.Failed)
        assertEquals(1, h.songDao.songs.size)
    }

    @Test
    fun refreshForcedAsyncReportsASkippedRefreshWithoutASession() = runTest {
        val h = Harness(this, activeId = null)
        val outcomes = mutableListOf<SyncOutcome>()

        h.repo.refreshForcedAsync { outcomes += it }
        advanceUntilIdle()

        assertEquals(listOf<SyncOutcome>(SyncOutcome.Skipped("no-session")), outcomes)
    }

    @Test
    fun refreshForcedAsyncInNetworkOnlyModeIsSkippedAndAsksTheRunningFlowsAgain() = runTest {
        val h = Harness(this, offlineEnabled = false)
        h.sessionApi.starredHandler = { starredCall(songs = listOf(song("s1"))) }
        val states = h.collect(h.repo.observeStarredSongsState())
        advanceUntilIdle()
        val outcomes = mutableListOf<SyncOutcome>()

        h.repo.refreshForcedAsync { outcomes += it }
        advanceUntilIdle()

        assertEquals(listOf<SyncOutcome>(SyncOutcome.Skipped("network-only")), outcomes)
        assertEquals("the flow asked the server again", 2, h.sessionApi.starredCalls)
        assertEquals(listOf("s1"), states.last().items.map { it.id })
    }

    // ------------------------------------------------------------------------------------ one-shot reads

    @Test
    fun revalidatedStarredReadsRoomAfterTheTtlAwareRevalidation() = runTest {
        val h = Harness(this)
        h.seedState(lastSuccessAgo = hour / 2)
        h.seedAlbums("a1")

        val albums = h.repo.revalidatedStarredAlbums(force = false, requireSuccess = false)

        assertEquals(listOf("a1"), albums!!.map { it.id })
        assertEquals("fresh: no request", 0, h.api.starredCalls)
    }

    @Test
    fun revalidatedStarredForceAsksOnceAndReturnsTheNewList() = runTest {
        val h = Harness(this)
        h.seedState(lastSuccessAgo = hour / 2)
        h.seedAlbums("old")
        h.api.starredHandler = {
            starredCall(albums = listOf(album("a1", 4)), artists = listOf(artist("ar1", 3)), songs = listOf(Child(id = "s1", albumId = "al", starred = Date(2L))))
        }

        assertEquals(listOf("a1"), h.repo.revalidatedStarredAlbums(force = true, requireSuccess = true)!!.map { it.id })
        assertEquals(listOf("ar1"), h.repo.revalidatedStarredArtists(force = true, requireSuccess = true)!!.map { it.id })
        assertEquals(listOf("s1"), h.repo.revalidatedStarredSongs(force = true, requireSuccess = true)!!.map { it.id })
        assertEquals(3, h.api.starredCalls)
    }

    @Test
    fun revalidatedStarredRequireSuccessGivesNullOnAFailedPassAndRoomOtherwise() = runTest {
        val h = Harness(this)
        h.seedAlbums("a1")
        h.api.starredHandler = { FakeCall(failure = IOException("offline")) }

        assertEquals(null, h.repo.revalidatedStarredAlbums(force = true, requireSuccess = true))
        assertEquals(listOf("a1"), h.repo.revalidatedStarredAlbums(force = true, requireSuccess = false)!!.map { it.id })
    }

    @Test
    fun revalidatedStarredInNetworkOnlyModeUsesTheSessionRequestAndNeverRefreshes() = runTest {
        val h = Harness(this, offlineEnabled = false)
        h.sessionApi.starredHandler = { starredCall(albums = listOf(album("n1"))) }

        assertEquals(listOf("n1"), h.repo.revalidatedStarredAlbums(force = true, requireSuccess = true)!!.map { it.id })
        assertEquals(1, h.sessionApi.starredCalls)
        assertEquals(0, h.api.starredCalls)

        h.sessionApi.starredHandler = { FakeCall(failure = IOException("offline")) }
        assertEquals(null, h.repo.revalidatedStarredAlbums(force = false, requireSuccess = false))
    }

    @Test
    fun revalidatedStarredWithoutASessionOrAfterAServerSwitchIsNull() = runTest {
        assertEquals(null, Harness(this, activeId = null).repo.revalidatedStarredSongs(force = true, requireSuccess = true))

        val h = Harness(this, serverIds = setOf("A", "B"))
        h.api.starredHandler = { h.active.value = "B"; starredCall(albums = listOf(album("a1", 4))) }
        assertEquals(null, h.repo.revalidatedStarredAlbums(force = true, requireSuccess = false))
    }

    // -------------------------------------------------------------------------------- reconnect (P6-T4)

    private fun Harness.goOffline() {
        offline.connectedChanged(false)
        testScope.testScheduler.advanceUntilIdle()
    }

    private fun Harness.comeBack() {
        offline.connectedChanged(true)
        testScope.testScheduler.advanceUntilIdle()
    }

    @Test
    fun aFailedStarredListIsForcedPastTheCooldownWhenOfflineModeEnds() = runTest {
        val h = Harness(this)
        h.seedState(lastAttemptAgo = 1_000L, error = "network")
        h.api.starredHandler = { starredCall(albums = listOf(album("a1", 4))) }
        h.goOffline()

        h.collect(h.repo.observeStarredAlbums())
        advanceUntilIdle()
        assertEquals("the normal sync is inside the cool-down", 0, h.api.starredCalls)

        h.comeBack()

        assertEquals("one forced request", 1, h.api.starredCalls)
        assertEquals(4L, h.albumDao.albums["A" to "a1"]!!.starred)
    }

    @Test
    fun aFailedStarredStateIsForcedOnceEvenWithTwoCollectors() = runTest {
        val h = Harness(this)
        h.seedState(lastAttemptAgo = 1_000L, error = "network")
        h.api.starredHandler = { starredCall(albums = listOf(album("a1", 4))) }
        h.goOffline()

        h.collect(h.repo.observeStarredAlbumsState())
        h.collect(h.repo.observeStarredSongsState())
        advanceUntilIdle()
        assertEquals(0, h.api.starredCalls)

        h.comeBack()

        assertEquals("both collectors share the one starred key", 1, h.api.starredCalls)
    }

    @Test
    fun aHealthyFreshStarredKeyMakesNoRequestWhenOfflineModeEnds() = runTest {
        val h = Harness(this)
        h.seedState(lastSuccessAgo = hour / 2)
        h.goOffline()

        h.collect(h.repo.observeStarredAlbums())
        h.collect(h.repo.observeStarredArtistsState())
        advanceUntilIdle()
        h.comeBack()

        assertEquals(0, h.api.starredCalls)
    }

    @Test
    fun aStarredFlowThatIsNoLongerCollectedMakesNoRequestWhenOfflineModeEnds() = runTest {
        val h = Harness(this)
        h.seedState(lastAttemptAgo = 1_000L, error = "network")
        h.api.starredHandler = { starredCall(albums = listOf(album("a1", 4))) }
        h.goOffline()
        val job = launch { h.repo.observeStarredAlbums().collect { } }
        advanceUntilIdle()

        job.cancel()
        advanceUntilIdle()
        h.comeBack()

        assertEquals(0, h.api.starredCalls)
    }
}
