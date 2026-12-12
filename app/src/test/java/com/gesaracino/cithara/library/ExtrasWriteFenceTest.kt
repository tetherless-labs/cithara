package com.gesaracino.cithara.library

import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.library.album.AlbumExtrasStore
import com.gesaracino.cithara.library.artist.ArtistExtrasStore
import com.gesaracino.cithara.library.genre.GenreStore
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.testutil.FakeGenreDao
import kotlinx.coroutines.flow.MutableStateFlow
import com.gesaracino.cithara.library.songlist.SavedSongListStore
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.subsonic.models.AlbumInfo
import com.gesaracino.cithara.subsonic.models.ArtistInfo2
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.testutil.FakeAlbumExtrasDao
import com.gesaracino.cithara.testutil.FakeArtistExtrasDao
import com.gesaracino.cithara.testutil.FakeSavedSongListDao
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import com.gesaracino.cithara.database.library.dao.LibraryAlbumExtrasDao
import com.gesaracino.cithara.database.library.entity.LibraryAlbumExtrasEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ExtrasWriteFenceTest {
    @Test fun queuedWritesDiscardOldEpochAndAcceptNewEpoch() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = object : DispatcherProvider {
            override val io: CoroutineDispatcher = dispatcher
            override val main: CoroutineDispatcher = dispatcher
            override val default: CoroutineDispatcher = dispatcher
        }
        val counter = ServerChangeCounter()
        val albumDao = FakeAlbumExtrasDao()
        val artistDao = FakeArtistExtrasDao()
        val songsDao = FakeSavedSongListDao()
        val album = AlbumExtrasStore(albumDao, { "a" }, true, backgroundScope, dispatchers, { 1 }, counter)
        val artist = ArtistExtrasStore(artistDao, { "a" }, true, backgroundScope, dispatchers, { 1 }, counter)
        val songs = SavedSongListStore(songsDao, { "a" }, backgroundScope, dispatchers, { 1 }, counter)
        album.saveInfoAsync("a", "album", AlbumInfo().apply { notes = "old" }, 0)
        artist.saveInfoAsync("a", "artist", ArtistInfo2().apply { biography = "old" }, 0)
        artist.saveTopSongsAsync("a", "artist", listOf(Child("old")), 0)
        songs.saveAsync("a", "discovery", listOf(Child("old")), 0)
        counter.forgetSuspending("a")
        assertTrue(counter.current("a") > 0L)
        assertFalse(counter.counts.value.containsKey("a"))
        testScheduler.runCurrent()
        assertNull(albumDao.row("a", "album"))
        assertNull(artistDao.row("a", "artist"))
        assertNull(songsDao.row("a", "discovery"))
        val count = counter.current("a")
        album.saveInfoAsync("a", "album", AlbumInfo().apply { notes = "new" }, count)
        artist.saveInfoAsync("a", "artist", ArtistInfo2().apply { biography = "new" }, count)
        artist.saveTopSongsAsync("a", "artist", listOf(Child("new")), count)
        songs.saveAsync("a", "discovery", listOf(Child("new")), count)
        testScheduler.runCurrent()
        assertTrue(albumDao.row("a", "album")!!.infoJson!!.contains("new"))
        assertTrue(artistDao.row("a", "artist")!!.infoJson!!.contains("new"))
        assertTrue(artistDao.row("a", "artist")!!.topSongsJson!!.contains("new"))
        assertTrue(songsDao.row("a", "discovery")!!.songsJson.contains("new"))
    }
    @Test fun suspendedDaoAndChangeMakeProgressOnSingleThread() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = object : DispatcherProvider {
            override val io: CoroutineDispatcher = dispatcher
            override val main: CoroutineDispatcher = dispatcher
            override val default: CoroutineDispatcher = dispatcher
        }
        val rows = FakeAlbumExtrasDao()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val held = object : LibraryAlbumExtrasDao by rows {
            override suspend fun save(row: LibraryAlbumExtrasEntity) {
                entered.complete(Unit)
                release.await()
                rows.save(row)
            }
        }
        val counter = ServerChangeCounter(backgroundScope)
        val store = AlbumExtrasStore(held, { "a" }, true, backgroundScope, dispatchers, { 1 }, counter)
        store.saveInfoAsync("a", "album", AlbumInfo().apply { notes = "old" }, 0)
        testScheduler.runCurrent()
        assertTrue(entered.isCompleted)
        val changed = backgroundScope.launch { counter.changedSuspending("a") }
        testScheduler.runCurrent()
        assertFalse(changed.isCompleted)
        var delivered = false
        assertTrue(counter.deliverIfCurrent("a", counter.current("a"), Runnable { delivered = true }))
        assertTrue(delivered)
        release.complete(Unit)
        testScheduler.runCurrent()
        assertTrue(changed.isCompleted)
        assertNotNull(rows.row("a", "album"))
        store.saveInfoAsync("a", "album", AlbumInfo().apply { notes = "new" }, counter.current("a"))
        testScheduler.runCurrent()
        assertTrue(rows.row("a", "album")!!.infoJson!!.contains("new"))
    }

    @Test fun cachedReadsCompletedBeforeChangeAreNotDeliveredAfterward() = runTest {
        val posted = mutableListOf<Runnable>()
        val heldMain = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { posted += block }
        }
        val dispatchers = object : DispatcherProvider {
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val main: CoroutineDispatcher = heldMain
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
        }
        val counter = ServerChangeCounter(backgroundScope)
        val album = AlbumExtrasStore(FakeAlbumExtrasDao(), { "a" }, true, backgroundScope, dispatchers, { 1 }, counter)
        val artist = ArtistExtrasStore(FakeArtistExtrasDao(), { "a" }, true, backgroundScope, dispatchers, { 1 }, counter)
        val songs = SavedSongListStore(FakeSavedSongListDao(), { "a" }, backgroundScope, dispatchers, { 1 }, counter)
        var deliveries = 0
        album.readInfoAsync("a", "album") { deliveries++ }
        artist.readInfoAsync("a", "artist") { deliveries++ }
        artist.readTopSongsAsync("a", "artist") { deliveries++ }
        songs.readAsync("a", "discovery") { deliveries++ }
        testScheduler.runCurrent()
        assertEquals(4, posted.size)
        counter.changedSuspending("a")
        posted.toList().forEach { it.run() }
        assertEquals(0, deliveries)
    }

}
