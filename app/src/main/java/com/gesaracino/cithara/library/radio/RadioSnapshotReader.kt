package com.gesaracino.cithara.library.radio

import androidx.annotation.Keep
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.subsonic.profile.Capabilities
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import kotlinx.coroutines.CancellationException
import retrofit2.awaitResponse

@Keep
data class RadioStationValue(val id: String, val name: String, val stream: String, val homepage: String?)

sealed interface RadioRead {
    data class Fresh(val stations: List<RadioStationValue>) : RadioRead
    data object Authentication : RadioRead
    data object Unavailable : RadioRead
}

/** A cached list cannot prove that a new station was created. */
class RadioSnapshotReader(private val factory: LibraryRemoteDataSourceFactory) {
    suspend fun read(server: String): RadioRead {
        val capabilities = Capabilities(serverId = { server })
        if (!capabilities.shouldCall("getInternetRadioStations")) return RadioRead.Unavailable
        return try {
            val response = factory.clientForServer(server)?.internetRadioClient?.internetRadioStationsFresh?.awaitResponse()
                ?: return RadioRead.Unavailable
            val outcome = ApiOutcomeClassifier.DEFAULT.classify(response)
            capabilities.record("getInternetRadioStations", outcome)
            if (outcome is ApiOutcome.WrongCredentials || outcome is ApiOutcome.MethodRefused || outcome is ApiOutcome.AuthConflict ||
                (outcome is ApiOutcome.Http && outcome.status in listOf(401, 403))) return RadioRead.Authentication
            if (outcome !is ApiOutcome.Ok || response.raw().networkResponse == null || response.raw().cacheResponse != null) return RadioRead.Unavailable
            val list = response.body()?.subsonicResponse?.internetRadioStations?.internetRadioStations.orEmpty()
            val stations = list.map { item ->
                val id = item.id?.takeIf { it.isNotBlank() } ?: return RadioRead.Unavailable
                val name = item.name?.takeIf { it.isNotBlank() } ?: return RadioRead.Unavailable
                val stream = item.streamUrl?.takeIf { it.isNotBlank() } ?: return RadioRead.Unavailable
                RadioStationValue(id, name, stream, item.homePageUrl?.trim()?.takeIf { it.isNotEmpty() })
            }
            if (stations.map { it.id }.toSet().size != stations.size) RadioRead.Unavailable else RadioRead.Fresh(stations)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            RadioRead.Unavailable
        }
    }
}
