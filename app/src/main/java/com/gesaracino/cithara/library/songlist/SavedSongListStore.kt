package com.gesaracino.cithara.library.songlist

import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.library.dao.LibrarySavedSongListDao
import com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity
import com.gesaracino.cithara.library.ExtrasStoreIo
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.album.LibraryJson
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.models.Child
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import java.util.function.Consumer

/** A saved list of songs, in order, and the epoch millis it was saved at. */
data class SavedSongList(val songs: List<Child>, val savedAt: Long)

/**
 * The saved song lists (`library_saved_song_list`): a list of songs that no sync owns, kept as the
 * screen showed it, per server and key. Today it holds the last random pick of Home's Discovery
 * ([discoveryKey]), so that the section shows it at once and asks the server for a new pick only
 * when this one is old.
 *
 * A list that is not there, or cannot be read back, reads as `null`: "nothing saved". An answer
 * with no songs is saved as an empty list. Nothing here throws except for the caller's own
 * cancellation, and the logs hold exception class names only.
 *
 * The JSON is [LibraryJson]'s. It holds the songs of the server's answer, never a request URL (a
 * `Child` has none, and a server may build such URLs with the session's credentials in them).
 *
 * No kill switch: no existing flag covers it, and nothing else reads this table.
 *
 * Java callers use the `...Async` methods. Reads are delivered to the callback on the main thread.
 * Saves start on the calling thread in call order, so the answer of a later request is never
 * overwritten by an earlier one that finished after it. A save is dropped when the active server
 * is not the one the request was sent for (D-10). These rules are `ExtrasStoreIo`'s, which the
 * saved page extras share.
 *
 * @param activeServerId the id of the active server (`ActiveServer.current`)
 */
class SavedSongListStore(
    private val dao: LibrarySavedSongListDao,
    activeServerId: () -> String? = ActiveServer::current,
    scope: CoroutineScope = AppCoroutines.applicationScope,
    dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val clock: () -> Long = System::currentTimeMillis,
    changes: ServerChangeCounter = LibraryGraph.serverChangeCounter,
) {
    private val io = ExtrasStoreIo(TAG, "song list", activeServerId, true, scope, dispatchers, changes)

    /**
     * The server a request is being sent for: read it when the request is sent, and pass it to the
     * reads and saves of its answer. Null without an active server.
     */
    fun serverIdForRequest(): String? = io.serverIdForRequest()
    fun changeCount(serverId: String): Long = io.changeCount(serverId)
    fun isCurrent(serverId: String?, count: Long): Boolean = serverId == null || io.isCurrent(serverId, count)
    fun deliverIfCurrent(serverId: String?, count: Long, delivery: Runnable): Boolean = io.deliverIfCurrent(serverId, count, delivery)

    // ---------------------------------------------------------------------------------------
    // Kotlin
    // ---------------------------------------------------------------------------------------

    /** The list saved under [listKey], or null when none is saved or it cannot be read. */
    suspend fun read(serverId: String, listKey: String): SavedSongList? =
        io.read("list") {
            val row = dao.get(serverId, listKey) ?: return@read null
            val songs = LibraryJson.gson.fromJson<List<Child?>?>(row.songsJson, SONGS_TYPE) ?: return@read null
            SavedSongList(songs.filterNotNull(), row.savedAt)
        }

    /** Saves [songs] (empty or not) under [listKey], replacing the saved list. */
    suspend fun save(serverId: String, listKey: String, songs: List<Child>) {
        io.write("list") {
            dao.save(LibrarySavedSongListEntity(serverId, listKey, LibraryJson.gson.toJson(songs, SONGS_TYPE), clock()))
        }
    }

    // ---------------------------------------------------------------------------------------
    // Java bridges
    // ---------------------------------------------------------------------------------------

    /**
     * Delivers the list under [listKey] on [serverId] to [callback] on the main thread, exactly
     * once: null when nothing is saved or readable, or when the active server is no longer
     * [serverId] (a copy of another server is never shown).
     */
    fun readAsync(serverId: String, listKey: String, callback: Consumer<SavedSongList?>) {
        io.readAsync(serverId, callback) { read(serverId, listKey) }
    }

    /**
     * Saves a list that came for a request sent for [serverId], and returns at once. Call it on the
     * main thread. Dropped when the active server changed since the request was sent. The caller
     * must not change [songs] afterwards.
     */
    fun saveAsync(serverId: String, listKey: String, songs: List<Child>) = saveAsync(serverId, listKey, songs, changeCount(serverId))

    fun saveAsync(serverId: String, listKey: String, songs: List<Child>, count: Long) {
        io.saveInOrder(serverId, count) { dao.save(LibrarySavedSongListEntity(serverId, listKey, LibraryJson.gson.toJson(songs, SONGS_TYPE), clock())) }
    }

    companion object {
        private const val TAG = "SavedSongListStore"
        private val SONGS_TYPE = object : TypeToken<List<Child?>>() {}.type

        /** The key of Home's Discovery pick for a music folder [scope] (`SyncScopes.folder`). */
        @JvmStatic
        fun discoveryKey(scope: String): String = "discovery|$scope"
    }
}
