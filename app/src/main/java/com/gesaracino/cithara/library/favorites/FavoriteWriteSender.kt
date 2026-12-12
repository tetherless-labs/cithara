package com.gesaracino.cithara.library.favorites

import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.subsonic.Subsonic
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import java.io.IOException

/** Send the persisted decision through B02, bound to the queue's captured server. */
class FavoriteWriteSender(private val client: OutboxWriteClient, private val changes: ServerChangeCounter) {
    suspend fun send(serverId: String, row: Favorite, epoch: Long): ApiOutcome = coroutineScope {
        val parameter = when {
            row.songId != null -> "id" to row.songId
            row.albumId != null -> "albumId" to row.albumId
            row.artistId != null -> "artistId" to row.artistId
            else -> return@coroutineScope ApiOutcome.Malformed
        }
        var captured: Subsonic? = null
        if (!changes.commitIfCurrentSuspending(serverId, epoch) { captured = client.prepare(serverId) }) {
            return@coroutineScope ApiOutcome.CacheOnly
        }
        val prepared = captured ?: return@coroutineScope ApiOutcome.CacheOnly
        var job: kotlinx.coroutines.Deferred<WriteResult>? = null
        if (!changes.deliverIfCurrent(serverId, epoch, Runnable {
            job = async(start = CoroutineStart.UNDISPATCHED) {
                client.sendPrepared(serverId, row.timestamp.toString(),
                    if (row.toStar) WriteOperation.STAR else WriteOperation.UNSTAR, listOf(parameter), prepared)
            }
        })) return@coroutineScope ApiOutcome.CacheOnly
        val result = checkNotNull(job).await()
        when (result) {
            is WriteResult.Confirmed -> ApiOutcome.Ok
            is WriteResult.AuthenticationRequired -> ApiOutcome.WrongCredentials
            is WriteResult.Refused -> when (result.code) {
                "SUBSONIC_70" -> ApiOutcome.NotFound
                "NOT_SUPPORTED" -> ApiOutcome.NotSupported
                "SUBSONIC_10" -> ApiOutcome.MissingParameter
                else -> ApiOutcome.NotAuthorized
            }
            is WriteResult.Retryable -> if (result.code == "OFFLINE") ApiOutcome.CacheOnly else ApiOutcome.Network(IOException())
            is WriteResult.Uncertain -> ApiOutcome.Network(IOException())
        }
    }
}
