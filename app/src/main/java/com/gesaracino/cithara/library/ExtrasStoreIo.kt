package com.gesaracino.cithara.library

import android.util.Log
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.function.Consumer
import kotlin.coroutines.cancellation.CancellationException

/**
 * The rules the stores of the saved page extras (`ArtistExtrasStore`, `AlbumExtrasStore`) have in
 * common, so that each store holds only what is its own (which table, which JSON):
 *
 * - **Kill switch.** With [enabled] false nothing is read or saved, and [serverIdForRequest] is null.
 * - **Reads** run off the main thread and never throw but for the caller's own cancellation: a
 *   value that cannot be read is "nothing saved". The logs hold exception class names only.
 * - **Async reads** are delivered to the callback on the main thread, exactly once, and a copy of
 *   another server is never delivered ([deliver]).
 * - **Saves** start on the calling thread in call order, so the answer of a later request is never
 *   overwritten by an earlier one that finished after it, and they are dropped when the active
 *   server is not the one the request was sent for (D-10).
 *
 * @param subject what the extras belong to ("artist", "album"), for the log lines
 * @param activeServerId the id of the active server (`ActiveServer.current`)
 */
internal class ExtrasStoreIo(
    private val tag: String,
    private val subject: String,
    private val activeServerId: () -> String?,
    val enabled: Boolean,
    private val scope: CoroutineScope,
    private val dispatchers: DispatcherProvider,
    private val changes: ServerChangeCounter,
) {
    private val writeOrder = Mutex()
    fun changeCount(serverId: String): Long = changes.current(serverId)
    fun isCurrent(serverId: String, count: Long): Boolean = activeServerId() == serverId && changes.current(serverId) == count
    fun deliverIfCurrent(serverId: String?, count: Long, delivery: Runnable): Boolean {
        if (serverId == null) { delivery.run(); return true }
        return changes.deliverIfCurrent(serverId, count, Runnable {
            if (activeServerId() == serverId) delivery.run()
        })
    }

    /**
     * The server a request is being sent for: read it when the request is sent, and pass it to the
     * reads and saves of its answer. Null without an active server, and with the kill switch off:
     * the page then reads and saves nothing.
     */
    fun serverIdForRequest(): String? = if (enabled) activeServerId() else null

    /** Reads one saved part off the main thread: null when [read] gives null, throws, or the switch is off. */
    suspend fun <T> read(what: String, read: suspend () -> T?): T? {
        if (!enabled) return null
        return try {
            withContext(dispatchers.io) { read() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // An unreadable value (or a failed read) is "nothing saved": the page loads from the server as before.
            Log.d(tag, "saved $subject $what not read (${e.javaClass.simpleName})")
            null
        }
    }

    /** Writes one part on the IO dispatcher; a failed write is logged and dropped. */
    suspend fun write(what: String, write: suspend () -> Unit) {
        if (!enabled) return
        try {
            withContext(dispatchers.io) { write() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(tag, "$subject $what not saved (${e.javaClass.simpleName})")
        }
    }

    /**
     * Reads with [read] and delivers the value to [callback] on the main thread, exactly once: the
     * value, or null when nothing is saved or readable, with the kill switch off, or when the active
     * server is no longer [serverId].
     */
    fun <T> readAsync(serverId: String, callback: Consumer<T?>, read: suspend () -> T?) {
        val count = changes.current(serverId)
        scope.launch {
            val saved = read()
            withContext(dispatchers.main) {
                changes.deliverIfCurrent(serverId, count, Runnable {
                    callback.accept(if (activeServerId() == serverId) saved else null)
                })
            }
        }
    }

    /**
     * Runs [save] in call order and returns at once, unless the kill switch is off or the active
     * server is not [serverId]. Call it on the main thread.
     */
    fun saveInOrder(serverId: String, count: Long, save: suspend () -> Unit) {
        if (!enabled || activeServerId() != serverId) return
        // UNDISPATCHED: the lock is taken here, in call order; the write itself runs on the IO dispatcher.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            writeOrder.withLock {
                try {
                    withContext(dispatchers.io) {
                        changes.commitIfCurrentSuspending(serverId, count) {
                            if (activeServerId() == serverId) save()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.d(tag, "$subject not saved (${e.javaClass.simpleName})")
                }
            }
        }
    }
}
