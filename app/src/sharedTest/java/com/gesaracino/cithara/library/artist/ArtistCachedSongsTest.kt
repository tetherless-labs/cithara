package com.gesaracino.cithara.library.artist

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.DEVICE_WAIT_MILLIS
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.LibraryTestData.syncState
import com.gesaracino.cithara.database.library.entity.LibraryAlbumListEntryEntity
import com.gesaracino.cithara.library.album.FakeRemoteProvider
import com.gesaracino.cithara.library.album.FakeServerApi
import com.gesaracino.cithara.library.album.fakeAlbum
import com.gesaracino.cithara.library.album.toEntity
import com.gesaracino.cithara.library.album.toSongEntity
import com.gesaracino.cithara.library.sync.RoomTransactionRunner
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.function.Consumer

/**
 * [ArtistLibraryRepository.cachedArtistSongsAsync] against a real in-memory [AppDatabase] and real
 * DAOs: songs across two albums, the compilation filter, isolation by server and the limit.
 * Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class ArtistCachedSongsTest {

    private val serverA = "srv-a"
    private val serverB = "srv-b"
    private val artistId = "ar1"

    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private val active = MutableStateFlow<String?>(serverA)

    private val dispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Default
        override val default: CoroutineDispatcher = Dispatchers.Default
        override val io: CoroutineDispatcher = Dispatchers.IO
    }

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After
    fun tearDown() {
        scope.cancelAndJoinBlocking()
        db.close()
    }

    private fun repository(): ArtistLibraryRepository {
        val store = SyncStateStore(db.librarySyncStateDao()) { 1_000_000L }
        val api = FakeServerApi()
        val provider = FakeRemoteProvider(mapOf(serverA to api, serverB to api))
        val coordinator = SyncCoordinator(scope)
        return ArtistLibraryRepository(
            artistDao = db.libraryArtistDao(),
            albumDao = db.libraryAlbumDao(),
            songDao = db.librarySongDao(),
            serverDao = db.serverDao(),
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = coordinator,
            indexSynchronizer = ArtistIndexSynchronizer(
                artistDao = db.libraryArtistDao(),
                serverDao = db.serverDao(),
                stateStore = store,
                policy = SyncPolicy(),
                coordinator = coordinator,
                remoteFactory = provider,
                tx = RoomTransactionRunner(db),
                changes = ServerChangeCounter(),
                folderIdFor = { null },
                clock = { 1_000_000L },
            ),
            remoteFactory = provider,
            tx = RoomTransactionRunner(db),
            activeServerId = active,
            folderIdFor = { null },
            scope = scope,
            dispatchers = dispatchers,
        )
    }

    private fun song(id: String, track: Int, byArtistId: String? = artistId, byName: String? = "Main artist") =
        Child(id = id, title = "Title $id", track = track, artistId = byArtistId, artist = byName)

    /**
     * The artist, its albums with the `artist|<id>` entries and the cached tracks, as a refresh and album visits leave them.
     * An album page visit also leaves a successful `ALBUM_DETAIL` state (DV-3), except for the [partialAlbums]: those
     * only hold songs that were saved for another reason, for example because they are starred.
     */
    private suspend fun seed(serverId: String, albums: Map<String, List<Child>>, partialAlbums: Set<String> = emptySet()) {
        db.libraryArtistDao().upsertArtists(listOf(ArtistID3(id = artistId, name = "Main artist", albumCount = albums.size).toEntity(serverId, 1L)))
        db.libraryAlbumDao().upsertAlbums(albums.keys.map { fakeAlbum(it).toEntity(serverId, 1L) })
        db.libraryAlbumDao().upsertEntries(
            albums.keys.mapIndexed { i, id ->
                LibraryAlbumListEntryEntity(serverId, ArtistLibraryRepository.albumsListKey(artistId), id, i, 0L)
            },
        )
        albums.forEach { (albumId, songs) ->
            db.librarySongDao().upsertSongs(songs.map { it.toSongEntity(serverId, albumId, 1L) })
            if (albumId !in partialAlbums) {
                db.librarySyncStateDao().upsert(
                    syncState(serverId, SyncResource.ALBUM_DETAIL.name, albumId, lastAttemptAt = 900L, lastSuccessAt = 1_000L),
                )
            }
        }
    }

    private fun cached(limit: Int = 0, name: String? = null): List<Child> = runBlocking {
        val delivered = CompletableDeferred<List<Child>>()
        repository().cachedArtistSongsAsync(artistId, name, limit, Consumer { delivered.complete(it) })
        withTimeout(DEVICE_WAIT_MILLIS) { delivered.await() }
    }

    @Test
    fun songsOfTwoAlbumsComeBackInAlbumThenTrackOrderWithoutTheCompilationTrackOfAnotherArtist() = runBlocking {
        seed(
            serverA,
            linkedMapOf(
                "al1" to listOf(song("a2", 2), song("a1", 1)),
                "comp" to listOf(song("c1", 1, byArtistId = "other", byName = "Other"), song("c2", 2)),
            ),
        )

        val songs = cached()

        assertEquals(listOf("a1", "a2", "c2"), songs.map { it.id })
    }

    @Test
    fun theCachedArtistsNameKeepsATrackWithoutAnArtistId() = runBlocking {
        seed(serverA, linkedMapOf("al1" to listOf(song("a1", 1, byArtistId = null, byName = "main ARTIST"), song("a2", 2, byArtistId = null, byName = "Other"))))

        assertEquals(listOf("a1"), cached().map { it.id })
    }

    @Test
    fun aSecondServerWithTheSameIdsDoesNotLeak() = runBlocking {
        seed(serverA, linkedMapOf("al1" to listOf(song("a1", 1)), "al2" to listOf(song("a2", 1))))
        seed(serverB, linkedMapOf("al1" to listOf(song("b1", 1)), "al2" to listOf(song("b2", 1), song("b3", 2))))

        assertEquals(listOf("a1", "a2"), cached().map { it.id })

        active.value = serverB
        assertEquals(listOf("b1", "b2", "b3"), cached().map { it.id })

        active.value = null
        assertTrue(cached().isEmpty())
    }

    @Test
    fun theLimitReturnsDistinctSongsOfTheCachedSet() = runBlocking {
        seed(serverA, linkedMapOf("al1" to listOf(song("a1", 1), song("a2", 2), song("a3", 3)), "al2" to listOf(song("b1", 1), song("b2", 2))))
        val all = setOf("a1", "a2", "a3", "b1", "b2")

        val three = cached(limit = 3).map { it.id }
        val ten = cached(limit = 10).map { it.id }

        assertEquals(3, three.toSet().size)
        assertEquals(3, three.size)
        assertTrue(all.containsAll(three))
        assertEquals(all, ten.toSet())
        assertEquals(5, ten.size)
    }

    @Test
    fun anAlbumWithoutASuccessfulDetailFetchContributesNoSongsDv3() = runBlocking {
        seed(
            serverA,
            linkedMapOf("al1" to listOf(song("a1", 1)), "starredOnly" to listOf(song("s1", 1))),
            partialAlbums = setOf("starredOnly"),
        )

        assertEquals(listOf("a1"), cached().map { it.id })
        assertEquals(listOf("a1"), cached(limit = 10).map { it.id })
    }

    @Test
    fun anArtistWithoutAnAlbumListIsEmpty() = runBlocking {
        db.librarySongDao().upsertSongs(listOf(song("a1", 1).toSongEntity(serverA, "al1", 1L)))

        assertTrue(cached().isEmpty())
    }
}
