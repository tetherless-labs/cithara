package com.gesaracino.cithara.library.server

import android.util.Log
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.dao.ServerDao
import com.gesaracino.cithara.database.library.dao.LibraryMaintenanceDao
import com.gesaracino.cithara.library.sync.SyncCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Removes the cached library of one server, for example when the server is deleted or edited to
 * point at another library.
 */
class LibraryCacheCleaner(
    private val coordinator: SyncCoordinator,
    private val maintenanceDao: LibraryMaintenanceDao,
    private val serverDao: ServerDao,
    private val scope: CoroutineScope = AppCoroutines.applicationScope,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val onPurged: (String) -> Unit = {},
    private val beforePurge: suspend (String) -> Unit = {},
    private val afterPurge: (String) -> Unit = {},
    private val beginPurge: suspend (String) -> Unit = {},
    private val endPurge: suspend (String) -> Unit = {},
) {
    /**
     * Cancels and joins the server's sync jobs, then deletes its rows. The order matters: a job
     * still running could otherwise write rows after the purge. [onPurged] runs right after the jobs
     * are cancelled (P6-T2, D-8: the background controller cancels the scheduled work of that server).
     */
    suspend fun purge(serverId: String) = withContext(NonCancellable) {
        Log.d(TAG, "purge server $serverId")
        var started = false
        try {
            beginPurge(serverId)
            started = true
            beforePurge(serverId)
            coordinator.cancelServer(serverId)
            onPurged(serverId)
            maintenanceDao.purgeServer(serverId)
        } finally {
            try { afterPurge(serverId) } finally { if (started) endPurge(serverId) }
        }
    }

    /** Runs [purge] in the cleaner's scope, so it outlives the caller. */
    fun purgeAsync(serverId: String): Job = scope.launch { purge(serverId) }

    /**
     * Purges every cached server id that has no `server` row any more (for example after an
     * interrupted delete or a restored backup). Returns the number of purged servers.
     * The `server` table is read through a blocking Java DAO, so it is read on the IO dispatcher.
     */
    suspend fun sweepOrphans(): Int {
        val known = withContext(dispatchers.io) { serverDao.getAllSync().map { it.serverId }.toSet() }
        val orphans = maintenanceDao.cachedServerIds().filter { it !in known }.toSet()
        orphans.forEach { purge(it) }
        Log.d(TAG, "orphan sweep: purged=${orphans.size}")
        return orphans.size
    }

    private companion object {
        const val TAG = "LibraryCacheCleaner"
    }
}
