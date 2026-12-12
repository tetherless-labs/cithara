package com.gesaracino.cithara.library.starred

import android.util.Log
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.library.album.AlbumLibraryRepository
import com.gesaracino.cithara.library.artist.ArtistLibraryRepository
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.repository.AlbumRepository
import com.gesaracino.cithara.repository.ArtistRepository
import com.gesaracino.cithara.subsonic.models.Child
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume

/**
 * The song lists behind the starred downloads and the Home "N songs to download" cards: the
 * starred songs, the songs of every starred album, the songs of every starred artist, and the
 * songs of one album or one artist. It replaces the per-album and per-artist network fan-out
 * of the old `StarredSync`: everything comes from Room after a TTL-aware revalidation.
 *
 * **Starred step** ([Mode]):
 * - [Mode.DOWNLOAD] (an explicit user action): a **forced** `STARRED` revalidation, so one
 *   `getStarred2` per action (a pass already running is joined). Unless it succeeded the result is
 *   null and no per-item request is made, as a failed `getStarred2` queued nothing before.
 * - [Mode.COUNT] (the Home cards): the TTL-aware revalidation. Whatever its outcome the lists are
 *   what Room has, because the counts are read-only.
 * - Network-only mode of [StarredRepository] (kill switch off, or no `server` row): the shared
 *   in-memory `getStarred2`, null when it fails.
 *
 * **Per album**: [AlbumLibraryRepository.refreshAlbum] (`force = false`: persisted, 24 h TTL,
 * cool-down, single-flight), then [AlbumLibraryRepository.cachedAlbumTracks] (D-3: tracks only
 * once the album's own fetch succeeded). An album the server reports as gone (code 70)
 * contributes nothing. When the album repository is network-only (`Skipped("network-only")`, or
 * `Skipped("no-server")`) the tracks come from [legacyAlbumTracks], the old network path. Any
 * other failure leaves what Room has.
 *
 * **Per artist**: [ArtistLibraryRepository.refreshArtist] (`force = false`), then a refresh of
 * every album of the artist's saved album list as above, then
 * [ArtistLibraryRepository.cachedArtistSongs] (compilation filter included). When the artist
 * repository is network-only, or an album one is, the songs come from [legacyArtistSongs]. An
 * artist the server reports as gone (code 70) contributes nothing. When the artist refresh
 * fails, the albums are not refreshed: Room's songs are used, and a down server is not asked once
 * per album.
 *
 * **Limits**: the network refreshes of one run go through one gate of [parallelism] permits (at
 * most [MAX_PARALLELISM] in flight, whatever the number of starred items), within the TTLs a run
 * makes no album or artist request, and a run makes at most one `getStarred2`. Songs are
 * de-duplicated by id across albums and artists.
 *
 * **Single-flight**: a call made while a run of the same server, kind, [Mode] and item is in
 * flight joins it and gets (a copy of) its result.
 *
 * **Server switch**: a run belongs to the server active when it started. It stops asking as soon
 * as the active server differs, and the result is null if the active server is not that one when
 * it is delivered, so the songs of one server are never queued on another.
 *
 * Every result is a list (possibly empty), or null for "could not load: queue nothing". The Java
 * bridges ([starredSongsAsync] and the like) run in [scope], so the work finishes after the screen
 * that asked is gone, and deliver on the main thread. Logs contain codes and counts only.
 */
class StarredDownloads(
    private val starred: StarredRepository,
    private val albums: AlbumLibraryRepository,
    private val artists: ArtistLibraryRepository,
    private val legacyAlbumTracks: (albumId: String, onResult: (List<Child>?) -> Unit) -> Unit = ::legacyAlbumTracksFromNetwork,
    private val legacyArtistSongs: (artistId: String, onResult: (List<Child>?) -> Unit) -> Unit = ::legacyArtistSongsFromNetwork,
    private val activeServerId: StateFlow<String?> = ActiveServer.serverId,
    private val scope: CoroutineScope = AppCoroutines.applicationScope,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val parallelism: Int = MAX_PARALLELISM,
) {
    /** How the starred step revalidates. */
    enum class Mode {
        /** An explicit user action: forced revalidation, and nothing is returned unless it succeeded. */
        DOWNLOAD,

        /** The Home counts: TTL-aware revalidation, then whatever Room has. */
        COUNT,
    }

    // force is part of the key: a plain run in flight (which may stop at a failure cooldown) must not
    // swallow a forced request made right after the server answered.
    private data class RunKey(val serverId: String, val kind: String, val mode: Mode?, val itemId: String?, val force: Boolean)

    /** The active server changed during a run. */
    private class ServerSwitched : Exception()

    private val lock = Any()
    private val inFlight = HashMap<RunKey, Deferred<List<Child>?>>()

    // ---------------------------------------------------------------------------------------
    // Kotlin API
    // ---------------------------------------------------------------------------------------

    /** The starred songs. */
    suspend fun starredSongs(mode: Mode): List<Child>? =
        run("songs", mode, null) {
            val songs = starred.revalidatedStarredSongs(force = mode == Mode.DOWNLOAD, requireSuccess = mode == Mode.DOWNLOAD)
            songs?.let { distinctById(it) }
        }

    /** The songs of every starred album. */
    suspend fun starredAlbumSongs(mode: Mode): List<Child>? =
        run("albums", mode, null) {
            val items = starred.revalidatedStarredAlbums(force = mode == Mode.DOWNLOAD, requireSuccess = mode == Mode.DOWNLOAD)
                ?: return@run null
            checkServer()
            val ids = items.mapNotNull { it.id }.distinct()
            distinctById(coroutineScope { ids.map { async { songsOfAlbum(it) } }.awaitAll().flatten() })
        }

    /** The songs of every starred artist (the compilation rule applies per artist). */
    suspend fun starredArtistSongs(mode: Mode): List<Child>? =
        run("artists", mode, null) {
            val items = starred.revalidatedStarredArtists(force = mode == Mode.DOWNLOAD, requireSuccess = mode == Mode.DOWNLOAD)
                ?: return@run null
            checkServer()
            val byId = LinkedHashMap<String, String?>()
            for (artist in items) artist.id?.let { byId.putIfAbsent(it, artist.name) }
            distinctById(coroutineScope { byId.map { (id, name) -> async { songsOfArtist(id, name) } }.awaitAll().flatten() })
        }

    /** The songs of one album, with no starred step (an album just starred). */
    suspend fun albumSongs(albumId: String, force: Boolean = false): List<Child>? =
        run("album", null, albumId, force) { distinctById(songsOfAlbum(albumId, force)) }

    /** The songs of one artist, with no starred step (an artist just starred). */
    suspend fun artistSongs(artistId: String, force: Boolean = false): List<Child>? =
        run("artist", null, artistId, force) { distinctById(songsOfArtist(artistId, null, force)) }

    // ---------------------------------------------------------------------------------------
    // Java bridges
    // ---------------------------------------------------------------------------------------

    /** Java bridge: [starredSongs]. [callback] runs on the main thread, with null for "queue nothing". */
    fun starredSongsAsync(mode: Mode, callback: Consumer<List<Child>?>) = deliver(callback) { starredSongs(mode) }

    /** Java bridge: [starredAlbumSongs]. */
    fun starredAlbumSongsAsync(mode: Mode, callback: Consumer<List<Child>?>) = deliver(callback) { starredAlbumSongs(mode) }

    /** Java bridge: [starredArtistSongs]. */
    fun starredArtistSongsAsync(mode: Mode, callback: Consumer<List<Child>?>) = deliver(callback) { starredArtistSongs(mode) }

    /** Java bridge: [albumSongs]. */
    fun albumSongsAsync(albumId: String, callback: Consumer<List<Child>?>) = albumSongsAsync(albumId, false, callback)

    /** Java bridge: [albumSongs] with [force] (skips the failure cooldown and the freshness window). */
    fun albumSongsAsync(albumId: String, force: Boolean, callback: Consumer<List<Child>?>) =
        deliver(callback) { albumSongs(albumId, force) }

    /** Java bridge: [artistSongs]. */
    fun artistSongsAsync(artistId: String, callback: Consumer<List<Child>?>) = artistSongsAsync(artistId, false, callback)

    /** Java bridge: [artistSongs] with [force]. */
    fun artistSongsAsync(artistId: String, force: Boolean, callback: Consumer<List<Child>?>) =
        deliver(callback) { artistSongs(artistId, force) }

    /**
     * Runs [load] in [scope] and hands its result to [callback] on the main thread. The server
     * that is active now is the one the result must belong to: if another is active at the
     * delivery, the callback gets null.
     */
    private fun deliver(callback: Consumer<List<Child>?>, load: suspend () -> List<Child>?) {
        val serverId = activeServerId.value
        scope.launch {
            val songs = try {
                load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "starred songs failed (${e.javaClass.simpleName})")
                null
            }
            withContext(dispatchers.main) {
                callback.accept(if (activeServerId.value == serverId) songs else null)
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Runs
    // ---------------------------------------------------------------------------------------

    /**
     * Single-flight per [RunKey]: the first call starts [block] in [scope] (so a caller that goes
     * away does not stop it for the others), later ones join it. Every caller gets its own copy.
     */
    private suspend fun run(
        kind: String, mode: Mode?, itemId: String?, force: Boolean = false, block: suspend Run.() -> List<Child>?,
    ): List<Child>? {
        val serverId = activeServerId.value ?: return null
        val key = RunKey(serverId, kind, mode, itemId, force)
        val job = synchronized(lock) {
            inFlight[key] ?: scope.async(start = CoroutineStart.LAZY) { execute(serverId, kind, block) }.also { created ->
                inFlight[key] = created
                created.invokeOnCompletion { synchronized(lock) { if (inFlight[key] === created) inFlight.remove(key) } }
                created.start()
            }
        }
        return job.await()?.let { ArrayList(it) }
    }

    private suspend fun execute(serverId: String, kind: String, block: suspend Run.() -> List<Child>?): List<Child>? =
        try {
            val songs = Run(serverId).block()
            if (activeServerId.value != serverId) throw ServerSwitched()
            Log.d(TAG, "starred $kind: songs=${songs?.size ?: -1}")
            songs
        } catch (e: ServerSwitched) {
            Log.d(TAG, "starred $kind: the active server changed, dropping the result")
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The exception type only: messages may carry URLs.
            Log.d(TAG, "starred $kind failed (${e.javaClass.simpleName})")
            null
        }

    /** The state of one run: its server and the gate on its network refreshes. */
    private inner class Run(private val serverId: String) {
        private val gate = Semaphore(parallelism.coerceAtLeast(1))

        /** Stops the run when the active server is no longer the one it started with. */
        fun checkServer() {
            if (activeServerId.value != serverId) throw ServerSwitched()
        }

        /**
         * Runs [block] (a network refresh or a network-only fallback) through the gate. The server
         * is checked once the permit is held, so a run that waited for it does not ask the new
         * server about the old one's items.
         */
        private suspend fun <T> gated(block: suspend () -> T): T = gate.withPermit {
            checkServer()
            block()
        }

        /**
         * [refresh] through the gate. A forced lookup is the one that follows a confirmed offline star: if the user
         * stars something else while it runs, its result is discarded as "favorite-changed", so it is asked again
         * (at most [FAVORITE_CHANGED_RETRIES] times, after a short delay). A plain lookup keeps its single try.
         */
        private suspend fun refreshGated(force: Boolean, refresh: suspend () -> SyncOutcome): SyncOutcome {
            var outcome = gated(refresh)
            var retries = 0
            while (force && outcome.isFavoriteChanged() && retries < FAVORITE_CHANGED_RETRIES) {
                retries++
                Log.d(TAG, "lookup discarded, favourites changed: retry $retries")
                delay(FAVORITE_CHANGED_RETRY_DELAY_MILLIS)
                outcome = gated(refresh)
            }
            return outcome
        }

        /** The tracks of one album, as described on [StarredDownloads]. */
        suspend fun songsOfAlbum(albumId: String, force: Boolean = false): List<Child> {
            checkServer()
            val outcome = refreshGated(force) { albums.refreshAlbum(albumId, force = force) }
            checkServer()
            if (outcome.isNetworkOnly()) return gated { legacyAlbum(albumId) }
            if (outcome.isGone()) return emptyList()
            return albums.cachedAlbumTracks(albumId)
        }

        /** The songs of one artist, as described on [StarredDownloads]. [name] is null when unknown. */
        suspend fun songsOfArtist(artistId: String, name: String?, force: Boolean = false): List<Child> {
            checkServer()
            val outcome = refreshGated(force) { artists.refreshArtist(artistId, force = force) }
            checkServer()
            if (outcome.isNetworkOnly()) return gated { legacyArtist(artistId) }
            if (outcome.isGone()) return emptyList()
            if (outcome !is SyncOutcome.Failed) {
                val albumOutcomes = coroutineScope {
                    artists.cachedArtistAlbumIds(artistId).map { id ->
                        async { refreshGated(force) { albums.refreshAlbum(id, force = force) } }
                    }.awaitAll()
                }
                checkServer()
                // The album repository alone is network-only: its detail is never saved, so Room
                // cannot answer for this artist. The old network path can.
                if (albumOutcomes.any { it.isNetworkOnly() }) return gated { legacyArtist(artistId) }
            }
            return artists.cachedArtistSongs(artistId, name, limit = 0)
        }
    }

    private suspend fun legacyAlbum(albumId: String): List<Child> =
        legacy("album") { onResult -> legacyAlbumTracks(albumId, onResult) }

    private suspend fun legacyArtist(artistId: String): List<Child> =
        legacy("artist") { onResult -> legacyArtistSongs(artistId, onResult) }

    /** Waits for the one answer of a callback-style network path; a null answer or a throw is an empty list. */
    private suspend fun legacy(what: String, start: ((List<Child>?) -> Unit) -> Unit): List<Child> =
        suspendCancellableCoroutine { continuation ->
            val answered = AtomicBoolean(false)
            val answer = { songs: List<Child>? ->
                if (answered.compareAndSet(false, true)) continuation.resume(songs.orEmpty())
            }
            try {
                start(answer)
            } catch (e: RuntimeException) {
                Log.d(TAG, "network $what songs failed (${e.javaClass.simpleName})")
                answer(null)
            }
        }

    private fun SyncOutcome.isNetworkOnly(): Boolean =
        this is SyncOutcome.Skipped && (reason == "network-only" || reason == "no-server")

    private fun SyncOutcome.isFavoriteChanged(): Boolean =
        this is SyncOutcome.Skipped && reason == "favorite-changed"

    private fun SyncOutcome.isGone(): Boolean =
        this is SyncOutcome.Failed && error.let { it is RemoteError.Subsonic && it.subsonicCode == NOT_FOUND }

    /** First occurrence wins; a song without an id (a malformed answer) is dropped. */
    private fun distinctById(songs: List<Child>): List<Child> {
        val byId = LinkedHashMap<String, Child>(songs.size * 2)
        for (song in songs) {
            val id = song.id as String? ?: continue
            byId.putIfAbsent(id, song)
        }
        return ArrayList(byId.values)
    }

    companion object {
        /** The most network refreshes of one run in flight at once. */
        const val MAX_PARALLELISM = 4

        /** How often a forced lookup discarded as "favorite-changed" is asked again, and how long it waits first. */
        private const val FAVORITE_CHANGED_RETRIES = 2
        private const val FAVORITE_CHANGED_RETRY_DELAY_MILLIS = 1_000L

        private const val TAG = "StarredDownloads"
        private const val NOT_FOUND = 70
    }
}

/** The old network path for one album: one `getAlbum` (with its cached fallback). */
private fun legacyAlbumTracksFromNetwork(albumId: String, onResult: (List<Child>?) -> Unit) {
    AlbumRepository().getAlbumTracks(albumId) { tracks -> onResult(tracks) }
}

/** The old network path for one artist: `getArtist` plus one `getAlbum` per album. Both callbacks carry usable songs. */
private fun legacyArtistSongsFromNetwork(artistId: String, onResult: (List<Child>?) -> Unit) {
    ArtistRepository().getArtistAllSongs(artistId, object : ArtistRepository.ArtistSongsCallback {
        override fun onSongsCollected(songs: List<Child>?) = onResult(songs)
    })
}
