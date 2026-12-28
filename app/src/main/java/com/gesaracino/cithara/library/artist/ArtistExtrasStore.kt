package com.gesaracino.cithara.library.artist

import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.library.dao.LibraryArtistExtrasDao
import com.gesaracino.cithara.library.ExtrasStoreIo
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.LibraryFeatureFlags
import com.gesaracino.cithara.library.album.LibraryJson
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.models.ArtistInfo2
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.SimilarArtistID3
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import java.util.function.Consumer

/**
 * The saved extras of the artist page: the top songs, and the biography, Last.fm link and similar
 * artists (`getArtistInfo2`). They let an artist that was opened once online show those sections
 * offline (the albums are saved by [ArtistLibraryRepository]).
 *
 * Both parts are independent and each may be missing. A part that was answered with nothing is
 * saved as such: an empty [ArtistInfo2] (no biography, no similar artists) and an empty list. A
 * part that is not there, or cannot be read back, reads as `null`: "nothing saved". Nothing here
 * throws except for the caller's own cancellation, and the logs hold exception class names only.
 *
 * The JSON is [LibraryJson]'s. It holds the server's answer, never a request URL: the image URLs
 * of the artist info (which nothing shows, and which a server may build with the session's
 * credentials in them) are dropped before saving.
 *
 * With [enabled] false ([LibraryFeatureFlags.OFFLINE_ARTISTS]) nothing is read or saved.
 *
 * Java callers use the `...Async` methods. Reads are delivered to the callback on the main thread.
 * Saves start on the calling thread in call order, so the answer of a later request is never
 * overwritten by an earlier one that finished after it. A save is dropped when the active server
 * is not the one the request was sent for (D-10). These rules are [ExtrasStoreIo]'s, which
 * `AlbumExtrasStore` shares.
 *
 * @param activeServerId the id of the active server (`ActiveServer.current`)
 */
class ArtistExtrasStore(
    private val dao: LibraryArtistExtrasDao,
    activeServerId: () -> String? = ActiveServer::current,
    enabled: Boolean = LibraryFeatureFlags.OFFLINE_ARTISTS,
    scope: CoroutineScope = AppCoroutines.applicationScope,
    dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val clock: () -> Long = System::currentTimeMillis,
    changes: ServerChangeCounter = LibraryGraph.serverChangeCounter,
) {
    private val io = ExtrasStoreIo(TAG, "artist", activeServerId, enabled, scope, dispatchers, changes)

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

    /** The saved info of [artistId], or null when none is saved or it cannot be read. */
    suspend fun readInfo(serverId: String, artistId: String): ArtistInfo2? =
        io.read("info") {
            val json = dao.get(serverId, artistId)?.infoJson ?: return@read null
            LibraryJson.gson.fromJson(json, ArtistInfo2::class.java)?.readable()
        }

    /** The saved top songs of [artistId], in the server's order (empty when the server answered with none), or null. */
    suspend fun readTopSongs(serverId: String, artistId: String): List<Child>? =
        io.read("top songs") {
            val json = dao.get(serverId, artistId)?.topSongsJson ?: return@read null
            LibraryJson.gson.fromJson<List<Child?>?>(json, TOP_SONGS_TYPE)?.filterNotNull()
        }

    /** Saves the info answer of [artistId] (empty or not), leaving the saved top songs alone. */
    suspend fun saveInfo(serverId: String, artistId: String, info: ArtistInfo2) {
        io.write("info") {
            dao.saveInfo(serverId, artistId, LibraryJson.gson.toJson(info.forStorage()), clock())
        }
    }

    /**
     * Saves the top songs answer of [artistId] (empty or not), leaving the saved info alone. An answer with a
     * song without an id removes no saved song (see [storeTopSongs]).
     */
    suspend fun saveTopSongs(serverId: String, artistId: String, songs: List<Child>) {
        io.write("top songs") { storeTopSongs(serverId, artistId, songs) }
    }

    // ---------------------------------------------------------------------------------------
    // Java bridges
    // ---------------------------------------------------------------------------------------

    /**
     * Delivers the saved info of [artistId] on [serverId] to [callback] on the main thread, exactly
     * once: null when nothing is saved or readable, with the kill switch off, or when the active
     * server is no longer [serverId] (a copy of another server is never shown).
     */
    fun readInfoAsync(serverId: String, artistId: String, callback: Consumer<ArtistInfo2?>) {
        io.readAsync(serverId, callback) { readInfo(serverId, artistId) }
    }

    /** Like [readInfoAsync], for the top songs. */
    fun readTopSongsAsync(serverId: String, artistId: String, callback: Consumer<List<Child>?>) {
        io.readAsync(serverId, callback) { readTopSongs(serverId, artistId) }
    }

    /**
     * Saves an info answer that came for a request sent for [serverId], and returns at once. Call it
     * on the main thread. Dropped when the active server changed since the request was sent.
     */
    fun saveInfoAsync(serverId: String, artistId: String, info: ArtistInfo2) = saveInfoAsync(serverId, artistId, info, changeCount(serverId))

    fun saveInfoAsync(serverId: String, artistId: String, info: ArtistInfo2, count: Long) {
        io.saveInOrder(serverId, count) { dao.saveInfo(serverId, artistId, LibraryJson.gson.toJson(info.forStorage()), clock()) }
    }

    /** Like [saveInfoAsync], for the top songs. */
    fun saveTopSongsAsync(serverId: String, artistId: String, songs: List<Child>) = saveTopSongsAsync(serverId, artistId, songs, changeCount(serverId))

    fun saveTopSongsAsync(serverId: String, artistId: String, songs: List<Child>, count: Long) {
        io.saveInOrder(serverId, count) { storeTopSongs(serverId, artistId, songs) }
    }

    // ---------------------------------------------------------------------------------------

    /**
     * A list with a song without an id is not whole: the songs it names are saved first, then the saved ones it
     * does not name, up to [MOST_TOP_SONGS].
     */
    private suspend fun storeTopSongs(serverId: String, artistId: String, songs: List<Child>) {
        var saving = songs
        if (!LibraryRemoteDataSource.allHaveAnId(songs) { it.id as String? }) {
            val saved = dao.get(serverId, artistId)?.topSongsJson
                ?.let { LibraryJson.gson.fromJson<List<Child?>?>(it, TOP_SONGS_TYPE) }?.filterNotNull().orEmpty()
            val named = songs.filter { !(it.id as String?).isNullOrBlank() }
            val ids = named.mapTo(HashSet()) { it.id }
            saving = (named + saved.filter { !(it.id as String?).isNullOrBlank() && it.id !in ids })
                .take(MOST_TOP_SONGS)
        }
        dao.saveTopSongs(serverId, artistId, LibraryJson.gson.toJson(saving, TOP_SONGS_TYPE), clock())
    }

    /** A copy with only what the page uses: no image URLs, which could carry the session's credentials. */
    private fun ArtistInfo2.forStorage(): ArtistInfo2 {
        val source = this
        return ArtistInfo2().apply {
            biography = source.biography
            musicBrainzId = source.musicBrainzId
            lastFmUrl = source.lastFmUrl
            similarArtists = source.similarArtists.orEmpty().map { similar ->
                SimilarArtistID3().apply {
                    id = similar.id
                    name = similar.name
                    coverArtId = similar.coverArtId
                    albumCount = similar.albumCount
                    starred = similar.starred
                }
            }
        }
    }

    /** Gson skips the constructors of what it reads, so a list or an element can be missing: a list with no holes. */
    private fun ArtistInfo2.readable(): ArtistInfo2 = apply { similarArtists = similarArtists?.filterNotNull().orEmpty() }

    companion object {
        /** The top songs the artist page asks for, and so the most a saved list holds. */
        const val MOST_TOP_SONGS = 20

        private const val TAG = "ArtistExtrasStore"
        private val TOP_SONGS_TYPE = object : TypeToken<List<Child?>>() {}.type
    }
}
