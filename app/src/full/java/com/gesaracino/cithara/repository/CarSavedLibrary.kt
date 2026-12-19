package com.gesaracino.cithara.repository

import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.core.search.SavedSearch
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.album.AlbumCatalogueSynchronizer
import com.gesaracino.cithara.library.album.AlbumListSynchronizer
import com.gesaracino.cithara.library.album.toAlbumID3
import com.gesaracino.cithara.library.album.toChild
import com.gesaracino.cithara.library.artist.ArtistIndexSynchronizer
import com.gesaracino.cithara.library.artist.ArtistLibraryRepository
import com.gesaracino.cithara.library.artist.toArtistID3
import com.gesaracino.cithara.library.playlist.PlaylistDetailStore
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncScopes
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * What the phone has saved of one server's library, for the car when the server cannot be asked
 * (OUX-3.05). Every read is scoped to the server it is given, so another server's rows never show (radio: see [radioStations]).
 * Every call reads Room and blocks: call it off the main thread. A list is empty when nothing is
 * saved; it is never an error. The lists are whole, in the order the phone shows them: the caller
 * cuts them to what the car takes.
 */
interface CarSavedLibrary {
    /** The active server, or null when there is none. */
    fun activeServerId(): String?

    /** The album catalogue of the active music folder, in the order it was saved (by name). */
    fun albums(serverId: String): List<AlbumID3>

    /** The artist index of the active music folder. */
    fun artists(serverId: String): List<ArtistID3>

    fun playlists(serverId: String): List<Playlist>

    fun starredAlbums(serverId: String): List<AlbumID3>

    fun starredArtists(serverId: String): List<ArtistID3>

    fun starredSongs(serverId: String): List<Child>

    /** The albums of an artist, when the artist page saved them; empty otherwise (never a part of them). */
    fun artistAlbums(serverId: String, artistId: String): List<AlbumID3>

    /**
     * The tracks of an album: the saved tracks when the album was fetched completely, otherwise the
     * completed downloads of it. Empty when there is neither.
     */
    fun albumTracks(serverId: String, albumId: String): List<Child>

    fun playlistSongs(serverId: String, playlistId: String): List<Child>

    /** The completed downloads whose title, album or artist contains [query], at most [limit]. */
    fun downloadedMatches(serverId: String, query: String, limit: Int): List<Child>

    /** The ids, among [songIds], whose download is complete. */
    fun downloadedIds(serverId: String, songIds: List<String>): Set<String>

    /**
     * The saved Home album list of [type] ("recent", "frequent" or "newest") of the active music folder,
     * in the order it was saved.
     */
    fun albumList(serverId: String, type: String): List<AlbumID3>

    /** The genres of the server, in the order they were saved; the caller sorts them. */
    fun genres(serverId: String): List<Genre>

    /** The completed downloads of [genre] (exact name, ignoring case); podcast episodes are not among them. */
    fun genreSongs(serverId: String, genre: String): List<Child>

    /** The completed podcast episode downloads of the server, newest first. */
    fun podcastEpisodes(serverId: String): List<Download>

    /**
     * The stations the phone saved for the server and the ones stored on the phone, by name, with the changes
     * still waiting to be sent applied. As the phone's read: the phone's own stations and, while the server has
     * none saved, the rows saved before servers were told apart; with no server, "" (the phone's own).
     */
    fun radioStations(serverId: String): List<InternetRadioStation>
}

/** The saved library as Room holds it: the library DAOs, read through [LibraryGraph]'s database. */
@UnstableApi
class RoomCarSavedLibrary(
    private val database: () -> AppDatabase = { LibraryGraph.database },
    private val activeServer: () -> String? = { ActiveServer.current() },
    private val folderIdFor: (String) -> String? = { Preferences.getActiveMusicFolderId(it) },
    private val savedStations: (String) -> List<InternetRadioStation> = { RadioRepository().savedStations(it) },
) : CarSavedLibrary {

    override fun activeServerId(): String? = activeServer()

    private fun scope(serverId: String): String = SyncScopes.folder(folderIdFor(serverId))

    override fun albums(serverId: String): List<AlbumID3> = runBlocking {
        database().libraryAlbumDao()
            .observeList(serverId, AlbumCatalogueSynchronizer.listKey(scope(serverId))).first()
            .map { it.toAlbumID3(includeExtras = false) }
    }

    override fun artists(serverId: String): List<ArtistID3> = runBlocking {
        database().libraryArtistDao()
            .observeList(serverId, ArtistIndexSynchronizer.listKey(scope(serverId))).first()
            .map { it.toArtistID3() }
    }

    override fun playlists(serverId: String): List<Playlist> = runBlocking {
        database().playlistCatalogueDao().getAll(serverId)
            .sortedBy { it.name.orEmpty().lowercase() }
    }

    override fun starredAlbums(serverId: String): List<AlbumID3> = runBlocking {
        database().libraryAlbumDao().observeStarred(serverId).first().map { it.toAlbumID3(includeExtras = false) }
    }

    override fun starredArtists(serverId: String): List<ArtistID3> = runBlocking {
        database().libraryArtistDao().observeStarred(serverId).first().map { it.toArtistID3() }
    }

    override fun starredSongs(serverId: String): List<Child> = runBlocking {
        database().librarySongDao().observeStarred(serverId).first().map { it.song.toChild(it.rating) }
    }

    override fun artistAlbums(serverId: String, artistId: String): List<AlbumID3> = runBlocking {
        database().libraryAlbumDao()
            .observeList(serverId, ArtistLibraryRepository.albumsListKey(artistId)).first()
            .map { it.toAlbumID3(includeExtras = false) }
    }

    override fun albumTracks(serverId: String, albumId: String): List<Child> = runBlocking {
        val db = database()
        // Track rows can exist without the album fetch (songs saved because they are starred): only a
        // successful album fetch makes them the album.
        val complete = db.librarySyncStateDao()
            .get(serverId, SyncResource.ALBUM_DETAIL.name, albumId)?.lastSuccessAt != null
        val tracks = if (complete) {
            db.librarySongDao().observeAlbumTracks(serverId, albumId).first().map { it.song.toChild(it.rating) }
        } else {
            emptyList()
        }
        tracks.ifEmpty { db.downloadDao().getCompletedByAlbumSync(serverId, albumId) }
    }

    override fun playlistSongs(serverId: String, playlistId: String): List<Child> {
        val db = database()
        PlaylistDetailStore.readProjection(db, serverId, playlistId)?.let { return it }
        PlaylistDetailStore.readSnapshot(db, serverId, playlistId)?.let { return it }
        return db.playlistSongDao().getSongsForPlaylistSync(serverId, playlistId).map { row ->
            Child(row.id).apply {
                title = row.title
                artist = row.artist
                album = row.album
                track = row.track
                coverArtId = row.coverArtId
                duration = row.duration
                albumId = row.albumId
                artistId = row.artistId
            }
        }
    }

    override fun downloadedMatches(serverId: String, query: String, limit: Int): List<Child> =
        database().downloadDao().searchCompletedSync(serverId, SavedSearch.likePattern(query), limit)

    override fun downloadedIds(serverId: String, songIds: List<String>): Set<String> {
        val dao = database().downloadDao()
        val found = HashSet<String>()
        // SQLite before 3.32 (Android 10 and lower) refuses more than 999 bound arguments.
        for (from in songIds.indices step 500) {
            dao.getByIds(serverId, songIds.subList(from, minOf(from + 500, songIds.size)))
                .filter { it.downloadState == COMPLETED }
                .mapTo(found) { it.id }
        }
        return found
    }

    override fun albumList(serverId: String, type: String): List<AlbumID3> = runBlocking {
        database().libraryAlbumDao()
            .observeList(serverId, AlbumListSynchronizer.listKey(type, scope(serverId))).first()
            .map { it.toAlbumID3(includeExtras = false) }
    }

    override fun genres(serverId: String): List<Genre> = runBlocking {
        database().libraryGenreDao().getAll(serverId).map { Genre(it.value, it.songCount, it.albumCount) }
    }

    override fun genreSongs(serverId: String, genre: String): List<Child> =
        database().downloadDao().getCompletedByGenreSync(serverId, genre)

    override fun podcastEpisodes(serverId: String): List<Download> =
        database().downloadDao().getCompletedEpisodesSync(serverId)

    override fun radioStations(serverId: String): List<InternetRadioStation> = savedStations(serverId)

    private companion object {
        const val COMPLETED = 1
    }
}
