package com.gesaracino.cithara.library.fakes

import com.gesaracino.cithara.database.library.dao.LibraryAlbumDao
import com.gesaracino.cithara.database.library.dao.YearRange
import com.gesaracino.cithara.database.library.entity.LibraryAlbumEntity
import com.gesaracino.cithara.database.library.entity.LibraryAlbumListEntryEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * In-memory [LibraryAlbumDao] for control-flow tests. It keeps simple state and records the calls
 * that matter. It does not model the `ALBUM_DETAIL` survivor rule of the real `deleteOrphanAlbums`
 * (the instrumented test does).
 *
 * The observable queries behave like Room's: every write bumps a table version, and every
 * observer re-queries and re-emits (a new but equal list) even when nothing changed (F-6).
 * [invalidate] does the same without a write.
 */
class FakeLibraryAlbumDao : LibraryAlbumDao {
    data class Sweep(val serverId: String, val listKey: String, val generation: Long)

    val albums = LinkedHashMap<Pair<String, String>, LibraryAlbumEntity>()
    val entries = LinkedHashMap<Triple<String, String, String>, LibraryAlbumListEntryEntity>()

    /** One element per `upsertPage` call, in order. */
    val pages = mutableListOf<List<LibraryAlbumListEntryEntity>>()
    val sweeps = mutableListOf<Sweep>()
    val orphanSweeps = mutableListOf<String>()

    /** `(serverId, albumId)` of every `deleteAlbumCascade` call. */
    val cascades = mutableListOf<Pair<String, String>>()

    /** Number of write calls of any kind (upserts and deletes). */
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

    override fun observeList(serverId: String, listKey: String): Flow<List<LibraryAlbumEntity>> =
        version.map {
            entries.values
                .filter { it.serverId == serverId && it.listKey == listKey }
                .sortedBy { it.position }
                .mapNotNull { albums[serverId to it.albumId] }
        }

    override fun observeYearRange(serverId: String, listKey: String, fromYear: Int, toYear: Int): Flow<YearRange> =
        version.map {
            val years = entries.values
                .filter { it.serverId == serverId && it.listKey == listKey }
                .mapNotNull { albums[serverId to it.albumId]?.year }
                .filter { it in fromYear..toYear }
            YearRange(years.minOrNull(), years.maxOrNull())
        }

    override fun observeAlbum(serverId: String, albumId: String): Flow<LibraryAlbumEntity?> =
        version.map { albums[serverId to albumId] }

    override suspend fun getAlbum(serverId: String, albumId: String): LibraryAlbumEntity? = albums[serverId to albumId]

    override suspend fun storedStars(serverId: String, ids: List<String>) =
        ids.mapNotNull { id -> albums[serverId to id]?.let { com.gesaracino.cithara.library.starred.StoredStar(id, it.starred) } }

    /** Queued likes are not modelled by this fake. */
    override suspend fun queuedAlbumLikes(serverId: String, ids: List<String>) = emptyList<com.gesaracino.cithara.model.Favorite>()

    override suspend fun searchByName(serverId: String, pattern: String, limit: Int): List<LibraryAlbumEntity> =
        albums.values.filter { it.serverId == serverId && it.name?.contains(pattern.trim('%'), ignoreCase = true) == true }
            .sortedBy { it.name }.take(limit)

    override suspend fun getAlbumsOfArtist(serverId: String, artistId: String): List<LibraryAlbumEntity> =
        albums.values.filter { it.serverId == serverId && it.artistId == artistId }
            .sortedWith(compareByDescending<LibraryAlbumEntity> { it.year }.thenBy { it.name })

    override suspend fun countEntries(serverId: String, listKey: String): Int =
        entries.keys.count { it.first == serverId && it.second == listKey }

    override suspend fun upsertAlbums(albums: List<LibraryAlbumEntity>) {
        albums.forEach { this.albums[it.serverId to it.id] = it }
        written()
    }

    override suspend fun upsertEntries(entries: List<LibraryAlbumListEntryEntity>) {
        entries.forEach { this.entries[Triple(it.serverId, it.listKey, it.albumId)] = it }
        written()
    }

    override suspend fun upsertPage(albums: List<LibraryAlbumEntity>, entries: List<LibraryAlbumListEntryEntity>) {
        pages += entries
        upsertAlbums(albums)
        upsertEntries(entries)
    }

    override suspend fun clearStarred(serverId: String) {
        albums.replaceAll { key, album -> if (key.first == serverId && album.starred != null) album.copy(starred = null) else album }
        written()
    }

    override suspend fun setStarred(serverId: String, id: String, starred: Long?) {
        albums[serverId to id]?.let { albums[serverId to id] = it.copy(starred = starred) }
        written()
    }

    override fun observeStarred(serverId: String): Flow<List<LibraryAlbumEntity>> =
        version.map {
            albums.values
                .filter { it.serverId == serverId && it.starred != null }
                .sortedWith(compareByDescending<LibraryAlbumEntity> { it.starred }.thenBy { it.id })
        }

    override suspend fun deleteEntriesOlderThan(serverId: String, listKey: String, generation: Long): Int {
        sweeps += Sweep(serverId, listKey, generation)
        val doomed = entries.filterValues {
            it.serverId == serverId && it.listKey == listKey && it.syncGeneration < generation
        }.keys
        doomed.forEach { entries.remove(it) }
        written()
        return doomed.size
    }

    override suspend fun deleteOrphanAlbums(serverId: String): Int {
        orphanSweeps += serverId
        val referenced = entries.keys.map { it.first to it.third }.toSet()
        // DV-4: starred rows survive the sweep.
        val doomed = albums.filter { (key, album) -> key.first == serverId && key !in referenced && album.starred == null }.keys.toList()
        doomed.forEach { albums.remove(it) }
        written()
        return doomed.size
    }

    override suspend fun deleteEntriesForAlbum(serverId: String, albumId: String) = unsupported()
    override suspend fun deleteSongsOfAlbum(serverId: String, albumId: String) = unsupported()
    override suspend fun deleteAlbumDetailState(serverId: String, albumId: String) = unsupported()
    override suspend fun deleteAlbum(serverId: String, albumId: String) = unsupported()
    override suspend fun deleteAlbumExtras(serverId: String, albumId: String) = unsupported()

    // The real one is a concrete @Transaction method; the fake drops the album and its list entries
    // (the saved notes are not this fake's table: the cascade is recorded in `cascades`).
    override suspend fun deleteAlbumCascade(serverId: String, albumId: String) {
        cascades += serverId to albumId
        albums.remove(serverId to albumId)
        entries.keys.filter { it.first == serverId && it.third == albumId }.forEach { entries.remove(it) }
        written()
    }

    private fun unsupported(): Nothing = throw UnsupportedOperationException("not used by the tests")
}
