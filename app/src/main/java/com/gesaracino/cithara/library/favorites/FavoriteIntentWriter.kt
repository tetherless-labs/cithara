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
                    revertProjection(server, rows.first())
                    rows.forEach { db.favoriteDao().delete(it) }
                    FavoriteMutationVersion.changed(server)
                    dropped = rows
                }
            }
        }
        dropped.forEach { FavoriteRegistry.acknowledge(server, it.timestamp, false) }
        return dropped.isNotEmpty()
    }

    /**
     * Puts the saved starred state of the item of [first], the oldest queued row of the item, back to the last state
     * the server confirmed: the opposite of what that row asked for. An unlike that is reverted restores the starred
     * time as the time of that row, as the true one is not saved; the next starred read corrects it. Inside a transaction.
     */
    private suspend fun revertProjection(server: String, first: Favorite) {
        val starred = if (first.toStar) null else first.timestamp
        when {
            first.songId != null -> db.librarySongDao().setStarred(server, first.songId, starred)
            first.albumId != null -> db.libraryAlbumDao().setStarred(server, first.albumId, starred)
            first.artistId != null -> db.libraryArtistDao().setStarred(server, first.artistId, starred)
        }
    }

    /**
     * The server definitively refused [row] with [code]: the row stays, marked refused, so it is never sent
     * again by itself and the list of waiting changes shows it as "Not accepted"; the saved starred state goes back to the
     * last confirmed one and the in-memory taps are struck. Applies to exactly [row]: false (nothing changed) when the row is
     * gone, already refused, or a newer like or unlike of the item exists (a late refusal never overwrites a newer
     * intent). Older rows of the item are superseded by the refused one and go with it. In the server's epoch fence.
     */
    suspend fun refuse(server: String, epoch: Long, row: Favorite, code: String): Boolean {
        var refused: List<Favorite> = emptyList()
        changes.commitIfCurrentSuspending(server, epoch) {
            withContext(dispatchers.io) {
                db.withTransaction {
                    val rows = db.favoriteDao().getForServer(server).filter { it.itemKey() == row.itemKey() }
                    val current = rows.firstOrNull { it.timestamp == row.timestamp } ?: return@withTransaction
                    if (current.refusalCode != null || rows.any { it.timestamp > row.timestamp }) return@withTransaction
                    if (db.favoriteDao().markRefused(server, row.timestamp, code) != 1) return@withTransaction
                    revertProjection(server, rows.first())
                    rows.filter { it.timestamp < row.timestamp }.forEach { db.favoriteDao().delete(it) }
                    FavoriteMutationVersion.changed(server)
                    refused = rows
                }
            }
        }
        refused.forEach { FavoriteRegistry.acknowledge(server, it.timestamp, false) }
        return refused.isNotEmpty()
    }

    /**
     * "Try again" on a refused like (the list of waiting changes): hands the item's newest row back for sending and shows
     * the state it asked for again. Safe: a star or an unstar sets a value, so a repeat ends the same. False when the item
     * has no refused row (gone, replaced, or not refused). A newer row of the item is not touched.
     */
    suspend fun retry(server: String, epoch: Long, itemKey: String): Boolean {
        var done = false
        changes.commitIfCurrentSuspending(server, epoch) {
            withContext(dispatchers.io) {
                db.withTransaction {
                    val newest = db.favoriteDao().getForServer(server).filter { it.itemKey() == itemKey }.maxByOrNull { it.timestamp }
                        ?: return@withTransaction
                    if (newest.refusalCode == null) return@withTransaction
                    if (db.favoriteDao().clearRefusal(server, newest.timestamp) != 1) return@withTransaction
                    val starred = if (newest.toStar) newest.timestamp else null
                    when {
                        newest.songId != null -> db.librarySongDao().setStarred(server, newest.songId, starred)
                        newest.albumId != null -> db.libraryAlbumDao().setStarred(server, newest.albumId, starred)
                        newest.artistId != null -> db.libraryArtistDao().setStarred(server, newest.artistId, starred)
                    }
                    FavoriteMutationVersion.changed(server)
                    done = true
                }
            }
        }
        if (done) requestFlush()
        return done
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
