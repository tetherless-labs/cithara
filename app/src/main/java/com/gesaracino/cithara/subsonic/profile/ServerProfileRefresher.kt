package com.gesaracino.cithara.subsonic.profile

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.RetrofitClient
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.OpenSubsonicExtension
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import retrofit2.Call
import retrofit2.awaitResponse
import retrofit2.http.GET
import retrofit2.http.Headers
import retrofit2.http.QueryMap
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/**
 * Fills the [ServerProfile] of the active server from the server's own answers (ARCH-004, F-08,
 * F-22). [LibraryRuntime][com.gesaracino.cithara.library.LibraryRuntime] starts it once per process.
 *
 * When it asks:
 * - It follows [activeServerId]. For the first id and for every change of it (a first sign-in is a
 *   change from "none" to an id, a switch of server is a change from one id to another) it waits
 *   [debounceMillis] and then refreshes the profile of the new id once. A sign-in that is undone
 *   within the wait (the sign-in screen clears the id when the server refuses) starts no refresh,
 *   and a second change inside the wait replaces the first.
 * - While no refresh has succeeded in this process for what the active server's row says now (id,
 *   address and user), each rise of [reconnects] starts one attempt. A rise counted while an
 *   attempt runs starts nothing more. There is no timer and no other trigger.
 *
 * What a refresh does: it reads the `server` row of the id, builds a client from it (the address a
 * library sync would use), sends `ping` and, when the answer says `openSubsonic`,
 * `getOpenSubsonicExtensions`, both with `Cache-Control: no-cache`. An answer that was not served
 * by the network (`raw().networkResponse == null`: the HTTP cache, or OkHttp's synthetic 504 when
 * the phone is offline) is ignored, so a stale cache can never fill the profile.
 *
 * What it stores:
 * - On success: `type` (literally as the server sent it), `serverVersion`, the API `version` as
 *   [ServerProfile.apiVersion], the `openSubsonic` flag, the extensions with their versions (an
 *   `ok` answer with an empty list is "none") and `refreshedAt`.
 * - A good `ping` with an unclear extensions answer (anything but `ok` with the list): the facts of
 *   the `ping`; the known extensions stay while the server version is the same, else they are
 *   cleared. `refreshedAt` stays, and this is not a success.
 * - No usable `ping` (no answer, not from the network, a failed or unreadable one): nothing. The
 *   stored profile stays as it is.
 *
 * The profile is changed only through [ServerProfileStore.update], by copying the stored one, so
 * the operation records (see `OperationCapabilities`) survive a refresh; one learnt under another
 * server version no longer counts. An answer is stored only if no purge of the server's library
 * started since before the request ([changes]) and the row still has the address and user that
 * were asked, else it is dropped. The profile of an entry that becomes another library is removed
 * where the entry is changed (`ServerRepository`), in the same step as the purge; a deleted
 * entry's profile is removed with it.
 *
 * Legacy flags: the global `open_subsonic` and `open_subsonic_extensions` preferences, kept
 * written for one release ([legacy]). They say what the stored profile of the active server says:
 * written at every change of the active server after the first one (cleared when there is none or
 * nothing is stored for it), and after a refresh that stored something for the server that is
 * still active. A failed refresh does not write them.
 *
 * Constructor parameters are production defaults; tests pass their own. [activeServerId] defaults to
 * [ActiveServer.serverId], so build the refresher after `App.onCreate`.
 */
@OptIn(markerClass = [UnstableApi::class]) // AppDatabase, in the default server lookup
class ServerProfileRefresher(
    private val activeServerId: Flow<String?> = ActiveServer.serverId,
    private val servers: suspend (String) -> Server? = { id -> LibraryGraph.database.serverDao().getById(id) },
    private val fetcher: ProfileFetcher = NetworkProfileFetcher(),
    private val store: ServerProfileStore = ServerProfileStore(),
    private val legacy: LegacyOpenSubsonicFlags = PreferencesOpenSubsonicFlags,
    private val scope: CoroutineScope = AppCoroutines.applicationScope,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val clock: () -> Long = System::currentTimeMillis,
    private val debounceMillis: Long = DEBOUNCE_MILLIS,
    private val changes: ServerChangeCounter = LibraryGraph.serverChangeCounter,
    private val reconnects: StateFlow<Long> = NetworkGraph.reconnects,
) {
    private val lock = Any()

    // Guarded by lock: the id the legacy flags may be written for.
    private var activeId: String? = null

    // What a refresh has succeeded for in this process.
    private val succeeded: MutableSet<Identity> = Collections.synchronizedSet(HashSet())

    private data class Identity(val id: String, val address: String, val username: String)

    private fun identity(server: Server) = Identity(server.serverId, server.address, server.username)

    /** Starts following the active server in [scope]. Call it once. */
    fun start(): Job = scope.launch {
        val first = AtomicBoolean(true)
        activeServerId.distinctUntilChanged().collectLatest { id ->
            onActiveServerChanged(id, firstEmission = first.getAndSet(false))
            if (id == null) return@collectLatest
            delay(debounceMillis)
            refresh(id)
            // The rises counted up to the end of an attempt start nothing more.
            var seen = reconnects.value
            reconnects.collect { count ->
                if (count <= seen) return@collect
                refresh(id, onlyWithoutSuccess = true)
                seen = reconnects.value
            }
        }
    }

    private fun onActiveServerChanged(id: String?, firstEmission: Boolean) {
        synchronized(lock) {
            activeId = id
            // The first id of the process keeps the flags the last run wrote for it.
            if (id == null) writeLegacy(ServerProfile.EMPTY)
            else if (!firstEmission) writeLegacy(store.get(id))
        }
    }

    /** One attempt for [id]. [onlyWithoutSuccess]: none when one has succeeded for what its row says now. */
    private suspend fun refresh(id: String, onlyWithoutSuccess: Boolean = false) {
        try {
            // Taken before the row is read: a purge of the server's library from here on drops the answer.
            val epoch = changes.current(id)
            val asked = withContext(dispatchers.io) { servers(id) } ?: return
            if (onlyWithoutSuccess && identity(asked) in succeeded && store.get(id).isRefreshed) return
            val fetch = withContext(dispatchers.io) { fetcher.fetch(asked) }
            currentCoroutineContext().ensureActive()
            if (fetch !is ProfileFetch.Answer) return
            changes.commitIfCurrentSuspending(id, epoch) {
                withContext(dispatchers.io) { record(id, asked, fetch) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The profile is rebuildable: the next change, sign-in or reconnect tries again.
            Log.w(TAG, "profile refresh failed: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun record(id: String, asked: Server, answer: ProfileFetch.Answer) {
        val row = servers(id) ?: return
        // An edit can keep the library, and so the epoch: the answer of the old address or user is not the row's.
        if (row.address != asked.address || row.username != asked.username) return
        val now = clock()
        val extensions = answer.extensions?.toVersionMap()
        val profile = store.update(id) { stored ->
            stored.copy(
                openSubsonic = answer.openSubsonic,
                type = answer.type,
                serverVersion = answer.serverVersion,
                apiVersion = answer.apiVersion,
                extensions = extensions
                    ?: stored.extensions.takeIf { stored.serverVersion == answer.serverVersion }.orEmpty(),
                refreshedAt = if (extensions != null) now else stored.refreshedAt,
            )
        }
        if (extensions != null) succeeded += identity(asked)
        synchronized(lock) {
            // Only for the server that is active now: a refresh that finished late must not write another's flags.
            if (activeId == id) writeLegacy(profile)
        }
    }

    private fun writeLegacy(profile: ServerProfile) {
        try {
            if (!profile.openSubsonic && profile.extensions.isEmpty() && !profile.isRefreshed) {
                legacy.clear()
                return
            }
            val extensions = profile.extensions.map { (name, versions) ->
                OpenSubsonicExtension().apply {
                    this.name = name
                    this.versions = versions
                }
            }
            legacy.write(profile.openSubsonic, extensions)
        } catch (e: Exception) {
            Log.w(TAG, "legacy flags not written: ${e.javaClass.simpleName}")
        }
    }

    private fun List<OpenSubsonicExtension>.toVersionMap(): Map<String, List<Int>> =
        mapNotNull { extension -> extension.name?.let { it to extension.versions.orEmpty() } }.toMap()

    companion object {
        private const val TAG = "ServerProfileRefresher"

        /** How long an id must stay active before its profile is refreshed. */
        const val DEBOUNCE_MILLIS = 1_000L
    }
}

/** What one refresh learnt from the network. */
sealed interface ProfileFetch {
    /**
     * `ping` was answered by the network. [extensions] is empty when the server has none (not OpenSubsonic, or it
     * listed none) and null when the extensions request was not answered clearly.
     */
    data class Answer(
        val type: String?,
        val serverVersion: String?,
        val apiVersion: String?,
        val openSubsonic: Boolean,
        val extensions: List<OpenSubsonicExtension>?,
    ) : ProfileFetch

    /** No usable answer from the network. */
    data object Failed : ProfileFetch
}

/** Asks a server who it is. Never throws except for a cancellation. */
fun interface ProfileFetcher {
    suspend fun fetch(server: Server): ProfileFetch
}

/**
 * The global preferences the profile replaced (`open_subsonic`, `open_subsonic_extensions`), kept
 * written for one release so a downgrade still finds them.
 */
interface LegacyOpenSubsonicFlags {
    fun write(openSubsonic: Boolean, extensions: List<OpenSubsonicExtension>)

    fun clear()
}

/** [LegacyOpenSubsonicFlags] over [Preferences]. */
object PreferencesOpenSubsonicFlags : LegacyOpenSubsonicFlags {
    override fun write(openSubsonic: Boolean, extensions: List<OpenSubsonicExtension>) {
        Preferences.setOpenSubsonic(openSubsonic)
        Preferences.setOpenSubsonicExtensions(extensions)
    }

    override fun clear() = write(false, emptyList())
}

/**
 * The two requests of a refresh, both sent `no-cache`: their answers are kept, and the reader refuses a stored one. Their
 * own interface because `SystemService` declares them with other headers.
 */
interface ProfileService {
    @Headers("Cache-Control: no-cache")
    @GET("ping")
    fun ping(@QueryMap params: Map<String, String>): Call<ApiResponse>

    @Headers("Cache-Control: no-cache")
    @GET("getOpenSubsonicExtensions")
    fun getOpenSubsonicExtensions(@QueryMap params: Map<String, String>): Call<ApiResponse>
}

/**
 * The production [ProfileFetcher]: the real client stack (`RetrofitClient`, its interceptors, the
 * client certificate and headers of the session) over a client built from the `server` row.
 *
 * - [addressFor] gives the address to ask (default: the one a library sync uses).
 * - [serviceFor] builds the two requests for a client.
 * - A `ping` that was not served by the network, or not answered `ok`, is [ProfileFetch.Failed].
 * - An extensions request that was not answered `ok` from the network with the list (a missing
 *   route, "not found", any error, no answer) leaves [ProfileFetch.Answer.extensions] null.
 * - Nothing here logs an address, a request line or a message of an exception: only outcome and
 *   exception type names.
 */
class NetworkProfileFetcher(
    private val addressFor: (Server) -> String = { server -> server.address },
    private val serviceFor: (Subsonic) -> ProfileService = { client ->
        RetrofitClient(client).retrofit.create(ProfileService::class.java)
    },
    private val classifier: ApiOutcomeClassifier = ApiOutcomeClassifier(),
    private val timeoutSeconds: Long = TIMEOUT_SECONDS,
) : ProfileFetcher {

    override suspend fun fetch(server: Server): ProfileFetch {
        try {
            val client = App.getSubsonicClientInstance(server.copy(address = addressFor(server)))
            val service = serviceFor(client)
            val params = client.params

            val pingBody = answer(service.ping(params), "ping") ?: return ProfileFetch.Failed
            val openSubsonic = pingBody.openSubsonic == true

            val extensions = if (openSubsonic) {
                answer(service.getOpenSubsonicExtensions(params), "getOpenSubsonicExtensions")?.openSubsonicExtensions
            } else {
                emptyList()
            }

            return ProfileFetch.Answer(
                type = pingBody.type,
                serverVersion = pingBody.serverVersion,
                apiVersion = pingBody.version,
                openSubsonic = openSubsonic,
                extensions = extensions,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "profile request failed: ${e.javaClass.simpleName}")
            return ProfileFetch.Failed
        }
    }

    /** The body of an `ok` answer of the network, else null. */
    private suspend fun answer(call: Call<ApiResponse>, operation: String): SubsonicResponse? {
        call.timeout().timeout(timeoutSeconds, TimeUnit.SECONDS)
        val response = try {
            call.awaitResponse()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "$operation: no answer (${e.javaClass.simpleName})")
            return null
        }

        // The HTTP cache, or OkHttp's synthetic 504 while offline, says nothing about the server now.
        if (response.raw().networkResponse == null) {
            Log.d(TAG, "$operation: not served by the network, ignored")
            return null
        }

        val outcome = classifier.classify(response)
        if (outcome == ApiOutcome.Ok) return response.body()?.subsonicResponse
        // The outcome's class only: a server's error message is not ours to log.
        Log.d(TAG, "$operation: ${outcome.javaClass.simpleName}")
        return null
    }

    private companion object {
        const val TAG = "ServerProfileRefresher"
        const val TIMEOUT_SECONDS = 10L
    }
}
