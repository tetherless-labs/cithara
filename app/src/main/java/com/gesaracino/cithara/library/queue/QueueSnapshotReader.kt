package com.gesaracino.cithara.library.queue

import androidx.annotation.Keep
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.library.outbox.OutboxDelivery
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.subsonic.RetrofitClient
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import retrofit2.Retrofit
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.ResponseBody
import retrofit2.Call
import retrofit2.Response
import retrofit2.awaitResponse
import retrofit2.http.GET
import retrofit2.http.Headers
import retrofit2.http.Url

@Keep
data class QueueSnapshot(val ids: List<String>, val current: String?, val position: Long?, val changed: String? = null) {
    /**
     * Whether this answer of the server is the queue [expected]. "position" is optional in the answer and some servers
     * leave it out when it is 0, so a missing one stands for an expected 0 and for no other position.
     */
    fun sameContent(expected: QueueSnapshot) = ids == expected.ids && current == expected.current &&
        (position == expected.position || (position == null && expected.position == 0L))
}

sealed interface QueueRead {
    data class Fresh(val snapshot: QueueSnapshot) : QueueRead
    data object Authentication : QueueRead
    /** A conclusive refusal of the read, with its classified [code]: asking again would get the same. */
    data class Refused(val code: String) : QueueRead
    data object Unavailable : QueueRead
}

internal interface QueueReadService {
    @Headers("Cache-Control: no-cache, no-store") @GET fun read(@Url url: String): Call<ResponseBody>
}

/** A saved queue used for overwrite decisions must come directly from the captured server. */
class QueueSnapshotReader internal constructor(
    private val clientForServer: suspend (String) -> Subsonic?,
    private val retrofitForClient: (Subsonic) -> Retrofit,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
) {
    constructor(factory: LibraryRemoteDataSourceFactory) : this(factory::clientForServer, cachedRetrofit())
    suspend fun read(server: String): QueueRead {
        // Inside a claimed delivery: the captured client, and the request starts only while the claim's epoch holds.
        val client = OutboxDelivery.clientFor(server, clientForServer) ?: return QueueRead.Unavailable
        return OutboxDelivery.started(server) { fetch(client) } ?: QueueRead.Unavailable
    }

    private suspend fun fetch(client: Subsonic): QueueRead {
        return withContext(dispatchers.io) {
            try {
                val url = client.url.toHttpUrl().newBuilder().addPathSegment("getPlayQueue")
                client.params.forEach { (key, value) -> url.addQueryParameter(key, value) }
                val response = retrofitForClient(client).create(QueueReadService::class.java).read(url.build().toString()).awaitResponse()
                if (response.raw().networkResponse == null || response.raw().cacheResponse != null) return@withContext QueueRead.Unavailable
                if (!response.isSuccessful) {
                    // The classifier reads a code from the start of the error body; a specific code wins over the status.
                    val error = Response.error<ApiResponse>(checkNotNull(response.errorBody()), response.raw())
                    return@withContext failed(ApiOutcomeClassifier.DEFAULT.classify(error))
                }
                val body = response.body()?.use { it.string() } ?: return@withContext QueueRead.Unavailable
                parse(body)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                QueueRead.Unavailable
            }
        }
    }

    companion object {
        private fun cachedRetrofit(): (Subsonic) -> Retrofit {
            val clients = WeakHashMap<Subsonic, WeakReference<Retrofit>>()
            return { client -> synchronized(clients) {
                clients[client]?.get() ?: RetrofitClient(client).retrofit.also { clients[client] = WeakReference(it) }
            } }
        }

        /** What the classification of a failed read before a write says, as for every other such read. */
        private fun failed(outcome: ApiOutcome): QueueRead =
            when (val result = OutboxWriteClient.classifyPreRead("", outcome)) {
                is WriteResult.AuthenticationRequired -> QueueRead.Authentication
                is WriteResult.Refused -> QueueRead.Refused(result.code)
                else -> QueueRead.Unavailable
            }

        /** Only documented empty shapes and complete, parseable queue entries are accepted. */
        internal fun parse(body: String): QueueRead {
            return try {
            val wrapper = JsonParser.parseString(body).asJsonObject.getAsJsonObject("subsonic-response") ?: return QueueRead.Unavailable
            if (wrapper.get("status")?.asString != "ok") {
                val code = wrapper.getAsJsonObject("error")?.get("code")?.asInt
                return failed(ApiOutcomeClassifier.DEFAULT.forSubsonicError(code, null))
            }
            val value = wrapper.get("playQueue")
            if (value == null || value.isJsonNull || (value.isJsonArray && value.asJsonArray.size() == 0)) {
                return QueueRead.Fresh(QueueSnapshot(emptyList(), null, null))
            }
            if (!value.isJsonObject) return QueueRead.Unavailable
            val queue = value.asJsonObject
            val entries = queue.get("entry")
            val items = when {
                entries == null || entries.isJsonNull -> emptyList()
                entries.isJsonArray -> entries.asJsonArray.toList()
                entries.isJsonObject -> listOf(entries)
                else -> return QueueRead.Unavailable
            }
            val ids = items.map {
                if (!it.isJsonObject) return QueueRead.Unavailable
                val id = it.asJsonObject.get("id")
                if (id == null || !id.isJsonPrimitive || !id.asJsonPrimitive.isString || id.asString.isBlank()) return QueueRead.Unavailable
                id.asString
            }
            if (ids.isEmpty()) {
                val current = queue.get("current")
                if (current != null && !current.isJsonNull) return QueueRead.Unavailable
                val position = queue.get("position")
                if (position != null && !position.isJsonNull && position.asString.toDoubleOrNull() != 0.0) return QueueRead.Unavailable
                return QueueRead.Fresh(QueueSnapshot(emptyList(), null, null))
            }
            fun optionalString(obj: JsonObject, key: String): String? {
                val item = obj.get(key) ?: return null
                if (item.isJsonNull) return null
                require(item.isJsonPrimitive && item.asJsonPrimitive.isString)
                return item.asString
            }
            val current = optionalString(queue, "current")
            val positionValue = queue.get("position")
            val position = if (positionValue == null || positionValue.isJsonNull) null else {
                val raw = positionValue.asString.trim()
                raw.toLongOrNull() ?: raw.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong() ?: return QueueRead.Unavailable
            }
            if (position != null && position < 0) return QueueRead.Unavailable
            QueueRead.Fresh(QueueSnapshot(ids, current, position, optionalString(queue, "changed")))
            } catch (_: Exception) { QueueRead.Unavailable }
        }
    }
}
