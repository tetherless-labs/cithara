package com.gesaracino.cithara.testutil

import com.gesaracino.cithara.database.library.dao.LibrarySavedSongListDao
import com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity
import com.gesaracino.cithara.library.songlist.SavedSongListStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * The saved song lists without Room, for the JVM tests of Home's Discovery: rows in a map, and
 * reads that a test can hold back ([holdReads]) to make the saved copy arrive late. Everything runs
 * on the calling thread (unconfined, see [UnconfinedDispatchers]), so a held read continues right
 * where the test opens it ([releaseReads]).
 */
class FakeSavedSongListDao : LibrarySavedSongListDao {
    override fun playlistProjections(serverId: String) = kotlinx.coroutines.flow.flowOf(emptyList<LibrarySavedSongListEntity>())
    override suspend fun getPlaylistProjections(serverId: String) = emptyList<LibrarySavedSongListEntity>()
    override fun observe(serverId: String, listKey: String) = kotlinx.coroutines.flow.flowOf(rows[serverId to listKey])
    private val rows = mutableMapOf<Pair<String, String>, LibrarySavedSongListEntity>()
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

    /** Puts a row in, as an earlier visit to Home would have saved it. */
    fun seed(row: LibrarySavedSongListEntity) {
        rows[row.serverId to row.listKey] = row
    }

    fun row(serverId: String, listKey: String): LibrarySavedSongListEntity? = rows[serverId to listKey]

    fun rowCount(): Int = rows.size

    override fun getSync(serverId: String, listKey: String): LibrarySavedSongListEntity? = rows[serverId to listKey]
    override fun saveSync(row: LibrarySavedSongListEntity) { rows[row.serverId to row.listKey] = row }
    override fun deleteSync(serverId: String, listKey: String) { rows.remove(serverId to listKey) }

    override suspend fun get(serverId: String, listKey: String): LibrarySavedSongListEntity? {
        reads++
        gate?.await()
        return rows[serverId to listKey]
    }

    override suspend fun save(row: LibrarySavedSongListEntity) {
        writes++
        rows[row.serverId to row.listKey] = row
    }
}

/**
 * A [SavedSongListStore] on [dao], working on the test's thread. [activeServer] is read each time
 * the store asks for the active server, so a test can change it.
 */
fun savedSongListStore(
    dao: FakeSavedSongListDao,
    activeServer: () -> String? = { "srv-a" },
    clock: () -> Long = { 1_000L },
) = SavedSongListStore(
    dao = dao,
    activeServerId = activeServer,
    scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    dispatchers = UnconfinedDispatchers,
    clock = clock,
)
