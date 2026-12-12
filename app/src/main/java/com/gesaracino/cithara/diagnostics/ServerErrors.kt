package com.gesaracino.cithara.diagnostics

import com.gesaracino.cithara.core.network.FailureCause
import com.google.gson.JsonParser
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Turns what came back from the server into the short text of a server log entry. Pure. Nothing
 * here keeps an exception's message or an address: they can hold the server address, the user
 * name or the login token. Only the kind of failure and the server's own error message are kept.
 */
object ServerErrors {
    private const val MAX_MESSAGE = 200

    private val REASONS = mapOf(
        400 to "Bad Request", 401 to "Unauthorized", 403 to "Forbidden", 404 to "Not Found",
        405 to "Method Not Allowed", 408 to "Request Timeout", 410 to "Gone", 413 to "Payload Too Large",
        416 to "Range Not Satisfiable", 429 to "Too Many Requests", 500 to "Internal Server Error",
        501 to "Not Implemented", 502 to "Bad Gateway", 503 to "Service Unavailable", 504 to "Gateway Timeout",
    )

    /** "HTTP 502 Bad Gateway" for an error status, null for a status that is not one (below 400). */
    @JvmStatic
    fun forHttpStatus(code: Int, reason: String?): String? {
        if (code < 400) return null
        val text = reason?.trim()?.takeIf { it.isNotEmpty() && it.length <= 60 } ?: REASONS[code]
        return if (text != null) "HTTP $code $text" else "HTTP $code"
    }

    /**
     * "No answer: …" for a request that got no answer, or null when it was cancelled (the user
     * skipped, a list scrolled), which says nothing about the server. Wrapped causes are followed.
     */
    @JvmStatic
    fun noAnswer(error: Throwable): String? {
        val cause = rootNetworkCause(error) ?: return "No answer: ${error.javaClass.simpleName}"
        val kind = when (cause) {
            is SocketTimeoutException -> if (cause.message.orEmpty().contains("connect", ignoreCase = true)) "connection timed out" else "timed out"
            is InterruptedIOException -> if (cause.message == "timeout") "timed out" else return null
            is UnknownHostException -> "unknown host"
            is NoRouteToHostException -> "no route to host"
            is ConnectException -> connectKind(cause)
            is SSLException -> "secure connection failed (certificate or TLS)"
            is SocketException -> "connection lost"
            is EOFException, is ProtocolException -> "answer cut off"
            is IOException -> if (cause.message == "Canceled") return null else cause.javaClass.simpleName
            else -> cause.javaClass.simpleName
        }
        return "No answer: $kind"
    }

    /**
     * "Subsonic error 70: Album not found" when [body] (the start of an answer, JSON or XML) is a
     * Subsonic `status="failed"` answer, null otherwise.
     */
    @JvmStatic
    fun subsonicFailure(body: String?): String? =
        parseFailure(body)?.let { format(it.codeText, it.message) }

    /**
     * What a failed Subsonic answer says: the `code` and `message` of its error, as the server
     * wrote them. [codeText] is the code's digits exactly as found, [code] the same as a number
     * (null when there is none, or it does not fit an `Int`). Either is null when the answer has
     * no such part.
     */
    data class Failure(val codeText: String?, val message: String?) {
        val code: Int? get() = codeText?.toIntOrNull()
    }

    /**
     * The [Failure] in [body] (the start of an answer, JSON or XML) when it is a Subsonic
     * `status="failed"` answer, null otherwise (an `ok` answer, another document, no body). A
     * failed answer with no readable error gives a [Failure] with both parts null.
     */
    @JvmStatic
    fun parseFailure(body: String?): Failure? {
        if (body.isNullOrEmpty()) return null
        return if (JSON_FAILED.containsMatchIn(body)) {
            val error = JSON_ERROR.find(body)?.value ?: return Failure(null, null)
            val code = JSON_CODE.find(error)?.groupValues?.get(1)
            val message = JSON_MESSAGE.find(error)?.groupValues?.get(1)?.let(::unescapeJson)
            Failure(code, message)
        } else if (XML_FAILED.containsMatchIn(body)) {
            val error = XML_ERROR.find(body)?.value ?: return Failure(null, null)
            val code = XML_CODE.find(error)?.groupValues?.get(1)
            val message = XML_MESSAGE.find(error)?.groupValues?.get(1)?.let(::unescapeXml)
            Failure(code, message)
        } else {
            null
        }
    }

    /** Whether a Content-Type is one a Subsonic error comes in (JSON or XML), so the body is worth a look. */
    @JvmStatic
    fun isTextAnswer(contentType: String?): Boolean {
        val type = contentType?.lowercase() ?: return false
        return "json" in type || "xml" in type
    }

    /** The request's name from a URL path: `/rest/getAlbum.view` is `getAlbum`. */
    @JvmStatic
    fun requestName(path: String?): String {
        val last = path?.trimEnd('/')?.substringAfterLast('/').orEmpty()
        return last.removeSuffix(".view").ifEmpty { "-" }
    }

    private fun format(code: String?, message: String?): String {
        val text = message?.trim()?.take(MAX_MESSAGE)?.takeIf { it.isNotEmpty() }
        return when {
            code != null && text != null -> "Subsonic error $code: $text"
            code != null -> "Subsonic error $code"
            text != null -> "Subsonic error: $text"
            else -> "Subsonic error"
        }
    }

    // Follows wrappers (Media3's HttpDataSourceException, Retrofit's) down to the network failure.
    private fun rootNetworkCause(error: Throwable): Throwable? = FailureCause.rootNetworkCause(error)

    private fun connectKind(e: ConnectException): String {
        val messages = generateSequence<Throwable>(e) { it.cause }.take(6).joinToString(" ") { it.message.orEmpty() }
        return when {
            "ECONNREFUSED" in messages || "refused" in messages.lowercase() -> "connection refused"
            "EHOSTUNREACH" in messages || "No route to host" in messages -> "no route to host"
            "ENETUNREACH" in messages || "Network is unreachable" in messages -> "network unreachable"
            "ETIMEDOUT" in messages || "timed out" in messages.lowercase() -> "connection timed out"
            else -> "could not connect"
        }
    }

    private fun unescapeJson(raw: String): String = try {
        JsonParser.parseString("\"$raw\"").asString
    } catch (e: RuntimeException) {
        raw
    }

    private fun unescapeXml(raw: String): String = raw
        .replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    private val JSON_FAILED = Regex(""""status"\s*:\s*"failed"""")
    private val JSON_ERROR = Regex(""""error"\s*:\s*\{[^}]*\}""")
    private val JSON_CODE = Regex(""""code"\s*:\s*(\d+)""")
    private val JSON_MESSAGE = Regex(""""message"\s*:\s*"((?:[^"\\]|\\.)*)"""")
    private val XML_FAILED = Regex("""<subsonic-response\b[^>]*\bstatus\s*=\s*["']failed["']""")
    private val XML_ERROR = Regex("""<error\b[^>]*>""")
    private val XML_CODE = Regex("""\bcode\s*=\s*["'](\d+)["']""")
    private val XML_MESSAGE = Regex("""\bmessage\s*=\s*"([^"]*)"""")
}
