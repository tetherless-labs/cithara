package com.gesaracino.cithara.library.remote

import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.dao.ServerDao
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.Subsonic
import kotlinx.coroutines.withContext

/**
 * Builds [LibraryRemoteDataSource]s for library sync.
 *
 * The client is always built from the `server` row of the requested id, never from the static
 * session client (`App.getSubsonicClientInstance(false)`). Login writes the server id before it
 * rebuilds the session client, so the session client could belong to another server than the id
 * a job captured. One [Subsonic] is cached per server id, keyed by its connection settings, so
 * repeated jobs do not create new OkHttp clients and caches. The key changing rebuilds it.
 *
 * Known limitations, all caused by OkHttp settings that are process-wide or taken from the
 * session rather than from the row:
 * - custom headers (`ServerHeaders`) are only sent to the session's own server addresses;
 * - the client certificate (`ClientCertManager`) is a single process-wide setting taken from the
 *   session.
 *
 * Syncing a non-active server that needs either may therefore fail with `AUTH` or `HTTP` errors.
 * Data is not affected. Under OD-4 (background sync for the active server only) this does not
 * occur. It would only matter if non-active servers were ever synced.
 */
class LibraryRemoteDataSourceFactory(
    private val serverDao: ServerDao,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
) : LibraryRemoteProvider {
    private data class ClientKey(
        val address: String,
        val username: String,
        val password: String,
        val isLowSecurity: Boolean,
    )

    private class CachedClient(val key: ClientKey, val subsonic: Subsonic)

    private val cache = HashMap<String, CachedClient>()

    /** Null when no server row exists for [serverId]. */
    override suspend fun forServer(serverId: String): LibraryRemoteDataSource? =
        clientForServer(serverId)?.let { LibraryRemoteDataSource(SubsonicLibraryApi(it)) }

    /** Captures a client constructed from this server's stored connection, never the session. */
    suspend fun clientForServer(serverId: String): Subsonic? {
        val server: Server = withContext(dispatchers.io) { serverDao.getById(serverId) } ?: return null
        val key = ClientKey(server.address, server.username, server.password, server.isLowSecurity)
        val subsonic = synchronized(cache) {
            val cached = cache[serverId]
            if (cached != null && cached.key == key) {
                cached.subsonic
            } else {
                App.getSubsonicClientInstance(server).also {
                    cache[serverId] = CachedClient(key, it)
                }
            }
        }
        return subsonic
    }
}
