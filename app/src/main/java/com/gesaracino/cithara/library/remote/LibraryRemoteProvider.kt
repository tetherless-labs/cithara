package com.gesaracino.cithara.library.remote

/**
 * Source of [LibraryRemoteDataSource]s per server. It is a seam: production code uses
 * [LibraryRemoteDataSourceFactory], JVM tests pass a fake that wraps a fake `LibraryApi`.
 */
interface LibraryRemoteProvider {
    /** Null when no `server` row exists for [serverId]. */
    suspend fun forServer(serverId: String): LibraryRemoteDataSource?
}
