package com.gesaracino.cithara.library.sync

import com.gesaracino.cithara.database.library.dao.LibrarySyncStateDao
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import com.gesaracino.cithara.library.remote.RemoteError
import kotlinx.coroutines.flow.Flow

/**
 * Reads and writes the `library_sync_state` bookkeeping of a [SyncKey].
 *
 * Only plain DAO suspend calls, no dispatcher switching, so every method is safe to call inside
 * `AppDatabase.withTransaction { }`. Read-modify-write is not atomic on its own: callers rely on
 * [SyncCoordinator] single-flight (one writer per key), or on an enclosing transaction.
 *
 * `markSuccess` and `markFailure` on a missing row create it with generation 0 (no attempt was
 * begun). Only [beginAttempt] increments the generation.
 */
class SyncStateStore(
    private val dao: LibrarySyncStateDao,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun get(key: SyncKey): LibrarySyncStateEntity? = dao.get(key.serverId, key.resource.name, key.scope)

    fun observe(key: SyncKey): Flow<LibrarySyncStateEntity?> = dao.observe(key.serverId, key.resource.name, key.scope)

    /** Creates the row if missing, sets `generation + 1` and `last_attempt_at = now`. Returns the new generation. */
    suspend fun beginAttempt(key: SyncKey): Long {
        val current = get(key) ?: empty(key)
        val updated = current.copy(lastAttemptAt = clock(), generation = current.generation + 1)
        dao.upsert(updated)
        return updated.generation
    }

    /**
     * Sets `last_success_at = now` and clears `last_error`. With [fullPass] it also sets
     * `last_full_pass_at = now` and `change_token = changeToken`; otherwise those two are kept.
     */
    suspend fun markSuccess(key: SyncKey, fullPass: Boolean, changeToken: String?) {
        val now = clock()
        val current = get(key) ?: empty(key)
        dao.upsert(
            current.copy(
                lastSuccessAt = now,
                lastFullPassAt = if (fullPass) now else current.lastFullPassAt,
                changeToken = if (fullPass) changeToken else current.changeToken,
                lastError = null,
            )
        )
    }

    /** Stores the classified `error.code` (never a message or URL). `last_success_at` is unchanged. */
    suspend fun markFailure(key: SyncKey, error: RemoteError) {
        val current = get(key) ?: empty(key)
        dao.upsert(current.copy(lastError = error.code))
    }

    /** Makes a locally changed resource due again, including after process restart. */
    suspend fun invalidate(key: SyncKey) {
        val current = get(key) ?: return
        dao.upsert(current.copy(lastAttemptAt = null, lastSuccessAt = null, lastFullPassAt = null, lastError = null))
    }

    private fun empty(key: SyncKey) = LibrarySyncStateEntity(
        serverId = key.serverId,
        resource = key.resource.name,
        scope = key.scope,
        lastAttemptAt = null,
        lastSuccessAt = null,
        lastFullPassAt = null,
        lastError = null,
        generation = 0L,
        changeToken = null,
    )
}
