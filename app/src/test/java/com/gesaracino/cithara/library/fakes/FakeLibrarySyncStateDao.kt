package com.gesaracino.cithara.library.fakes

import com.gesaracino.cithara.database.library.dao.LibrarySyncStateDao
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** In-memory [LibrarySyncStateDao]: a map of rows and one [MutableStateFlow] per key. */
class FakeLibrarySyncStateDao : LibrarySyncStateDao {
    private data class Key(val serverId: String, val resource: String, val scope: String)

    private val rows = HashMap<Key, LibrarySyncStateEntity>()
    private val flows = HashMap<Key, MutableStateFlow<LibrarySyncStateEntity?>>()

    private fun flowOf(key: Key) = flows.getOrPut(key) { MutableStateFlow(rows[key]) }

    override suspend fun get(serverId: String, resource: String, scope: String): LibrarySyncStateEntity? =
        rows[Key(serverId, resource, scope)]

    override fun observe(serverId: String, resource: String, scope: String): Flow<LibrarySyncStateEntity?> =
        flowOf(Key(serverId, resource, scope))

    override suspend fun newestSuccessAt(serverId: String): Long? =
        rows.values.filter { it.serverId == serverId && it.resource != "BOOKMARKS" }.mapNotNull { it.lastSuccessAt }.maxOrNull()

    override suspend fun upsert(state: LibrarySyncStateEntity) {
        val key = Key(state.serverId, state.resource, state.scope)
        rows[key] = state
        flowOf(key).value = state
    }
}
