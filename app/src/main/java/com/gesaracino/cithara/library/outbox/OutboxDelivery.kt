package com.gesaracino.cithara.library.outbox

import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.subsonic.Subsonic
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * What one claimed delivery carries while its handler runs, with no lock held and no transaction open (see
 * [OutboxStore.claim]). It travels in the coroutine context of the handler call, so every request of the operation,
 * the preliminary and the reconciliation reads included, finds it without a parameter in every handler and reader.
 *
 * - [client] is the server client captured at the claim: a request never resolves the server row again, so an edit of
 *   the server to another address or account cannot redirect the request of the old row. Null only when the store has no
 *   client source (stand-in handlers in unit tests); the sites then resolve the client themselves.
 * - [epoch] is the server epoch of the claim. A request is started only while it still holds ([start]), and a side
 *   effect that belongs to the library the claim was made for is recorded only while it still holds ([recordIfCurrent]).
 *
 * A request already dispatched reached the server it was made for, which is intended; its answer is discarded at the
 * commit when the epoch changed.
 */
class OutboxDelivery(
    val serverId: String,
    val epoch: Long,
    val client: Subsonic?,
    private val changes: ServerChangeCounter,
) : AbstractCoroutineContextElement(OutboxDelivery) {
    companion object Key : CoroutineContext.Key<OutboxDelivery> {
        /** The delivery of the handler call that is running, when it is for [serverId]. */
        suspend fun current(serverId: String): OutboxDelivery? =
            currentCoroutineContext()[Key]?.takeIf { it.serverId == serverId }

        /** The client captured at the claim, or the one [fallback] resolves outside a delivery. */
        suspend fun clientFor(serverId: String, fallback: suspend (String) -> Subsonic?): Subsonic? =
            current(serverId)?.client ?: fallback(serverId)

        /**
         * Starts [request], undispatched like the likes' sender, inside the epoch check of the running delivery for
         * [serverId]; null when the epoch changed (nothing was dispatched). Outside a delivery it just runs [request].
         */
        suspend fun <T : Any> started(serverId: String, request: suspend () -> T): T? {
            val delivery = current(serverId)
            return if (delivery == null) request() else delivery.start(request)
        }

        /**
         * Runs [record] (a side effect of an answer on the server's own state, such as a capability record) only while the
         * epoch of the running delivery holds. Outside a delivery it just runs. False when it was not run.
         */
        suspend fun recordIfCurrent(serverId: String, record: () -> Unit): Boolean {
            val delivery = current(serverId) ?: run { record(); return true }
            return delivery.changes.deliverIfCurrent(serverId, delivery.epoch, Runnable(record))
        }
    }

    suspend fun <T : Any> start(request: suspend () -> T): T? = coroutineScope {
        var job: Deferred<T>? = null
        if (!changes.deliverIfCurrent(serverId, epoch, Runnable { job = async(start = CoroutineStart.UNDISPATCHED) { request() } })) null
        else checkNotNull(job).await()
    }
}
