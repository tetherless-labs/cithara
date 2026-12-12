package com.gesaracino.cithara.library.queue

import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.library.LibraryGraph
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Java entry point: preserve capture order while Room saves run in the application scope. */
object QueueSnapshotBridge {
    private val tails = mutableMapOf<String, Job>()

    @JvmStatic
    @Synchronized
    fun submit(server: String, epoch: Long, ids: List<String>, current: String?, position: Long) {
        val snapshot = QueueSnapshot(ids.toList(), current, position)
        val previous = tails[server]
        val job = AppCoroutines.applicationScope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            LibraryGraph.queueSnapshotOutbox.enqueue(server, epoch, snapshot)
        }
        tails[server] = job
        job.invokeOnCompletion { synchronized(this) { if (tails[server] === job) tails.remove(server) } }
        job.start()
    }
}
