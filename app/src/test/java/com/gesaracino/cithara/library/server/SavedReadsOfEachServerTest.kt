package com.gesaracino.cithara.library.server

import android.os.Looper
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.library.entity.LibraryAlbumExtrasEntity
import com.gesaracino.cithara.database.library.entity.LibraryAlbumListEntryEntity
import com.gesaracino.cithara.database.library.entity.LibraryArtistEntity
import com.gesaracino.cithara.database.library.entity.LibraryArtistListEntryEntity
import com.gesaracino.cithara.database.library.entity.LibraryGenreEntity
import com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.album.toEntity
import com.gesaracino.cithara.library.album.toSongEntity
import com.gesaracino.cithara.model.Chronology
import com.gesaracino.cithara.model.ChronologyPlay
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.model.LyricsCache
import com.gesaracino.cithara.model.PendingPlay
import com.gesaracino.cithara.model.PlaylistSong
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * BS-004-005: every read of saved data that a screen uses, with two servers that have saved
 * content under the same identifiers and a third server with nothing saved. Each read returns the
 * content of the server it is asked for, never the content of another, and nothing for the third.
 *
 * Every saved value says which server it came from ("A" or "B"), so a read that lost its server
 * filter fails for one of the two whatever row SQLite returns first. The follow of a switch by a
 * screen that stays open is tested by [ServerSwitchOnOpenScreensTest].
 */
@RunWith(AndroidJUnit4::class)
class SavedReadsOfEachServerTest {
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        db = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        save("srv-a", "A", year = 1990)
        save("srv-b", "B", year = 2000)
    }

    @After
    fun tearDown() {
        db.close()
    }

    /** The albums screen, the Home album rows and the decades of "flashback". */
    @Test
    fun albumCatalogueAlbumListsAndDecades() {
        val dao = db.libraryAlbumDao()
        ownRows("catalogue", "album") { server -> dao.observeList(server, "catalogue|all").first().map { it.name } }
        ownRows("newest albums", "album") { server -> dao.observeList(server, "newest").first().map { it.name } }
        own("years of the catalogue", { listOf(if (it == "A") 1990 else 2000) }, listOf<Int?>(null)) { server ->
            listOf(dao.observeYearRange(server, "catalogue|all", 1, 9999).first().minYear)
        }
    }

    @Test
    fun albumPage() {
        val albums = db.libraryAlbumDao()
        val songs = db.librarySongDao()
        ownRows("album, observed", "album") { listOfNotNull(albums.observeAlbum(it, "al-1").first()?.name) }
        ownRows("album, read", "album") { listOfNotNull(albums.getAlbum(it, "al-1")?.name) }
        ownRows("tracks", "song") { server -> songs.observeAlbumTracks(server, "al-1").first().map { it.song.title } }
        own("track ids", { listOf("so-1") }, emptyList<String>()) { songs.getAlbumTrackIds(it, "al-1") }
        ownRows("album notes", "notes") { listOfNotNull(db.libraryAlbumExtrasDao().get(it, "al-1")?.infoJson) }
    }

    @Test
    fun artistScreenAndArtistPage() {
        val artists = db.libraryArtistDao()
        ownRows("artist index", "artist") { server -> artists.observeList(server, "artist_index|all").first().map { it.name } }
        ownRows("artist, observed", "artist") { listOfNotNull(artists.observeArtist(it, "ar-1").first()?.name) }
        ownRows("artist, read", "artist") { listOfNotNull(artists.getArtist(it, "ar-1")?.name) }
        ownRows("albums of the artist", "album") { server -> db.libraryAlbumDao().getAlbumsOfArtist(server, "ar-1").map { it.name } }
        ownRows("biography", "biography") { listOfNotNull(db.libraryArtistExtrasDao().get(it, "ar-1")?.infoJson) }
    }

    @Test
    fun starredAlbumsArtistsAndSongsAndTheStarsOfASongList() {
        ownRows("starred albums", "album") { server -> db.libraryAlbumDao().observeStarred(server).first().map { it.name } }
        ownRows("starred artists", "artist") { server -> db.libraryArtistDao().observeStarred(server).first().map { it.name } }
        ownRows("starred songs", "song") { server -> db.librarySongDao().observeStarred(server).first().map { it.song.title } }
        own("stars of a song list", { listOf(if (it == "A") 1L else 2L) }, emptyList<Long?>()) { server ->
            db.librarySongDao().observeFavorites(server, listOf("so-1")).first().map { it.starred }
        }
        own("likes waiting to be sent", { listOf("so-1=${it == "A"}") }, emptyList<String>()) { server ->
            db.librarySongDao().observePendingFavorites(server).first().map { "${it.id}=${it.starred}" }
        }
    }

    @Test
    fun genreList() {
        ownRows("genres, observed", "genre") { server -> db.libraryGenreDao().observe(server).first().map { it.value } }
        ownRows("genres, read", "genre") { server -> db.libraryGenreDao().getAll(server).map { it.value } }
    }

    @Test
    fun savedSearchAndALinkToASong() {
        ownRows("albums found", "album") { server -> db.libraryAlbumDao().searchByName(server, "%", 10).map { it.name } }
        ownRows("artists found", "artist") { server -> db.libraryArtistDao().searchByName(server, "%", 10).map { it.name } }
        ownRows("downloads found", "download") { server -> db.downloadDao().searchCompletedSync(server, "%download%", 10).map { it.title } }
        ownRows("song, observed", "song") { listOfNotNull(db.librarySongDao().observeSong(it, "so-1").first()?.title) }
        ownRows("song, read", "song") { listOfNotNull(db.librarySongDao().getSong(it, "so-1")?.title) }
    }

    @Test
    fun downloadsScreenAndSavedCopies() {
        val dao = db.downloadDao()
        ownRows("downloads", "download") { server -> value(dao.getAll(server)).map { it.title }.filter { it != "${markOf(server)} episode" } }
        ownRows("waiting downloads", "waiting") { server -> value(dao.observeWaiting(server)).map { it.title } }
        own("all completed rows", { listOf("$it download", "$it episode") }, emptyList<String?>()) { server ->
            dao.getAllSync(server).map { it.title }.sortedBy { it }
        }
        ownRows("one download", "download") { listOfNotNull(dao.getOne(it, "so-1")?.title) }
        ownRows("downloads by id", "download") { server -> dao.getByIds(server, listOf("so-1")).map { it.title } }
        ownRows("downloads of an album", "download") { server -> dao.getCompletedByAlbumSync(server, "al-1").map { it.title } }
        ownRows("downloads of a genre", "download") { server -> dao.getCompletedByGenreSync(server, "Rock").map { it.title } }
        ownRows("downloads of a decade", "download") { server -> dao.getCompletedByYearRangeSync(server, 1980, 2009).map { it.title } }
        ownRows("downloaded episodes", "episode") { server -> dao.getCompletedEpisodesSync(server).map { it.title } }
        own("number of downloads", { 2 }, 0) { dao.countDownloaded(it) }
    }

    @Test
    fun savedQueueOfThePlayer() {
        val dao = db.queueDao()
        ownRows("queue, observed", "queued") { server -> value(dao.getAll(server)).map { it.title } }
        ownRows("queue, read", "queued") { server -> dao.getAllSimple(server).map { it.title } }
        ownRows("last played", "queued") { listOfNotNull(dao.getLastPlayed(it)?.title) }
        own("queue length", { 1 }, 0) { dao.count(it) }
    }

    @Test
    fun recentlyPlayedAndTopSongs() {
        val dao = db.chronologyDao()
        ownRows("recently played", "heard") { server -> value(dao.getLastPlayed(server, 10)).map { it.title } }
        ownRows("recently played, read", "heard") { server -> dao.getLastPlayedSync(server, 10).map { it.title } }
        ownRows("top songs", "heard") { server -> value(dao.getTopSince(server, 0L)).map { it.title } }
    }

    @Test
    fun playlistListAndPlaylistPage() {
        val dao = db.playlistDao()
        ownRows("playlists", "playlist") { server -> value(dao.getAll(server)).map { it.name } }
        ownRows("playlists, read", "playlist") { server -> dao.getAllSync(server).map { it.name } }
        ownRows("playlist catalogue, observed", "playlist") { server -> db.playlistCatalogueDao().observe(server).first().map { it.name } }
        ownRows("playlist catalogue, read", "playlist") { server -> db.playlistCatalogueDao().getAll(server).map { it.name } }
        ownRows("sorted playlists", "playlist") { server -> value(dao.getSortedPlaylists(server, "ORDER_BY_NAME")).map { it.name } }
        ownRows("playlist preview", "playlist") { server -> value(dao.getSortedPlaylistsPreview(server, "ORDER_BY_NAME", 5)).map { it.name } }
        ownRows("playlist name", "playlist") { listOfNotNull(dao.getPlaylistName(it, "pl-1")) }
        ownRows("playlist cover", "cover") { listOfNotNull(dao.getPlaylistCoverArtId(it, "pl-1")) }
        own("playlist public", { it == "A" }, null as Boolean?) { dao.isPlaylistPublic(it, "pl-1") }
        ownRows("playlist songs, observed", "entry") { server -> value(db.playlistSongDao().getSongsForPlaylist(server, "pl-1")).map { it.title } }
        ownRows("playlist songs, read", "entry") { server -> db.playlistSongDao().getSongsForPlaylistSync(server, "pl-1").map { it.title } }
    }

    /** Server A pinned and keeps offline its playlist; server B, with the same playlist id, did neither. */
    @Test
    fun pinnedAndSyncedPlaylists() {
        own("pinned ids", { if (it == "A") listOf("pl-1") else emptyList() }, emptyList<String>()) { server ->
            value(db.pinnedPlaylistDao().getAllPinnedIds(server)).map { it.playlistId }
        }
        own("is pinned", { it == "A" }, false) { db.pinnedPlaylistDao().isPinned(it, "pl-1") }
        own("kept offline", { it == "A" }, false) { value(db.syncedPlaylistDao().isSynced("pl-1", it)) }
        own("playlists kept offline", { if (it == "A") listOf("A playlist") else emptyList() }, emptyList<String?>()) { server ->
            db.syncedPlaylistDao().getAllSynced(server).map { it.name }
        }
    }

    /** The Discovery pick and the saved songs of a playlist page. */
    @Test
    fun savedSongLists() {
        val dao = db.librarySavedSongListDao()
        ownRows("saved list, observed", "picked") { listOfNotNull(dao.observe(it, "pick").first()?.songsJson) }
        ownRows("saved list, read", "picked") { listOfNotNull(dao.get(it, "pick")?.songsJson) }
        ownRows("saved list, read at once", "picked") { listOfNotNull(dao.getSync(it, "pick")?.songsJson) }
        ownRows("playlist pages, observed", "projected") { server -> dao.playlistProjections(server).first().map { it.songsJson } }
        ownRows("playlist pages, read", "projected") { server -> dao.getPlaylistProjections(server).map { it.songsJson } }
    }

    @Test
    fun radioStationsAndLyrics() {
        ownRows("stations", "station") { server -> db.internetRadioStationDao().getAll(server).map { it.name } }
        ownRows("one station", "station") { listOfNotNull(db.internetRadioStationDao().getById(it, "st-1")?.name) }
        ownRows("lyrics, read", "words") { listOfNotNull(db.lyricsDao().getOne(it, "so-1")?.lyrics) }
        ownRows("lyrics, observed", "words") { listOfNotNull(valueOrNull(db.lyricsDao().observeOne(it, "so-1"))?.lyrics) }
    }

    /** When the offline banner and its details say the saved data were loaded. */
    @Test
    fun ageOfTheSavedData() {
        val dao = db.librarySyncStateDao()
        own("newest load", { if (it == "A") 10L else 20L }, null as Long?) { dao.newestSuccessAt(it) }
        own("catalogue load, read", { if (it == "A") 10L else 20L }, null as Long?) { dao.get(it, "ALBUM_CATALOGUE", "all")?.lastSuccessAt }
        own("catalogue load, observed", { if (it == "A") 10L else 20L }, null as Long?) {
            dao.observe(it, "ALBUM_CATALOGUE", "all").first()?.lastSuccessAt
        }
    }

    @Test
    fun changesWaitingToBeSent() {
        val dao = db.pendingChangesDao()
        ownRows("waiting changes", "change") { server -> dao.observeOutbox(server).first().map { it.payload } }
        own("waiting likes", { listOf(if (it == "A") 1L else 2L) }, emptyList<Long>()) { server ->
            dao.observeFavorites(server).first().map { it.timestamp }
        }
        own("waiting plays", { if (it == "A") listOf(100L) else listOf(200L, 201L) }, emptyList<Long>()) { server ->
            dao.observePlays(server).first().map { it.playedAt }
        }
        // One change, one like and one play each; server B has one play more.
        own("number of waiting changes", { if (it == "A") 3 else 4 }, 0) { dao.observeCount(it).first() }
    }

    // ---- the check ----

    private fun markOf(server: String) = if (server == "srv-a") "A" else "B"

    /** [read] gives the value of the server's own mark for A and B, and [nothing] for the server that saved nothing. */
    private fun <T> own(what: String, expected: (String) -> T, nothing: T, read: suspend (String) -> T) = runBlocking {
        assertEquals("$what of server A", expected("A"), read("srv-a"))
        assertEquals("$what of server B", expected("B"), read("srv-b"))
        assertEquals("$what of the server with nothing saved", nothing, read("srv-c"))
    }

    /** [own] for a read of rows whose only value is "<mark> <kind>". */
    private fun ownRows(what: String, kind: String, read: suspend (String) -> List<String?>) =
        own(what, { listOf<String?>("$it $kind") }, emptyList(), read)

    private fun <T> value(data: LiveData<T>): T = checkNotNull(valueOrNull(data)) { "the read gave no value" }

    /** The first value Room posts to [data]; Room reads on its own thread. */
    private fun <T> valueOrNull(data: LiveData<T>): T? {
        var posted = false
        var result: T? = null
        val observer = Observer<T> {
            result = it
            posted = true
        }
        data.observeForever(observer)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!posted) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < deadline) { "no value was posted" }
            Thread.sleep(2)
        }
        data.removeObserver(observer)
        return result
    }

    // ---- what one server saved ----

    private fun save(server: String, mark: String, year: Int) = runBlocking {
        val first = mark == "A"
        val star = Date(if (first) 1L else 2L)

        val album = AlbumID3(id = "al-1", name = "$mark album", artistId = "ar-1", year = year, starred = star)
        db.libraryAlbumDao().upsertPage(
            listOf(album.toEntity(server, 1L)),
            listOf("catalogue|all", "newest").map { LibraryAlbumListEntryEntity(server, it, "al-1", 0, 1L) },
        )
        db.libraryArtistDao().upsertPage(
            listOf(LibraryArtistEntity(server, "ar-1", "$mark artist", null, 1, star.time, 1L)),
            listOf(LibraryArtistListEntryEntity(server, "artist_index|all", "ar-1", 0, 1L)),
        )
        val song = Child("so-1").apply {
            title = "$mark song"
            albumId = "al-1"
            starred = star
        }
        db.librarySongDao().upsertSongs(listOf(song.toSongEntity(server, null, 1L)))
        db.libraryAlbumExtrasDao().save(LibraryAlbumExtrasEntity(server, "al-1", "$mark notes", 1L))
        db.libraryArtistExtrasDao().saveInfo(server, "ar-1", "$mark biography", 1L)
        db.libraryGenreDao().insertAll(listOf(LibraryGenreEntity(server, "$mark genre", 1, 1, 0)))
        db.librarySavedSongListDao().save(LibrarySavedSongListEntity(server, "pick", "$mark picked", 1L))
        db.librarySavedSongListDao().save(LibrarySavedSongListEntity(server, "playlist-projection|pl-1", "$mark projected", 1L))
        val loaded = if (first) 10L else 20L
        db.librarySyncStateDao().upsert(LibrarySyncStateEntity(server, "ALBUM_CATALOGUE", "all", loaded, loaded, loaded, null, 1L, null))

        fun download(id: String, title: String, state: Int, type: String) = Download(
            Child(id).apply {
                this.title = title
                albumId = "al-1"
                genre = "Rock"
                this.year = year
                this.type = type
            },
            server,
        ).apply { downloadState = state }
        db.downloadDao().insert(download("so-1", "$mark download", 1, "music"))
        db.downloadDao().insert(download("ep-1", "$mark episode", 1, "podcast"))
        db.downloadDao().insert(download("so-2", "$mark waiting", 0, "music"))

        db.queueDao().insert(Queue(Child("so-1").apply { title = "$mark queued" }).apply {
            serverId = server
            trackOrder = 0
            lastPlay = 1L
        })
        db.chronologyDao().insert(Chronology("so-1", 5L, server).apply { title = "$mark heard" })
        db.chronologyDao().insertPlay(ChronologyPlay(0, server, "so-1", 5L))

        db.playlistCatalogueDao().upsertAllFor(server, listOf(Playlist("pl-1", "$mark playlist", 0L, "$mark cover").apply { isUniversal = first }))
        db.playlistSongDao().insertAllFor(
            server,
            listOf(PlaylistSong("pl-1", "so-1", "$mark entry", null, null, null, null, null, null, null)),
        )
        if (first) {
            db.pinnedPlaylistDao().pin(server, "pl-1")
            db.syncedPlaylistDao().add("pl-1", server)
        }

        db.internetRadioStationDao().insert(InternetRadioStationCache("st-1", "$mark station", serverId = server))
        db.lyricsDao().insert(LyricsCache(server, "so-1", lyrics = "$mark words"))

        db.outboxDao().put(OutboxEntry(server, "op-1", "r1", "rating", "rating:so-1", "$mark change", 1L, 0L, 0, "pending"))
        db.favoriteDao().insert(Favorite(if (first) 1L else 2L, "so-1", null, null, first, server))
        db.pendingPlayDao().insert(PendingPlay(serverId = server, songId = "so-1", playedAt = if (first) 100L else 200L))
        if (!first) db.pendingPlayDao().insert(PendingPlay(serverId = server, songId = "so-2", playedAt = 201L))
    }
}
