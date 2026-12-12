package com.gesaracino.cithara.subsonic.profile

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.ServerIdentity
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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import retrofit2.Call
import retrofit2.awaitResponse
import retrofit2.http.GET
import retrofit2.http.Headers
import retrofit2.http.QueryMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/**
 * Fills the [ServerProfile] of the active server from the server's own answers (ARCH-004, F-08,
 * F-22). [LibraryRuntime][com.gesaracino.cithara.library.LibraryRuntime] starts it once per process.
 *
 * What it does:
 * - It follows [activeServerId]. For the first id and for every change of it (a first sign-in is a
 *   change from "none" to an id, a switch of server is a change from one id to another) it waits
 *   [debounceMillis] and then refreshes the profile of the new id once. A sign-in that is undone
 *   within the wait (the sign-in screen clears the id when the server refuses) starts no refresh,
 *   and a second change inside the wait replaces the first.
 * - A refresh reads the `server` row of the id, builds a client from it (the address a library sync
 *   would use), sends `ping` and, when the answer says `openSubsonic`, `getOpenSubsonicExtensions`,
 *   both with `Cache-Control: no-cache`. An answer that was not served by the network
 *   (`raw().networkResponse == null`: the HTTP cache, or OkHttp's synthetic 504 when the phone is
 *   offline) is ignored, so a stale cache can never fill the profile.
 * - On success it stores `type` (literally as the server sent it), `serverVersion`, the API
 *   `version` as [ServerProfile.apiVersion], the `openSubsonic` flag, the extensions with their
 *   versions and `refreshedAt`.
 * - On failure (no answer, not from the network, a failed Subsonic answer, an unreadable one, or an
 *   extension list that failed for another reason than "the server has no such operation") it
 *   stores the profile as unknown: not OpenSubsonic, no extensions, `refreshedAt` 0. A failed
 *   refresh is not retried by a timer: the next change of the active server or the next sign-in
 *   (which clears and sets the id) refreshes again.
 *
 * What it keeps and what it resets (FU-17, FU-10):
 * - The profile is changed only through [ServerProfileStore.update], by copying the stored one, so
 *   `unsupportedOperations` (recorded by [Capabilities]) survive a refresh. A failed refresh also
 *   keeps `type`, `serverVersion` and `apiVersion` of the stored profile: they are facts about the
 *   same library, and `Capabilities` drops a record learnt under another `serverVersion`, so
 *   blanking the version would silently drop every unsupported-operation record.
 * - An edit that changes a saved server's address or user keeps its id and so its profile. The
 *   refresher remembers, per id and for the life of the process, the `server` row of its last
 *   refresh; when the row it refreshes now is not [ServerIdentity.isSameLibrary] as that one (the
 *   normalised public address or the user name differ) the stored profile is replaced by an empty
 *   one, unsupported operations included, before it is filled. It compares nothing else: not the
 *   `type` (only [ServerPolicies] may read it), not the password or headers. After
 *   a restart nothing is remembered, so an edit made in an earlier process is not noticed here.
 *
 * Legacy flags: the global `open_subsonic` and `open_subsonic_extensions` preferences, which
 * `OpenSubsonicExtensionsUtil` still reads, stay written for one release ([legacy]). They are
 * cleared at every change of the active server after the first one (and whenever there is none),
 * and written after a successful refresh of the server that is still active, so a second server
 * never reads the first one's extensions. A failed refresh does not write them.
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
) {
    private val lock = Any()

    // Guarded by lock: the id the legacy flags may be written for, and the row of each id's last refresh.
    private var activeId: String? = null
    private val lastRefreshed = HashMap<String, Server>()

    /** Starts following the active server in [scope]. Call it once. */
    fun start(): Job = scope.launch {
        val first = AtomicBoolean(true)
        activeServerId.distinctUntilChanged().collectLatest { id ->
            onActiveServerChanged(id, firstEmission = first.getAndSet(false))
            if (id != null) {
                delay(debounceMillis)
                refresh(id)
            }
        }
    }

    private fun onActiveServerChanged(id: String?, firstEmission: Boolean) {
        synchronized(lock) {
            activeId = id
            // The first id of the process keeps the flags the last run wrote for it.
            if (!firstEmission || id == null) clearLegacy()
        }
    }

    private suspend fun refresh(id: String) {
        try {
            val server = withContext(dispatchers.io) { servers(id) }
            if (server == null) {
                synchronized(lock) { lastRefreshed.remove(id) }
                return
            }
            val fetch = withContext(dispatchers.io) { fetcher.fetch(server) }
            currentCoroutineContext().ensureActive()
            withContext(dispatchers.io) { record(id, server, fetch) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The profile is rebuildable: the next change or sign-in tries again.
            Log.w(TAG, "profile refresh failed: ${e.javaClass.simpleName}")
        }
    }

    private fun record(id: String, server: Server, fetch: ProfileFetch) {
        val now = clock()
        val previous = synchronized(lock) { lastRefreshed.put(id, server) }
        val sameLibrary = previous == null || ServerIdentity.isSameLibrary(previous, server)

        store.update(id) { stored ->
            val kept = if (sameLibrary) stored else ServerProfile.EMPTY
            when (fetch) {
                is ProfileFetch.Answer -> kept.copy(
                    openSubsonic = fetch.openSubsonic,
                    type = fetch.type,
                    serverVersion = fetch.serverVersion,
                    apiVersion = fetch.apiVersion,
                    extensions = fetch.extensions.toVersionMap(),
                    refreshedAt = now,
                )
                ProfileFetch.Failed -> kept.copy(
                    openSubsonic = false,
                    extensions = emptyMap(),
                    refreshedAt = 0L,
                )
            }
        }

        if (fetch is ProfileFetch.Answer) {
            synchronized(lock) {
                // Only for the server that is active now: a refresh that finished late must not write another's flags.
                if (activeId == id) writeLegacy(fetch)
            }
        }
    }

    private fun writeLegacy(answer: ProfileFetch.Answer) {
        try {
            legacy.write(answer.openSubsonic, answer.extensions)
        } catch (e: Exception) {
            Log.w(TAG, "legacy flags not written: ${e.javaClass.simpleName}")
        }
    }

    private fun clearLegacy() {
        try {
            legacy.clear()
        } catch (e: Exception) {
            Log.w(TAG, "legacy flags not cleared: ${e.javaClass.simpleName}")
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
    /** Both requests were answered by the network. [extensions] is empty when the server is not OpenSubsonic. */
    data class Answer(
        val type: String?,
        val serverVersion: String?,
        val apiVersion: String?,
        val openSubsonic: Boolean,
        val extensions: List<OpenSubsonicExtension>,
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
 * written for one release so a downgrade still finds them. The readers are in
 * `OpenSubsonicExtensionsUtil` (EXT-001 switches them to the profile).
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

/** The two requests of a refresh. Their own interface because `SystemService` has no way to set a request header. */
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
 * - A reply that was not served by the network is [ProfileFetch.Failed]. A server without
 *   `getOpenSubsonicExtensions` (the outcome is not supported or not found) is OpenSubsonic with no
 *   extensions; any other failure of that request fails the refresh.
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

            val ping = answer(service.ping(params), "ping")
            if (ping.kind != Kind.OK) return ProfileFetch.Failed
            val pingBody = ping.body ?: return ProfileFetch.Failed
            val openSubsonic = pingBody.openSubsonic == true

            val extensions = if (openSubsonic) {
                val reply = answer(service.getOpenSubsonicExtensions(params), "getOpenSubsonicExtensions")
                when (reply.kind) {
                    Kind.OK -> reply.body?.openSubsonicExtensions.orEmpty()
                    Kind.MISSING -> emptyList()
                    Kind.FAILED -> return ProfileFetch.Failed
                }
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

    private enum class Kind { OK, MISSING, FAILED }

    private class Reply(val kind: Kind, val body: SubsonicResponse? = null)

    private suspend fun answer(call: Call<ApiResponse>, operation: String): Reply {
        call.timeout().timeout(timeoutSeconds, TimeUnit.SECONDS)
        val response = try {
            call.awaitResponse()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "$operation: no answer (${e.javaClass.simpleName})")
            return Reply(Kind.FAILED)
        }

        // The HTTP cache, or OkHttp's synthetic 504 while offline, says nothing about the server now.
        if (response.raw().networkResponse == null) {
            Log.d(TAG, "$operation: not served by the network, ignored")
            return Reply(Kind.FAILED)
        }

        val outcome = classifier.classify(response)
        return when (outcome) {
            ApiOutcome.Ok -> Reply(Kind.OK, response.body()?.subsonicResponse)
            ApiOutcome.NotSupported, ApiOutcome.NotFound -> Reply(Kind.MISSING)
            else -> {
                // The outcome's class only: a server's error message is not ours to log.
                Log.d(TAG, "$operation: ${outcome.javaClass.simpleName}")
                Reply(Kind.FAILED)
            }
        }
    }

    private companion object {
        const val TAG = "ServerProfileRefresher"
        const val TIMEOUT_SECONDS = 10L
    }
}
