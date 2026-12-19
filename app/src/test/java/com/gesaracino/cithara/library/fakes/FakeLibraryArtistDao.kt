package com.gesaracino.cithara.library.fakes

import com.gesaracino.cithara.database.library.dao.LibraryArtistDao
import com.gesaracino.cithara.database.library.entity.LibraryAlbumListEntryEntity
import com.gesaracino.cithara.database.library.entity.LibraryArtistEntity
import com.gesaracino.cithara.database.library.entity.LibraryArtistListEntryEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * In-memory [LibraryArtistDao] for control-flow tests. It keeps simple state and records the calls
 * that matter, in order, into [events] (shared with other recorders when passed in).
 *
 * [detailProtected] stands in for the `ARTIST_DETAIL` survivor rule of the real
 * `deleteOrphanArtists`: artists listed there (`serverId to artistId`) are never swept. The
 * instrumented test covers the real SQL.
 *
 * Observable queries re-emit on every write, like Room's.
 */
class FakeLibraryArtistDao(
    val events: MutableList<String> = mutableListOf(),
    /**
     * When set, the album list entries written here (`artist|<id>` lists) are mirrored into this
     * fake's `entries` (and observers are invalidated), as one real table would do.
     */
    private val albumDao: FakeLibraryAlbumDao? = null,
) : LibraryArtistDao {
    data class Sweep(val serverId: String, val listKey: String, val generation: Long)

    val artists = LinkedHashMap<Pair<String, String>, LibraryArtistEntity>()
    val entries = LinkedHashMap<Triple<String, String, String>, LibraryArtistListEntryEntity>()
    val albumEntries = LinkedHashMap<Triple<String, String, String>, LibraryAlbumListEntryEntity>()
    val detailProtected = mutableSetOf<Pair<String, String>>()

    /** One element per `upsertPage` call, in order. */
    val pages = mutableListOf<List<LibraryArtistListEntryEntity>>()
    val sweeps = mutableListOf<Sweep>()
    val orphanSweeps = mutableListOf<String>()

    /** `(serverId, artistId)` of every `deleteArtistCascade` call. */
    val cascades = mutableListOf<Pair<String, String>>()

    /** Number of write calls of any kind (upserts and deletes). */
    var writeCalls = 0
        private set

    private val version = MutableStateFlow(0)

    /** Simulates a table invalidation without a data change. */
    fun invalidate() {
        version.value++
    }

    private fun written(event: String) {
        events += event
        writeCalls++
        version.value++
    }

    override fun observeList(serverId: String, listKey: String): Flow<List<LibraryArtistEntity>> =
        version.map {
            entries.values
                .filter { it.serverId == serverId && it.listKey == listKey }
                .sortedBy { it.position }
                .mapNotNull { artists[serverId to it.artistId] }
        }

    override fun observeArtist(serverId: String, artistId: String): Flow<LibraryArtistEntity?> =
        version.map { artists[serverId to artistId] }

    override suspend fun searchByName(serverId: String, pattern: String, limit: Int): List<LibraryArtistEntity> =
        artists.values.filter { it.serverId == serverId && it.name?.contains(pattern.trim('%'), ignoreCase = true) == true }
            .sortedBy { it.name }.take(limit)

    override suspend fun storedStars(serverId: String, ids: List<String>) =
        ids.mapNotNull { id -> artists[serverId to id]?.let { com.gesaracino.cithara.library.starred.StoredStar(id, it.starred) } }

    /** Queued likes are not modelled by this fake. */
    override suspend fun queuedArtistLikes(serverId: String, ids: List<String>) = emptyList<com.gesaracino.cithara.model.Favorite>()

    override suspend fun getArtist(serverId: String, artistId: String): LibraryArtistEntity? =
        artists[serverId to artistId]

    override suspend fun countEntries(serverId: String, listKey: String): Int =
        entries.keys.count { it.first == serverId && it.second == listKey }

    override suspend fun upsertArtists(artists: List<LibraryArtistEntity>) {
        artists.forEach { this.artists[it.serverId to it.id] = it }
        written("upsertArtists")
    }

    override suspend fun upsertEntries(entries: List<LibraryArtistListEntryEntity>) {
        entries.forEach { this.entries[Triple(it.serverId, it.listKey, it.artistId)] = it }
        written("upsertEntries")
    }

    override suspend fun upsertPage(artists: List<LibraryArtistEntity>, entries: List<LibraryArtistListEntryEntity>) {
        events += "upsertPage"
        pages += entries
        upsertArtists(artists)
        upsertEntries(entries)
    }

    override suspend fun clearStarred(serverId: String) {
        artists.replaceAll { key, artist -> if (key.first == serverId && artist.starred != null) artist.copy(starred = null) else artist }
        written("clearStarred")
    }

    override suspend fun setStarred(serverId: String, id: String, starred: Long?) {
        artists[serverId to id]?.let { artists[serverId to id] = it.copy(starred = starred) }
        written("setStarred")
    }

    override fun observeStarred(serverId: String): Flow<List<LibraryArtistEntity>> =
        version.map {
            artists.values
                .filter { it.serverId == serverId && it.starred != null }
                .sortedWith(compareByDescending<LibraryArtistEntity> { it.starred }.thenBy { it.id })
        }

    override suspend fun deleteEntriesOlderThan(serverId: String, listKey: String, generation: Long): Int {
        sweeps += Sweep(serverId, listKey, generation)
        val doomed = entries.filterValues {
            it.serverId == serverId && it.listKey == listKey && it.syncGeneration < generation
        }.keys
        doomed.forEach { entries.remove(it) }
        written("deleteEntriesOlderThan")
        return doomed.size
    }

    override suspend fun deleteOrphanArtists(serverId: String): Int {
        orphanSweeps += serverId
        val referenced = entries.keys.map { it.first to it.third }.toSet()
        // DV-4: starred rows survive the sweep.
        val doomed = artists.filter { (key, artist) ->
            key.first == serverId && key !in referenced && key !in detailProtected && artist.starred == null
        }.keys.toList()
        doomed.forEach { artists.remove(it) }
        written("deleteOrphanArtists")
        return doomed.size
    }

    override suspend fun deleteAlbumListEntries(serverId: String, listKey: String) {
        albumEntries.keys.filter { it.first == serverId && it.second == listKey }.forEach { albumEntries.remove(it) }
        albumDao?.let { dao ->
            dao.entries.keys.filter { it.first == serverId && it.second == listKey }.forEach { dao.entries.remove(it) }
            dao.invalidate()
        }
        written("deleteAlbumListEntries")
    }

    override suspend fun upsertAlbumListEntries(entries: List<LibraryAlbumListEntryEntity>) {
        entries.forEach { albumEntries[Triple(it.serverId, it.listKey, it.albumId)] = it }
        albumDao?.let { dao ->
            entries.forEach { dao.entries[Triple(it.serverId, it.listKey, it.albumId)] = it }
            dao.invalidate()
        }
        written("upsertAlbumListEntries")
    }

    override suspend fun deleteIndexEntriesForArtist(serverId: String, artistId: String) {
        entries.keys.filter { it.first == serverId && it.third == artistId }.forEach { entries.remove(it) }
        written("deleteIndexEntriesForArtist")
    }

    override suspend fun deleteArtistDetailState(serverId: String, artistId: String) {
        detailProtected -= serverId to artistId
        written("deleteArtistDetailState")
    }

    override suspend fun deleteArtist(serverId: String, artistId: String) {
        artists.remove(serverId to artistId)
        written("deleteArtist")
    }

    /** `(serverId, artistId)` of every saved-extras delete (AOS-2); not an [events] entry, the table is not this fake's. */
    val extrasDeleted = mutableListOf<Pair<String, String>>()

    override suspend fun deleteArtistExtras(serverId: String, artistId: String) {
        extrasDeleted += serverId to artistId
    }

    // The real ones are concrete @Transaction methods; the fake delegates to the primitives.
    override suspend fun replaceArtistAlbums(serverId: String, listKey: String, entries: List<LibraryAlbumListEntryEntity>) {
        deleteAlbumListEntries(serverId, listKey)
        upsertAlbumListEntries(entries)
    }

    override suspend fun deleteArtistCascade(serverId: String, artistId: String, albumListKey: String) {
        cascades += serverId to artistId
        deleteIndexEntriesForArtist(serverId, artistId)
        deleteAlbumListEntries(serverId, albumListKey)
        deleteArtistDetailState(serverId, artistId)
        deleteArtistExtras(serverId, artistId)
        deleteArtist(serverId, artistId)
    }
}
