package com.gesaracino.cithara.testutil

import com.gesaracino.cithara.database.library.dao.LibraryAlbumExtrasDao
import com.gesaracino.cithara.database.library.entity.LibraryAlbumExtrasEntity
import com.gesaracino.cithara.library.album.AlbumExtrasStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * The saved album notes without Room, for the JVM tests of the album page: rows in a map, and reads
 * that a test can hold back ([holdReads]) to make the saved copy arrive after the server's answer.
 * Everything runs on the calling thread (unconfined, see [UnconfinedDispatchers]), so a held read
 * continues right where the test opens it ([releaseReads]).
 */
class FakeAlbumExtrasDao : LibraryAlbumExtrasDao {
    private val rows = mutableMapOf<Pair<String, String>, LibraryAlbumExtrasEntity>()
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

    /** Puts a row in, as an earlier visit to the album would have saved it. */
    fun seed(row: LibraryAlbumExtrasEntity) {
        rows[row.serverId to row.albumId] = row
    }

    fun row(serverId: String, albumId: String): LibraryAlbumExtrasEntity? = rows[serverId to albumId]

    override suspend fun get(serverId: String, albumId: String): LibraryAlbumExtrasEntity? {
        reads++
        gate?.await()
        return rows[serverId to albumId]
    }

    override suspend fun save(row: LibraryAlbumExtrasEntity) {
        writes++
        rows[row.serverId to row.albumId] = row
    }
}

/**
 * An [AlbumExtrasStore] on [dao], working on the test's thread. [activeServer] is read each time
 * the store asks for the active server, so a test can change it.
 */
fun albumExtrasStore(
    dao: FakeAlbumExtrasDao,
    activeServer: () -> String? = { "srv-a" },
    enabled: Boolean = true,
    clock: () -> Long = { 1_000L },
) = AlbumExtrasStore(
    dao = dao,
    activeServerId = activeServer,
    enabled = enabled,
    scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    dispatchers = UnconfinedDispatchers,
    clock = clock,
)
