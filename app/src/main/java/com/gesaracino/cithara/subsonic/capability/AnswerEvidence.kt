package com.gesaracino.cithara.subsonic.capability

import com.gesaracino.cithara.diagnostics.ServerErrors
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import com.google.gson.JsonParseException
import com.google.gson.stream.MalformedJsonException
import okhttp3.ResponseBody
import retrofit2.Response
import java.io.IOException
import java.util.concurrent.CancellationException

/**
 * What a raw answer proves about a server, and nothing more. Only categories and numbers are kept:
 * never a server message, an address or a credential. Most values say whether a Subsonic answer
 * was present ([hasSubsonicBody]), because the same status means different things with and
 * without one.
 */
sealed interface AnswerEvidence {
    /** A successful Subsonic answer: the operation ran. The only evidence that proves support. */
    data object Ok : AnswerEvidence

    /** An answer of the HTTP cache alone, or OkHttp's own to a request only the cache could serve. It says nothing about the server. */
    data object CacheOnly : AnswerEvidence

    /** HTTP 404, 410 or 501 with no Subsonic answer: a route is missing, which a proxy or a disabled feature can also mean. */
    data class NoRoute(val status: Int) : AnswerEvidence

    /** Any other HTTP status that is not success and carries no Subsonic answer. */
    data class HttpError(val status: Int) : AnswerEvidence

    /** HTTP 401 without a Subsonic code that says otherwise, or Subsonic error 40, 41, 42 or 44. */
    data class Authentication(val hasSubsonicBody: Boolean) : AnswerEvidence

    /** Subsonic error 50: the user may not do this. */
    data class Authorization(val hasSubsonicBody: Boolean) : AnswerEvidence

    /** Subsonic error 10: a required parameter is missing. */
    data class MissingParameter(val hasSubsonicBody: Boolean) : AnswerEvidence

    /** Subsonic error 20 or 30: client or server must upgrade. */
    data class VersionMismatch(val code: Int, val hasSubsonicBody: Boolean) : AnswerEvidence

    /** Subsonic error 70, whatever its message says: it may be a missing item or a missing operation. */
    data class NotFound(val hasSubsonicBody: Boolean) : AnswerEvidence

    /**
     * Any other Subsonic error: 0 ("something went wrong" on every server), 43 (several sign-in methods sent: a client
     * error), 60 (the trial is over) and codes without a documented meaning.
     */
    data class ServerError(val code: Int, val hasSubsonicBody: Boolean) : AnswerEvidence

    /** An answer that is not a usable Subsonic answer. */
    data object Malformed : AnswerEvidence

    /** The request got no answer (timeout, refused or cut connection, TLS). */
    data object Network : AnswerEvidence
}

/**
 * Reads a raw answer into an [AnswerEvidence]. It never reads an error message: the same status or code can mean
 * several things, and this class only reports which one it saw.
 *
 * - A Retrofit answer: one the HTTP cache served without the network, whatever its status, and
 *   OkHttp's synthetic only-if-cached miss are [AnswerEvidence.CacheOnly]. A
 *   status that is not 2xx is read through at most [MAX_HEAD] bytes of its error body (not
 *   consumed): for 401 and 403 a code with a documented meaning (10, 20, 30, 40 to 44, 50, 60, 70)
 *   is classified by that code, and anything else (error 0, another code, no code, no body) by the
 *   status, 401 as [AnswerEvidence.Authentication] (its `hasSubsonicBody` tells whether a Subsonic
 *   error came with it) and 403 as [AnswerEvidence.HttpError]; for the other statuses a failed Subsonic
 *   answer with a code is classified by that code; otherwise 404, 410 and 501 are
 *   [AnswerEvidence.NoRoute], any other status [AnswerEvidence.HttpError]. A 2xx answer is [AnswerEvidence.Ok] for status `ok`, by
 *   code for status `failed` with a code, and [AnswerEvidence.Malformed] otherwise.
 * - Codes: 40, 41, 42 and 44 authentication, 50 authorization, 10 missing parameter, 20 and 30 version
 *   mismatch, 70 not found, every other code (0 included) a server error.
 * - An exception ([classify]): cancellation and any `Error` are rethrown, a JSON parse failure is
 *   [AnswerEvidence.Malformed], any other `IOException` [AnswerEvidence.Network], anything else
 *   [AnswerEvidence.Malformed].
 */
object AnswerEvidenceClassifier {
    /** Most bytes of an error body that are read. */
    const val MAX_HEAD = 2048

    private const val CONFLICTING_SIGN_IN = 43
    private val DOCUMENTED_CODES = setOf(10, 20, 30, 40, 41, 42, 43, 44, 50, 60, 70)

    /** The evidence in a Retrofit answer. Reads at most [MAX_HEAD] bytes of the error body, without consuming it. */
    fun classify(response: Response<ApiResponse>): AnswerEvidence {
        val raw = response.raw()
        if (ApiOutcomeClassifier.isOfflineCacheMiss(raw) || (raw.cacheResponse != null && raw.networkResponse == null)) {
            return AnswerEvidence.CacheOnly
        }

        if (!response.isSuccessful) {
            val head = peekHead(response.errorBody())
            val code = if (looksLikeText(head)) {
                ServerErrors.parseFailure(String(head, Charsets.UTF_8))?.code
            } else {
                null
            }
            val status = response.code()
            // Under 401 and 403 a code with a documented meaning decides; otherwise the status does. 401 asks for a
            // sign-in; 403 does not say that the credentials are invalid (RFC 9110 15.5.4).
            if (status == 401 || status == 403) {
                return when {
                    code != null && code in DOCUMENTED_CODES -> forCode(code, hasSubsonicBody = true)
                    status == 401 -> AnswerEvidence.Authentication(hasSubsonicBody = code != null)
                    else -> AnswerEvidence.HttpError(status)
                }
            }
            if (code != null) return forCode(code, hasSubsonicBody = true)
            return when (status) {
                404, 410, 501 -> AnswerEvidence.NoRoute(status)
                else -> AnswerEvidence.HttpError(status)
            }
        }

        // The Kotlin type is non-null, but Gson can still store null for an explicit JSON null.
        val answer = response.body()?.subsonicResponse ?: return AnswerEvidence.Malformed
        return when (answer.status) {
            ResponseStatus.OK -> AnswerEvidence.Ok
            ResponseStatus.FAILED -> answer.error?.code?.let { forCode(it, hasSubsonicBody = true) } ?: AnswerEvidence.Malformed
            else -> AnswerEvidence.Malformed
        }
    }

    /**
     * Whether [evidence] says the server did not serve the operation: any server error but 43 (a client error), a missing
     * route, an HTTP 5xx, 408 or 429, a malformed answer, "not found". Not: connectivity (network, cache only), sign-in and permission answers, a missing parameter,
     * a version mismatch, any other HTTP 4xx, and [AnswerEvidence.Ok]. Android Auto answers the saved stations for these.
     */
    fun isServerFailure(evidence: AnswerEvidence): Boolean = when (evidence) {
        is AnswerEvidence.ServerError -> evidence.code != CONFLICTING_SIGN_IN
        is AnswerEvidence.NoRoute, is AnswerEvidence.Malformed, is AnswerEvidence.NotFound -> true
        is AnswerEvidence.HttpError -> evidence.status in 500..599 || evidence.status == 408 || evidence.status == 429
        AnswerEvidence.Ok, AnswerEvidence.Network, AnswerEvidence.CacheOnly,
        is AnswerEvidence.Authentication, is AnswerEvidence.Authorization,
        is AnswerEvidence.MissingParameter, is AnswerEvidence.VersionMismatch -> false
    }

    /** The evidence in a request that got no answer. Rethrows a [CancellationException] and any `Error`. */
    fun classify(error: Throwable): AnswerEvidence = when (error) {
        is CancellationException -> throw error
        is Error -> throw error
        is MalformedJsonException, is JsonParseException -> AnswerEvidence.Malformed
        is IOException -> AnswerEvidence.Network
        else -> AnswerEvidence.Malformed
    }

    private fun forCode(code: Int, hasSubsonicBody: Boolean): AnswerEvidence = when (code) {
        40, 41, 42, 44 -> AnswerEvidence.Authentication(hasSubsonicBody)
        50 -> AnswerEvidence.Authorization(hasSubsonicBody)
        10 -> AnswerEvidence.MissingParameter(hasSubsonicBody)
        20, 30 -> AnswerEvidence.VersionMismatch(code, hasSubsonicBody)
        70 -> AnswerEvidence.NotFound(hasSubsonicBody)
        else -> AnswerEvidence.ServerError(code, hasSubsonicBody)
    }

    private fun peekHead(body: ResponseBody?): ByteArray {
        if (body == null) return ByteArray(0)
        return try {
            val source = body.source().peek()
            val buffer = ByteArray(MAX_HEAD)
            var size = 0
            while (size < MAX_HEAD) {
                val read = source.read(buffer, size, MAX_HEAD - size)
                if (read < 0) break
                size += read
            }
            buffer.copyOf(size)
        } catch (e: IOException) {
            ByteArray(0)
        }
    }

    // JSON and XML documents start with "{" or "<" (after a byte order mark and white space).
    private fun looksLikeText(head: ByteArray): Boolean {
        var i = 0
        if (head.size >= 3 && head[0] == 0xEF.toByte() && head[1] == 0xBB.toByte() && head[2] == 0xBF.toByte()) i = 3
        while (i < head.size && head[i].toInt().toChar() in " \t\r\n") i++
        return i < head.size && (head[i] == '{'.code.toByte() || head[i] == '<'.code.toByte())
    }
}
