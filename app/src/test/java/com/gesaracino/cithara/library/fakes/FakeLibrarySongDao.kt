package com.gesaracino.cithara.library.fakes

import com.gesaracino.cithara.database.library.dao.LibrarySongDao
import com.gesaracino.cithara.database.library.dao.LibrarySongWithRating
import com.gesaracino.cithara.database.library.dao.SavedSongFavorite
import com.gesaracino.cithara.database.library.dao.PendingSongFavorite
import com.gesaracino.cithara.database.library.entity.LibrarySongEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * In-memory [LibrarySongDao]. Like Room, every write bumps a version and every observer
 * re-queries and re-emits, even when nothing changed. [invalidate] does the same without a write.
 */
class FakeLibrarySongDao : LibrarySongDao {
    val songs = LinkedHashMap<Pair<String, String>, LibrarySongEntity>()

    /** `(serverId, albumId)` of every `replaceAlbumTracks` call. */
    val replaced = mutableListOf<Pair<String, String>>()

    /** Number of write calls of any kind. */
    var writeCalls = 0
        private set

    private val version = MutableStateFlow(0)

    /** Simulates a table invalidation without a data change. */
    fun invalidate() {
        version.value++
    }

    private fun written() {
        writeCalls++
        invalidate()
    }

    override fun observeAlbumTracks(serverId: String, albumId: String): Flow<List<LibrarySongWithRating>> =
        version.map {
            songs.values
                .filter { it.serverId == serverId && it.albumId == albumId }
                .sortedWith(compareBy({ it.discNumber }, { it.track }, { it.title }))
                .map { LibrarySongWithRating(it, null) }
        }

    override fun observeSong(serverId: String, id: String): Flow<LibrarySongEntity?> =
        version.map { songs[serverId to id] }

    override suspend fun getSong(serverId: String, id: String): LibrarySongEntity? = songs[serverId to id]

    override fun observeFavorites(serverId: String, ids: List<String>): Flow<List<SavedSongFavorite>> =
        version.map { ids.mapNotNull { id -> songs[serverId to id]?.let { SavedSongFavorite(it.id, it.starred) } } }

    override fun observePendingFavorites(serverId: String): Flow<List<PendingSongFavorite>> = version.map { emptyList() }

    override suspend fun getAlbumTrackIds(serverId: String, albumId: String): List<String> =
        songs.values.filter { it.serverId == serverId && it.albumId == albumId }.map { it.id }

    override suspend fun upsertSongs(songs: List<LibrarySongEntity>) {
        songs.forEach { this.songs[it.serverId to it.id] = it }
        written()
    }

    override suspend fun clearStarred(serverId: String) {
        songs.replaceAll { key, song -> if (key.first == serverId && song.starred != null) song.copy(starred = null) else song }
        written()
    }

    override suspend fun setStarred(serverId: String, id: String, starred: Long?) {
        songs[serverId to id]?.let { songs[serverId to id] = it.copy(starred = starred) }
        written()
    }

    override fun observeStarred(serverId: String): Flow<List<LibrarySongWithRating>> =
        version.map {
            songs.values
                .filter { it.serverId == serverId && it.starred != null }
                .sortedWith(compareByDescending<LibrarySongEntity> { it.starred }.thenBy { it.id })
                .map { LibrarySongWithRating(it, null) }
        }

    override suspend fun deleteSongsOfAlbum(serverId: String, albumId: String) {
        songs.values.filter { it.serverId == serverId && it.albumId == albumId }
            .forEach { songs.remove(it.serverId to it.id) }
        written()
    }

    // The real one is a concrete @Transaction method.
    override suspend fun replaceAlbumTracks(serverId: String, albumId: String, songs: List<LibrarySongEntity>) {
        replaced += serverId to albumId
        deleteSongsOfAlbum(serverId, albumId)
        upsertSongs(songs)
    }
}
