package com.gesaracino.cithara.library.album

import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.library.dao.LibraryAlbumExtrasDao
import com.gesaracino.cithara.database.library.entity.LibraryAlbumExtrasEntity
import com.gesaracino.cithara.library.ExtrasStoreIo
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.LibraryFeatureFlags
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.models.AlbumInfo
import kotlinx.coroutines.CoroutineScope
import java.util.function.Consumer

/**
 * The saved notes of the album page: the `getAlbumInfo2` answer (the notes and the Last.fm link).
 * They let an album that was opened once online show its notes offline (the tracks are saved by
 * [AlbumLibraryRepository]).
 *
 * An answer with nothing is saved as such: an empty [AlbumInfo] (no notes). One that is not there,
 * or cannot be read back, reads as `null`: "nothing saved". Nothing here throws except for the
 * caller's own cancellation, and the logs hold exception class names only.
 *
 * The JSON is [LibraryJson]'s. It holds the server's answer, never a request URL: the image URLs
 * (which nothing shows, and which a server may build with the session's credentials in them) are
 * dropped before saving.
 *
 * With [enabled] false ([LibraryFeatureFlags.OFFLINE_ALBUMS]) nothing is read or saved.
 *
 * Java callers use the `...Async` methods. Reads are delivered to the callback on the main thread.
 * Saves start on the calling thread in call order, so the answer of a later request is never
 * overwritten by an earlier one that finished after it. A save is dropped when the active server
 * is not the one the request was sent for (D-10). These rules are `ExtrasStoreIo`'s, which
 * `ArtistExtrasStore` shares.
 *
 * @param activeServerId the id of the active server (`ActiveServer.current`)
 */
class AlbumExtrasStore(
    private val dao: LibraryAlbumExtrasDao,
    activeServerId: () -> String? = ActiveServer::current,
    enabled: Boolean = LibraryFeatureFlags.OFFLINE_ALBUMS,
    scope: CoroutineScope = AppCoroutines.applicationScope,
    dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val clock: () -> Long = System::currentTimeMillis,
    changes: ServerChangeCounter = LibraryGraph.serverChangeCounter,
) {
    private val io = ExtrasStoreIo(TAG, "album", activeServerId, enabled, scope, dispatchers, changes)

    /**
     * The server a request is being sent for: read it when the request is sent, and pass it to the
     * reads and saves of its answer. Null without an active server, and with the kill switch off:
     * the page then reads and saves nothing.
     */
    fun serverIdForRequest(): String? = io.serverIdForRequest()
    fun changeCount(serverId: String): Long = io.changeCount(serverId)
    fun isCurrent(serverId: String?, count: Long): Boolean = serverId == null || io.isCurrent(serverId, count)
    fun deliverIfCurrent(serverId: String?, count: Long, delivery: Runnable): Boolean = io.deliverIfCurrent(serverId, count, delivery)

    // ---------------------------------------------------------------------------------------
    // Kotlin
    // ---------------------------------------------------------------------------------------

    /** The saved info of [albumId], or null when none is saved or it cannot be read. */
    suspend fun readInfo(serverId: String, albumId: String): AlbumInfo? =
        io.read("info") {
            val json = dao.get(serverId, albumId)?.infoJson ?: return@read null
            LibraryJson.gson.fromJson(json, AlbumInfo::class.java)
        }

    /** Saves the info answer of [albumId] (empty or not), replacing the saved one. */
    suspend fun saveInfo(serverId: String, albumId: String, info: AlbumInfo) {
        io.write("info") {
            dao.save(LibraryAlbumExtrasEntity(serverId, albumId, LibraryJson.gson.toJson(info.forStorage()), clock()))
        }
    }

    // ---------------------------------------------------------------------------------------
    // Java bridges
    // ---------------------------------------------------------------------------------------

    /**
     * Delivers the saved info of [albumId] on [serverId] to [callback] on the main thread, exactly
     * once: null when nothing is saved or readable, with the kill switch off, or when the active
     * server is no longer [serverId] (a copy of another server is never shown).
     */
    fun readInfoAsync(serverId: String, albumId: String, callback: Consumer<AlbumInfo?>) {
        io.readAsync(serverId, callback) { readInfo(serverId, albumId) }
    }

    /**
     * Saves an info answer that came for a request sent for [serverId], and returns at once. Call it
     * on the main thread. Dropped when the active server changed since the request was sent.
     */
    fun saveInfoAsync(serverId: String, albumId: String, info: AlbumInfo) = saveInfoAsync(serverId, albumId, info, changeCount(serverId))

    fun saveInfoAsync(serverId: String, albumId: String, info: AlbumInfo, count: Long) {
        io.saveInOrder(serverId, count) { dao.save(LibraryAlbumExtrasEntity(serverId, albumId, LibraryJson.gson.toJson(info.forStorage()), clock())) }
    }

    // ---------------------------------------------------------------------------------------

    /** A copy with only what the page uses: no image URLs, which could carry the session's credentials. */
    private fun AlbumInfo.forStorage(): AlbumInfo {
        val source = this
        return AlbumInfo().apply {
            notes = source.notes
            musicBrainzId = source.musicBrainzId
            lastFmUrl = source.lastFmUrl
        }
    }

    private companion object {
        const val TAG = "AlbumExtrasStore"
    }
}
