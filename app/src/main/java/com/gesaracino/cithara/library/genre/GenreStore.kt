package com.gesaracino.cithara.library.genre

import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.library.dao.LibraryGenreDao
import com.gesaracino.cithara.database.library.entity.LibraryGenreEntity
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.models.Genre
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * The saved genres (`library_genre`): what the Genres section of the Library tab, the Genres screen
 * and the genre filter show, offline and online. The server's answer is not their data: it only
 * refreshes this table, which they read.
 *
 * - **Reading.** [observeSaved] follows the active server and emits that server's genres in the
 *   server's own order (an empty list when there are none, or no server is active).
 * - **Saving.** A valid `getGenres` answer replaces the server's genres as a whole in one
 *   transaction ([replaceAll]); a failed call saves nothing, so the caller simply does not call it.
 *   [replaceAll] is used by the catalogue synchronizer, inside the server-change commit fence.
 *
 * No kill switch: no existing flag covers genres, and nothing else reads this table.
 *
 * @param activeServer the active server id as a flow (`ActiveServer.serverId`)
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GenreStore(
    private val dao: LibraryGenreDao,
    private val activeServer: StateFlow<String?> = ActiveServer.serverId,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
) {
    /** The saved genres of the active server, in the server's order; it follows a server switch. */
    fun observeSaved(): Flow<List<Genre>> = activeServer.flatMapLatest { serverId ->
        if (serverId == null) {
            flowOf(emptyList())
        } else {
            // Compared as entities, before they are mapped (D-2).
            dao.observe(serverId).distinctUntilChanged().map { rows -> rows.map { it.toGenre() } }
        }
}
    /**
     * Replaces the saved genres of [serverId] with [genres], in the server's order, in one
     * transaction. A genre with no name is skipped, and a name that comes twice is saved once.
     */
    suspend fun replaceAll(serverId: String, genres: List<Genre>) {
        val rows = rowsFor(serverId, genres)
        withContext(dispatchers.io) { dao.replaceAll(serverId, rows) }
    }

    private fun rowsFor(serverId: String, genres: List<Genre>): List<LibraryGenreEntity> =
        genres
            .filter { !it.genre.isNullOrBlank() }
            .distinctBy { it.genre }
            .mapIndexed { index, genre ->
                LibraryGenreEntity(serverId, genre.genre!!, genre.songCount, genre.albumCount, index)
            }

    private fun LibraryGenreEntity.toGenre() = Genre(value, songCount, albumCount)

}
