package com.gesaracino.cithara.testutil

import com.gesaracino.cithara.database.library.dao.LibraryGenreDao
import com.gesaracino.cithara.database.library.entity.LibraryGenreEntity
import com.gesaracino.cithara.library.genre.GenreStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * The saved genres without Room, for the JVM tests: rows per server in a map, in the order they were
 * inserted, and a count of the transactions that replaced a server's genres.
 */
class FakeGenreDao : LibraryGenreDao {
    private val table = MutableStateFlow<Map<String, List<LibraryGenreEntity>>>(emptyMap())

    /** The servers whose genres were replaced, in order (one entry per transaction). */
    val replaced = mutableListOf<String>()

    fun rowsOf(serverId: String): List<LibraryGenreEntity> = table.value[serverId].orEmpty()

    /** Puts rows in, as an earlier answer would have saved them. */
    fun seed(serverId: String, rows: List<LibraryGenreEntity>) {
        table.value = table.value + (serverId to rows)
    }

    override fun observe(serverId: String): Flow<List<LibraryGenreEntity>> = table.map { it[serverId].orEmpty().sortedBy { row -> row.position } }

    override suspend fun getAll(serverId: String): List<LibraryGenreEntity> = rowsOf(serverId).sortedBy { it.position }

    override suspend fun deleteAll(serverId: String) {
        table.value = table.value - serverId
    }

    override suspend fun insertAll(rows: List<LibraryGenreEntity>) {
        for (row in rows) table.value = table.value + (row.serverId to (rowsOf(row.serverId).filter { it.value != row.value } + row))
    }

    /** Runs when a replace has the table; lets a test see what happens before and after it. */
    var onReplace: (() -> Unit)? = null

    override suspend fun replaceAll(serverId: String, rows: List<LibraryGenreEntity>) {
        replaced += serverId
        onReplace?.invoke()
        deleteAll(serverId)
        insertAll(rows)
    }
}

/**
 * A [GenreStore] on [dao], working on the test's thread. [activeServer] is read each time the store
 * asks for the active server, so a test can change it.
 */
fun genreStore(
    dao: FakeGenreDao,
    activeServer: () -> String? = { "srv-a" },
) = GenreStore(
    dao = dao,
    activeServer = MutableStateFlow(activeServer()),
    dispatchers = UnconfinedDispatchers,
)
