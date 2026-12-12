package com.gesaracino.cithara.service

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.library.entity.LibraryAlbumListEntryEntity
import com.gesaracino.cithara.database.library.entity.LibraryArtistEntity
import com.gesaracino.cithara.database.library.entity.LibraryArtistListEntryEntity
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import com.gesaracino.cithara.library.album.toEntity
import com.gesaracino.cithara.library.album.toSongEntity
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.model.PlaylistSong
import com.gesaracino.cithara.repository.AutomotiveRepository
import com.gesaracino.cithara.repository.RoomCarSavedLibrary
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.ConstantsAA
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * OUX-3.05 (OTH-13, PLB-08): with the server unreachable or no network the car answers from the
 * library the phone saved, for the active server only, and sends no request. Runs the real
 * [AutomotiveRepository] over a real in-memory database and a mock server that counts requests.
 * "Offline" is the repository's offline source: the one switch that no-network and an unreachable
 * server both flip in the app.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class CarSavedLibraryTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    private val active = "srv-a"
    private val other = "srv-b"
    private var server = active
    private var offline = true

    private lateinit var database: AppDatabase
    private var databaseBefore: AppDatabase? = null
    private lateinit var car: AutomotiveRepository

    @Before
    fun setUp() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        database = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        databaseBefore = appDatabase()
        appDatabase(database)
        car = AutomotiveRepository(
            null,
            RoomCarSavedLibrary(database = { database }, activeServer = { server }, folderIdFor = { null }),
        ) { offline }
    }

    @After
    fun tearDown() {
        mock.shutdown()
        appDatabase(databaseBefore)
        database.close()
    }

    private fun appDatabase(): AppDatabase? =
        AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.get(null) as AppDatabase?

    private fun appDatabase(value: AppDatabase?) {
        AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, value)
    }

    private fun result(future: ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>): LibraryResult<ImmutableList<MediaItem>> {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!future.isDone) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < deadline) { "Timed out waiting for the answer" }
            Thread.sleep(10)
        }
        return future.get()
    }

    private fun items(future: ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>): List<MediaItem> {
        val answer = result(future)
        assertEquals("a list, not an error", LibraryResult.RESULT_SUCCESS, answer.resultCode)
        return answer.value!!
    }

    private fun titles(list: List<MediaItem>) = list.map { it.mediaMetadata.title.toString() }

    private fun assertNoRequestWasSent() {
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertEquals("the server must not be asked", 0, mock.requestCount)
    }

    // ---- seeding ----

    private fun saveAlbums(serverId: String, vararg albums: AlbumID3, listKey: String = "catalogue|all") = runBlocking {
        val entities = albums.map { it.toEntity(serverId, 1L) }
        val entries = albums.mapIndexed { index, album -> LibraryAlbumListEntryEntity(serverId, listKey, album.id!!, index, 1L) }
        database.libraryAlbumDao().upsertPage(entities, entries)
    }

    private fun album(id: String, name: String, artist: String, artistId: String = "ar-$id") =
        AlbumID3(id = id, name = name, artist = artist, artistId = artistId)

    private fun saveArtists(serverId: String, vararg names: Pair<String, String>) = runBlocking {
        val dao = database.libraryArtistDao()
        val entities = names.map { (id, name) -> LibraryArtistEntity(serverId, id, name, null, 1, null, 1L) }
        val entries = names.mapIndexed { index, (id, _) -> LibraryArtistListEntryEntity(serverId, "artist_index|all", id, index, 1L) }
        dao.upsertPage(entities, entries)
    }

    private fun savePlaylists(serverId: String, vararg playlists: Pair<String, String>) = runBlocking {
        database.playlistCatalogueDao().upsertAllFor(serverId, playlists.map { (id, name) -> Playlist(id, name) })
    }

    private fun song(id: String, title: String, albumId: String? = null) = Child(id).apply {
        this.title = title
        this.artist = "Ada"
        this.album = "Afterglow"
        this.albumId = albumId
        this.track = 1
    }

    // ---- the lists ----

    @Test
    fun savedAlbumsAreServedOfflineForTheActiveServerOnly() {
        saveAlbums(active, album("a2", "Zenith", "Ada"), album("a1", "Afterglow", "Ada"))
        saveAlbums(other, album("b1", "Other server album", "Bob"))

        val rows = items(car.getAlbums(ConstantsAA.ALBUM_ID, "alphabeticalByName", ConstantsAA.MAX_ITEMS))

        // the order the catalogue was saved in; the other server's album is not there
        assertEquals(listOf("Zenith", "Afterglow"), titles(rows))
        assertEquals(listOf(ConstantsAA.ALBUM_ID + "a2", ConstantsAA.ALBUM_ID + "a1"), rows.map { it.mediaId })
        assertNoRequestWasSent()
    }

    @Test
    fun anotherActiveServerShowsItsOwnAlbums() {
        saveAlbums(active, album("a1", "Afterglow", "Ada"))
        saveAlbums(other, album("b1", "Other server album", "Bob"))
        server = other

        assertEquals(listOf("Other server album"), titles(items(car.getAlbums(ConstantsAA.ALBUM_ID, "alphabeticalByName", 500))))
    }

    @Test
    fun theByArtistViewIsTitledByTheArtistAndSortedByIt() {
        saveAlbums(active, album("a1", "Afterglow", "Zed"), album("a2", "Zenith", "Ada"))

        val rows = items(car.getAlbums(ConstantsAA.ALBUM_ID, "alphabeticalByArtist", 500))

        assertEquals(listOf("Ada", "Zed"), titles(rows))
        assertEquals("Zenith", rows[0].mediaMetadata.artist.toString())
    }

    @Test
    fun theAlbumListsAreCutToWhatTheCarTakes() {
        val many = (1..ConstantsAA.MAX_ITEMS + 100).map { album("a$it", "Album %04d".format(it), "Ada") }
        saveAlbums(active, *many.toTypedArray())

        assertEquals(ConstantsAA.MAX_ITEMS, items(car.getAlbums(ConstantsAA.ALBUM_ID, "alphabeticalByName", ConstantsAA.MAX_ITEMS)).size)
        assertEquals(15, items(car.getAlbums(ConstantsAA.ALBUM_ID, "alphabeticalByName", 15)).size)
    }

    @Test
    fun savedArtistsAreServedOffline() {
        saveArtists(active, "ar1" to "Ada", "ar2" to "Bob")
        saveArtists(other, "ar9" to "Not mine")

        val rows = items(car.getArtists(ConstantsAA.ARTIST_ID))

        assertEquals(listOf("Ada", "Bob"), titles(rows))
        assertEquals(ConstantsAA.ARTIST_ID + "ar1", rows[0].mediaId)
        assertEquals("A", rows[0].mediaMetadata.extras!!.getString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE))
    }

    @Test
    fun savedPlaylistsAreServedOfflineForTheActiveServerOnly() {
        savePlaylists(active, "p2" to "Workout", "p1" to "Road trip")
        savePlaylists(other, "p9" to "Not mine")

        val rows = items(car.getPlaylists(ConstantsAA.PLAYLIST_ID))

        assertEquals(listOf("Road trip", "Workout"), titles(rows))
        assertEquals(listOf(ConstantsAA.PLAYLIST_ID + "p1", ConstantsAA.PLAYLIST_ID + "p2"), rows.map { it.mediaId })
        assertNoRequestWasSent()
    }

    @Test
    fun theTracksOfASavedPlaylistAreServedOffline() {
        savePlaylists(active, "p1" to "Road trip")
        database.playlistSongDao().insertAllFor(
            active,
            listOf(PlaylistSong("p1", song("s1", "One")), PlaylistSong("p1", song("s2", "Two")))
        )

        val rows = items(car.getPlaylistSongs("p1"))

        assertEquals(listOf("One", "Two"), titles(rows))
        assertEquals(listOf("s1", "s2"), rows.map { it.mediaId })
        assertNoRequestWasSent()
    }

    @Test
    fun theTracksOfAnAlbumFetchedCompletelyAreServedOffline() {
        saveAlbums(active, album("a1", "Afterglow", "Ada"))
        runBlocking {
            database.librarySongDao().upsertSongs(
                listOf(
                    song("s2", "Two", "a1").also { it.track = 2 }.toSongEntity(active, "a1", 1L),
                    song("s1", "One", "a1").toSongEntity(active, "a1", 1L),
                )
            )
            database.librarySyncStateDao().upsert(
                LibrarySyncStateEntity(active, "ALBUM_DETAIL", "a1", 1L, 1L, null, null, 1L, null)
            )
        }

        val rows = items(car.getAlbumTracks("a1"))

        assertEquals(listOf("One", "Two"), titles(rows))
        assertNoRequestWasSent()
    }

    @Test
    fun aPartialAlbumIsNeverShownAsTheAlbumButItsDownloadsAre() {
        // a song saved because it is starred: no successful album fetch
        runBlocking {
            database.librarySongDao().upsertSongs(listOf(song("s1", "Starred only", "a1").toSongEntity(active, "a1", 1L)))
        }
        database.downloadDao().insert(Download(song("d1", "Downloaded", "a1"), active).apply { downloadState = 1 })

        val rows = items(car.getAlbumTracks("a1"))

        assertEquals(listOf("Downloaded"), titles(rows))
    }

    @Test
    fun theStarredListsAreServedOffline() {
        saveAlbums(active, album("a1", "Afterglow", "Ada"), album("a2", "Zenith", "Ada"))
        saveArtists(active, "ar1" to "Ada")
        runBlocking {
            database.libraryAlbumDao().setStarred(active, "a2", 5L)
            database.libraryArtistDao().setStarred(active, "ar1", 5L)
            database.librarySongDao().upsertSongs(listOf(song("s1", "Starred song", "a1").toSongEntity(active, "a1", 1L)))
            database.librarySongDao().setStarred(active, "s1", 5L)
        }

        assertEquals(listOf("Zenith"), titles(items(car.getStarredAlbums(ConstantsAA.ALBUM_ID))))
        assertEquals(listOf("Ada"), titles(items(car.getStarredArtists(ConstantsAA.ARTIST_ID))))
        assertEquals(listOf("Starred song"), titles(items(car.getStarredSongs())))
        assertNoRequestWasSent()
    }

    @Test
    fun theAlbumsOfAnArtistAreServedWhenTheArtistPageSavedThem() {
        saveAlbums(active, album("a1", "Afterglow", "Ada"), listKey = "artist|ar1")

        assertEquals(listOf("Afterglow"), titles(items(car.getArtistAlbum(ConstantsAA.ALBUM_ID, "ar1"))))
        assertTrue(items(car.getArtistAlbum(ConstantsAA.ALBUM_ID, "ar-unknown")).isEmpty())
    }

    @Test
    fun withNothingSavedTheListIsEmptyNotAnError() {
        assertTrue(items(car.getAlbums(ConstantsAA.ALBUM_ID, "alphabeticalByName", 500)).isEmpty())
        assertTrue(items(car.getPlaylists(ConstantsAA.PLAYLIST_ID)).isEmpty())
        server = "" // no active server is read as nothing saved
        assertTrue(items(car.getArtists(ConstantsAA.ARTIST_ID)).isEmpty())
    }

    // ---- online: the server's answers stay ----

    private fun enqueueJson(body: String) {
        mock.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build())
    }

    @Test
    fun onlineTheServersAnswerIsUsedNotWhatIsSaved() {
        offline = false
        saveAlbums(active, album("a1", "Saved album", "Ada"))
        enqueueJson(
            """{"subsonic-response":{"status":"ok","version":"1.16.1","albumList2":{"album":[""" +
                """{"id":"srv1","name":"Server album","artist":"Ada"}]}}}"""
        )

        assertEquals(listOf("Server album"), titles(items(car.getAlbums(ConstantsAA.ALBUM_ID, "alphabeticalByName", 500))))
    }

    @Test
    fun onlineAFailedRequestFallsBackToWhatIsSavedWhenThereIsSome() {
        offline = false
        saveAlbums(active, album("a1", "Saved album", "Ada"))
        mock.enqueue(MockResponse.Builder().code(500).body("boom").build())

        assertEquals(listOf("Saved album"), titles(items(car.getAlbums(ConstantsAA.ALBUM_ID, "alphabeticalByName", 500))))
    }

    @Test
    fun onlineAFailedRequestWithNothingSavedKeepsTheFailure() {
        offline = false
        mock.enqueue(MockResponse.Builder().code(500).body("boom").build())

        val answer = result(car.getAlbums(ConstantsAA.ALBUM_ID, "alphabeticalByName", 500))

        assertTrue(answer.resultCode != LibraryResult.RESULT_SUCCESS)
    }

    @Test
    fun theRecentAlbumsAreNeverAnsweredWithTheCatalogue() {
        saveAlbums(active, album("a1", "Saved album", "Ada"))
        mock.enqueue(MockResponse.Builder().code(500).body("boom").build())

        // "recent" is the server's list: the catalogue is not it, whatever is saved
        val answer = result(car.getAlbums(ConstantsAA.ALBUM_ID, "recent", 15))

        assertTrue(answer.resultCode != LibraryResult.RESULT_SUCCESS)
        assertEquals(1, mock.requestCount)
    }

    // ---- downloads: the search and the marks ----

    @Test
    fun theDownloadSearchFindsTheCompletedDownloadsOfTheActiveServerOnly() {
        val dao = database.downloadDao()
        dao.insert(Download(song("d1", "Afterglow (live)"), active).apply { downloadState = 1 })
        dao.insert(Download(song("d2", "Afterglow waiting"), active).apply { downloadState = 0 })
        dao.insert(Download(song("d3", "Afterglow elsewhere"), other).apply { downloadState = 1 })
        dao.insert(Download(song("d4", "Unrelated").apply { album = "Else"; artist = "Zed" }, active).apply { downloadState = 1 })

        val rows = items(car.searchSaved("afterglow"))

        assertEquals(listOf("d1"), rows.map { it.mediaId })
        assertTrue(items(car.searchSaved("   ")).isEmpty())
    }

    @Test
    fun downloadedIdsAreCompleteRowsOfTheActiveServer() {
        val dao = database.downloadDao()
        dao.insert(Download(song("d1", "One"), active).apply { downloadState = 1 })
        dao.insert(Download(song("d2", "Two"), active).apply { downloadState = 0 })
        dao.insert(Download(song("d3", "Three"), other).apply { downloadState = 1 })

        assertEquals(setOf("d1"), car.downloadedIds(listOf("d1", "d2", "d3", "d4")))
    }

    @Test
    fun theStatusMarksOnlyTheSongRowsAndSaysWhichAreDownloaded() {
        saveAlbums(active, album("a1", "Afterglow", "Ada"))
        savePlaylists(active, "p1" to "Road trip")
        database.playlistSongDao().insertAllFor(active, listOf(PlaylistSong("p1", song("s1", "One")), PlaylistSong("p1", song("s2", "Two"))))
        val rows = items(car.getPlaylistSongs("p1")) + items(car.getAlbums(ConstantsAA.ALBUM_ID, "alphabeticalByName", 500))

        val marked = AutomotiveRepository.withDownloadStatus(rows, setOf("s1"))

        fun status(id: String) = marked.first { it.mediaId.endsWith(id) }.mediaMetadata.extras
            ?.takeIf { it.containsKey(MediaConstants.EXTRAS_KEY_DOWNLOAD_STATUS) }
            ?.getLong(MediaConstants.EXTRAS_KEY_DOWNLOAD_STATUS)
        assertEquals(MediaConstants.EXTRAS_VALUE_STATUS_DOWNLOADED, status("s1"))
        assertEquals(MediaConstants.EXTRAS_VALUE_STATUS_NOT_DOWNLOADED, status("s2"))
        assertEquals("an album row has no status", null, status("a1"))
    }
}
