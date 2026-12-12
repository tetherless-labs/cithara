package com.gesaracino.cithara.library.fakes

import com.gesaracino.cithara.database.library.dao.LibraryMaintenanceDao

/**
 * [LibraryMaintenanceDao] that records calls in order. [onPurge] runs inside [purgeServer], so a
 * test can observe the state of other components at that moment.
 */
class FakeLibraryMaintenanceDao(
    private val onPurge: suspend (String) -> Unit = {},
) : LibraryMaintenanceDao {
    /** Calls in order, e.g. `purgeServer(A)`. */
    val calls = mutableListOf<String>()

    override suspend fun deleteEntries(serverId: String) { calls += "deleteEntries($serverId)" }
    override suspend fun deleteSongs(serverId: String) { calls += "deleteSongs($serverId)" }
    override suspend fun deleteAlbums(serverId: String) { calls += "deleteAlbums($serverId)" }
    override suspend fun deleteArtistEntries(serverId: String) { calls += "deleteArtistEntries($serverId)" }
    override suspend fun deleteArtists(serverId: String) { calls += "deleteArtists($serverId)" }
    override suspend fun deleteArtistExtras(serverId: String) { calls += "deleteArtistExtras($serverId)" }
    override suspend fun deleteAlbumExtras(serverId: String) { calls += "deleteAlbumExtras($serverId)" }
    override suspend fun deleteGenres(serverId: String) { calls += "deleteGenres($serverId)" }
    override suspend fun deleteSavedSongLists(serverId: String) { calls += "deleteSavedSongLists($serverId)" }
    override suspend fun deleteSyncState(serverId: String) { calls += "deleteSyncState($serverId)" }
    override suspend fun deletePlaylistSongs(serverId: String) { calls += "deletePlaylistSongs($serverId)" }
    override suspend fun deletePinnedPlaylists(serverId: String) { calls += "deletePinnedPlaylists($serverId)" }
    override suspend fun deletePlaylists(serverId: String) { calls += "deletePlaylists($serverId)" }
    override suspend fun deleteSyncedPlaylists(serverId: String) { calls += "deleteSyncedPlaylists($serverId)" }
    override suspend fun deleteFavorites(serverId: String) { calls += "deleteFavorites($serverId)" }
    override suspend fun deleteChronology(serverId: String) { calls += "deleteChronology($serverId)" }
    override suspend fun deleteChronologyPlays(serverId: String) { calls += "deleteChronologyPlays($serverId)" }
    override suspend fun deleteRadioStations(serverId: String) { calls += "deleteRadioStations($serverId)" }
    override suspend fun deletePendingPlays(serverId: String) { calls += "deletePendingPlays($serverId)" }

    override suspend fun deleteOutbox(serverId: String) { calls += "deleteOutbox($serverId)" }

    override suspend fun deleteUserItemState(serverId: String) { calls += "deleteUserItemState($serverId)" }

    override suspend fun deleteLyrics(serverId: String) { calls += "deleteLyrics($serverId)" }

    override suspend fun deleteQueue(serverId: String) { calls += "deleteQueue($serverId)" }

    // The real purgeServer is a concrete @Transaction method of the interface, overridden here
    // to record a single call.
    override suspend fun purgeServer(serverId: String) {
        calls += "purgeServer($serverId)"
        onPurge(serverId)
    }

    /** What [cachedServerIds] returns. */
    var cachedIds: List<String> = emptyList()

    override suspend fun cachedServerIds(): List<String> = cachedIds
}
