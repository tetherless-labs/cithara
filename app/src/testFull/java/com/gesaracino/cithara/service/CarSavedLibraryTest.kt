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
import com.gesaracino.cithara.database.library.entity.LibraryGenreEntity
import com.gesaracino.cithara.library.album.AlbumListSynchronizer
import com.gesaracino.cithara.library.album.toEntity
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.radio.RadioOutbox
import com.gesaracino.cithara.library.radio.RadioRead
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncScopes
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.library.album.toSongEntity
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.model.PlaylistSong
import com.gesaracino.cithara.repository.AutomotiveRepository
import com.gesaracino.cithara.repository.RoomCarSavedLibrary
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.library.radio.RadioCapabilities
import com.gesaracino.cithara.subsonic.profile.Capabilities
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import androidx.media3.session.SessionError
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.ConstantsAA
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketPolicy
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

        // "recent" is its own saved list: the catalogue is not it, whatever else is saved
        assertTrue(items(car.getAlbums(ConstantsAA.ALBUM_ID, "recent", 15)).isEmpty())
        assertNoRequestWasSent()
    }

    @Test
    fun onlineTheRecentAlbumsAreNeverAnsweredWithTheCatalogue() {
        offline = false
        saveAlbums(active, album("a1", "Saved album", "Ada"))
        mock.enqueue(MockResponse.Builder().code(500).body("boom").build())

        // the "recent" request failed and no "recent" list is saved: the failure stands, not the catalogue
        val answer = result(car.getAlbums(ConstantsAA.ALBUM_ID, "recent", 15))

        assertTrue(answer.resultCode != LibraryResult.RESULT_SUCCESS)
        assertEquals(1, mock.requestCount)
    }

    @Test
    fun anOtherAlbumListTypeStillGoesStraightToTheServer() {
        offline = false
        saveHomeLists()
        mock.enqueue(MockResponse.Builder().code(500).body("boom").build())

        // "random" is not a saved list: no fallback
        val answer = result(car.getAlbums(ConstantsAA.ALBUM_ID, "random", 15))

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

    // ---- the car's offline reads ----

    private val library = RoomCarSavedLibrary(database = { database }, activeServer = { server }, folderIdFor = { null })

    private fun listKey(type: String, folderId: String? = null) =
        AlbumListSynchronizer.listKey(type, SyncScopes.folder(folderId))

    @Test
    fun albumListIsTheSavedListOfThatTypeInSavedOrder() {
        saveAlbums(active, album("a2", "Second", "Ada"), album("a1", "First", "Ada"), listKey = listKey("recent"))
        saveAlbums(other, album("b1", "Other server", "Bo"), listKey = listKey("recent"))
        saveAlbums(active, album("c1", "Other folder", "Cy"), listKey = listKey("recent", "folder-2"))
        saveAlbums(active, album("d1", "Other type", "Di"), listKey = listKey("frequent"))

        assertEquals(listOf("a2", "a1"), library.albumList(active, "recent").map { it.id })
        assertEquals(listOf("d1"), library.albumList(active, "frequent").map { it.id })
        assertEquals(emptyList<String>(), library.albumList(active, "newest").map { it.id })
    }

    @Test
    fun genresAreTheServersSavedGenresInSavedOrder() {
        runBlocking {
            database.libraryGenreDao().replaceAll(active, listOf(
                LibraryGenreEntity(active, "Rock", 10, 2, 0),
                LibraryGenreEntity(active, "Jazz", 5, 1, 1),
            ))
            database.libraryGenreDao().replaceAll(other, listOf(LibraryGenreEntity(other, "Folk", 1, 1, 0)))
        }

        val genres = library.genres(active)
        assertEquals(listOf("Rock", "Jazz"), genres.map { it.genre })
        assertEquals(listOf(10, 5), genres.map { it.songCount })
        assertEquals(listOf(2, 1), genres.map { it.albumCount })
        assertEquals(emptyList<String?>(), library.genres("srv-none").map { it.genre })
    }

    @Test
    fun genreSongsAreTheCompletedDownloadsOfTheGenreIgnoringCase() {
        val dao = database.downloadDao()
        fun download(id: String, serverId: String, state: Int, genre: String = "Jazz", type: String? = null) =
            Download(song(id, id).apply { this.genre = genre; this.type = type }, serverId).apply { downloadState = state }
        dao.insert(download("d1", active, 1))
        dao.insert(download("d2", active, 1, genre = "jazz"))
        dao.insert(download("d3", active, 0))
        dao.insert(download("d4", active, 1, type = "podcast"))
        dao.insert(download("d5", other, 1))
        dao.insert(download("d6", active, 1, genre = "Rock"))

        assertEquals(setOf("d1", "d2"), library.genreSongs(active, "JAZZ").map { it.id }.toSet())
        assertEquals(emptyList<String>(), library.genreSongs(active, "Blues").map { it.id })
    }

    private fun station(id: String, name: String, serverId: String, source: String = InternetRadioStationCache.SOURCE_SUBSONIC) =
        InternetRadioStationCache(id = id, name = name, streamUrl = "https://$id.test/live", source = source)
            .also { database.internetRadioStationDao().insertFor(serverId, it) }

    @Test
    fun radioStationsAreTheSavedAndLocalStationsByName() {
        station("r1", "Zeta FM", active)
        station("r2", "Alpha FM", other)
        station("l1", "Mine", active, InternetRadioStationCache.SOURCE_LOCAL)

        assertEquals(listOf("Mine", "Zeta FM"), library.radioStations(active).map { it.name })
        assertEquals(listOf("Alpha FM", "Mine"), library.radioStations(other).map { it.name })
        assertEquals("a server with nothing saved still has the phone's own stations",
            listOf("Mine"), library.radioStations("srv-none").map { it.name })
    }

    @Test
    fun radioStationsShowAChangeStillWaitingToBeSent() = runBlocking {
        database.serverDao().insertNew(Server(active, active, "user", "secret", "https://example.test", 0, false, null))
        station("r1", "Zeta FM", active)
        val outbox = RadioOutbox(database, ServerChangeCounter(), { RadioRead.Fresh(emptyList()) },
            { _, revision, _, _ -> WriteResult.Confirmed(revision) }, { false })
        assertTrue(outbox.edit(active, 0, "r1", "Alpha FM renamed", "https://r1.test/live", null))

        val shown = library.radioStations(active).single()
        assertEquals("Alpha FM renamed", shown.name)
        assertEquals("the pending change is marked", true, shown.pendingState != null)
    }

    // ---- the Home lists, genres and radio offline ----

    private fun saveHomeLists() {
        saveAlbums(active, album("r2", "Played second", "Ada"), album("r1", "Played first", "Ada"), listKey = listKey("recent"))
        saveAlbums(active, album("f1", "Often", "Bo"), listKey = listKey("frequent"))
        saveAlbums(active, album("n1", "Brand new", "Cy"), listKey = listKey("newest"))
    }

    private fun saveGenres() = runBlocking {
        database.libraryGenreDao().replaceAll(active, listOf(
            LibraryGenreEntity(active, "rock", 10, 2, 0),
            LibraryGenreEntity(active, "Jazz", 5, 1, 1),
        ))
    }

    private fun saveGenreDownloads() {
        fun download(id: String, genre: String) =
            Download(song(id, id).apply { this.genre = genre }, active).apply { downloadState = 1 }
        database.downloadDao().insert(download("d1", "Jazz"))
        database.downloadDao().insert(download("d2", "jazz"))
        database.downloadDao().insert(download("d3", "Rock"))
    }

    private val homeLists = listOf(
        Triple("recent", listOf("Played second", "Played first"), listOf("r2", "r1")),
        Triple("frequent", listOf("Often"), listOf("f1")),
        Triple("newest", listOf("Brand new"), listOf("n1")),
    )

    @Test
    fun offlineTheHomeListsAreTheSavedListsInSavedOrderWithoutARequest() {
        saveHomeLists()
        for ((type, expectedTitles, ids) in homeLists) {
            val rows = items(car.getAlbums(ConstantsAA.ALBUM_ID, type, ConstantsAA.NUMBER_OF_DISPLAYED_ALBUMS))
            assertEquals(type, expectedTitles, titles(rows))
            assertEquals(type, ids.map { ConstantsAA.ALBUM_ID + it }, rows.map { it.mediaId })
        }
        assertNoRequestWasSent()
    }

    @Test
    fun offlineTheGenresAreTheSavedOnesSortedByNameWithoutARequest() {
        saveGenres()

        val rows = items(car.getGenresForBrowsing(ConstantsAA.GENRES_ID))

        assertEquals(listOf("Jazz", "rock"), titles(rows))
        assertEquals(listOf(ConstantsAA.GENRES_ID + "Jazz", ConstantsAA.GENRES_ID + "rock"), rows.map { it.mediaId })
        assertEquals(true, rows[0].mediaMetadata.isBrowsable)
        assertEquals(false, rows[0].mediaMetadata.isPlayable)
        assertNoRequestWasSent()
    }

    @Test
    fun offlineAGenresSongsAreItsDownloadsInSavedOrderWithoutARequest() {
        saveGenreDownloads()

        val rows = items(car.getSongsByGenreForBrowsing("JAZZ", ConstantsAA.MAX_ITEMS, false))

        assertEquals(setOf("d1", "d2"), rows.map { it.mediaId }.toSet())
        assertEquals("the plain list keeps the order of the saved read",
            library.genreSongs(active, "JAZZ").map { it.id }, rows.map { it.mediaId })
        assertNoRequestWasSent()
    }

    @Test
    fun offlineAShuffledGenreListHoldsTheSameSongs() {
        saveGenreDownloads()

        val rows = items(car.getSongsByGenreForBrowsing("Jazz", ConstantsAA.MAX_SHUFFLE_ITEMS, true))

        assertEquals(setOf("d1", "d2"), rows.map { it.mediaId }.toSet())
        assertNoRequestWasSent()
    }

    @Test
    fun offlineTheRadioIsTheSavedStationsIncludingThePhoneOnesWithoutARequest() {
        station("r1", "Zeta FM", active)
        station("l1", "Mine", active, InternetRadioStationCache.SOURCE_LOCAL)

        assertEquals(listOf("Mine", "Zeta FM"), titles(items(car.getInternetRadioStations())))
        assertNoRequestWasSent()
    }

    @Test
    fun offlineWithNothingSavedEachNewSectionIsAnEmptySuccessfulList() {
        for ((type, _, _) in homeLists) {
            assertTrue(type, items(car.getAlbums(ConstantsAA.ALBUM_ID, type, 15)).isEmpty())
        }
        assertTrue(items(car.getGenresForBrowsing(ConstantsAA.GENRES_ID)).isEmpty())
        assertTrue(items(car.getSongsByGenreForBrowsing("Jazz", ConstantsAA.MAX_ITEMS, false)).isEmpty())
        assertTrue(items(car.getInternetRadioStations()).isEmpty())
        assertNoRequestWasSent()
    }

    @Test
    fun onlineTheServersAnswerIsUsedForTheNewSections() {
        offline = false
        saveHomeLists()
        saveGenres()
        station("r1", "Saved FM", active)

        for ((type, _, _) in homeLists) {
            enqueueJson(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","albumList2":{"album":[""" +
                    """{"id":"srv-$type","name":"Server $type","artist":"Ada"}]}}}"""
            )
            assertEquals(type, listOf("Server $type"), titles(items(car.getAlbums(ConstantsAA.ALBUM_ID, type, 15))))
        }

        enqueueJson("""{"subsonic-response":{"status":"ok","version":"1.16.1","genres":{"genre":[{"value":"Blues","songCount":1,"albumCount":1}]}}}""")
        assertEquals(listOf("Blues"), titles(items(car.getGenresForBrowsing(ConstantsAA.GENRES_ID))))

        enqueueJson("""{"subsonic-response":{"status":"ok","version":"1.16.1","songsByGenre":{"song":[{"id":"sv1","title":"Server song"}]}}}""")
        assertEquals(listOf("Server song"), titles(items(car.getSongsByGenreForBrowsing("Blues", ConstantsAA.MAX_ITEMS, false))))

        enqueueJson(
            """{"subsonic-response":{"status":"ok","version":"1.16.1","internetRadioStations":{"internetRadioStation":[""" +
                """{"id":"sr1","name":"Server FM","streamUrl":"https://sr1.test/live"}]}}}"""
        )
        assertEquals(listOf("Server FM"), titles(items(car.getInternetRadioStations())))
    }

    @Test
    fun onlineAFailedRequestFallsBackToTheSavedNewSections() {
        offline = false
        saveHomeLists()
        saveGenres()
        saveGenreDownloads()
        station("r1", "Saved FM", active)
        station("l1", "Mine", active, InternetRadioStationCache.SOURCE_LOCAL)

        for ((type, expectedTitles, _) in homeLists) {
            mock.enqueue(MockResponse.Builder().code(500).body("boom").build())
            assertEquals(type, expectedTitles, titles(items(car.getAlbums(ConstantsAA.ALBUM_ID, type, 15))))
        }
        mock.enqueue(MockResponse.Builder().code(500).body("boom").build())
        assertEquals(listOf("Jazz", "rock"), titles(items(car.getGenresForBrowsing(ConstantsAA.GENRES_ID))))
        mock.enqueue(MockResponse.Builder().code(500).body("boom").build())
        assertEquals(
            setOf("d1", "d2"),
            items(car.getSongsByGenreForBrowsing("Jazz", ConstantsAA.MAX_ITEMS, false)).map { it.mediaId }.toSet()
        )
        mock.enqueue(MockResponse.Builder().code(500).body("boom").build())
        assertEquals("the saved server station and the phone-only one are listed",
            listOf("Mine", "Saved FM"), titles(items(car.getInternetRadioStations())))
    }

    @Test
    fun onlineAFailedRequestWithNothingSavedKeepsTheFailureForTheNewSections() {
        offline = false
        mock.enqueue(MockResponse.Builder().code(500).body("boom").build())
        assertTrue(result(car.getAlbums(ConstantsAA.ALBUM_ID, "frequent", 15)).resultCode != LibraryResult.RESULT_SUCCESS)
        mock.enqueue(MockResponse.Builder().code(500).body("boom").build())
        assertTrue(result(car.getGenresForBrowsing(ConstantsAA.GENRES_ID)).resultCode != LibraryResult.RESULT_SUCCESS)
        mock.enqueue(MockResponse.Builder().code(500).body("boom").build())
        assertTrue(result(car.getSongsByGenreForBrowsing("Jazz", ConstantsAA.MAX_ITEMS, false)).resultCode != LibraryResult.RESULT_SUCCESS)
    }

    // ---- radio: every answer that is not ok lists what is saved, as the phone does ----

    private fun seedRadio() {
        station("r1", "Saved FM", active)
        station("l1", "Mine", active, InternetRadioStationCache.SOURCE_LOCAL)
    }

    private val bothStations = listOf("Mine", "Saved FM")

    @Test
    fun radioAnHttp500ListsTheSavedAndThePhoneStations() {
        offline = false
        seedRadio()
        mock.enqueue(MockResponse.Builder().code(500).body("boom").build())

        assertEquals(bothStations, titles(items(car.getInternetRadioStations())))
    }

    @Test
    fun radioAFailedSubsonicStatusListsTheSavedAndThePhoneStations() {
        offline = false
        seedRadio()
        // error 0 "boom" is an ordinary failure: only 0 "Not implemented" and the like mean "not supported"
        enqueueJson("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"boom"}}}""")

        assertEquals(bothStations, titles(items(car.getInternetRadioStations())))
    }

    @Test
    fun radioADroppedConnectionListsTheSavedAndThePhoneStations() {
        offline = false
        seedRadio()
        repeat(4) { mock.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build()) }

        assertEquals(bothStations, titles(items(car.getInternetRadioStations())))
    }

    @Test
    fun radioANotImplementedAnswerListsTheSavedStationsAndIsAskedAgainNextTime() {
        offline = false
        seedRadio()
        val profiles = ServerProfileStore(FakeSharedPreferences())
        val withCapabilities = AutomotiveRepository(
            Capabilities(profiles, { active }, { 1_700_000_000_000L }),
            RadioCapabilities.forServer(active, profiles),
            RoomCarSavedLibrary(database = { database }, activeServer = { server }, folderIdFor = { null }),
        ) { offline }
        repeat(2) {
            mock.enqueue(MockResponse.Builder().code(501).addHeader("Content-Type", "text/plain").body("Not Implemented").build())
            assertEquals(bothStations, titles(items(withCapabilities.getInternetRadioStations())))
        }
        assertEquals("each browse asks the server", 2, mock.requestCount)
        assertTrue(profiles.get(active).unsupportedOperations.isEmpty())
    }

    private val refusedCredentials =
        """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":40,"message":"Wrong username or password"}}}"""

    @Test
    fun radioRefusedCredentialsStillListTheSavedAndThePhoneStations() {
        offline = false
        seedRadio()
        enqueueJson(refusedCredentials)

        assertEquals(bothStations, titles(items(car.getInternetRadioStations())))
    }

    @Test
    fun radioRefusedCredentialsWithNothingSavedAreTheSignInError() {
        offline = false
        enqueueJson(refusedCredentials)

        assertEquals(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, result(car.getInternetRadioStations()).resultCode)
    }

    // AC-029.5: a server failure of the list (the server did not serve it: HTTP 500 here) with nothing saved is an empty
    // successful list, no longer an error. Was: radioAFailedAnswerWithNothingSavedIsTheErrorNotAnEmptyList.
    @Test
    fun radioAServerFailureWithNothingSavedIsAnEmptyListNotAnError() {
        offline = false
        mock.enqueue(MockResponse.Builder().code(500).body("boom").build())

        val answer = result(car.getInternetRadioStations())

        assertEquals(LibraryResult.RESULT_SUCCESS, answer.resultCode)
        assertTrue(answer.value!!.isEmpty())
    }

    // AC-029.5: every kind of server failure of the list is answered from what is saved, an empty successful list when nothing is.
    @Test
    fun radioEveryKindOfServerFailureWithNothingSavedIsAnEmptyListNeverAnError() {
        offline = false
        val failedAnswer = { code: Int -> enqueueJson("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"x"}}}""") }
        for ((what, enqueue) in listOf<Pair<String, () -> Unit>>(
            "error 0" to { failedAnswer(0) },
            "not found (70)" to { failedAnswer(70) },
            "http 404" to { mock.enqueue(MockResponse.Builder().code(404).build()) },
            "http 503" to { mock.enqueue(MockResponse.Builder().code(503).build()) },
            "http 429" to { mock.enqueue(MockResponse.Builder().code(429).build()) },
            "an unreadable page" to { mock.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/html").body("<html>maintenance</html>").build()) },
        )) {
            enqueue()
            val answer = result(car.getInternetRadioStations())
            assertEquals(what, LibraryResult.RESULT_SUCCESS, answer.resultCode)
            assertTrue(what, answer.value!!.isEmpty())
        }
    }

    // AC-029.5: with stations saved, a server failure lists them.
    @Test
    fun radioAServerFailureWithStationsSavedListsThem() {
        offline = false
        seedRadio()
        enqueueJson("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"x"}}}""")

        assertEquals(bothStations, titles(items(car.getInternetRadioStations())))
    }

    // A bare HTTP 401 keeps the error it had: not an empty list.
    @Test
    fun radioABareHttp401WithNothingSavedIsStillAnError() {
        offline = false
        mock.enqueue(MockResponse.Builder().code(401).build())

        assertTrue(result(car.getInternetRadioStations()).resultCode != LibraryResult.RESULT_SUCCESS)
    }

    // AC-029.1 and AC-029.5: nothing is remembered about failures: every browse asks the server once, however many failed before.
    @Test
    fun radioEveryBrowseAsksTheServerOnceHoweverManyFailedBefore() {
        offline = false
        repeat(5) { browse ->
            mock.enqueue(MockResponse.Builder().code(503).build())
            assertEquals(LibraryResult.RESULT_SUCCESS, result(car.getInternetRadioStations()).resultCode)
            assertEquals("browse ${browse + 1} sent exactly one request", browse + 1, mock.requestCount)
        }
    }

    // Unchanged: a failure that is not the server's (the device could not reach the server) with nothing saved goes on as it was.
    @Test
    fun radioAnUnreachableServerWithNothingSavedIsStillNotAnEmptyList() {
        offline = false
        repeat(4) { mock.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build()) }

        val failed = try { result(car.getInternetRadioStations()).resultCode != LibraryResult.RESULT_SUCCESS } catch (_: java.util.concurrent.ExecutionException) { true }

        assertTrue(failed)
    }

    @Test
    fun radioAnOkAnswerListsTheServerStationAndThePhoneStation() {
        offline = false
        seedRadio()
        enqueueJson(
            """{"subsonic-response":{"status":"ok","version":"1.16.1","internetRadioStations":{"internetRadioStation":[""" +
                """{"id":"sr1","name":"Server FM","streamUrl":"https://sr1.test/live"}]}}}"""
        )

        assertEquals(listOf("Mine", "Server FM"), titles(items(car.getInternetRadioStations())))
    }

    // ---- Made for you always completes ----

    @Test
    fun madeForYouWithAnEmptyAlbumFallsBackToARandomSong() {
        offline = false
        enqueueJson("""{"subsonic-response":{"status":"ok","version":"1.16.1","albumList2":{"album":[{"id":"al1","name":"Empty","artist":"Ada"}]}}}""")
        enqueueJson("""{"subsonic-response":{"status":"ok","version":"1.16.1","album":{"id":"al1","name":"Empty","song":[]}}}""")
        enqueueJson("""{"subsonic-response":{"status":"ok","version":"1.16.1","randomSongs":{"song":[{"id":"rs1","title":"Random one"}]}}}""")

        val answer = car.getMadeForYou("quick", 15).get(5, TimeUnit.SECONDS)

        assertEquals(LibraryResult.RESULT_SUCCESS, answer.resultCode)
        assertEquals(listOf("Random one"), titles(answer.value!!))
    }

    @Test
    fun madeForYouWithNoRecentAlbumsAndNoRandomSongIsAnEmptyListNotAHang() {
        offline = false
        enqueueJson("""{"subsonic-response":{"status":"ok","version":"1.16.1","albumList2":{"album":[]}}}""")
        enqueueJson("""{"subsonic-response":{"status":"ok","version":"1.16.1","randomSongs":{"song":[]}}}""")

        val answer = car.getMadeForYou("quick", 15).get(5, TimeUnit.SECONDS)

        assertEquals(LibraryResult.RESULT_SUCCESS, answer.resultCode)
        assertTrue(answer.value!!.isEmpty())
    }

    @Test
    fun radioWithNoActiveServerStillListsThePhoneStationsOffline() {
        val noServer = AutomotiveRepository(
            null,
            RoomCarSavedLibrary(database = { database }, activeServer = { null }, folderIdFor = { null }),
        ) { true }
        station("l1", "Mine", "", InternetRadioStationCache.SOURCE_LOCAL)
        station("r1", "Other server FM", active)

        assertEquals(listOf("Mine"), titles(items(noServer.getInternetRadioStations())))
        assertNoRequestWasSent()
    }

    // ---- podcast: the downloaded episodes ----

    private fun day(n: Int) = java.util.Date(1_700_000_000_000L + n * 86_400_000L)

    private fun episodeDownload(
        id: String,
        serverId: String = active,
        state: Int = 1,
        created: java.util.Date? = day(1),
        title: String = id,
        type: String? = "podcast",
    ) = Download(song(id, title).apply { this.created = created; this.type = type }, serverId).apply { downloadState = state }

    private fun saveEpisodes() {
        val dao = database.downloadDao()
        dao.insert(episodeDownload("e-old", created = day(1)))
        dao.insert(episodeDownload("e-new", created = day(3)))
        dao.insert(episodeDownload("e-mid", created = day(2)))
    }

    private fun episodeJson(vararg ids: String) =
        """{"subsonic-response":{"status":"ok","version":"1.16.1","newestPodcasts":{"episode":[""" +
            ids.joinToString(",") { """{"id":"$it","title":"Server $it","streamId":"s-$it"}""" } + "]}}}"

    private fun episodeTitles(rows: List<MediaItem>) = rows.map { it.mediaId }

    @Test
    fun podcastEpisodesAreOnlyTheCompletedEpisodeDownloads() {
        val dao = database.downloadDao()
        dao.insert(episodeDownload("e1"))
        dao.insert(episodeDownload("e2", type = "podcastepisode"))
        dao.insert(episodeDownload("e3", state = 0))

        assertEquals(setOf("e1", "e2"), library.podcastEpisodes(active).map { it.id }.toSet())
    }

    @Test
    fun podcastEpisodesLeaveOutTheSongs() {
        val dao = database.downloadDao()
        dao.insert(episodeDownload("e1"))
        dao.insert(episodeDownload("song1", type = null))
        dao.insert(episodeDownload("song2", type = "music"))

        assertEquals(listOf("e1"), library.podcastEpisodes(active).map { it.id })
    }

    @Test
    fun podcastEpisodesAreOfTheGivenServerOnly() {
        val dao = database.downloadDao()
        dao.insert(episodeDownload("e1"))
        dao.insert(episodeDownload("e2", serverId = other))

        assertEquals(listOf("e1"), library.podcastEpisodes(active).map { it.id })
        assertEquals(listOf("e2"), library.podcastEpisodes(other).map { it.id })
    }

    @Test
    fun podcastEpisodesAreNewestFirstThenByTitleWithUndatedLast() {
        saveEpisodes()
        val dao = database.downloadDao()
        dao.insert(episodeDownload("e-tie-b", created = day(3), title = "B"))
        dao.insert(episodeDownload("e-tie-a", created = day(3), title = "A"))
        dao.insert(episodeDownload("e-undated", created = null))

        assertEquals(
            listOf("e-tie-a", "e-tie-b", "e-new", "e-mid", "e-old", "e-undated"),
            library.podcastEpisodes(active).map { it.id }
        )
    }

    @Test
    fun podcastEpisodesAreEmptyWhenNoneIsDownloaded() {
        database.downloadDao().insert(episodeDownload("song1", type = null))

        assertEquals(emptyList<String>(), library.podcastEpisodes(active).map { it.id })
        assertEquals(emptyList<String>(), library.podcastEpisodes("srv-none").map { it.id })
    }

    @Test
    fun offlinePodcastIsTheDownloadedEpisodesNewestFirstWithoutARequest() {
        saveEpisodes()
        database.downloadDao().insert(episodeDownload("e-other", serverId = other, created = day(9)))
        database.downloadDao().insert(episodeDownload("e-part", state = 0, created = day(8)))

        assertEquals(listOf("e-new", "e-mid", "e-old"), episodeTitles(items(car.getNewestPodcastEpisodes(15))))
        assertNoRequestWasSent()
    }

    @Test
    fun offlinePodcastIsCutToTheCount() {
        saveEpisodes()

        assertEquals(listOf("e-new", "e-mid"), episodeTitles(items(car.getNewestPodcastEpisodes(2))))
        assertNoRequestWasSent()
    }

    @Test
    fun offlinePodcastWithNothingDownloadedIsAnEmptySuccessfulList() {
        assertTrue(items(car.getNewestPodcastEpisodes(15)).isEmpty())
        assertNoRequestWasSent()
    }

    @Test
    fun onlinePodcastIsTheServersListUnchanged() {
        offline = false
        saveEpisodes()
        enqueueJson(episodeJson("sv1", "sv2"))

        assertEquals(listOf("sv1", "sv2"), episodeTitles(items(car.getNewestPodcastEpisodes(15))))
    }

    @Test
    fun onlinePodcastAnExceptionListsTheDownloadedEpisodes() {
        offline = false
        saveEpisodes()
        repeat(4) { mock.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build()) }

        assertEquals(listOf("e-new", "e-mid", "e-old"), episodeTitles(items(car.getNewestPodcastEpisodes(15))))
    }

    @Test
    fun onlinePodcastAnHttp500ListsTheDownloadedEpisodes() {
        offline = false
        saveEpisodes()
        mock.enqueue(MockResponse.Builder().code(500).body("boom").build())

        assertEquals(listOf("e-new", "e-mid", "e-old"), episodeTitles(items(car.getNewestPodcastEpisodes(15))))
    }

    @Test
    fun onlinePodcastAFailedSubsonicStatusListsTheDownloadedEpisodes() {
        offline = false
        saveEpisodes()
        enqueueJson("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"boom"}}}""")

        assertEquals(listOf("e-new", "e-mid", "e-old"), episodeTitles(items(car.getNewestPodcastEpisodes(15))))
    }

    @Test
    fun onlinePodcastAFailedAnswerWithNothingDownloadedIsTheErrorNotAnEmptyList() {
        offline = false
        mock.enqueue(MockResponse.Builder().code(500).body("boom").build())

        assertTrue(result(car.getNewestPodcastEpisodes(15)).resultCode != LibraryResult.RESULT_SUCCESS)
    }

    @Test
    fun podcastANotSupportedAnswerIsTheEmptyNodeThenIsNotAskedAgain() {
        offline = false
        saveEpisodes()
        val withCapabilities = AutomotiveRepository(
            Capabilities(ServerProfileStore(FakeSharedPreferences()), { active }, { 1_700_000_000_000L }),
            RoomCarSavedLibrary(database = { database }, activeServer = { server }, folderIdFor = { null }),
        ) { offline }
        mock.enqueue(MockResponse.Builder().code(501).addHeader("Content-Type", "text/plain").body("Not Implemented").build())

        assertTrue(items(withCapabilities.getNewestPodcastEpisodes(15)).isEmpty())
        val asked = mock.requestCount
        assertEquals(1, asked)

        assertTrue(items(withCapabilities.getNewestPodcastEpisodes(15)).isEmpty())
        assertEquals("a server that does not support podcasts is not asked again", asked, mock.requestCount)
    }

    @Test
    fun podcastRefusedCredentialsAreTheSignInErrorWhetherOrNotEpisodesAreDownloaded() {
        offline = false
        enqueueJson(refusedCredentials)
        assertEquals(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, result(car.getNewestPodcastEpisodes(15)).resultCode)

        saveEpisodes()
        enqueueJson(refusedCredentials)
        assertEquals(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, result(car.getNewestPodcastEpisodes(15)).resultCode)
    }

    // ---- folder rows: which rows are songs of the library ----

    @Test
    fun folderDirectoryRowsAreSongsOnlyForTheFilesAndKeepTheirIdsAndFlags() {
        offline = false
        enqueueJson(
            """{"subsonic-response":{"status":"ok","version":"1.16.1","directory":{"id":"d1","name":"Dir","child":[""" +
                """{"id":"sub1","title":"Sub","isDir":true},""" +
                """{"id":"f1","title":"Song","isDir":false,"type":"music"},""" +
                """{"id":"f2","title":"Clip","isDir":false,"isVideo":true},""" +
                """{"id":"f3","title":"Episode","isDir":false,"type":"podcast"}]}}}"""
        )

        val rows = items(car.getDirectories(ConstantsAA.DIRECTORY_ID, "d1"))

        val dir = rows[0]
        assertEquals(ConstantsAA.DIRECTORY_ID + "sub1", dir.mediaId)
        assertEquals(true, dir.mediaMetadata.isBrowsable)
        assertEquals(null, dir.mediaMetadata.extras)
        assertTrue(!AutomotiveRepository.isSongRow(dir))

        val song = rows[1]
        assertEquals("f1", song.mediaId)
        assertEquals(true, song.mediaMetadata.isPlayable)
        assertEquals("f1", song.mediaMetadata.extras!!.getString("id"))
        assertEquals("music", song.mediaMetadata.extras!!.getString("type"))
        assertTrue("no parent: a tap builds its queue as before", !song.mediaMetadata.extras!!.containsKey("parent_id"))
        assertTrue(AutomotiveRepository.isSongRow(song))

        assertTrue("a video is not a music row", !AutomotiveRepository.isSongRow(rows[2]))
        assertEquals("video", rows[2].mediaMetadata.extras!!.getString("type"))
        assertTrue("a podcast is not a music row", !AutomotiveRepository.isSongRow(rows[3]))
        assertEquals("podcast", rows[3].mediaMetadata.extras!!.getString("type"))
    }

    @Test
    fun folderIndexRowsMarkTheSongsAndLeaveTheArtistRowsWithoutExtras() {
        offline = false
        enqueueJson(
            """{"subsonic-response":{"status":"ok","version":"1.16.1","indexes":{"index":[{"name":"A","artist":[""" +
                """{"id":"ar1","name":"Ada"}]}],"child":[{"id":"f1","title":"Loose song","isDir":false}]}}}"""
        )

        val rows = items(car.getIndexes(ConstantsAA.INDEX_ID, "m1"))

        val artist = rows.single { it.mediaId == ConstantsAA.INDEX_ID + "ar1" }
        assertEquals(null, artist.mediaMetadata.extras)
        assertTrue(!AutomotiveRepository.isSongRow(artist))
        val song = rows.single { it.mediaId == "f1" }
        assertEquals("f1", song.mediaMetadata.extras!!.getString("id"))
        assertEquals("music", song.mediaMetadata.extras!!.getString("type"))
        assertTrue(!song.mediaMetadata.extras!!.containsKey("parent_id"))
        assertTrue(AutomotiveRepository.isSongRow(song))
    }
}
