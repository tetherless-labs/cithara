package com.gesaracino.cithara.library.sync

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.library.genre.GenreIndexSynchronizer
import com.gesaracino.cithara.library.genre.GenreStore
import com.gesaracino.cithara.library.playlist.PlaylistCatalogueStore
import com.gesaracino.cithara.library.playlist.PlaylistCatalogueSynchronizer
import com.gesaracino.cithara.library.playlist.PlaylistRevision
import com.gesaracino.cithara.library.remote.*
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.subsonic.models.Genres
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.Playlists
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.TimeUnit

/** A background pass shares the two catalogue policies and the real Room state. */
@RunWith(RobolectricTestRunner::class)
@OptIn(markerClass = [UnstableApi::class])
class LibrarySyncCatalogueIntegrationTest {
    private lateinit var db: AppDatabase
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var now = 100_000L
    @Before fun setup() { db = TestDatabases.inMemory(ApplicationProvider.getApplicationContext()) }
    @After fun close() { scope.cancelAndJoinBlocking(); db.close() }

    @Test fun backgroundCataloguesRespectTwelveHourFreshness() = runBlocking {
        val response = okApiResponse {
            playlists = Playlists(listOf(Playlist("p", "One")))
            genres = Genres().apply { genres = listOf(Genre("Jazz")) }
        }
        val api = FakeLibraryApi(successCall(response))
        val provider = object : LibraryRemoteProvider { override suspend fun forServer(serverId: String) = LibraryRemoteDataSource(api) }
        db.librarySyncStateDao().upsert(com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity(
            "s", "SERVER_FINGERPRINT", "all", null, null, now + TimeUnit.DAYS.toMillis(30), null, 0L, "old"))
        val tx = RoomTransactionRunner(db)
        val state = SyncStateStore(db.librarySyncStateDao()) { now }
        val policy = SyncPolicy()
        val coordinator = SyncCoordinator(scope)
        val changes = ServerChangeCounter(scope)
        val playlists = PlaylistCatalogueSynchronizer(PlaylistCatalogueStore(db), state, policy, coordinator,
            provider, tx, changes, PlaylistRevision(), { false }, { "s" }, { now })
        val genres = GenreIndexSynchronizer(GenreStore(db.libraryGenreDao(), MutableStateFlow<String?>("s")),
            state, policy, coordinator, provider, tx, changes, { false }, { "s" }, { now })
        val runner = LibrarySyncRunner(activeServerId = { "s" }, serverExists = { true },
            flushOutbox = { SyncOutcome.Success }, syncStarred = { SyncOutcome.Success },
            syncAlbumCatalogue = { SyncOutcome.Success }, syncArtistIndex = { SyncOutcome.Success },
            syncPlaylistCatalogue = { playlists.sync(it, false) }, syncGenreIndex = { genres.sync(it, false) })

        assertEquals(LibrarySyncRunner.RunResult.SUCCESS, runner.run("s"))
        assertEquals(1, api.playlistSyncCalls)
        assertEquals(1, api.genreSyncCalls)
        assertEquals(now, state.get(SyncKey("s", SyncResource.PLAYLIST_CATALOGUE, SyncScopes.ALL))?.lastSuccessAt)
        assertEquals(now, state.get(SyncKey("s", SyncResource.GENRE_INDEX, SyncScopes.ALL))?.lastSuccessAt)
        assertEquals(listOf("p"), db.playlistDao().getAllSync("s").map { it.id })
        assertEquals(listOf("Jazz"), db.libraryGenreDao().getAll("s").map { it.value })
        now += TimeUnit.HOURS.toMillis(12) - 1
        assertEquals(LibrarySyncRunner.RunResult.SUCCESS, runner.run("s"))
        assertEquals(1, api.playlistSyncCalls)
        assertEquals(1, api.genreSyncCalls)
        now++
        assertEquals(LibrarySyncRunner.RunResult.SUCCESS, runner.run("s"))
        assertEquals(2, api.playlistSyncCalls)
        assertEquals(2, api.genreSyncCalls)
    }
}
