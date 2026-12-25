package com.gesaracino.cithara.subsonic.protocol

import com.gesaracino.cithara.diagnostics.ServerErrors
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.google.gson.JsonParseException
import com.google.gson.stream.MalformedJsonException
import okhttp3.ResponseBody
import java.io.IOException
import java.util.concurrent.CancellationException
import retrofit2.Response

/**
 * Turns any answer into one [ApiOutcome], so every caller decides on meaning and not on
 * transport. Pure: no Android type, no I/O beyond reading the start of an error body.
 *
 * Inputs: a Retrofit `Response<ApiResponse>` ([classify]), an exception ([classify]), and a
 * media answer, that is status, content type and the first bytes ([classifyMedia]).
 *
 * Precedence for a `Response<ApiResponse>`, the first that applies wins:
 * 1. OkHttp's synthetic 504 for an `only-if-cached` request the cache could not answer: [ApiOutcome.CacheOnly].
 * 2. A status that is not success: a failed Subsonic answer in the error body decides through [forSubsonicError] when
 *    its code has a documented meaning (10, 20, 30, 40 to 44, 50, 60, 70). Any other code (0 included) says nothing the
 *    status does not say, and gives way to it: [ApiOutcome.Http].
 * 3. Success without a body or without the `subsonic-response` wrapper: [ApiOutcome.Malformed].
 * 4. Status `ok`: [ApiOutcome.Ok]. The classifier does not look for the wrapper's content: an `ok`
 *    answer without the part the caller wanted is the caller's rule (library sync treats it as empty).
 * 5. Status `failed` with a code: [forSubsonicError]. Without a code, or any other status: [ApiOutcome.Malformed].
 *
 * Precedence for a media answer ([classifyMedia]):
 * 1. A status that is not 2xx: as in 2.
 * 2. Bytes that are a failed Subsonic answer: [forSubsonicError], whatever the content type says
 *    (servers send a JSON or XML error as `audio/mpeg` or as `text/xml`).
 * 3. No bytes, or text where media was due (a text content type with text bytes, or any Subsonic
 *    wrapper): [ApiOutcome.Malformed].
 * 4. Anything else is [ApiOutcome.Ok]: the bytes decide, so audio served with a `text/xml` type plays.
 *
 * An exception ([classify]): cancellation is rethrown (it is not an answer), a JSON parse failure is
 * [ApiOutcome.Malformed], any other `IOException` (timeout, refused or cut connection, TLS) is
 * [ApiOutcome.Network], any other exception is [ApiOutcome.Malformed]. An `Error` is rethrown.
 *
 * No answer is read as "the server does not have this operation": a missing route, a message text and a code that also
 * means something else do not prove it. That is decided from the documented API version and the documented server
 * limits only ([com.gesaracino.cithara.subsonic.capability.OperationCapabilities]).
 */
class ApiOutcomeClassifier {
    /** The outcome of a Retrofit answer. Reads at most the first [MAX_HEAD] bytes of the error body, without consuming it. */
    fun classify(response: Response<ApiResponse>): ApiOutcome {
        if (isOfflineCacheMiss(response.raw())) return ApiOutcome.CacheOnly

        if (!response.isSuccessful) {
            val head = peekHead(response.errorBody())
            val failure = if (looksLikeText(head)) ServerErrors.parseFailure(decode(head)) else null
            return forErrorStatus(response.code(), failure)
        }

        // The Kotlin type is non-null, but Gson can still store null for an explicit JSON null.
        val answer: SubsonicResponse = response.body()?.subsonicResponse ?: return ApiOutcome.Malformed
        return when (answer.status) {
            ResponseStatus.OK -> ApiOutcome.Ok
            ResponseStatus.FAILED -> forSubsonicError(answer.error?.code, answer.error?.message)
            else -> ApiOutcome.Malformed
        }
    }

    /** The outcome of a request that got no answer. Rethrows a [CancellationException] and any `Error`. */
    fun classify(error: Throwable): ApiOutcome = when (error) {
        is CancellationException -> throw error
        is Error -> throw error
        is MalformedJsonException, is JsonParseException -> ApiOutcome.Malformed
        is IOException -> ApiOutcome.Network(error)
        else -> ApiOutcome.Malformed
    }

    /**
     * The outcome of a media answer (stream, download, cover): the HTTP [status], the
     * `Content-Type` header ([contentType], null when absent) and the first bytes of the body
     * ([head], 512 are enough; only the first [MAX_HEAD] are read).
     */
    fun classifyMedia(status: Int, contentType: String?, head: ByteArray): ApiOutcome {
        val textual = looksLikeText(head)
        val failure = if (textual) ServerErrors.parseFailure(decode(head)) else null

        if (status !in 200..299) return forErrorStatus(status, failure)

        if (failure != null) return forSubsonicError(failure.code, failure.message)
        if (head.isEmpty()) return ApiOutcome.Malformed
        if (textual && (isTextType(contentType) || WRAPPER in decode(head))) return ApiOutcome.Malformed
        return ApiOutcome.Ok
    }

    /** The outcome of a Subsonic error, by its code alone. A missing [code] is [ApiOutcome.Malformed]. */
    fun forSubsonicError(code: Int?, message: String?): ApiOutcome {
        if (code == null) return ApiOutcome.Malformed
        return when (code) {
            10 -> ApiOutcome.MissingParameter
            20, 30 -> ApiOutcome.VersionMismatch(code)
            40 -> ApiOutcome.WrongCredentials
            41, 42 -> ApiOutcome.MethodRefused(code)
            43, 44 -> ApiOutcome.AuthConflict(code)
            50 -> ApiOutcome.NotAuthorized
            70 -> ApiOutcome.NotFound
            else -> ApiOutcome.ServerError(code, message)
        }
    }

    // A status that is not success, with the failed Subsonic answer in its body when there is one.
    private fun forErrorStatus(status: Int, failure: ServerErrors.Failure?): ApiOutcome {
        val code = failure?.code ?: return ApiOutcome.Http(status)
        // An error 0 or another code without a documented meaning: the status (429, 500) is the better answer.
        val outcome = forSubsonicError(code, failure.message)
        return if (outcome is ApiOutcome.ServerError && outcome.code != TRIAL_OVER) ApiOutcome.Http(status) else outcome
    }

    companion object {
        /** Most bytes of a body the classifier reads. */
        const val MAX_HEAD = 2048

        private const val WRAPPER = "subsonic-response"
        private const val TRIAL_OVER = 60

        /** The one classifier. */
        val DEFAULT = ApiOutcomeClassifier()

        /**
         * Whether [raw] is OkHttp's synthetic answer to a request that may only be answered from
         * the cache and was not: status 504, no network response, no cache response, and a request
         * that asked for `only-if-cached` (the offline interceptor does, `CacheUtil`). A 504 that
         * a server or gateway sent has a network response; one built by hand has no such request.
         */
        @JvmStatic
        fun isOfflineCacheMiss(raw: okhttp3.Response): Boolean =
            raw.code == 504 && raw.networkResponse == null && raw.cacheResponse == null &&
                raw.request.cacheControl.onlyIfCached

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

        private fun decode(head: ByteArray): String = String(head, 0, minOf(head.size, MAX_HEAD), Charsets.UTF_8)

        // JSON and XML documents start with "{" or "<" (after a byte order mark and white space).
        private fun looksLikeText(head: ByteArray): Boolean {
            var i = 0
            if (head.size >= 3 && head[0] == 0xEF.toByte() && head[1] == 0xBB.toByte() && head[2] == 0xBF.toByte()) i = 3
            while (i < head.size && head[i] in WHITE_SPACE) i++
            return i < head.size && (head[i] == '{'.code.toByte() || head[i] == '<'.code.toByte())
        }

        private val WHITE_SPACE = byteArrayOf(' '.code.toByte(), '\t'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())

        private fun isTextType(contentType: String?): Boolean {
            val type = contentType?.lowercase() ?: return false
            return ServerErrors.isTextAnswer(type) || "html" in type || type.startsWith("text/")
        }
    }
}
