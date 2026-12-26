package com.gesaracino.cithara.testutil.subsonic

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.Reachability
import com.gesaracino.cithara.core.network.ServerCondition
import com.gesaracino.cithara.core.network.ServerReachability
import com.gesaracino.cithara.diagnostics.ServerLog
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.util.Preferences
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.util.logging.Level
import java.util.logging.Logger

/**
 * Gives a Robolectric test Cithara's real Subsonic client, pointed at a base URL: a `MockWebServer`
 * on 127.0.0.1 or a live server. The client is the production one (`RetrofitClient` with its
 * interceptors and the real Retrofit interfaces), not a fake.
 *
 * ```
 * @RunWith(AndroidJUnit4::class)
 * class PingContractTest {
 *     private val mock = MockWebServer()
 *
 *     @get:Rule
 *     val subsonic = SubsonicClientRule.forMockServer(mock)
 *
 *     @Before
 *     fun startServer() = mock.start(InetAddress.getByName("127.0.0.1"), 0)
 *
 *     @After
 *     fun stopServer() = mock.shutdown()
 *
 *     @Test
 *     fun pingParses() {
 *         mock.enqueue(MockResponse.Builder().body(OK_PING).build())
 *         val response = subsonic.client().systemClient.ping().execute()
 *         ...
 *     }
 * }
 * ```
 *
 * The base URL is read when a client is asked for, not when the rule is created, because a
 * MockWebServer only has its port once it is started.
 *
 * Two modes:
 * - [client]: a client for one [Server] built from the rule's options, exactly like
 *   `App.getSubsonicClientInstance(Server)`. Nothing about the active server is touched: no
 *   preferences, no static client. Use it for API tests.
 * - [signIn]: writes the preferences of a signed-in server the way `LoginFragment` does at sign-in
 *   (server id, address, user, password, Legacy flag, no client
 *   certificate, no custom headers) and calls `App.refreshSubsonicClient()`. Use it for code that
 *   reads the active server: `MusicUtil` URL builders, repositories, `ServerHeaders`. From then on
 *   `ServerReachabilityInterceptor` and `ServerLogInterceptor` treat the base URL as the active
 *   address, which tear-down undoes.
 *
 * Set up, for every test: `java.util.logging` switched off for `okhttp3.OkHttpClient` (the debug
 * client's HEADERS logging writes through it into the saved test report), the connectivity shadow
 * online (`NET_CAPABILITY_INTERNET` and a transport, or `CacheUtil.offlineInterceptor` answers
 * from the cache only), the OkHttp cache directory emptied, and a snapshot of what [signIn] can
 * change.
 *
 * Tear-down, also after a failed test, restores every one of them: see [after].
 *
 * Credentials are test values only. Never put a request line in a message or a log: it carries
 * the query with the credentials.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
class SubsonicClientRule(
    private val baseUrl: () -> String,
    val user: String = DEFAULT_USER,
    val password: String = DEFAULT_PASSWORD,
    val lowSecurity: Boolean = false,
    val serverId: String = DEFAULT_SERVER_ID,
) : TestRule {

    // Held by a field: java.util.logging keeps loggers weakly, and a logger that is collected
    // loses its level.
    private val okHttpLog: Logger = Logger.getLogger(OkHttpClient::class.java.name)
    private var okHttpLogLevel: Level? = null

    private var connectivity: Connectivity? = null
    private var preferenceSnapshot: Map<String, Any?> = emptyMap()
    private var staticClient: Subsonic? = null
    private var signedIn = false

    /** A new client for [server], not stored anywhere. By default the server of the rule's options. */
    @JvmOverloads
    fun client(server: Server = server()): Subsonic = App.getSubsonicClientInstance(server)

    /** [client] with the Legacy (`p`) or token (`t` and `s`) authentication chosen for this call. */
    fun client(lowSecurity: Boolean): Subsonic = client(server(lowSecurity = lowSecurity))

    /** The [Server] described by the rule's options, for a client that is not signed in. */
    @JvmOverloads
    fun server(lowSecurity: Boolean = this.lowSecurity): Server = Server(
        serverId = serverId,
        serverName = "Rule server",
        username = user,
        password = password,
        address = baseUrl(),        timestamp = 0L,
        isLowSecurity = lowSecurity,
        clientCert = null,
    )

    /**
     * Signs in to the rule's server: writes the preferences as `LoginFragment.saveServerPreference`
     * does, refreshes the static client and returns it (`App.getSubsonicClientInstance(false)`).
     * Can be called again, for example to change [lowSecurity]; tear-down still restores the state
     * from before the first call.
     */
    @JvmOverloads
    fun signIn(lowSecurity: Boolean = this.lowSecurity): Subsonic {
        signedIn = true
        val server = server(lowSecurity = lowSecurity)
        Preferences.setServerId(server.serverId)
        Preferences.setServer(server.address)
        Preferences.setUser(server.username)
        Preferences.setPassword(server.password)
        Preferences.setLowSecurity(server.isLowSecurity)
        Preferences.setClientCert(server.clientCert)
        Preferences.setCustomHeaders(server.customHeaders)
        App.refreshSubsonicClient()
        return App.getSubsonicClientInstance(false)
    }

    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val failures = mutableListOf<Throwable>()
            try {
                before()
                base.evaluate()
            } catch (t: Throwable) {
                failures += t
            } finally {
                failures += after()
            }
            if (failures.isNotEmpty()) {
                throw failures.first().also { first -> failures.drop(1).forEach { first.addSuppressed(it) } }
            }
        }
    }

    private fun before() {
        signedIn = false
        okHttpLogLevel = okHttpLog.level
        okHttpLog.level = Level.OFF
        preferenceSnapshot = snapshotPreferences()
        staticClient = readStaticClient()
        connectivity = Connectivity.goOnline(context())
        emptyCache()
    }

    /**
     * Restores, in this order, each step on its own so that one failing does not skip the rest:
     * 1. the OkHttp cache directory is emptied again;
     * 2. the server log is cleared, if the test switched it on and so entries may have been added;
     * 3. the preferences keys [PREFERENCE_KEYS] go back to their values from before the test (a
     *    key that had none is removed);
     * 4. the static `App.subsonic` goes back to the instance from before the test (null for a fresh
     *    app), so it no longer points at the base URL;
     * 5. if [signIn] was used, `NetworkGraph.serverReachability` goes back to UNKNOWN with no
     *    last-reached time and to its initial `ServerCondition()` (no sign-in needed, no problem,
     *    no cause), see [resetReachability];
     * 6. the connectivity shadow gets its previous capabilities back;
     * 7. the `okhttp3.OkHttpClient` logger level.
     */
    private fun after(): List<Throwable> {
        val failures = mutableListOf<Throwable>()
        fun step(action: () -> Unit) {
            try {
                action()
            } catch (t: Throwable) {
                failures += t
            }
        }
        step { emptyCache() }
        step {
            val enabledBefore = preferenceSnapshot[LOG_KEY] == true
            if (!enabledBefore && Preferences.isServerLogEnabled()) ServerLog.clear()
        }
        step { restorePreferences(preferenceSnapshot) }
        step { writeStaticClient(staticClient) }
        step { if (signedIn) resetReachability() }
        step { connectivity?.restore(context()) }
        step { okHttpLog.level = okHttpLogLevel }
        connectivity = null
        staticClient = null
        preferenceSnapshot = emptyMap()
        return failures
    }

    private fun context(): Context = App.getContext()

    // The process keeps one cache object for this folder. Tear-down leaves it open: a request that a test left running
    // on another thread may still use it, and a call on a closed cache crashes. `DropEarlierHttpCaches` drops it.
    private fun emptyCache() {
        context().cacheDir.listFiles()?.forEach { deleteTree(it) }
    }

    /**
     * Deletes [file] and what it holds, whatever other threads do to the same files meanwhile. `File.deleteRecursively` checks
     * the root twice and fails with "rootFile must be verified to be file beforehand" when a background writer of the cache
     * (an image or HTTP cache) removes the file between the two checks (libre unit run of 2026-11-26,
     * `QueueRepositoryPlayQueueTest`, which passed alone); a file that is gone is what was wanted.
     */
    private fun deleteTree(file: java.io.File) {
        file.listFiles()?.forEach { deleteTree(it) }
        file.delete()
    }

    private fun snapshotPreferences(): Map<String, Any?> {
        val all = App.getInstance().preferences.all
        return PREFERENCE_KEYS.filter { all.containsKey(it) }.associateWith { all[it] }
    }

    @Suppress("UNCHECKED_CAST")
    private fun restorePreferences(snapshot: Map<String, Any?>) {
        val editor = App.getInstance().preferences.edit()
        for (key in PREFERENCE_KEYS) {
            when (val value = snapshot[key]) {
                null -> editor.remove(key)
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Set<*> -> editor.putStringSet(key, value as Set<String>)
                else -> error("Unexpected preference type for key $key")
            }
        }
        editor.commit()
    }

    // `App.subsonic` is private and has no setter that accepts null, which is what a fresh app has.
    private fun staticClientField() = App::class.java.getDeclaredField("subsonic").apply { isAccessible = true }

    private fun readStaticClient(): Subsonic? = staticClientField().get(null) as Subsonic?

    private fun writeStaticClient(client: Subsonic?) = staticClientField().set(null, client)

    /**
     * `ServerReachability` resets itself when the active server id changes, but only through
     * `ActiveServer.serverId`, whose observer is bound to the preferences of the Application of the
     * first test that touched it, and Robolectric builds a new Application (and new preferences)
     * for every test. So in a later test the id change never reaches it, and a state recorded by a
     * signed-in request (REACHABLE, the time of the last answer) would stay for the tests after.
     *
     * The class has no public reset, and the task allows no production change: until it has one,
     * its own private writer is called, `set(UNKNOWN)` (the state and the reconnect counter change
     * together there), and the time of the last answer is cleared. The seam that replaces this is
     * a `ServerReachability.reset()`.
     *
     * The condition (`signInNeeded`, `problem`, `cause`) is process-wide too: a 401 sets
     * `signInNeeded` and a 502/503/504 sets `problem`, and later tests would read them through
     * `OfflineNotice`. It goes back to `ServerCondition()` by writing the private `_condition`
     * flow directly; `recordSignedIn()` is not used because it emits signals and runs callbacks.
     */
    private fun resetReachability() {
        val reachability = NetworkGraph.serverReachability
        val type = ServerReachability::class.java
        type.getDeclaredMethod("set", Reachability::class.java)
            .apply { isAccessible = true }
            .invoke(reachability, Reachability.UNKNOWN)
        type.getDeclaredField("lastReachedAtMillis")
            .apply { isAccessible = true }
            .set(reachability, null)
        @Suppress("UNCHECKED_CAST")
        val condition = type.getDeclaredField("_condition")
            .apply { isAccessible = true }
            .get(reachability) as kotlinx.coroutines.flow.MutableStateFlow<ServerCondition>
        condition.value = ServerCondition()
        check(
            reachability.state.value == Reachability.UNKNOWN &&
                reachability.lastReachedAtMillis == null &&
                reachability.condition.value == ServerCondition()
        ) {
            "The server reachability was not reset"
        }
    }

    /** The connectivity shadow as it was, and the way to make it online. */
    private class Connectivity(private val previous: NetworkCapabilities?) {
        fun restore(context: Context) {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, previous)
        }

        companion object {
            fun goOnline(context: Context): Connectivity {
                val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val network = manager.activeNetwork
                val previous = manager.getNetworkCapabilities(network)
                val capabilities = ShadowNetworkCapabilities.newInstance()
                shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                shadowOf(manager).setNetworkCapabilities(network, capabilities)
                return Connectivity(previous)
            }
        }
    }

    companion object {
        /** Test credentials only. */
        const val DEFAULT_USER = "tester"
        const val DEFAULT_PASSWORD = "sesame"
        const val DEFAULT_SERVER_ID = "rule-server"

        private const val LOG_KEY = Preferences.SERVER_LOG_ENABLED

        /**
         * What [signIn] writes (the keys of `LoginFragment.saveServerPreference`), plus the token and
         * salt that `App.refreshSubsonicClient()` stores and the server-log switch, which a test
         * may turn on. The key names are private in [Preferences]; `SubsonicClientRuleTest` checks
         * that [signIn] writes no key that is not in this list.
         */
        val PREFERENCE_KEYS = listOf(
            Preferences.SERVER_ID,
            "server",
            "user",
            "password",
            "token",
            "salt",
            "low_security",
            "client_cert",
            "custom_headers",
            LOG_KEY,
        )

        /**
         * A rule for a MockWebServer that the test starts on 127.0.0.1 (as the spike does:
         * `mock.start(InetAddress.getByName("127.0.0.1"), 0)`), in a `@Before` or before the first
         * client is asked for.
         */
        @JvmStatic
        @JvmOverloads
        fun forMockServer(
            mock: MockWebServer,
            user: String = DEFAULT_USER,
            password: String = DEFAULT_PASSWORD,
            lowSecurity: Boolean = false,
            serverId: String = DEFAULT_SERVER_ID,
        ) = SubsonicClientRule({ "http://127.0.0.1:${mock.port}" }, user, password, lowSecurity, serverId)

        /** A rule for a server at a fixed address, a live server of the integration tests for example. */
        @JvmStatic
        @JvmOverloads
        fun forUrl(
            baseUrl: String,
            user: String = DEFAULT_USER,
            password: String = DEFAULT_PASSWORD,
            lowSecurity: Boolean = false,
            serverId: String = DEFAULT_SERVER_ID,
        ) = SubsonicClientRule({ baseUrl }, user, password, lowSecurity, serverId)
    }
}
