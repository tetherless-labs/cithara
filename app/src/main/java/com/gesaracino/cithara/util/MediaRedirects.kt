package com.gesaracino.cithara.util

import okhttp3.HttpUrl
import okhttp3.Interceptor

/**
 * The one rule for a redirect of a song or a download (ADR-004 004-5). A step from https to http is never taken. A
 * step to an address that carries sign-in data of the first request (`t`, `s`, `p`, `apiKey`) is taken only within
 * the origin of that request: the same scheme, host and port (RFC 9110 §4.3.1; [HttpUrl] lower-cases the host and
 * resolves the default port). Every other step is taken.
 */
object MediaRedirects {
    private val SIGN_IN = listOf("t", "s", "p", "apiKey")

    /** A shorter value is not looked for: it could be part of any address. What opens an account is longer. */
    private const val SHORTEST = 6

    /** How many times an address inside an address is decoded. A login proxy encodes it once or twice. */
    private const val DECODINGS = 5

    private val ENCODED = Regex("(%[0-9A-Fa-f]{2})+")

    /** Where [location], the answer to a request for [from], leads; null when that step must not be taken. */
    fun follow(first: HttpUrl, from: HttpUrl, location: String): HttpUrl? {
        val to = from.resolve(location) ?: return null
        if (from.isHttps && !to.isHttps) return null
        val sameOrigin = to.scheme == first.scheme && to.host == first.host && to.port == first.port
        return to.takeIf { sameOrigin || !carriesSignIn(first, it) }
    }

    /**
     * For OkHttp, as a network interceptor, so it sees every step: the answer of a step that must not be taken loses
     * its `Location`. OkHttp then follows nothing and the caller gets the HTTP status.
     */
    @JvmField
    val interceptor = Interceptor { chain ->
        val response = chain.proceed(chain.request())
        val location = response.header("Location")
        if (location == null || follow(chain.call().request().url, chain.request().url, location) != null) {
            response
        } else {
            response.newBuilder().removeHeader("Location").build()
        }
    }

    /** The values are looked for anywhere in [to], by value: under any name, also inside an encoded address. */
    private fun carriesSignIn(first: HttpUrl, to: HttpUrl): Boolean {
        val values = SIGN_IN.flatMap { first.queryParameterValues(it) }.filterNotNull().filter { it.length >= SHORTEST }
        return generateSequence(to.toString(), ::decode).take(DECODINGS + 1).any { text -> values.any { it in text } }
    }

    /** [text] with its percent escapes resolved once, or null when it has none. */
    private fun decode(text: String): String? {
        if (!ENCODED.containsMatchIn(text)) return null
        return ENCODED.replace(text) { run ->
            String(ByteArray(run.value.length / 3) { run.value.substring(it * 3 + 1, it * 3 + 3).toInt(16).toByte() })
        }
    }
}
