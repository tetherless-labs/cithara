package com.gesaracino.cithara.testutil.subsonic

import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.subsonic.RetrofitClient

/**
 * The HTTP cache belongs to the process: one `Cache` object for its directory, which every API client uses. New clients
 * therefore do not read the directory again, and a test that means "the next process" has to end that owner first.
 */
object HttpCacheOwner {
    /**
     * What the end of the process does for the cache: it is closed and dropped, so that the next client opens the
     * directory anew. The API clients that `LibraryGraph` keeps for the saved servers go with it, because they hold
     * the closed cache; a test that keeps a client of its own past this has to build a new one.
     * Call it only when every request has ended: a call on a closed cache crashes.
     */
    fun endProcess() {
        forgetClientsOfTheGraph()
        synchronized(RetrofitClient) {
            RetrofitClient.openCaches.values.forEach { it.close() }
            RetrofitClient.openCaches.clear()
        }
    }

    /**
     * Drops the caches without closing them: between two tests, when a request that the earlier one left running may
     * still arrive and must not crash on a closed cache. Nothing keeps a dropped cache once its clients are gone.
     */
    fun forget() {
        synchronized(RetrofitClient) { RetrofitClient.openCaches.clear() }
    }

    // Only when the factory exists: asking the graph for it would build its database in a test that has none.
    private fun forgetClientsOfTheGraph() {
        val factory = LibraryGraph::class.java.getDeclaredField("remoteFactory\$delegate").apply { isAccessible = true }
            .get(null) as Lazy<*>
        if (!factory.isInitialized()) return
        val clients = LibraryRemoteDataSourceFactory::class.java.getDeclaredField("cache").apply { isAccessible = true }
            .get(factory.value) as MutableMap<*, *>
        synchronized(clients) { clients.clear() }
    }
}
