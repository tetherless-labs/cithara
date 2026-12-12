package com.gesaracino.cithara.testutil

import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.library.dao.LibraryArtistExtrasDao
import com.gesaracino.cithara.database.library.entity.LibraryArtistExtrasEntity
import com.gesaracino.cithara.library.artist.ArtistExtrasStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * The saved artist extras without Room, for the JVM tests of the artist page: rows in a map, and
 * reads that a test can hold back ([holdReads]) to make the saved copy arrive after the server's
 * answer. Everything runs on the calling thread (unconfined), so a held read continues right where
 * the test opens it ([releaseReads]).
 */
class FakeArtistExtrasDao : LibraryArtistExtrasDao {
    private val rows = mutableMapOf<Pair<String, String>, LibraryArtistExtrasEntity>()
    private var gate: CompletableDeferred<Unit>? = null

    /** How many reads and writes reached the DAO. */
    var reads = 0
        private set
    var writes = 0
        private set

    fun holdReads() {
        gate = CompletableDeferred()
    }

    fun releaseReads() {
        gate?.complete(Unit)
        gate = null
    }

    /** Puts a row in, as an earlier visit to the artist would have saved it. */
    fun seed(row: LibraryArtistExtrasEntity) {
        rows[row.serverId to row.artistId] = row
    }

    fun row(serverId: String, artistId: String): LibraryArtistExtrasEntity? = rows[serverId to artistId]

    override suspend fun get(serverId: String, artistId: String): LibraryArtistExtrasEntity? {
        reads++
        gate?.await()
        return rows[serverId to artistId]
    }

    override suspend fun insertIfAbsent(row: LibraryArtistExtrasEntity) {
        rows.putIfAbsent(row.serverId to row.artistId, row)
    }

    override suspend fun updateInfo(serverId: String, artistId: String, json: String, savedAt: Long) {
        writes++
        rows[serverId to artistId]?.let { rows[serverId to artistId] = it.copy(infoJson = json, infoSavedAt = savedAt) }
    }

    override suspend fun updateTopSongs(serverId: String, artistId: String, json: String, savedAt: Long) {
        writes++
        rows[serverId to artistId]?.let { rows[serverId to artistId] = it.copy(topSongsJson = json, topSongsSavedAt = savedAt) }
    }
}

/** Every dispatcher is the calling thread's. */
object UnconfinedDispatchers : DispatcherProvider {
    override val main: CoroutineDispatcher = Dispatchers.Unconfined
    override val default: CoroutineDispatcher = Dispatchers.Unconfined
    override val io: CoroutineDispatcher = Dispatchers.Unconfined
}

/**
 * An [ArtistExtrasStore] on [dao], working on the test's thread. [activeServer] is read each time
 * the store asks for the active server, so a test can change it.
 */
fun artistExtrasStore(
    dao: FakeArtistExtrasDao,
    activeServer: () -> String? = { "srv-a" },
    enabled: Boolean = true,
    clock: () -> Long = { 1_000L },
) = ArtistExtrasStore(
    dao = dao,
    activeServerId = activeServer,
    enabled = enabled,
    scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    dispatchers = UnconfinedDispatchers,
    clock = clock,
)

/** A store that reads and saves nothing: the artist page as it was before the extras were saved. */
fun noSavedArtistExtras() = artistExtrasStore(FakeArtistExtrasDao(), enabled = false)
