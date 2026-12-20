package com.gesaracino.cithara.library.radio

import android.os.Handler
import android.os.Looper
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.outbox.ServerAnswer
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.function.Consumer

/** Java screens submit in capture order; completion means the intent was committed locally. */
object RadioOutboxBridge {
    private val tails = mutableMapOf<String, Job>()
    private val main = Handler(Looper.getMainLooper())

    @JvmStatic
    @Synchronized
    fun submit(server: String, epoch: Long, action: String, id: String?, name: String?, stream: String?, homepage: String?, done: Consumer<Boolean>) {
        val previous = tails[server]
        val job = AppCoroutines.applicationScope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            val result = try {
                when (action) {
                    "create" -> LibraryGraph.radioOutbox.create(server, epoch, name.orEmpty(), stream.orEmpty(), homepage) != null
                    "update" -> id != null && LibraryGraph.radioOutbox.edit(server, epoch, id, name.orEmpty(), stream.orEmpty(), homepage)
                    "delete" -> id != null && LibraryGraph.radioOutbox.delete(server, epoch, id)
                    else -> false
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
            main.post {
                // Always answered: a changed server or epoch answers false, so the editor's Save is enabled again.
                ServerAnswer.deliver(LibraryGraph.serverChangeCounter, com.gesaracino.cithara.library.server.ActiveServer::current, server, epoch, result, done)
                if (result) { LibraryGraph.requestOutboxWork() }
            }
        }
        tails[server] = job
        job.invokeOnCompletion { synchronized(this) { if (tails[server] === job) tails.remove(server) } }
        job.start()
    }

    /** Drops the conflicting edit of the station [key] (the revision shown on its card); the server station shows again. */
    @JvmStatic
    fun discard(key: String, revision: String, done: Consumer<Boolean>) {
        val server = com.gesaracino.cithara.library.server.ActiveServer.current()
        if (server == null) { main.post { done.accept(false) }; return }
        val epoch = LibraryGraph.serverChangeCounter.current(server)
        AppCoroutines.applicationScope.launch {
            val result = try { LibraryGraph.radioOutbox.discard(server, epoch, key, revision) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
            main.post {
                done.accept(com.gesaracino.cithara.library.server.ActiveServer.current() == server && result)
            }
        }
    }

    /**
     * Keeps the new station [key] (the revision shown on its card) on this device instead of the server. [done] gets
     * whether it was kept; a station that is not eligible any more (delivery started, or it changed) is left as it is.
     */
    @JvmStatic
    fun keepOnDevice(key: String, revision: String, done: Consumer<Boolean>) {
        val server = com.gesaracino.cithara.library.server.ActiveServer.current()
        if (server == null) { main.post { done.accept(false) }; return }
        val epoch = LibraryGraph.serverChangeCounter.current(server)
        AppCoroutines.applicationScope.launch {
            val result = try { LibraryGraph.radioOutbox.keepOnDevice(server, epoch, key, revision) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
            main.post {
                done.accept(com.gesaracino.cithara.library.server.ActiveServer.current() == server && result)
            }
        }
    }

    @JvmStatic
    fun resolve(server: String, epoch: Long, key: String, revision: String, done: Consumer<Boolean>) {
        AppCoroutines.applicationScope.launch {
            val result = try { LibraryGraph.radioOutbox.resolveCandidate(server, epoch, key, revision) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
            main.post {
                // Always answered: a changed server or epoch answers false, so the editor's Save is enabled again.
                ServerAnswer.deliver(LibraryGraph.serverChangeCounter, com.gesaracino.cithara.library.server.ActiveServer::current, server, epoch, result, done)
                if (result) { LibraryGraph.requestOutboxWork() }
            }
        }
    }
}
