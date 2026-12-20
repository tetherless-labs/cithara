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
        outcomeOf(checkNotNull(job).await())
    }

    internal companion object {
        /**
         * The classified answer kept as it was: the outbox decides on its meaning, and a refusal stores its code.
         * A refusal comes back as the outcome that [OutboxWriteClient.classify] maps to the same refusal again (43 as
         * [ApiOutcome.AuthConflict], an HTTP status as [ApiOutcome.Http]), so [FavoriteOutcomePolicy.definitiveRefusal]
         * can keep its reason. A refused 43 is not a sign-in answer: only the sign-in results ask for a sign-in.
         */
        fun outcomeOf(result: WriteResult): ApiOutcome = when (result) {
            is WriteResult.Confirmed -> ApiOutcome.Ok
            is WriteResult.AuthenticationRequired -> when (result.code) {
                "SUBSONIC_41", "SUBSONIC_42" -> ApiOutcome.MethodRefused(result.code.removePrefix("SUBSONIC_").toInt())
                "SUBSONIC_44" -> ApiOutcome.AuthConflict(44)
                else -> ApiOutcome.WrongCredentials
            }
            is WriteResult.Refused -> when (result.code) {
                "SUBSONIC_70" -> ApiOutcome.NotFound
                "SUBSONIC_50" -> ApiOutcome.NotAuthorized
                "SUBSONIC_10" -> ApiOutcome.MissingParameter
                "SUBSONIC_20", "SUBSONIC_30" -> ApiOutcome.VersionMismatch(result.code.removePrefix("SUBSONIC_").toInt())
                "SUBSONIC_43" -> ApiOutcome.AuthConflict(43)
                "NOT_SUPPORTED" -> ApiOutcome.NotSupported
                else -> result.code.removePrefix("HTTP_").takeIf { result.code.startsWith("HTTP_") }?.toIntOrNull()?.let { ApiOutcome.Http(it) }
                    ?: result.code.removePrefix("SUBSONIC_").takeIf { result.code.startsWith("SUBSONIC_") }?.toIntOrNull()
                        ?.let { ApiOutcome.ServerError(it, null) }
                    ?: ApiOutcome.Malformed
            }
            is WriteResult.Retryable -> when (result.code) {
                "OFFLINE" -> ApiOutcome.CacheOnly
                "HTTP_429" -> ApiOutcome.Http(429)
                else -> ApiOutcome.Network(IOException())
            }
            is WriteResult.Uncertain -> ApiOutcome.Network(IOException())
        }
    }
}
