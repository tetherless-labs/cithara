package com.gesaracino.cithara.library.radio

import androidx.annotation.Keep
import com.gesaracino.cithara.library.outbox.OutboxDelivery
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.subsonic.capability.AnswerEvidence
import com.gesaracino.cithara.subsonic.capability.AnswerEvidenceClassifier
import com.gesaracino.cithara.subsonic.capability.CapabilityState
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import kotlinx.coroutines.CancellationException
import retrofit2.awaitResponse

@Keep
data class RadioStationValue(val id: String, val name: String, val stream: String, val homepage: String?)

sealed interface RadioRead {
    data class Fresh(val stations: List<RadioStationValue>) : RadioRead
    data object Authentication : RadioRead
    /** The server answered that this user may not do this (Subsonic error 50). */
    data object NotAuthorized : RadioRead
    /** The server refused the request for another reason (HTTP 403, another client error, Subsonic error 10, 20, 30, 43 or 60). */
    data object Refused : RadioRead
    /** The device cannot reach the server now (no answer, or only a cached one). */
    data object Unavailable : RadioRead
    /** The server answered, but not usefully (any error, a missing route, an unreadable answer): temporarily unavailable. */
    data object ServerProblem : RadioRead
    /** The server has no internet radio: its API version or its documentation says so. Nothing was asked. */
    data object Unsupported : RadioRead
}

/**
 * A cached list cannot prove that a new station was created. A failed answer is never read as "not supported":
 * only the documented API version or a documented server limit gives [RadioRead.Unsupported], and only a
 * usable list ([RadioRead.Fresh]) is remembered. An ok answer without the list's container, or with the list
 * sent as `null`, proves nothing about the stations ([RadioRead.ServerProblem]); `{}` is an empty list.
 *
 * What a failed answer means is the rule of every read that precedes a write ([OutboxWriteClient.classifyPreRead]):
 * sign-in, a refusal, or a problem that may pass. "Not found" (error 70) is not a refusal of a list.
 */
class RadioSnapshotReader(
    private val factory: LibraryRemoteDataSourceFactory,
    private val capabilities: (String) -> OperationCapabilities = { RadioCapabilities.forServer(it) },
) {
    suspend fun read(server: String): RadioRead {
        val operations = capabilities(server)
        if (operations.state(RadioCapabilities.LIST) == CapabilityState.NOT_SUPPORTED) return RadioRead.Unsupported
        return try {
            // Inside a claimed delivery the captured client is used and the request starts only while the claim's epoch holds.
            val call = OutboxDelivery.clientFor(server, factory::clientForServer)?.internetRadioClient?.internetRadioStationsFresh
                ?: return RadioRead.Unavailable
            val response = OutboxDelivery.started(server) { call.awaitResponse() } ?: return RadioRead.Unavailable
            val evidence = AnswerEvidenceClassifier.classify(response)
            val result = when (evidence) {
                AnswerEvidence.Ok -> fresh(response)
                AnswerEvidence.CacheOnly, AnswerEvidence.Network -> RadioRead.Unavailable
                else -> failed(response)
            }
            if (result is RadioRead.Fresh) {
                OutboxDelivery.recordIfCurrent(server) { operations.record(RadioCapabilities.LIST, evidence) }
            }
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            when (AnswerEvidenceClassifier.classify(e)) {
                AnswerEvidence.Network -> RadioRead.Unavailable
                else -> RadioRead.ServerProblem
            }
        }
    }

    private fun failed(response: retrofit2.Response<com.gesaracino.cithara.subsonic.base.ApiResponse>): RadioRead =
        when (val result = OutboxWriteClient.classifyPreRead("", ApiOutcomeClassifier.DEFAULT.classify(response))) {
            is WriteResult.AuthenticationRequired -> RadioRead.Authentication
            is WriteResult.Refused -> when (result.code) {
                "SUBSONIC_50" -> RadioRead.NotAuthorized
                "SUBSONIC_70" -> RadioRead.ServerProblem
                else -> RadioRead.Refused
            }
            else -> RadioRead.ServerProblem
        }

    // An ok answer from the cache says nothing about the server now (Unavailable); an ok answer whose stations
    // cannot be used is a problem of the server's answer.
    private fun fresh(response: retrofit2.Response<com.gesaracino.cithara.subsonic.base.ApiResponse>): RadioRead {
        if (response.raw().networkResponse == null || response.raw().cacheResponse != null) return RadioRead.Unavailable
        val wrapper = response.body()?.subsonicResponse?.internetRadioStations
        if (wrapper == null || wrapper.sentAsNull("internetRadioStation")) return RadioRead.ServerProblem
        val stations = wrapper.internetRadioStations.orEmpty().map { item ->
            val id = item.id?.takeIf { it.isNotBlank() } ?: return RadioRead.ServerProblem
            val name = item.name?.takeIf { it.isNotBlank() } ?: return RadioRead.ServerProblem
            val stream = item.streamUrl?.takeIf { it.isNotBlank() } ?: return RadioRead.ServerProblem
            RadioStationValue(id, name, stream, item.homePageUrl?.trim()?.takeIf { it.isNotEmpty() })
        }
        return if (stations.map { it.id }.toSet().size != stations.size) RadioRead.ServerProblem else RadioRead.Fresh(stations)
    }
}
