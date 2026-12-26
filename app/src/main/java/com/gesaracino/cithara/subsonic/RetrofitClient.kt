package com.gesaracino.cithara.subsonic

import com.gesaracino.cithara.App
import com.gesaracino.cithara.BuildConfig
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.diagnostics.ServerLogInterceptor
import com.gesaracino.cithara.core.network.ProbeTimeoutInterceptor
import com.gesaracino.cithara.core.network.ServerReachabilityInterceptor
import com.gesaracino.cithara.subsonic.models.Bookmarks
import com.gesaracino.cithara.subsonic.models.BookmarksDeserializer
import com.gesaracino.cithara.subsonic.utils.CacheUtil
import com.gesaracino.cithara.subsonic.utils.EmptyDateTypeAdapter
import com.gesaracino.cithara.subsonic.utils.JsonMembersAdapterFactory
import com.gesaracino.cithara.util.ClientCertManager
import com.gesaracino.cithara.util.ServerHeaders
import com.google.gson.GsonBuilder
import okhttp3.Cache
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.File
import java.util.Date
import java.util.concurrent.TimeUnit

class RetrofitClient(private val subsonic: Subsonic) {
    val retrofit: Retrofit

    init {
        val gson = GsonBuilder()
            .registerTypeAdapter(Date::class.java, EmptyDateTypeAdapter())
            .registerTypeAdapter(Bookmarks::class.java, BookmarksDeserializer())
            .registerTypeAdapterFactory(JsonMembersAdapterFactory())
            .setLenient()
            .create()

        retrofit = Retrofit.Builder()
            .baseUrl(sanitizeBaseUrl(subsonic.url))
            .addConverterFactory(GsonConverterFactory.create(gson))
            .client(getOkHttpClient())
            .build()
    }

    /**
     * Retrofit requires a syntactically valid base URL with an http/https scheme AND a parseable
     * host, throwing IllegalArgumentException otherwise. Two distinct failure modes reach here:
     *
     *  - unconfigured / blank / scheme-less address (timed-out first login, half-configured local
     *    address) -> "Expected URL scheme 'http' or 'https'" (issues #776, #758)
     *  - a scheme is present but the host is malformed, e.g. a typo'd FQDN with a space
     *    ("http://navi.example com") -> "Invalid URL host" (issue #795)
     *
     * Parsing with OkHttp (the same parser Retrofit uses) catches both: an unparseable address
     * yields null, so we fall back to an unreachable placeholder. The client then builds and
     * requests fail through the normal onFailure callbacks instead of taking down the process.
     */
    private fun sanitizeBaseUrl(url: String?): String {
        val trimmed = url?.trim().orEmpty()
        val parsed = trimmed.toHttpUrlOrNull()
        return if (parsed != null && parsed.host.isNotEmpty()) {
            trimmed
        } else {
            PLACEHOLDER_BASE_URL
        }
    }

    /** Constants for [RetrofitClient], and the HTTP caches of the process. */
    companion object {
        /** Syntactically valid but unreachable; used only when no usable server URL is configured. */
        private const val PLACEHOLDER_BASE_URL = "https://localhost/rest/"

        /**
         * The call timeout of the API client, in milliseconds: every call ends, with an answer or a
         * failure, within it.
         */
        const val CALL_TIMEOUT_MILLIS = 120_000L

        /** The connect timeout of the API client, in seconds. */
        const val CONNECT_TIMEOUT_SECONDS = 10L

        /** The read timeout of the API client, in seconds. */
        const val READ_TIMEOUT_SECONDS = 20L

        /** The write timeout of the API client, in seconds. */
        const val WRITE_TIMEOUT_SECONDS = 20L

        /**
         * The open HTTP caches, by canonical directory; in the app this is one entry. OkHttp requires that one `Cache`
         * object alone uses a directory, and allows any number of clients to share it. The process owns them: nothing
         * closes them, so no client can close the cache of another. Guarded by the monitor of this companion;
         * `internal` so a test can end the owner as the end of the process does.
         */
        internal val openCaches = HashMap<File, Cache>()

        /**
         * The one cache of [directory]. A new one gets the one-time eviction before any client can use it.
         */
        @Synchronized
        internal fun cacheOf(directory: File, maxSize: Long): Cache {
            val canonical = directory.canonicalFile
            return openCaches[canonical] ?: Cache(canonical, maxSize).also {
                CacheUtil.evictCredentialedEntriesOnce(it)
                openCaches[canonical] = it
            }
        }

        /** The logging interceptor of the client, at [level]; `internal` so a test can build it at any level. */
        internal fun createLoggingInterceptor(level: HttpLoggingInterceptor.Level): HttpLoggingInterceptor =
            HttpLoggingInterceptor().apply {
                // The credentials travel in the query string (F-31): never log their values.
                redactQueryParams("u", "p", "t", "s", "apiKey")
                // A redirect can carry them in its Location (FU-11).
                redactHeader("Location")
                setLevel(level)
            }
    }

    private fun getOkHttpClient(): OkHttpClient {
        val cacheUtil = CacheUtil(60, 60 * 60 * 24 * 30)

        // BrowsingClient 60
        // MediaAnnotationClient 0
        // MediaLibraryScanningClient 0
        // MediaRetrievalClient 0
        // PlaylistClient 0
        // PodcastClient 60
        // SearchClient 60
        // SystemClient 60
        // AlbumSongListClient 60

        return OkHttpClient.Builder()
            .callTimeout(CALL_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .addInterceptor(ProbeTimeoutInterceptor())
            .addInterceptor(ServerReachabilityInterceptor(NetworkGraph.serverReachability, NetworkGraph::isActiveServerUrl, NetworkGraph::isDeviceConnected))
            .addInterceptor(ServerLogInterceptor())
            .addInterceptor(getHttpLoggingInterceptor())
            .addInterceptor(cacheUtil.offlineInterceptor)
            // Last, so the interceptors above see the request as it was built (A20, AUTH-010): the
            // cache key without the credentials, and a new salt for each call in token mode.
            // The pairs come from this client's own preferences, never from "the active server".
            .addInterceptor(CacheUtil.apiCacheKeyInterceptor { subsonic.newTokenPair() })
            .addNetworkInterceptor(ServerHeaders.createInterceptor())
            .addNetworkInterceptor(CacheUtil.failedRefreshInterceptor)
            // .addNetworkInterceptor(cacheUtil.onlineInterceptor)
            .cache(getCache())
            .setupSsl()
            .build()
    }

    private fun getHttpLoggingInterceptor(): HttpLoggingInterceptor {
        val level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.HEADERS else HttpLoggingInterceptor.Level.NONE
        return createLoggingInterceptor(level)
    }

    private fun getCache(): Cache {
        val cacheSize = 10 * 1024 * 1024
        return cacheOf(App.getContext().cacheDir, cacheSize.toLong())
    }

    private fun OkHttpClient.Builder.setupSsl(): OkHttpClient.Builder {
        ClientCertManager.sslSocketFactory?.let { sslSocketFactory ->
            sslSocketFactory(sslSocketFactory, ClientCertManager.trustManager)
        }
        return this
    }
}