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
 * One way a server says "I do not have this operation". The shapes differ per server (see
 * [ApiOutcomeClassifier.DEFAULT_NOT_SUPPORTED]); every row names the server and the evidence it
 * comes from, so a recorded answer can confirm or change it (PROTO-001) by editing one row.
 */
data class NotSupportedRule(
    /** The server this shape was read from. */
    val server: String,
    /** Where the shape comes from: the evidence note, its section and line, and the server source line. */
    val evidence: String,
    val shape: Shape,
) {
    sealed interface Shape

    /**
     * An HTTP status that says it. [onlyWithoutEnvelope]: only when the body is not a Subsonic
     * answer (a Subsonic answer on the same status says more than the status does).
     * [onMedia]: whether the rule also applies to a media answer. A missing media item is a 404
     * too, so a rule that reads a status as "operation missing" must keep it off the media path.
     */
    data class HttpStatus(
        val status: Int,
        val onlyWithoutEnvelope: Boolean = false,
        val onMedia: Boolean = true,
    ) : Shape

    /** A Subsonic error with this [code] whose message matches [message] (whole message, trimmed, ignoring case). */
    data class ErrorMessage(val code: Int, val message: Regex) : Shape
}

/**
 * Turns any answer into one [ApiOutcome], so every caller decides on meaning and not on
 * transport. Pure: no Android type, no I/O beyond reading the start of an error body.
 *
 * Inputs: a Retrofit `Response<ApiResponse>` ([classify]), an exception ([classify]), and a
 * media answer, that is status, content type and the first bytes ([classifyMedia]).
 *
 * Precedence for a `Response<ApiResponse>`, the first that applies wins:
 * 1. OkHttp's synthetic 504 for an `only-if-cached` request the cache could not answer: [ApiOutcome.CacheOnly].
 * 2. A status that is not success: a [NotSupportedRule.HttpStatus] row gives [ApiOutcome.NotSupported]; else
 *    a failed Subsonic answer in the error body decides through [forSubsonicError], except that a
 *    plain error 0 gives way to the status (it says nothing the status does not): [ApiOutcome.Http].
 * 3. Success without a body or without the `subsonic-response` wrapper: [ApiOutcome.Malformed].
 * 4. Status `ok`: [ApiOutcome.Ok]. The classifier does not look for the wrapper's content: an `ok`
 *    answer without the part the caller wanted is the caller's rule (library sync treats it as empty).
 * 5. Status `failed` with a code: [forSubsonicError]. Without a code, or any other status: [ApiOutcome.Malformed].
 *
 * Precedence for a media answer ([classifyMedia]):
 * 1. A status that is not 2xx: as in 2, but a 404 is [ApiOutcome.Http] unless the body says more (the item is gone, the
 *    operation is not missing).
 * 2. Bytes that are a failed Subsonic answer: [forSubsonicError], whatever the content type says
 *    (servers send a JSON or XML error as `audio/mpeg` or as `text/xml`).
 * 3. No bytes, or text where media was due (a text content type with text bytes, or any Subsonic
 *    wrapper): [ApiOutcome.Malformed].
 * 4. Anything else is [ApiOutcome.Ok]: the bytes decide, so audio served with a `text/xml` type plays.
 *
 * An exception ([classify]): cancellation is rethrown (it is not an answer), a JSON parse failure is
 * [ApiOutcome.Malformed], any other `IOException` (timeout, refused or cut connection, TLS) is
 * [ApiOutcome.Network], any other exception is [ApiOutcome.Malformed]. An `Error` is rethrown.
 */
class ApiOutcomeClassifier(
    private val notSupported: List<NotSupportedRule> = DEFAULT_NOT_SUPPORTED,
) {
    /** The outcome of a Retrofit answer. Reads at most the first [MAX_HEAD] bytes of the error body, without consuming it. */
    fun classify(response: Response<ApiResponse>): ApiOutcome {
        if (isOfflineCacheMiss(response.raw())) return ApiOutcome.CacheOnly

        if (!response.isSuccessful) {
            val head = peekHead(response.errorBody())
            val failure = if (looksLikeText(head)) ServerErrors.parseFailure(decode(head)) else null
            return forErrorStatus(response.code(), failure, media = false)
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

        if (status !in 200..299) return forErrorStatus(status, failure, media = true)

        if (failure != null) return forSubsonicError(failure.code, failure.message)
        if (head.isEmpty()) return ApiOutcome.Malformed
        if (textual && (isTextType(contentType) || WRAPPER in decode(head))) return ApiOutcome.Malformed
        return ApiOutcome.Ok
    }

    /**
     * The outcome of a Subsonic error: the [NotSupportedRule.ErrorMessage] rows first, then the code.
     * A missing [code] is [ApiOutcome.Malformed].
     */
    fun forSubsonicError(code: Int?, message: String?): ApiOutcome {
        if (code == null) return ApiOutcome.Malformed
        val text = message?.trim().orEmpty()
        val missing = notSupported.any { rule ->
            val shape = rule.shape
            shape is NotSupportedRule.ErrorMessage && shape.code == code && shape.message.matches(text)
        }
        if (missing) return ApiOutcome.NotSupported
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
    private fun forErrorStatus(status: Int, failure: ServerErrors.Failure?, media: Boolean): ApiOutcome {
        val missing = notSupported.any { rule ->
            val shape = rule.shape
            shape is NotSupportedRule.HttpStatus && shape.status == status &&
                (failure == null || !shape.onlyWithoutEnvelope) && (!media || shape.onMedia)
        }
        if (missing) return ApiOutcome.NotSupported

        val code = failure?.code ?: return ApiOutcome.Http(status)
        // A plain error 0 is "something went wrong": the status (429, 500) is the better answer.
        val outcome = forSubsonicError(code, failure.message)
        return if (outcome is ApiOutcome.ServerError && outcome.code == 0) ApiOutcome.Http(status) else outcome
    }

    companion object {
        /** Most bytes of a body the classifier reads. */
        const val MAX_HEAD = 2048

        private const val WRAPPER = "subsonic-response"

        // The evidence notes live in docs/api/evidence (not in the repository). "Section 2" is the
        // note's "Transport and auth" section, whose error table lists how the server answers an
        // unknown or unimplemented operation. Source lines are those the note cites in its own tree.
        //
        // Every ErrorMessage row needs the message to match, not the code: a plain error 0 is
        // "something went wrong" on every server, and a false "not supported" would switch a
        // working feature off (SUBSONIC_API_ASSESSMENT.md, PROTO-001 risks). Matching is on the whole
        // message, trimmed, ignoring case, with an optional final full stop.
        /**
         * How each target server says "no such operation". Rows are data: PROTO-001 confirms or
         * corrects them with recorded answers. A plain error 0 matches none of them.
         */
        val DEFAULT_NOT_SUPPORTED: List<NotSupportedRule> = listOf(
            // Navidrome: operations it does not implement (podcasts, user management, shares when
            // sharing is off, jukebox when off) answer HTTP 501, plain text, after authentication.
            // docs/api/evidence/server-navidrome.md section 3 "Error returns", line 79 and the list
            // of operations at lines 88-91; source S/api.go:229-231,270-279. Any server's 501
            // means the same, so the row has no restriction.
            NotSupportedRule(
                server = "Navidrome",
                evidence = "docs/api/evidence/server-navidrome.md section 3 'Error returns' line 79, 88-91 (S/api.go:229-231,270-279)",
                shape = NotSupportedRule.HttpStatus(501),
            ),
            // Navidrome: an operation name it has no route for gets chi's default 404 with no
            // Subsonic answer. INFER in the note (no custom NotFound handler); confirmed by PROTO-001
            // on 0.64.2: HTTP 404, text/plain "404 page not found" for getNoSuchOperation, sent with
            // valid credentials (navidrome-0.64.2/getNoSuchOperation/unsupported-unknown-operation.json).
            // Only for API calls: for media a 404 is a missing item (LMS, Ampache and
            // the Gonic file-gone case answer 404 for a stream or cover: server-lms.md lines 115
            // and 358, server-ampache.md line 95, server-gonic.md line 63). The same 404 also
            // appears for a wrong server address (Ampache without its rewrite rules,
            // server-ampache.md line 59; Nextcloud Music host root, server-nextcloud-music.md
            // line 341), which this row reads as "not supported" too: a known limit of the rule.
            NotSupportedRule(
                server = "Navidrome",
                evidence = "docs/api/evidence/server-navidrome.md section 3 'Error returns' line 81 (S/api.go:87-239); PROTO-001: navidrome-0.64.2/getNoSuchOperation/unsupported-unknown-operation.json",
                shape = NotSupportedRule.HttpStatus(404, onlyWithoutEnvelope = true, onMedia = false),
            ),
            // Navidrome: an operation it will never implement (search, getVideos, getVideoInfo,
            // getCaptions, hls, chat) answers HTTP 410, plain text "This endpoint will not be
            // implemented", after authentication. Gone for good, so the same meaning as 501 and
            // without the retry that a plain Http(410) invited. Without a Subsonic answer only, and
            // not for media (a gone media item must stay an item error, not an operation error).
            // docs/api/evidence/server-navidrome.md section 3 'Error returns' line 80 and the list of
            // operations at line 93 (S/api.go:234-236,282-290); confirmed by PROTO-001 on 0.64.2:
            // app/src/test/resources/subsonic/navidrome-0.64.2/getVideos/unsupported-video.json.
            NotSupportedRule(
                server = "Navidrome",
                evidence = "docs/api/evidence/server-navidrome.md section 3 'Error returns' line 80, 93 (S/api.go:234-236,282-290); PROTO-001: navidrome-0.64.2/getVideos/unsupported-video.json",
                shape = NotSupportedRule.HttpStatus(410, onlyWithoutEnvelope = true, onMedia = false),
            ),
            // LMS: an operation in its table but not implemented (internet radio, shares,
            // getAlbumList2 type=highest, search, getVideos, ...): HTTP 200, error 0 "Not implemented".
            // docs/api/evidence/server-lms.md section 2 "Errors" line 116 (S/SubsonicResource.cpp:115-118).
            NotSupportedRule(
                server = "LMS",
                evidence = "docs/api/evidence/server-lms.md section 2 'Errors' line 116 (S/SubsonicResource.cpp:115-118)",
                shape = NotSupportedRule.ErrorMessage(0, Regex("not implemented\\.?", RegexOption.IGNORE_CASE)),
            ),
            // LMS: an operation that is not in its table at all (createShare is misspelt there):
            // HTTP 200, error 0 "Unknown API method".
            // docs/api/evidence/server-lms.md section 2 "Errors" line 117 (S/SubsonicResource.cpp:412-416).
            NotSupportedRule(
                server = "LMS",
                evidence = "docs/api/evidence/server-lms.md section 2 'Errors' line 117 (S/SubsonicResource.cpp:412-416)",
                shape = NotSupportedRule.ErrorMessage(0, Regex("unknown api method\\.?", RegexOption.IGNORE_CASE)),
            ),
            // Nextcloud Music: an operation with no handler: HTTP 200, error 0 "Requested action X
            // is not supported", X being the operation name. The id errors of the same server
            // ("id of type X not supported", "Unexpected ID format: X") do not start with
            // "Requested action" and stay plain errors.
            // docs/api/evidence/server-nextcloud-music.md section 2 error table line 82 (SC:230-231).
            NotSupportedRule(
                server = "Nextcloud Music",
                evidence = "docs/api/evidence/server-nextcloud-music.md section 2 error table line 82 (SC:230-231)",
                shape = NotSupportedRule.ErrorMessage(0, Regex("requested action .+ is not supported\\.?", RegexOption.IGNORE_CASE)),
            ),
            // Ampache: an unknown or unimplemented operation: HTTP 200, error 0 "Error creating
            // response.". The same body also answers an uncaught PHP error inside a handler (line
            // 92, App:500-508), so this row can read a server fault as "not supported": a known
            // limit, as the server gives no other sign. Confirmed by PROTO-001 on 8.4.0 for an
            // unknown name (ampache-8.4.0/getNoSuchOperation/unsupported-unknown-operation.json); it is
            // also what getSimilarSongs and getSimilarSongs2 answer for a song that exists while the
            // server's `show_similar` setting is off, its default (ampache-8.4.0/getSimilarSongs2/
            // unsupported-similar-songs-off.json): the row then says "this server gives no similar
            // songs", which is what the answer means. Kept; the row is not proven wrong.
            // docs/api/evidence/server-ampache.md section 2 error table line 91 (App:533-543, Json:1967-1984).
            NotSupportedRule(
                server = "Ampache",
                evidence = "docs/api/evidence/server-ampache.md section 2 error table line 91-92 (App:533-543, Json:1967-1984)",
                shape = NotSupportedRule.ErrorMessage(0, Regex("error creating response\\.?", RegexOption.IGNORE_CASE)),
            ),
            // Gonic: an unknown or unimplemented operation (shares, podcast episode, search,
            // getVideos, ...): HTTP 200, error 70 "view not found", the code every server uses for
            // "item not found". The code alone must not decide: only this message does (a real
            // missing item says "Album not found" and the like).
            // docs/api/evidence/server-gonic.md section 2 error table line 61 (S/ctrl.go:186,
            // S/handlers_common.go:195-197); SUBSONIC_API_ASSESSMENT.md line 760 (the risk).
            NotSupportedRule(
                server = "Gonic",
                evidence = "docs/api/evidence/server-gonic.md section 2 error table line 61 (S/ctrl.go:186, S/handlers_common.go:195-197)",
                shape = NotSupportedRule.ErrorMessage(70, Regex("view not found\\.?", RegexOption.IGNORE_CASE)),
            ),
        )

        /** The classifier with the rules known today. Declared after the rules: it reads them when it is created. */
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
