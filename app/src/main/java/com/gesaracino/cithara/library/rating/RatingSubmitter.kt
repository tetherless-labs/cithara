package com.gesaracino.cithara.library.rating

import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.function.Consumer

fun interface RatingSubmission {
    fun submit(type: RatingItemType, id: String, rating: Int, result: Consumer<Boolean>)

    fun submit(target: RatingTarget?, type: RatingItemType, id: String, rating: Int, result: Consumer<Boolean>) =
        submit(type, id, rating, result)

    fun captureTarget(): RatingTarget? = null

    fun observe(target: RatingTarget, type: RatingItemType, id: String): LiveData<RatingState?> = MutableLiveData(null)
}

data class RatingTarget(val serverId: String, val epoch: Long)

/** Java entry point: capture the destination and its epoch before asynchronous persistence. */
object RatingSubmitter : RatingSubmission {
    private val submissions = Mutex()

    override fun captureTarget(): RatingTarget? {
        val server = ActiveServer.current() ?: return null
        return RatingTarget(server, LibraryGraph.serverChangeCounter.current(server))
    }

    override fun observe(target: RatingTarget, type: RatingItemType, id: String): LiveData<RatingState?> =
        LibraryGraph.ratingOutbox.observe(target.serverId, target.epoch, type, id)

    override fun submit(type: RatingItemType, id: String, rating: Int, result: Consumer<Boolean>) {
        submit(captureTarget(), type, id, rating, result)
    }

    override fun submit(target: RatingTarget?, type: RatingItemType, id: String, rating: Int, result: Consumer<Boolean>) {
        if (target == null) { result.accept(false); return }
        val server = target.serverId
        val epoch = target.epoch
        AppCoroutines.applicationScope.launch(start = CoroutineStart.UNDISPATCHED) {
          submissions.withLock {
            val saved = try {
                LibraryGraph.ratingOutbox.enqueue(server, epoch, type, id, rating, System.currentTimeMillis())
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
              catch (_: Exception) { false }
            withContext(DefaultDispatcherProvider.main) {
                LibraryGraph.serverChangeCounter.deliverIfCurrent(server, epoch, Runnable {
                    if (ActiveServer.current() == server) result.accept(saved)
                })
            }
          }
        }
    }
}
