package com.gesaracino.cithara.library.starred

import com.gesaracino.cithara.core.coroutines.DispatcherProvider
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
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.remote.httpErrorCall
import com.gesaracino.cithara.library.remote.okApiResponse
import com.gesaracino.cithara.library.remote.rawResponse
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import java.io.IOException
import java.util.Date
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

/**
 * Control flow of [StarredSynchronizer] on fakes: what is requested, what is cleared, set and
 * re-applied, and what a failure leaves alone. Atomicity and the real SQL are covered by the
 * instrumented `StarredSyncIntegrationTest`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StarredSynchronizerTest {
    private val serverId = "A"
    private val key = SyncKey(serverId, SyncResource.STARRED, "all")
    private val now = 10_000_000_000L
    private val hour = TimeUnit.HOURS.toMillis(1)
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    private class FakeFavoriteDao(rows: List<Favorite> = emptyList()) : FavoriteDao {
        override fun markRefused(serverId: String, timestamp: Long, code: String): Int = 0
        override fun clearRefusal(serverId: String, timestamp: Long): Int = 0
        override fun maxTimestamp(): Long = getAll().maxOfOrNull { it.timestamp } ?: 0L
        val rows = rows.toMutableList()
        val readsFor = mutableListOf<String>()

        override fun getAll(): List<Favorite> = rows.toList()

        override fun getForServer(serverId: String): List<Favorite> {
            readsFor += serverId
            return rows.filter { it.serverId == serverId }.sortedBy { it.timestamp }
        }

        override fun insert(favorite: Favorite) {
            rows += favorite
        }

        override fun delete(favorite: Favorite) {
            rows.removeAll { it.timestamp == favorite.timestamp }
        }

        override fun deleteAll() {
            rows.clear()
        }
    }

    private inner class Harness(
        testScope: TestScope,
        outbox: List<Favorite> = emptyList(),
        knownServers: Set<String> = setOf(serverId),
    ) {
        val dispatcher: CoroutineDispatcher = StandardTestDispatcher(testScope.testScheduler)
        val api = ScriptedLibraryApi()
        val albumDao = FakeLibraryAlbumDao()
        val artistDao = FakeLibraryArtistDao()
        val songDao = FakeLibrarySongDao()
        val favoriteDao = FakeFavoriteDao(outbox)
        val serverDao = FakeServerDao(*knownServers.toTypedArray())
        val stateDao = FakeLibrarySyncStateDao()
        val tx = PassThroughTransactionRunner()
        val provider = FakeRemoteProvider(api, knownServers)
        var clock = now
        val store = SyncStateStore(stateDao) { clock }
        val coordinatorScope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes += it }
        val synchronizer = StarredSynchronizer(
            albumDao = albumDao,
            artistDao = artistDao,
            songDao = songDao,
            favoriteDao = favoriteDao,
            serverDao = serverDao,
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = SyncCoordinator(coordinatorScope),
            remoteFactory = provider,
            tx = tx,
            dispatchers = object : DispatcherProvider {
                override val main = dispatcher
                override val default = dispatcher
                override val io = dispatcher
            },
            clock = { clock },
        )

        suspend fun state(): LibrarySyncStateEntity? = store.get(key)

        suspend fun seedState(lastAttemptAgo: Long?, lastSuccessAgo: Long?) {
            stateDao.upsert(
                LibrarySyncStateEntity(
                    serverId = serverId,
                    resource = SyncResource.STARRED.name,
                    scope = "all",
                    lastAttemptAt = lastAttemptAgo?.let { now - it },
                    lastSuccessAt = lastSuccessAgo?.let { now - it },
                    lastFullPassAt = lastSuccessAgo?.let { now - it },
                    lastError = null,
                    generation = 1L,
                    changeToken = null,
                ),
            )
        }

        /** Existing library rows of [server], starred with [starredAt] when it is given. */
        suspend fun seedAlbum(id: String, starredAt: Long? = null, server: String = serverId) {
            albumDao.upsertAlbums(listOf(album(id, starredAt).toEntity(server, 1L)))
        }

        suspend fun seedArtist(id: String, starredAt: Long? = null, server: String = serverId) {
            artistDao.upsertArtists(listOf(artist(id, starredAt).toEntity(server, 1L)))
        }

        suspend fun seedSong(id: String, starredAt: Long? = null, server: String = serverId) {
            songDao.upsertSongs(listOf(song(id, starredAt).toSongEntity(server, "al", 1L)))
        }

        fun albumStar(id: String, server: String = serverId) = albumDao.albums[server to id]?.starred
        fun artistStar(id: String, server: String = serverId) = artistDao.artists[server to id]?.starred
        fun songStar(id: String, server: String = serverId) = songDao.songs[server to id]?.starred
    }

    private fun album(id: String, starredAt: Long? = null) =
        AlbumID3(id = id, name = "Album $id", starred = starredAt?.let(::Date))

    private fun artist(id: String, starredAt: Long? = null) =
        ArtistID3(id = id, name = "Artist $id", albumCount = 2, starred = starredAt?.let(::Date))

    private fun song(id: String, starredAt: Long? = null) =
        Child(id = id, title = "Song $id", albumId = "al", starred = starredAt?.let(::Date))

    private fun fav(
        timestamp: Long,
        song: String? = null,
        album: String? = null,
        artist: String? = null,
        toStar: Boolean = true,
        server: String? = serverId,
    ) = Favorite(timestamp, song, album, artist, toStar, server)

    // ---------------------------------------------------------------------------- clear, then set

    @Test
    fun clearsTheOldStarsThenSetsTheServersAndKeepsTheRows() = runTest {
        val h = Harness(this)
        h.seedAlbum("gone", starredAt = 100)
        h.seedAlbum("kept", starredAt = 100)
        h.seedArtist("gone", starredAt = 100)
        h.seedSong("gone", starredAt = 100)
        h.api.starredHandler = {
            starredCall(
                albums = listOf(album("kept", 5_000), album("new", 4_000)),
                artists = listOf(artist("ar1", 3_000)),
                songs = listOf(song("s1", 2_000), song("s2", 1_000)),
            )
        }

        val outcome = h.synchronizer.sync(serverId, force = false)

        assertEquals(SyncOutcome.Success, outcome)
        // Unstarred on the server: the row stays (a cached album page may still need it), the star is gone.
        assertNull(h.albumStar("gone"))
        assertNotNull(h.albumDao.albums[serverId to "gone"])
        assertNull(h.artistStar("gone"))
        assertNotNull(h.artistDao.artists[serverId to "gone"])
        assertNull(h.songStar("gone"))
        assertNotNull(h.songDao.songs[serverId to "gone"])
        // The server's own timestamps, in epoch millis.
        assertEquals(5_000L, h.albumStar("kept"))
        assertEquals(4_000L, h.albumStar("new"))
        assertEquals(3_000L, h.artistStar("ar1"))
        assertEquals(2_000L, h.songStar("s1"))
        assertEquals(1_000L, h.songStar("s2"))
        // Songs go through the Phase 3 mapper with the album id of the response.
        assertEquals("al", h.songDao.songs[serverId to "s1"]!!.albumId)
        assertEquals(1, h.api.starredCalls)
        assertEquals(1, h.tx.runs)
        val after = h.state()!!
        assertEquals(now, after.lastSuccessAt)
        assertEquals(now, after.lastAttemptAt)
        assertNull(after.lastError)
    }

    @Test
    fun theFakeStarredQueryReturnsTheNewestStarFirst() = runTest {
        val h = Harness(this)
        h.api.starredHandler = { starredCall(albums = listOf(album("old", 1_000), album("new", 9_000), album("mid", 5_000))) }

        h.synchronizer.sync(serverId, force = false)

        val ids = h.albumDao.observeStarred(serverId).first().map { it.id }
        assertEquals(listOf("new", "mid", "old"), ids)
    }

    @Test
    fun itemsWithoutAnIdAndDuplicatesAreSkipped() = runTest {
        val h = Harness(this)
        h.api.starredHandler = {
            starredCall(
                albums = listOf(AlbumID3(id = null, name = "no id", starred = Date(1)), album("a1", 2), album("a1", 3)),
                artists = listOf(ArtistID3(id = null, name = "no id"), artist("ar1", 4)),
                songs = listOf(song("s1", 5), song("s1", 6)),
            )
        }

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        assertEquals(listOf("a1"), h.albumDao.albums.values.map { it.id })
        assertEquals(2L, h.albumStar("a1"))
        assertEquals(listOf("ar1"), h.artistDao.artists.values.map { it.id })
        assertEquals(listOf("s1"), h.songDao.songs.values.map { it.id })
        assertEquals(5L, h.songStar("s1"))
    }

    @Test
    fun anEmptyStarred2ClearsEverything() = runTest {
        val h = Harness(this)
        h.seedAlbum("a1", starredAt = 100)
        h.seedArtist("ar1", starredAt = 100)
        h.seedSong("s1", starredAt = 100)
        // "starred2": {} has no album, artist or song key at all.
        h.api.starredHandler = { starredCall() }

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        assertNull(h.albumStar("a1"))
        assertNull(h.artistStar("ar1"))
        assertNull(h.songStar("s1"))
        assertNotNull(h.songDao.songs[serverId to "s1"])
        assertNotNull(h.state()!!.lastSuccessAt)
    }

    // ------------------------------------------------------------------------------ pending outbox

    @Test
    fun aPendingStarOnAnItemTheServerDoesNotStarStaysStarred() = runTest {
        val h = Harness(
            this,
            outbox = listOf(fav(777, song = "s"), fav(778, album = "a"), fav(779, artist = "ar")),
        )
        h.seedSong("s")
        h.seedAlbum("a")
        h.seedArtist("ar")
        h.api.starredHandler = { starredCall() }

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        assertEquals(777L, h.songStar("s"))
        assertEquals(778L, h.albumStar("a"))
        assertEquals(779L, h.artistStar("ar"))
        // The outbox is only read: the processor owns its rows.
        assertEquals(3, h.favoriteDao.rows.size)
    }

    @Test
    fun aPendingUnstarOfAnItemTheServerStarsStaysUnstarred() = runTest {
        val h = Harness(
            this,
            outbox = listOf(fav(10, song = "s", toStar = false), fav(11, album = "a", toStar = false), fav(12, artist = "ar", toStar = false)),
        )
        h.api.starredHandler = {
            starredCall(albums = listOf(album("a", 5)), artists = listOf(artist("ar", 5)), songs = listOf(song("s", 5)))
        }

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        // The rows exist (the response upserted them) but are not starred.
        assertNull(h.songStar("s"))
        assertNull(h.albumStar("a"))
        assertNull(h.artistStar("ar"))
        assertNotNull(h.songDao.songs[serverId to "s"])
        assertNotNull(h.albumDao.albums[serverId to "a"])
        assertNotNull(h.artistDao.artists[serverId to "ar"])
    }

    @Test
    fun aRefusedStarIsNotAppliedAgainAndTheServersStateShows() = runTest {
        val h = Harness(
            this,
            outbox = listOf(
                fav(777, song = "s").copy(refusalCode = "SUBSONIC_50"),
                fav(778, album = "a").copy(refusalCode = "SUBSONIC_50"),
                fav(779, artist = "ar").copy(refusalCode = "SUBSONIC_50"),
            ),
        )
        h.seedSong("s")
        h.seedAlbum("a")
        h.seedArtist("ar")
        h.api.starredHandler = { starredCall() }

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        // The server does not star them: a refused like is not the item's state.
        assertNull(h.songStar("s"))
        assertNull(h.albumStar("a"))
        assertNull(h.artistStar("ar"))
        // The refused rows are kept for the list of waiting changes: the synchronizer only reads.
        assertEquals(3, h.favoriteDao.rows.size)
    }

    @Test
    fun aRefusedUnstarIsNotAppliedAgainAndTheServersStateShows() = runTest {
        val h = Harness(this, outbox = listOf(fav(10, song = "s", toStar = false).copy(refusalCode = "SUBSONIC_50")))
        h.api.starredHandler = { starredCall(songs = listOf(song("s", 5))) }

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        // The server still stars it, and the refused unlike no longer hides that.
        assertNotNull(h.songStar("s"))
    }

    @Test
    fun onlyTheNewestPendingRowPerItemCounts() = runTest {
        val h = Harness(
            this,
            outbox = listOf(
                fav(1, song = "s1", toStar = true),
                fav(2, song = "s1", toStar = false), // newest: unstar
                fav(3, song = "s2", toStar = false),
                fav(4, song = "s2", toStar = true), // newest: star
                fav(5, album = "s1", toStar = true), // same id, another kind of item
            ),
        )
        h.seedSong("s1", starredAt = 50)
        h.seedSong("s2")
        h.seedAlbum("s1")
        h.api.starredHandler = { starredCall(songs = listOf(song("s1", 50))) }

        h.synchronizer.sync(serverId, force = false)

        assertNull(h.songStar("s1"))
        assertEquals(4L, h.songStar("s2"))
        assertEquals(5L, h.albumStar("s1"))
    }

    @Test
    fun unscopedLegacyRowsAndOtherServersRowsAreNotProjected() = runTest {
        val h = Harness(
            this,
            outbox = listOf(
                fav(1, song = "legacy", server = null),
                fav(2, song = "mine"),
                fav(3, song = "theirs", server = "B"),
            ),
            knownServers = setOf("A", "B"),
        )
        h.seedSong("legacy")
        h.seedSong("mine")
        h.seedSong("theirs")
        h.seedSong("theirs", server = "B")
        h.api.starredHandler = { starredCall() }

        h.synchronizer.sync(serverId, force = false)

        assertEquals(listOf("A"), h.favoriteDao.readsFor)
        assertNull(h.songStar("legacy"))
        assertEquals(2L, h.songStar("mine"))
        assertNull("another server's change is not this server's", h.songStar("theirs"))
        assertNull(h.songStar("theirs", server = "B"))
    }

    @Test
    fun aPendingStarOfAnUncachedItemCreatesNoRow() = runTest {
        val h = Harness(this, outbox = listOf(fav(1, album = "unknown")))
        h.api.starredHandler = { starredCall() }

        h.synchronizer.sync(serverId, force = false)

        assertTrue(h.albumDao.albums.isEmpty())
    }

    // ------------------------------------------------------------------------------------ failure

    @Test
    fun aFailureChangesNoTableAndRecordsTheAttempt() = runTest {
        val h = Harness(this, outbox = listOf(fav(1, song = "s")))
        h.seedAlbum("a1", starredAt = 100)
        h.seedArtist("ar1", starredAt = 100)
        h.seedSong("s1", starredAt = 100)
        h.seedSong("s")
        val writesBefore = h.albumDao.writeCalls + h.artistDao.writeCalls + h.songDao.writeCalls
        h.api.starredHandler = { FakeCall(failure = IOException("offline")) }

        val outcome = h.synchronizer.sync(serverId, force = false)

        assertEquals(SyncOutcome.Failed(RemoteError.Network), outcome)
        assertEquals(100L, h.albumStar("a1"))
        assertEquals(100L, h.artistStar("ar1"))
        assertEquals(100L, h.songStar("s1"))
        assertNull("the pending star is not applied without an answer", h.songStar("s"))
        assertEquals(writesBefore, h.albumDao.writeCalls + h.artistDao.writeCalls + h.songDao.writeCalls)
        assertEquals(0, h.tx.runs)
        val after = h.state()!!
        assertEquals("NETWORK", after.lastError)
        assertNull(after.lastSuccessAt)
        assertEquals("the failed attempt is recorded", now, after.lastAttemptAt)

        // ... so the next visit inside the cool-down does not hit the server again.
        assertEquals(SyncOutcome.Skipped("cooldown"), h.synchronizer.sync(serverId, force = false))
        assertEquals(1, h.api.starredCalls)
    }

    @Test
    fun httpSubsonicAndMalformedFailuresAreRecordedWithTheirCodes() = runTest {
        val h = Harness(this)
        h.api.starredHandler = { httpErrorCall(500) }
        assertEquals(SyncOutcome.Failed(RemoteError.Http(500)), h.synchronizer.sync(serverId, force = true))
        assertEquals("HTTP_500", h.state()!!.lastError)

        // No starred2 wrapper at all is malformed, unlike an empty one.
        h.api.starredHandler = {
            FakeCall(response = Response.success(okApiResponse { }, rawResponse(200)))
        }
        assertEquals(SyncOutcome.Failed(RemoteError.Malformed), h.synchronizer.sync(serverId, force = true))
        assertEquals("MALFORMED", h.state()!!.lastError)
        assertEquals(0, h.tx.runs)
        assertTrue(h.albumDao.albums.isEmpty())
    }

    @Test
    fun aServerDeletedDuringTheRequestIsSkippedWithoutWrites() = runTest {
        val h = Harness(this)
        h.api.starredHandler = {
            h.serverDao.remove(serverId)
            starredCall(albums = listOf(album("a1", 1)))
        }

        assertEquals(SyncOutcome.Skipped("server-gone"), h.synchronizer.sync(serverId, force = true))

        assertTrue(h.albumDao.albums.isEmpty())
        assertEquals(0, h.tx.runs)
    }

    @Test
    fun noServerMakesNoRequest() = runTest {
        val h = Harness(this, knownServers = emptySet())

        assertEquals(SyncOutcome.Skipped("no-server"), h.synchronizer.sync(serverId, force = true))

        assertEquals(0, h.api.starredCalls)
        assertNull(h.state())
    }

    // ---------------------------------------------------------------------------- policy, coalescing

    @Test
    fun aFreshStateMakesNoRequestAndNoWrites() = runTest {
        val h = Harness(this)
        h.seedState(lastAttemptAgo = hour - 1, lastSuccessAgo = hour - 1)

        assertEquals(SyncOutcome.Skipped("fresh"), h.synchronizer.sync(serverId, force = false))

        assertEquals(0, h.api.starredCalls)
        assertEquals(0, h.provider.forServerCalls)
        assertEquals(0, h.tx.runs)
        assertEquals(0, h.albumDao.writeCalls)
        assertTrue(h.favoriteDao.readsFor.isEmpty())
    }

    @Test
    fun aStateOlderThanTheTtlIsRefreshedAndForceIgnoresFreshness() = runTest {
        val h = Harness(this)
        h.seedState(lastAttemptAgo = hour, lastSuccessAgo = hour) // exactly the TTL: stale
        h.api.starredHandler = { starredCall(albums = listOf(album("a1", 1))) }

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))
        assertEquals(1, h.api.starredCalls)

        // Now fresh again, but force goes to the server.
        assertEquals(SyncOutcome.Skipped("fresh"), h.synchronizer.sync(serverId, force = false))
        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = true))
        assertEquals(2, h.api.starredCalls)
    }

    @Test
    fun concurrentSyncsShareOneRequest() = runTest {
        val h = Harness(this)
        h.api.starredHandler = { starredCall(albums = listOf(album("a1", 1))) }

        val first = async { h.synchronizer.sync(serverId, force = false) }
        val second = async { h.synchronizer.sync(serverId, force = false) }
        val third = async { h.synchronizer.sync(serverId, force = true) }
        advanceUntilIdle()

        assertEquals(SyncOutcome.Success, first.await())
        assertEquals(SyncOutcome.Success, second.await())
        assertEquals(SyncOutcome.Success, third.await())
        assertEquals(1, h.api.starredCalls)
        assertEquals(1, h.tx.runs)
    }

    @Test
    fun aForcedSyncJoiningANonForcedPassThatSkippedStillSendsOneRequest() = runTest {
        // FU-82: the sections' onStart starts a non-forced pass; the user's pull to refresh joins
        // it and used to get "fresh" without any request.
        val h = Harness(this)
        h.seedState(lastAttemptAgo = hour - 1, lastSuccessAgo = hour - 1)
        h.api.starredHandler = { starredCall(albums = listOf(album("a1", 1))) }

        val nonForced = async { h.synchronizer.sync(serverId, force = false) }
        val forced = async { h.synchronizer.sync(serverId, force = true) }
        val alsoForced = async { h.synchronizer.sync(serverId, force = true) }
        advanceUntilIdle()

        assertEquals(SyncOutcome.Skipped("fresh"), nonForced.await())
        assertEquals(SyncOutcome.Success, forced.await())
        assertEquals(SyncOutcome.Success, alsoForced.await())
        assertEquals(1, h.api.starredCalls)
        assertEquals(1, h.tx.runs)
        assertEquals(1L, h.albumStar("a1"))
    }

    // -------------------------------------------------------------------------------- isolation

    @Test
    fun anotherServersRowsAreNeverTouched() = runTest {
        val h = Harness(this, knownServers = setOf("A", "B"))
        h.seedAlbum("a1", starredAt = 100, server = "B")
        h.seedArtist("ar1", starredAt = 100, server = "B")
        h.seedSong("s1", starredAt = 100, server = "B")
        h.seedAlbum("a1", starredAt = 100)
        h.api.starredHandler = { starredCall(albums = listOf(album("a2", 7))) }

        h.synchronizer.sync(serverId, force = false)

        assertNull(h.albumStar("a1"))
        assertEquals(7L, h.albumStar("a2"))
        assertEquals(100L, h.albumStar("a1", server = "B"))
        assertEquals(100L, h.artistStar("ar1", server = "B"))
        assertEquals(100L, h.songStar("s1", server = "B"))
        assertNull(h.albumDao.albums["B" to "a2"])
        assertNull(h.store.get(SyncKey("B", SyncResource.STARRED, "all")))
    }

    @Test
    fun theStateRowIsTheStarredResourceWithScopeAll() {
        assertEquals(key, StarredSynchronizer.key(serverId))
    }
}
