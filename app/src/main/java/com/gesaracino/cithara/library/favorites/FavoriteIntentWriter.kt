package com.gesaracino.cithara.library.favorites

import androidx.room.withTransaction
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.util.FavoriteRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.function.Consumer
import kotlin.coroutines.cancellation.CancellationException

data class FavoriteSaveResult(val saved: Boolean, val current: Boolean)

/** Ordered capture of user intent. A Room projection and its legacy-compatible queue row commit together. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class FavoriteIntentWriter(
    private val db: AppDatabase,
    private val changes: ServerChangeCounter,
    private val requestFlush: () -> Unit,
    private val scope: CoroutineScope = AppCoroutines.applicationScope,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val now: () -> Long = System::currentTimeMillis,
    private val activeServer: () -> String? = ActiveServer::current,
) {
    private data class Intent(val server: String, val epoch: Long, val song: String?, val album: String?,
        val artist: String?, val star: Boolean, val record: FavoriteRegistry.Record?, val callback: Consumer<FavoriteSaveResult>?)
    private val pending = Channel<Intent>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (intent in pending) {
                val saved = try { persist(intent) } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
                if (!saved) FavoriteRegistry.withdraw(intent.record)
                withContext(dispatchers.main) {
                    val current = intent.record == null || FavoriteRegistry.isLatest(intent.record)
                    val result = FavoriteSaveResult(saved, current)
                    if (activeServer() != intent.server ||
                        !changes.deliverIfCurrent(intent.server, intent.epoch, Runnable { intent.callback?.accept(result) })) {
                        intent.callback?.accept(FavoriteSaveResult(false, current))
                    }
                }
                if (saved) requestFlush()
            }
        }.invokeOnCompletion { pending.close(it) }
    }

    fun enqueue(server: String, epoch: Long, song: String?, album: String?, artist: String?, star: Boolean,
        record: FavoriteRegistry.Record?, callback: Consumer<FavoriteSaveResult>?) {
        if (listOf(song, album, artist).count { !it.isNullOrBlank() } != 1 ||
            !pending.trySend(Intent(server, epoch, song, album, artist, star, record, callback)).isSuccess) {
            FavoriteRegistry.withdraw(record)
            android.os.Handler(android.os.Looper.getMainLooper()).post { callback?.accept(FavoriteSaveResult(false, true)) }
        }
    }

    /**
     * Drops every queued like or unlike of one item on the person's request (the list of waiting changes), in the
     * server's epoch fence: the queue rows go and the saved starred state goes back to what it was before the first
     * of them (the opposite of what that one asked), in one transaction. The in-memory taps are struck as after a
     * refusal ([FavoriteRegistry.acknowledge] with `false`). An unlike that is dropped restores the starred time as
     * the time of that row, as the true one is not saved; the next starred read of the server corrects it.
     * [itemKey] is [Favorite.itemKey]. False when no row of the item was queued.
     */
    suspend fun discard(server: String, epoch: Long, itemKey: String): Boolean {
        var dropped: List<Favorite> = emptyList()
        changes.commitIfCurrentSuspending(server, epoch) {
            withContext(dispatchers.io) {
                db.withTransaction {
                    val rows = db.favoriteDao().getForServer(server).filter { it.itemKey() == itemKey }
                    if (rows.isEmpty()) return@withTransaction
                    val first = rows.first()
                    val starred = if (first.toStar) null else first.timestamp
                    when {
                        first.songId != null -> db.librarySongDao().setStarred(server, first.songId, starred)
                        first.albumId != null -> db.libraryAlbumDao().setStarred(server, first.albumId, starred)
                        first.artistId != null -> db.libraryArtistDao().setStarred(server, first.artistId, starred)
                    }
                    rows.forEach { db.favoriteDao().delete(it) }
                    FavoriteMutationVersion.changed(server)
                    dropped = rows
                }
            }
        }
        dropped.forEach { FavoriteRegistry.acknowledge(server, it.timestamp, false) }
        return dropped.isNotEmpty()
    }

    private suspend fun persist(intent: Intent): Boolean {
        var saved = false
        changes.commitIfCurrentSuspending(intent.server, intent.epoch) {
            withContext(dispatchers.io) {
                var registered: Long? = null
                try {
                    db.withTransaction {
                        if (db.serverDao().getById(intent.server) != null) {
                            val previous = db.favoriteDao().maxTimestamp()
                            check(previous < Long.MAX_VALUE)
                            val stamp = maxOf(now(), previous + 1)
                            val starred = if (intent.star) stamp else null
                            when {
                                intent.song != null -> db.librarySongDao().setStarred(intent.server, intent.song, starred)
                                intent.album != null -> db.libraryAlbumDao().setStarred(intent.server, intent.album, starred)
                                intent.artist != null -> db.libraryArtistDao().setStarred(intent.server, intent.artist, starred)
                            }
                            db.favoriteDao().insert(Favorite(stamp, intent.song, intent.album, intent.artist, intent.star, intent.server))
                            FavoriteRegistry.queued(intent.server, stamp, intent.record)
                            registered = stamp
                            FavoriteMutationVersion.changed(intent.server)
                            saved = true
                        }
                    }
                } catch (e: Throwable) {
                    registered?.let { FavoriteRegistry.discardQueued(intent.server, it) }
                    throw e
                }
            }
        }
        return saved
    }
}

/** Java entry point: capture server identity, epoch and optimistic state before posting the intent. */
object FavoriteIntentBridge {
    @JvmStatic fun enqueue(song: String?, album: String?, artist: String?, star: Boolean, callback: Consumer<Boolean>?) {
        enqueueWithStatus(song, album, artist, star, Consumer { callback?.accept(it.saved) })
    }

    @JvmStatic @Synchronized fun enqueueWithStatus(song: String?, album: String?, artist: String?, star: Boolean,
        callback: Consumer<FavoriteSaveResult>?) {
        val server = ActiveServer.current()
        if (server == null || listOf(song, album, artist).count { !it.isNullOrBlank() } != 1) {
            android.os.Handler(android.os.Looper.getMainLooper()).post { callback?.accept(FavoriteSaveResult(false, true)) }; return
        }
        val kind = when { song != null -> FavoriteRegistry.Kind.SONG; album != null -> FavoriteRegistry.Kind.ALBUM; else -> FavoriteRegistry.Kind.ARTIST }
        val id = song ?: album ?: artist
        val record = FavoriteRegistry.set(kind, id, star)
        LibraryGraph.favoriteIntentWriter.enqueue(server, LibraryGraph.serverChangeCounter.current(server), song, album, artist, star, record, callback)
    }
}
