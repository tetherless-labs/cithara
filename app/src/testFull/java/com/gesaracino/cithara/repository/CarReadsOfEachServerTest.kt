package com.gesaracino.cithara.repository

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.library.entity.LibraryAlbumListEntryEntity
import com.gesaracino.cithara.database.library.entity.LibraryArtistEntity
import com.gesaracino.cithara.database.library.entity.LibraryArtistListEntryEntity
import com.gesaracino.cithara.database.library.entity.LibraryGenreEntity
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import com.gesaracino.cithara.library.album.AlbumCatalogueSynchronizer
import com.gesaracino.cithara.library.album.AlbumListSynchronizer
import com.gesaracino.cithara.library.album.toEntity
import com.gesaracino.cithara.library.album.toSongEntity
import com.gesaracino.cithara.library.artist.ArtistIndexSynchronizer
import com.gesaracino.cithara.library.artist.ArtistLibraryRepository
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.model.PlaylistSong
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Date

/**
 * BS-004-005 for the car: every read of the saved library that answers the car without the server,
 * with two servers that have saved content under the same identifiers and a third with nothing
 * saved. Each read returns the content of the server it is asked for, never the other's, and
 * nothing for the third. Every saved value says which server it came from ("A" or "B").
 */
@RunWith(AndroidJUnit4::class)
class CarReadsOfEachServerTest {
    private lateinit var db: AppDatabase
    private var databaseBefore: AppDatabase? = null
    private val car by lazy { RoomCarSavedLibrary(database = { db }, activeServer = { "srv-a" }, folderIdFor = { null }) }

    @Before
    fun setUp() {
        db = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        // The radio read goes through the phone's repository, which reads the app's database.
        databaseBefore = instance.get(null) as AppDatabase?
        instance.set(null, db)
        save("srv-a", "A")
        save("srv-b", "B")
    }

    @After
    fun tearDown() {
        instance.set(null, databaseBefore)
        db.close()
    }

    private val instance get() = AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }

    @Test
    fun albumLists() {
        own("albums", "album") { car.albums(it).map { album -> album.name } }
        own("newest albums", "album") { car.albumList(it, "newest").map { album -> album.name } }
        own("starred albums", "album") { car.starredAlbums(it).map { album -> album.name } }
        own("albums of an artist", "album") { car.artistAlbums(it, "ar-1").map { album -> album.name } }
    }

    @Test
    fun artistsGenresAndPlaylists() {
        own("artists", "artist") { car.artists(it).map { artist -> artist.name } }
        own("starred artists", "artist") { car.starredArtists(it).map { artist -> artist.name } }
        own("genres", "genre") { car.genres(it).map { genre -> genre.genre } }
        own("playlists", "playlist") { car.playlists(it).map { playlist -> playlist.name } }
        own("playlist songs", "entry") { car.playlistSongs(it, "pl-1").map { song -> song.title } }
    }

    @Test
    fun songs() {
        own("starred songs", "song") { car.starredSongs(it).map { song -> song.title } }
        own("tracks of a saved album", "song") { car.albumTracks(it, "al-1").map { song -> song.title } }
        own("tracks of an album that is only downloaded", "download") { car.albumTracks(it, "al-2").map { song -> song.title } }
        own("downloads found", "download") { car.downloadedMatches(it, "download", 10).map { song -> song.title } }
        own("downloads of a genre", "download") { car.genreSongs(it, "Rock").map { song -> song.title } }
        own("downloaded episodes", "episode") { car.podcastEpisodes(it).map { episode -> episode.title } }
    }

    /** Server A has a second download; server B has not, and the shared identifier is complete on both. */
    @Test
    fun whichSongsAreDownloaded() {
        val asked = listOf("so-2", "only-a")
        assertEquals("server A", setOf("so-2", "only-a"), car.downloadedIds("srv-a", asked))
        assertEquals("server B", setOf("so-2"), car.downloadedIds("srv-b", asked))
        assertEquals("the server with nothing saved", emptySet<String>(), car.downloadedIds("srv-c", asked))
    }

    @Test
    fun radioStations() {
        own("stations", "station") { car.radioStations(it).map { station -> station.name } }
    }

    private fun own(what: String, kind: String, read: (String) -> List<String?>) {
        assertEquals("$what of server A", listOf("A $kind"), read("srv-a"))
        assertEquals("$what of server B", listOf("B $kind"), read("srv-b"))
        assertEquals("$what of the server with nothing saved", emptyList<String>(), read("srv-c"))
    }

    private fun save(server: String, mark: String) = runBlocking {
        val star = Date(1L)
        val album = AlbumID3(id = "al-1", name = "$mark album", artistId = "ar-1", starred = star)
        db.libraryAlbumDao().upsertPage(
            listOf(album.toEntity(server, 1L)),
            listOf(
                AlbumCatalogueSynchronizer.listKey("all"),
                AlbumListSynchronizer.listKey("newest", "all"),
                ArtistLibraryRepository.albumsListKey("ar-1"),
            ).map { LibraryAlbumListEntryEntity(server, it, "al-1", 0, 1L) },
        )
        db.libraryArtistDao().upsertPage(
            listOf(LibraryArtistEntity(server, "ar-1", "$mark artist", null, 1, star.time, 1L)),
            listOf(LibraryArtistListEntryEntity(server, ArtistIndexSynchronizer.listKey("all"), "ar-1", 0, 1L)),
        )
        val song = Child("so-1").apply {
            title = "$mark song"
            albumId = "al-1"
            starred = star
        }
        db.librarySongDao().upsertSongs(listOf(song.toSongEntity(server, null, 1L)))
        db.librarySyncStateDao().upsert(LibrarySyncStateEntity(server, SyncResource.ALBUM_DETAIL.name, "al-1", 1L, 1L, 1L, null, 1L, null))
        db.libraryGenreDao().insertAll(listOf(LibraryGenreEntity(server, "$mark genre", 1, 1, 0)))
        db.playlistCatalogueDao().upsertAllFor(server, listOf(Playlist("pl-1", "$mark playlist")))
        db.playlistSongDao().insertAllFor(
            server,
            listOf(PlaylistSong("pl-1", "so-1", "$mark entry", null, null, null, null, null, null, null)),
        )

        fun download(id: String, title: String, type: String) = Download(
            Child(id).apply {
                this.title = title
                albumId = "al-2"
                genre = "Rock"
                this.type = type
            },
            server,
        ).apply { downloadState = 1 }
        db.downloadDao().insert(download("so-2", "$mark download", "music"))
        db.downloadDao().insert(download("ep-1", "$mark episode", "podcast"))
        if (mark == "A") db.downloadDao().insert(download("only-a", "Not matched by the other reads", "music").apply {
            albumId = "al-3"
            genre = "Pop"
        })

        db.internetRadioStationDao().insert(InternetRadioStationCache("st-1", "$mark station", serverId = server))
    }
}
