package com.gesaracino.cithara.library.album

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.DEVICE_WAIT_MILLIS
import com.gesaracino.cithara.database.LibraryTestData
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.library.sync.RoomTransactionRunner
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.models.Child
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * An album page whose album was never fetched (OUX-2.04): the songs of it that are downloaded on this
 * phone come in [AlbumDetail.savedTracks] and nowhere else. [AlbumDetail.tracks] stays empty and the
 * state stays [TracksState.UNAVAILABLE], so a partial list is never shown as the album (D-3), and
 * only the active server's downloads count. Real in-memory database; only the network is faked.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class AlbumSavedTracksFallbackTest {
    private val serverId = "srv-a"

    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var store: SyncStateStore
    private val api = FakeServerApi()
    private var clock = 1_000_000L

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        store = SyncStateStore(db.librarySyncStateDao()) { clock }
        db.serverDao().insert(
            Server(
                serverId = serverId,
                serverName = "Server A",
                username = "test-user",
                password = "test-pass",
                address = "https://music.test.invalid",                timestamp = 1L,
                isLowSecurity = false,
                clientCert = null,
            ),
        )
    }

    @After
    fun tearDown() {
        scope.cancelAndJoinBlocking()
        db.close()
    }

    private fun repository(): AlbumLibraryRepository {
        val tx = RoomTransactionRunner(db)
        val coordinator = SyncCoordinator(scope)
        val provider = FakeRemoteProvider(mapOf(serverId to api))
        return AlbumLibraryRepository(
            albumDao = db.libraryAlbumDao(),
            songDao = db.librarySongDao(),
            serverDao = db.serverDao(),
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = coordinator,
            synchronizer = AlbumCatalogueSynchronizer(
                albumDao = db.libraryAlbumDao(),
                serverDao = db.serverDao(),
                stateStore = store,
                policy = SyncPolicy(),
                coordinator = coordinator,
                remoteFactory = provider,
                tx = tx,
                folderIdFor = { null },
                clock = { clock },
            ),
            listSynchronizer = AlbumListSynchronizer(
                albumDao = db.libraryAlbumDao(),
                serverDao = db.serverDao(),
                stateStore = store,
                policy = SyncPolicy(),
                coordinator = coordinator,
                remoteFactory = provider,
                tx = tx,
                folderIdFor = { null },
                clock = { clock },
            ),
            remoteFactory = provider,
            tx = tx,
            activeServerId = MutableStateFlow(serverId),
            folderIdFor = { null },
            scope = scope,
            clock = { clock },
            userItemStateDao = db.userItemStateDao(),
            downloadDao = db.downloadDao(),
        )
    }

    private fun download(server: String, id: String, albumId: String, track: Int, state: Int = 1) =
        Download(Child(id).apply { title = "Song $id"; this.albumId = albumId; this.track = track; discNumber = 1 }, server)
            .apply { downloadState = state }

    /** The album's detail once its load is over (it failed: the network is down). */
    private fun settledDetail(repo: AlbumLibraryRepository, albumId: String): AlbumDetail = runBlocking {
        withTimeout(DEVICE_WAIT_MILLIS) { repo.observeAlbumDetail(albumId).first { it.tracksState != TracksState.LOADING } }
    }

    @Test
    fun aDownloadedSongOfAnAlbumNeverFetchedIsSavedOnlyAndNeverTheAlbum() {
        api.albumHandler = { timeoutCall() }
        db.libraryAlbumDao().let { dao -> runBlocking { dao.upsertAlbums(listOf(LibraryTestData.album(serverId, "al1"))) } }
        db.downloadDao().insert(download(serverId, "t2", "al1", track = 2))

        val detail = settledDetail(repository(), "al1")

        assertEquals(TracksState.UNAVAILABLE, detail.tracksState)
        assertTrue("the partial list is never the album's tracks (D-3)", detail.tracks.isEmpty())
        assertEquals(listOf("t2"), detail.savedTracks.map { it.id })
        assertTrue(detail.savedOnly)
    }

    @Test
    fun theSavedSongsAreInTrackOrderAndOnlyTheCompletedOnesOfTheActiveServer() {
        api.albumHandler = { timeoutCall() }
        db.downloadDao().insert(download(serverId, "t3", "al1", track = 3))
        db.downloadDao().insert(download(serverId, "t1", "al1", track = 1))
        db.downloadDao().insert(download(serverId, "queued", "al1", track = 2, state = 0))
        db.downloadDao().insert(download("srv-b", "other-server", "al1", track = 4))
        db.downloadDao().insert(download(serverId, "other-album", "al2", track = 1))

        val detail = settledDetail(repository(), "al1")

        assertEquals(listOf("t1", "t3"), detail.savedTracks.map { it.id })
        assertTrue(detail.tracks.isEmpty())
    }

    @Test
    fun withNothingDownloadedThereIsNothingSavedAndTheOfflineTextStays() {
        api.albumHandler = { timeoutCall() }

        val detail = settledDetail(repository(), "al1")

        assertEquals(TracksState.UNAVAILABLE, detail.tracksState)
        assertTrue(detail.savedTracks.isEmpty())
        assertFalse(detail.savedOnly)
    }

    @Test
    fun onceTheAlbumIsFetchedTheRealTracksReplaceTheSavedOnes() {
        api.albumHandler = { id -> albumDetailCall(id, listOf("t1", "t2", "t3")) }
        db.downloadDao().insert(download(serverId, "t2", "al1", track = 2))

        val detail = runBlocking {
            withTimeout(DEVICE_WAIT_MILLIS) {
                repository().observeAlbumDetail("al1").first { it.tracksState == TracksState.AVAILABLE && it.tracks.size == 3 }
            }
        }

        assertTrue("saved songs are read only for an album that could not load", detail.savedTracks.isEmpty())
        assertFalse(detail.savedOnly)
    }
}
