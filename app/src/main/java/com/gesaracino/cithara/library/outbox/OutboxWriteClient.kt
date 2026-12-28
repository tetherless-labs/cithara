package com.gesaracino.cithara.library.outbox

import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.ServerProblem
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.RetrofitClient
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.capability.AnswerEvidence
import com.gesaracino.cithara.subsonic.capability.AnswerEvidenceClassifier
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.RequestBody
import okhttp3.OkHttpClient
import retrofit2.Call
import retrofit2.awaitResponse
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Headers
import retrofit2.http.POST
import retrofit2.http.Url
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.WeakHashMap

/** Only protocol write commands, and the check that precedes one, may be dispatched through this API. */
enum class WriteOperation(val path: String, val supportsFormPost: Boolean = false) {
    STAR("star"), UNSTAR("unstar"), SET_RATING("setRating"), SCROBBLE("scrobble"),
    CREATE_BOOKMARK("createBookmark"), DELETE_BOOKMARK("deleteBookmark"),
    CREATE_PLAYLIST("createPlaylist", true), UPDATE_PLAYLIST("updatePlaylist", true), DELETE_PLAYLIST("deletePlaylist"),
    SAVE_PLAY_QUEUE("savePlayQueue", true), UPDATE_SHARE("updateShare"), DELETE_SHARE("deleteShare"),
    CREATE_INTERNET_RADIO_STATION("createInternetRadioStation"), UPDATE_INTERNET_RADIO_STATION("updateInternetRadioStation"),
    DELETE_INTERNET_RADIO_STATION("deleteInternetRadioStation"), CREATE_PODCAST_CHANNEL("createPodcastChannel"),
    DELETE_PODCAST_CHANNEL("deletePodcastChannel"), DELETE_PODCAST_EPISODE("deletePodcastEpisode"),
    DOWNLOAD_PODCAST_EPISODE("downloadPodcastEpisode"), START_SCAN("startScan"),
    /** Not a write: asks the server before a write that must not be repeated, on the same network-only, one-attempt path. */
    PING("ping"),
}

/** Stable evidence only: never retain request URLs, credentials or exception messages. */
sealed interface WriteResult {
    val revision: String
    val code: String
    data class Confirmed(override val revision: String) : WriteResult { override val code = "OK" }
    /** [notBefore] (epoch millis) overrides the processor's backoff, for a delay a feature chose. */
    data class Retryable(override val revision: String, override val code: String, val notBefore: Long? = null) : WriteResult
    data class AuthenticationRequired(override val revision: String, override val code: String) : WriteResult
    data class Refused(override val revision: String, override val code: String) : WriteResult
    data class Uncertain(override val revision: String, override val code: String) : WriteResult
}

/**
 * For a write that must not be repeated blindly. A 502, 503 or 504 without a Subsonic answer, or a 303, does not prove
 * that the server did not handle the request (RFC 9110 15.6, 15.4.4): the outcome is unknown, although
 * [OutboxWriteClient.classify] keeps these retryable for a write that may be repeated. Every other result is unchanged.
 */
fun WriteResult.forUnrepeatableWrite(): WriteResult =
    if (this is WriteResult.Retryable && code in MAY_HAVE_BEEN_HANDLED) WriteResult.Uncertain(revision, code) else this

private val MAY_HAVE_BEEN_HANDLED = setOf("HTTP_303", "HTTP_502", "HTTP_503", "HTTP_504")

/**
 * Whether this answer to a write says that the server did not carry it out: a sign-in, a refusal, or a failure after
 * which the request was not handled. False for a confirmed write and for one whose outcome is unknown.
 */
fun WriteResult.provesNotCarriedOut(): Boolean =
    this !is WriteResult.Confirmed && forUnrepeatableWrite() !is WriteResult.Uncertain

/**
 * A fresh write answer may identify the resource that the server created. [evidence] is what the same raw answer
 * (or failure) proves about the server, for the features that decide on it; null when nothing was asked or the
 * answer was not fresh. [result] is the same whether or not a feature reads it.
 */
data class PreparedWriteAnswer(val result: WriteResult, val createdPlaylistId: String? = null, val evidence: AnswerEvidence? = null)

internal interface OutboxWriteService {
    @Headers("Cache-Control: no-cache, no-store")
    @GET
    fun get(@Url url: String): Call<ApiResponse>

    @Headers("Cache-Control: no-cache, no-store")
    @POST
    fun post(@Url url: String, @Body body: RequestBody): Call<ApiResponse>
}

/**
 * A single network-only attempt, scoped to the captured server. It never retries or switches
 * transport after dispatch. The caller owns persistence, revision fencing and reconciliation.
 * Payload parameters cannot replace common authentication and protocol metadata.
 */
class OutboxWriteClient internal constructor(
    private val clientForServer: suspend (String) -> Subsonic?,
    private val formPostForServer: (String) -> Boolean,
    private val retrofitForClient: (Subsonic) -> Retrofit,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    /** Told the origin (`scheme://host`, nothing else) a write was redirected to, with the server it was for. */
    private val onAddressRedirect: (serverId: String, origin: String) -> Unit = { _, _ -> },
    /** Told the server a write was confirmed for: the address delivers writes, so a redirect problem is over. */
    private val onWriteConfirmed: (serverId: String) -> Unit = {},
) {
    constructor(factory: LibraryRemoteDataSourceFactory) : this(
        factory::clientForServer,
        { ServerProfileStore().get(it).extensions["formPost"]?.contains(1) == true },
        cachedRetrofit(),
        DefaultDispatcherProvider,
        { serverId, origin ->
            // The problem belongs to the server in use; a write for another server says nothing about it.
            if (serverId == ActiveServer.current()) {
                NetworkGraph.serverReachability.recordServerProblem(ServerProblem.AddressRedirects(origin))
            }
        },
        { serverId ->
            if (serverId == ActiveServer.current()) NetworkGraph.serverReachability.clearAddressRedirects()
        },
    )

    suspend fun send(serverId: String, revision: String, operation: WriteOperation, parameters: List<Pair<String, String>>): WriteResult =
        sendAnswer(serverId, revision, operation, parameters).result

    /**
     * [send], with the evidence of the answer next to the result. Inside a claimed delivery ([OutboxDelivery]) the request
     * uses the client captured at the claim, never the server row as it is now, and starts only while the claim's epoch
     * holds: after a purge or an identity change nothing is dispatched ("SERVER_UNAVAILABLE", which the commit discards).
     */
    suspend fun sendAnswer(serverId: String, revision: String, operation: WriteOperation, parameters: List<Pair<String, String>>): PreparedWriteAnswer {
        require(serverId.isNotBlank() && revision.isNotBlank())
        require(parameters.none { (name, _) -> name.lowercase() in RESERVED }) { "Reserved protocol parameter" }
        val notSent = PreparedWriteAnswer(WriteResult.Retryable(revision, "SERVER_UNAVAILABLE"))
        val client = OutboxDelivery.clientFor(serverId, clientForServer) ?: return notSent
        return OutboxDelivery.started(serverId) { sendPreparedAnswer(serverId, revision, operation, parameters, client) } ?: notSent
    }

    /** Capture the immutable server client while the caller holds its identity fence. */
    suspend fun prepare(serverId: String): Subsonic? = clientForServer(serverId)

    /** Send through a previously captured client without resolving a replaced server row. */
    suspend fun sendPrepared(serverId: String, revision: String, operation: WriteOperation,
        parameters: List<Pair<String, String>>, client: Subsonic): WriteResult =
        sendPreparedAnswer(serverId, revision, operation, parameters, client).result

    suspend fun sendPreparedAnswer(serverId: String, revision: String, operation: WriteOperation,
        parameters: List<Pair<String, String>>, client: Subsonic): PreparedWriteAnswer {
        require(serverId.isNotBlank() && revision.isNotBlank())
        require(parameters.none { (name, _) -> name.lowercase() in RESERVED }) { "Reserved protocol parameter" }
        return withContext(dispatchers.io) {
            val retrofit = retrofitForClient(client)
            val http = retrofit.callFactory() as OkHttpClient
            // A lost response must not trigger OkHttp replay or a redirected second write.
            val dispatched = AtomicBoolean(false)
            val firstStatus = AtomicInteger()
            val oneAttempt = http.newBuilder().retryOnConnectionFailure(false)
                .followRedirects(false).followSslRedirects(false)
                .addNetworkInterceptor { chain ->
                    if (!dispatched.compareAndSet(false, true)) throw IOException("write replay blocked")
                    chain.proceed(chain.request()).also { firstStatus.set(it.code) }
                }.build()
            val service = retrofit.newBuilder().client(oneAttempt).build().create(OutboxWriteService::class.java)
            val url = client.url.toHttpUrl().newBuilder().addPathSegment(operation.path)
            val params = client.params.toMutableMap()
            val post = operation.supportsFormPost && formPostForServer(serverId)
            if (post) {
                client.newTokenPair()?.let { params["t"] = it.token; params["s"] = it.salt }
            }
            val all = params.entries.map { it.key to it.value } + parameters
            val call = if (post) {
                val body = FormBody.Builder().apply { all.forEach { (key, value) -> add(key, value) } }.build()
                service.post(url.build().toString(), body)
            } else {
                all.forEach { (key, value) -> url.addQueryParameter(key, value) }
                service.get(url.build().toString())
            }
            try {
                val response = call.awaitResponse()
                val raw = response.raw()
                var evidence: AnswerEvidence? = null
                // A cache hit or revalidated cached body cannot acknowledge a write.
                val result = if (raw.networkResponse == null || raw.cacheResponse != null) {
                    WriteResult.Uncertain(revision, "NOT_NETWORK_FRESH")
                } else {
                    if (response.code() in 300..399) {
                        // A write of a claimed delivery that the library has left says nothing about the server now in use.
                        redirectOrigin(raw.request.url, raw.header("Location"))?.let {
                            OutboxDelivery.recordIfCurrent(serverId) { onAddressRedirect(serverId, it) }
                        }
                    }
                    evidence = AnswerEvidenceClassifier.classify(response)
                    val outcome = ApiOutcomeClassifier().classify(response)
                    classify(revision, outcome, hasEnvelope = outcome is ApiOutcome.Http && holdsSubsonicEnvelope(response.errorBody()))
                }
                // An answered ping says nothing about the delivery of writes.
                if (result is WriteResult.Confirmed && operation != WriteOperation.PING) {
                    OutboxDelivery.recordIfCurrent(serverId) { onWriteConfirmed(serverId) }
                }
                val id = if (result is WriteResult.Confirmed && operation == WriteOperation.CREATE_PLAYLIST)
                    response.body()?.subsonicResponse?.playlist?.id?.takeIf { it.isNotBlank() } else null
                PreparedWriteAnswer(result, id, evidence)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val outcome = ApiOutcomeClassifier().classify(error)
                // The network interceptor runs immediately before request bytes can be written.
                // Before it runs, a connection failure cannot have applied this operation.
                val result = if (outcome is ApiOutcome.Network && !dispatched.get()) {
                    WriteResult.Retryable(revision, "NETWORK_BEFORE_DISPATCH")
                } else if (firstStatus.get() == MISDIRECTED) {
                    // The client repeats a 421 by itself on a shared connection, and that repeat was blocked: the one
                    // request the server got was answered "not handled" (RFC 9110 15.5.20).
                    classify(revision, ApiOutcome.Http(MISDIRECTED))
                } else {
                    classify(revision, outcome)
                }
                PreparedWriteAnswer(result, evidence = AnswerEvidenceClassifier.classify(error))
            }
        }
    }

    companion object {
        private const val TRIAL_OVER = 60
        private const val MISDIRECTED = 421
        private val RESERVED = setOf("u", "p", "t", "s", "v", "c", "f", "apikey")
        private fun cachedRetrofit(): (Subsonic) -> Retrofit {
            val clients = WeakHashMap<Subsonic, WeakReference<Retrofit>>()
            return { client -> synchronized(clients) {
                clients[client]?.get() ?: RetrofitClient(client).retrofit.also { clients[client] = WeakReference(it) }
            } }
        }

        /**
         * The scheme, host and non-default port a redirect points to, or null when the `Location` is missing
         * or not a web address. Never the path, the query or the user info: they can hold credentials.
         */
        internal fun redirectOrigin(requestUrl: okhttp3.HttpUrl, location: String?): String? {
            val target = location?.let { requestUrl.resolve(it) } ?: return null
            val host = target.host.let { if (':' in it) "[$it]" else it }
            val port = if (target.port == okhttp3.HttpUrl.defaultPort(target.scheme)) "" else ":${target.port}"
            return "${target.scheme}://$host$port"
        }

        // The start of the error body, without consuming it, holds a Subsonic answer.
        private fun holdsSubsonicEnvelope(body: okhttp3.ResponseBody?): Boolean {
            if (body == null) return false
            return try {
                val source = body.source().peek()
                source.request(2048)
                source.readString(minOf(2048L, source.buffer.size), Charsets.UTF_8).contains("subsonic-response")
            } catch (error: IOException) {
                false
            }
        }

        /**
         * What a failed read that precedes a write says. Nothing was written yet, so what [classify] calls unknown (no
         * answer, a server fault, a malformed answer, error 0, HTTP 404, 410 or 501 without a Subsonic code: a proxy or a
         * route that is missing for now) is retryable here: [WriteResult.Retryable] instead of [WriteResult.Uncertain].
         * Everything else keeps the classification of [classify]: sign-in (40, 44, 41, 42, HTTP 401), refusal (50, 43,
         * 10, 20, 30, 60, 70, HTTP 403 and the other 4xx), never retried endlessly.
         */
        internal fun classifyPreRead(revision: String, outcome: ApiOutcome): WriteResult =
            when (val result = classify(revision, outcome)) {
                is WriteResult.Uncertain -> WriteResult.Retryable(revision, "READ_FAILED")
                else -> result
            }

        /**
         * How an answer to a write is classified. Reference: Subsonic REST API 1.16.1 (the error codes) and the
         * OpenSubsonic additions (codes 42 to 44); HTTP statuses follow RFC 9110. No server-specific assumption.
         *
         * | Answer | Result | Why |
         * | --- | --- | --- |
         * | `ok` | Confirmed | |
         * | error 40 (wrong username or password), 44 (invalid API key), HTTP 401 | AuthenticationRequired | the credentials are not valid: sign in again |
         * | error 41 (token authentication not supported), 42 (the authentication mechanism is not supported) | AuthenticationRequired | the sign-in screen offers its consent and fallback flow; a retry with the same mechanism cannot work |
         * | error 43 (conflicting authentication mechanisms) | Refused | the client sent a contradictory request: a client error that no sign-in cures (it used to ask for a sign-in) |
         * | error 50 (not authorized for this operation) | Refused | a permission refusal: never retried by itself, the person can Retry or Discard |
         * | HTTP 403 | Refused | RFC 9110 15.5.4: understood and refused. It does not say the credentials are invalid (that is 401, or 40/44 in the answer), so no sign-in is demanded (it used to be) |
         * | error 10 (parameter missing), 20, 30 (versions incompatible), 60 (the trial is over), 70 (not found), other 4xx | Refused | the request cannot succeed as sent; 60 is the server's own, conclusive answer, cured only on the server (the person can Retry after that) |
         * | HTTP 421, 425 | Retryable | the server did not handle the request (RFC 9110 15.5.20, RFC 8470 5.2): a new attempt of the outbox, never a repeat inside the client |
         * | HTTP 429, a 3xx, a 502-504 without a Subsonic answer, no network before dispatch, offline | Retryable | the write did not reach the server's handler |
         * | HTTP 404, 410 | Uncertain | a proxy or a route that is missing for now can answer it: it does not say what the server did |
         * | HTTP 408, 501 and other 5xx, no network after dispatch, a malformed answer, error 0 or any other code | Uncertain | the write may have been applied: never resent blindly |
         *
         * Under a failed HTTP status only a code with a documented meaning counts; any other code gives way to the status
         * ([ApiOutcomeClassifier]).
         *
         * A 502 to 504 without a Subsonic answer and a 303 stay Retryable here, which suits an idempotent write. After dispatch they
         * are ambiguous (RFC 9110 15.6.3, 15.6.5: the gateway may have forwarded the request; 15.4.4: a 303 points to the result of
         * the request), so the handler of a write that must not be repeated maps them to Uncertain: [forUnrepeatableWrite] for a
         * new playlist and a play report, the podcast channel add its own set (502, 504).
         *
         * [hasEnvelope]: the error body is a Subsonic answer. A 502, 503 or 504 without one comes from a
         * gateway in front of the server, which did not process the write: retryable. A redirect (3xx,
         * which the client never follows) is not delivered either: retryable, with the address to fix.
         */
        internal fun classify(revision: String, outcome: ApiOutcome, hasEnvelope: Boolean = false): WriteResult = when (outcome) {
            ApiOutcome.Ok -> WriteResult.Confirmed(revision)
            ApiOutcome.CacheOnly -> WriteResult.Retryable(revision, "OFFLINE")
            is ApiOutcome.Network -> WriteResult.Uncertain(revision, "NETWORK")
            ApiOutcome.Malformed -> WriteResult.Uncertain(revision, "MALFORMED")
            ApiOutcome.WrongCredentials -> WriteResult.AuthenticationRequired(revision, "SUBSONIC_40")
            is ApiOutcome.MethodRefused -> WriteResult.AuthenticationRequired(revision, "SUBSONIC_${outcome.code}")
            is ApiOutcome.AuthConflict ->
                if (outcome.code == 44) WriteResult.AuthenticationRequired(revision, "SUBSONIC_44")
                else WriteResult.Refused(revision, "SUBSONIC_${outcome.code}")
            is ApiOutcome.Http -> when (outcome.status) {
                401 -> WriteResult.AuthenticationRequired(revision, "HTTP_401")
                403 -> WriteResult.Refused(revision, "HTTP_403")
                404, 408, 410 -> WriteResult.Uncertain(revision, "HTTP_${outcome.status}")
                421, 425, 429 -> WriteResult.Retryable(revision, "HTTP_${outcome.status}")
                303 -> WriteResult.Retryable(revision, "HTTP_303")
                in 300..399 -> WriteResult.Retryable(revision, "REDIRECT")
                502, 503, 504 -> if (hasEnvelope) WriteResult.Uncertain(revision, "HTTP_${outcome.status}")
                    else WriteResult.Retryable(revision, "HTTP_${outcome.status}")
                in 500..599 -> WriteResult.Uncertain(revision, "HTTP_${outcome.status}")
                else -> WriteResult.Refused(revision, "HTTP_${outcome.status}")
            }
            ApiOutcome.NotFound -> WriteResult.Refused(revision, "SUBSONIC_70")
            ApiOutcome.NotAuthorized -> WriteResult.Refused(revision, "SUBSONIC_50")
            ApiOutcome.MissingParameter -> WriteResult.Refused(revision, "SUBSONIC_10")
            is ApiOutcome.VersionMismatch -> WriteResult.Refused(revision, "SUBSONIC_${outcome.code}")
            // The server said its trial period is over: a conclusive answer, not a lack of one.
            is ApiOutcome.ServerError ->
                if (outcome.code == TRIAL_OVER) WriteResult.Refused(revision, "SUBSONIC_$TRIAL_OVER")
                else WriteResult.Uncertain(revision, "SUBSONIC_${outcome.code}")
        }
    }
}
