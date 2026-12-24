package com.gesaracino.cithara.util

import android.util.Log
import com.gesaracino.cithara.model.ServerContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer

/**
 * Adds headers to requests sent to the signed-in server, for example `Authorization` for basic
 * auth. Register one with [ServerHeaders.register].
 *
 * A source is only called for URLs on the server's own origin. Whatever it returns is validated
 * like user-entered custom headers, so it doesn't need to repeat those checks.
 */
fun interface HeaderSource {
    fun getHeaders(server: ServerContext): Map<String, String>?
}

/**
 * Works out which headers a request to the signed-in server gets, and attaches them.
 *
 * Headers from every registered [HeaderSource] (e.g. basic auth) are merged first, in registration
 * order. The user's custom headers are applied last, so they override anything else. Header
 * names are compared case-insensitively.
 *
 * Every request path asks here, so a new source applies everywhere and gets the same guarantees as
 * custom headers:
 * - nothing is sent to other hosts, and each redirect hop is checked again;
 * - invalid names or values are dropped instead of sent;
 * - a source that throws is skipped, the request still goes out.
 *
 * Headers are attached either by [Interceptor] (Retrofit, Glide, ExoPlayer, all OkHttp) or by
 * [openConnectionForActiveServer] (external downloads, `HttpURLConnection`).
 *
 * Nothing is persisted: headers are computed per request and the stored server is never modified.
 */
object ServerHeaders {
    private const val TAG = "ServerHeaders"

    /** Most redirects [openConnectionForActiveServer] follows, like browsers and OkHttp. */
    private const val MAX_REDIRECTS = 20

    private val sources = CopyOnWriteArrayList<HeaderSource>()

    // Servers under a connection test: one from the editor, and every server of the list while
    // their status is checked. Each is asked in turn, so concurrent checks do not hide each other.
    private val testServers = CopyOnWriteArrayList<ServerContext>()

    @JvmStatic
    fun register(source: HeaderSource) {
        sources.addIfAbsent(source)
    }

    @JvmStatic
    fun unregister(source: HeaderSource) {
        sources.remove(source)
    }

    /**
     * Temporarily supplies [server]'s headers to [getHeadersForActiveServer] while a connection
     * test is in flight, before the server is signed in to. Replaces every other test server.
     * Clear it with [clearTestServer].
     */
    @JvmStatic
    @Synchronized
    fun setTestServer(server: ServerContext?) {
        testServers.clear()
        if (server != null) testServers.add(server)
    }

    /**
     * Clears the test server, but only if it is still [server], so a late result can't clear a newer
     * test. By identity: [ServerContext] is a data class, and two checks of one server are equal.
     * Not `removeIf`: Android 7's CopyOnWriteArrayList has no removeIf of its own, and the default
     * one removes through an iterator that cannot remove (UnsupportedOperationException). The
     * changes to the list are synchronized, so the index cannot move before the removal.
     */
    @JvmStatic
    @Synchronized
    fun clearTestServer(server: ServerContext) {
        val index = testServers.indexOfFirst { it === server }
        if (index >= 0) testServers.removeAt(index)
    }

    /**
     * Like [setTestServer], but keeps the other test servers, for checks that run side by side.
     * Remove it with [clearTestServer] when its check ends.
     */
    @JvmStatic
    @Synchronized
    fun addTestServer(server: ServerContext) {
        testServers.add(server)
    }

    /** Merged headers for [url] if it belongs to [server], otherwise empty. */
    @JvmStatic
    fun getHeadersForUrl(url: String?, server: ServerContext): Map<String, String> {
        if (sources.isEmpty() && server.customHeaders.isNullOrBlank()) return emptyMap()
        if (!CustomHeaders.isServerOrigin(url, server.addresses)) return emptyMap()

        val merged = LinkedHashMap<String, String>()
        for (source in sources) {
            val headers = try {
                source.getHeaders(server)
            } catch (e: Exception) {
                Log.w(TAG, "Header source ${source.javaClass.name} failed, skipping it", e)
                null
            } ?: continue
            for ((name, value) in headers) {
                if (CustomHeaders.isValid(name, value)) {
                    putIgnoringCase(merged, name, value)
                } else {
                    Log.w(TAG, "Dropping invalid header \"$name\" from ${source.javaClass.name}")
                }
            }
        }
        // Already validated by parse(). Applied last so the user's custom headers override sources.
        CustomHeaders.parse(server.customHeaders).forEach { (name, value) -> putIgnoringCase(merged, name, value) }
        return merged
    }

    /** Headers of the signed-in server (or the server under [setTestServer]) if [url] points at it, otherwise empty. */
    @JvmStatic
    fun getHeadersForActiveServer(url: String?): Map<String, String> =
        getHeadersForActiveServer(url) { signedInServer() }

    /** [getHeadersForActiveServer] with the signed-in server supplied by [signedInServer]. */
    internal fun getHeadersForActiveServer(
        url: String?,
        signedInServer: () -> ServerContext?
    ): Map<String, String> {
        val test = testServers.firstOrNull { CustomHeaders.isServerOrigin(url, it.addresses) }
        if (test != null) return getHeadersForUrl(url, test)
        val server = signedInServer() ?: return emptyMap()
        return getHeadersForUrl(url, server)
    }

    /** The signed-in server from the app preferences, or null when it has nothing to add. */
    private fun signedInServer(): ServerContext? {
        val raw = Preferences.getCustomHeaders()
        if (sources.isEmpty() && raw.isNullOrBlank()) return null
        return ServerContext(
            addresses = listOf(Preferences.getServer()),
            customHeaders = raw
        )
    }

    /** OkHttp interceptor adding the signed-in server's headers, looked up on every request. */
    @JvmStatic
    fun createInterceptor(): Interceptor = Interceptor { url -> getHeadersForActiveServer(url) }

    /**
     * Opens [url] with the signed-in server's headers when it points at that server.
     *
     * [HttpURLConnection] would follow a redirect without asking and carry the request headers with it, so redirects
     * are followed here: every step is checked ([MediaRedirects]) and gets the headers only at the server. A step that
     * must not be taken is not followed: the connection with its 3xx answer is returned. [configure] is applied to
     * each connection before it connects.
     */
    @JvmStatic
    fun openConnectionForActiveServer(url: String, configure: Consumer<HttpURLConnection>): HttpURLConnection {
        val first = url.toHttpUrlOrNull()
        var current = URL(url)
        repeat(MAX_REDIRECTS + 1) {
            val connection = current.openConnection() as HttpURLConnection
            configure.accept(connection)
            connection.instanceFollowRedirects = false
            getHeadersForActiveServer(current.toString()).forEach { (name, value) ->
                connection.setRequestProperty(name, value)
            }
            val code = connection.responseCode
            val location = connection.getHeaderField("Location")
            if (code !in 300..399 || code == HttpURLConnection.HTTP_NOT_MODIFIED || location == null) {
                return connection
            }
            val from = current.toString().toHttpUrlOrNull()
            val next = if (first != null && from != null) MediaRedirects.follow(first, from, location) else null
            current = next?.toUrl() ?: return connection
            connection.disconnect()
        }
        // Not the address: it carries the credentials, and the caller logs the exception's message.
        throw IOException("Too many redirects")
    }

    /** Puts [name] into [map], replacing an existing entry whose name differs only in case. */
    private fun putIgnoringCase(map: MutableMap<String, String>, name: String, value: String) {
        map.keys.firstOrNull { it.equals(name, ignoreCase = true) }?.let { map.remove(it) }
        map[name] = value
    }

    /**
     * Adds the headers returned by [getHeaders] for the request URL to OkHttp requests.
     *
     * Install it with `addNetworkInterceptor`: a network interceptor runs once per network request,
     * including every redirect hop, so [getHeaders] is asked again for each URL and the headers do
     * not follow a redirect to another host. It also runs after application interceptors such as
     * `HttpLoggingInterceptor`, so the values are not logged.
     */
    class Interceptor(
        private val getHeaders: (url: String) -> Map<String, String>
    ) : okhttp3.Interceptor {

        override fun intercept(chain: okhttp3.Interceptor.Chain): Response {
            val request = chain.request()
            val headers = getHeaders(request.url.toString())
            if (headers.isEmpty()) return chain.proceed(request)

            val builder = request.newBuilder()
            headers.forEach { (name, value) -> builder.header(name, value) }
            return chain.proceed(builder.build())
        }
    }
}
