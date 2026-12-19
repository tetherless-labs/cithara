package com.gesaracino.cithara.library.playlist

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.model.PlaylistSong
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist

/** Saves a fresh detail answer atomically without replacing its parent row or local flags. */
@OptIn(markerClass = [UnstableApi::class])
class PlaylistDetailStore(private val db: AppDatabase) {
    fun save(serverId: String, playlist: Playlist, songs: List<Child>) {
        val row = Playlist(playlist.id, playlist.name, playlist.duration, playlist.coverArtId).apply {
            comment = playlist.comment
            owner = playlist.owner
            isUniversal = playlist.isUniversal
            readonly = playlist.readonly
            songCount = playlist.songCount
            created = playlist.created
            changed = playlist.changed
            allowedUsers = playlist.allowedUsers
        }
        val id = row.id
        db.runInTransaction {
            val playlists = db.playlistDao()
            val tracks = db.playlistSongDao()
            playlists.insertIfAbsentFor(serverId, row)
            // A queued visibility change is the person's latest intent: keep it, as queued names and tracks are kept.
            val queuedVisibility = db.outboxDao().pendingPlaylistMetadataSync(serverId, PlaylistMetadataOutbox.key(id))
                .mapNotNull { try { com.gesaracino.cithara.library.album.LibraryJson.gson.fromJson(it.payload, PlaylistMetadataIntent::class.java) } catch (_: RuntimeException) { null } }
                .lastOrNull { it.visibility != null }?.visibility
            playlists.updateDetailSummary(serverId, id, row.songCount, row.duration, queuedVisibility ?: row.isUniversal)
            // The old playlist_song key collapses duplicate song IDs. Preserve the authoritative
            // ordered answer separately so offline editing never mistakes that partial cache for it.
            db.librarySavedSongListDao().saveSync(com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity(
                serverId, snapshotKey(id), com.gesaracino.cithara.library.album.LibraryJson.gson.toJson(songs), System.currentTimeMillis()))
            if (!db.outboxDao().hasPlaylistTracksSync(serverId, PlaylistMetadataOutbox.key(id))) {
                db.librarySavedSongListDao().deleteSync(serverId, projectionKey(id))
            }
            val cached = tracks.getSongsForPlaylistSync(serverId, id)
            if (cached.map { it.id } != songs.map { it.id }) {
                tracks.deleteForPlaylist(serverId, id)
                if (songs.isNotEmpty()) tracks.insertAllFor(serverId, songs.map { PlaylistSong(id, it) })
            }
        }
    }

    companion object {
        @JvmStatic fun snapshotKey(playlistId: String): String = "playlist-detail|$playlistId"
        @JvmStatic fun projectionKey(playlistId: String): String = "playlist-projection|$playlistId"
        /** A marker (no songs) saved when the server answered that a playlist with queued changes no longer exists. */
        @JvmStatic fun missingKey(playlistId: String): String = "playlist-missing|$playlistId"
        @JvmStatic fun readSnapshot(db: AppDatabase, serverId: String, playlistId: String): List<Child>? =
            readKey(db, serverId, snapshotKey(playlistId))
        @JvmStatic fun readProjection(db: AppDatabase, serverId: String, playlistId: String): List<Child>? =
            readKey(db, serverId, projectionKey(playlistId))
        private fun readKey(db: AppDatabase, serverId: String, key: String): List<Child>? {
            val row = db.librarySavedSongListDao().getSync(serverId, key) ?: return null
            return try {
                val type = object : com.google.gson.reflect.TypeToken<List<Child>>() {}.type
                val songs = com.gesaracino.cithara.library.album.LibraryJson.gson.fromJson<List<Child?>>(row.songsJson, type)
                if (songs == null || songs.any { it == null || it.id.isNullOrBlank() }) null else songs.filterNotNull()
            } catch (_: RuntimeException) { null }
        }
    }
}
