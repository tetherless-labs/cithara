package com.gesaracino.cithara.subsonic.media

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.gesaracino.cithara.diagnostics.ServerErrors
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream

/**
 * Refuses a Subsonic error that a server sent in place of the audio (F-03, MEDIA-003). Servers
 * answer a missing song or a refused request with HTTP 200 and an XML or JSON error, with an audio
 * content type or with `text/xml`; without this, the player takes the error as the song, the
 * streaming cache stores it under the song's key and plays it again without asking the server, and
 * a download ends as completed.
 *
 * Sits on the HTTP data source of [com.gesaracino.cithara.util.DownloadUtil], above the server log and
 * below the address resolution, so playback, the streaming cache (and its preload) and in-app downloads
 * all pass through it, and the bytes of a refused answer go no further. Internet radio has its own
 * HTTP data source and never reaches it: a station's address is not Subsonic and may answer a
 * playlist as text.
 *
 * After the upstream opens, it reads at most the first [HEAD_SIZE] bytes ahead (never the whole
 * file), has [ApiOutcomeClassifier.classifyMedia] judge them with the content type, and hands the same
 * bytes on to the first reads. Anything the classifier calls [ApiOutcome.Ok] (every real audio file)
 * passes unchanged. Anything else closes the upstream and throws a [MediaAnswerException], so
 * Media3's callers see an open that failed, with nothing read.
 *
 * An answer to a request that is not a plain GET (a HEAD has no body) is not judged.
 */
@UnstableApi
class MediaResponseGuard(
    private val upstream: DataSource,
    private val classifier: ApiOutcomeClassifier = ApiOutcomeClassifier.DEFAULT,
) : DataSource {

    private val head = ByteArray(HEAD_SIZE)
    private var headSize = 0
    private var headPosition = 0
    private var endOfInput = false

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        headSize = 0
        headPosition = 0
        endOfInput = false

        val length = upstream.open(dataSpec)
        if (dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET) return length

        try {
            readAhead()
            // An open that returned means the status is a success (the HTTP sources throw for the others).
            val refusal = MediaAnswerCheck.refusalOf(contentType(), head.copyOf(headSize), classifier)
            if (refusal != null) throw MediaAnswerException.of(refusal.outcome, refusal.subsonicCode, refusal.empty)
        } catch (e: IOException) {
            // The data sources above do not close a source whose open failed (ResolvingDataSource does
            // not), so the connection is released here.
            upstream.close()
            throw e
        }
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (headPosition < headSize) {
            val count = minOf(length, headSize - headPosition)
            System.arraycopy(head, headPosition, buffer, offset, count)
            headPosition += count
            return count
        }
        if (endOfInput) return C.RESULT_END_OF_INPUT
        return upstream.read(buffer, offset, length)
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        headSize = 0
        headPosition = 0
        endOfInput = false
        upstream.close()
    }

    private fun readAhead() {
        while (headSize < HEAD_SIZE) {
            val read = upstream.read(head, headSize, HEAD_SIZE - headSize)
            if (read == C.RESULT_END_OF_INPUT) {
                endOfInput = true
                return
            }
            headSize += read
        }
    }

    private fun contentType(): String? =
        upstream.responseHeaders.entries
            .firstOrNull { (it.key as String?)?.equals("Content-Type", ignoreCase = true) == true }
            ?.value?.firstOrNull()

    /** Wraps every data source of [upstream]. */
    class Factory(private val upstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = MediaResponseGuard(upstream.createDataSource())
    }

    companion object {
        /** Most bytes read ahead of the player: enough for the start of a Subsonic error, far less than a song. */
        const val HEAD_SIZE = MediaAnswerCheck.HEAD_SIZE
    }
}

/**
 * The check behind [MediaResponseGuard], as a pure function the other places that take media from
 * the server share (the Glide cover fetcher, the cover content provider, folder downloads, which do
 * not go through Media3): is this answer, a successful HTTP one, a Subsonic error or text where media
 * was due, or nothing at all? It has no Media3 type in its signature, so Java callers need no opt-in.
 */
object MediaAnswerCheck {
    /** Most bytes of an answer the check needs: enough for the start of a Subsonic error. */
    const val HEAD_SIZE = 512

    private const val HTTP_OK = 200

    /**
     * Why an answer is not media. [outcome] is what the answer means (never [ApiOutcome.Ok]),
     * [subsonicCode] the code of the Subsonic error in it, when it had one, [empty] that it had no
     * bytes. Neither [message] nor the other parts carry an address or a credential.
     */
    class Refusal(val outcome: ApiOutcome, val subsonicCode: Int?, val empty: Boolean) {
        /** True when asking again will not change the answer (a missing song, a refusal), false for a passing fault. */
        val isFinal: Boolean get() = isFinal(outcome)

        val message: String
            get() = when {
                subsonicCode != null -> "Subsonic error $subsonicCode"
                empty -> "The server sent no data instead of media"
                else -> "The server sent text instead of media"
            }
    }

    /**
     * The refusal of a successful answer with [contentType] (null when the header is absent) and
     * [head] as its first bytes (at most [HEAD_SIZE] are needed), or null when the answer is media:
     * every real audio file or image is, whatever its content type says.
     */
    @JvmStatic
    @JvmOverloads
    fun refusalOf(contentType: String?, head: ByteArray, classifier: ApiOutcomeClassifier = ApiOutcomeClassifier.DEFAULT): Refusal? {
        val outcome = classifier.classifyMedia(HTTP_OK, contentType, head)
        if (outcome == ApiOutcome.Ok) return null
        val code = ServerErrors.parseFailure(String(head, Charsets.UTF_8))?.code
        return Refusal(outcome, code, head.isEmpty())
    }

    /**
     * As [refusalOf] for an answer still to be read from [stream]: reads up to [HEAD_SIZE] bytes and
     * pushes them back, so the caller then reads the answer from the start. The stream must have
     * been built with a pushback buffer of at least [HEAD_SIZE].
     */
    @JvmStatic
    @Throws(IOException::class)
    fun refusalOf(contentType: String?, stream: PushbackInputStream): Refusal? {
        val head = readHead(stream)
        if (head.isNotEmpty()) stream.unread(head)
        return refusalOf(contentType, head)
    }

    /** As [refusalOf] for a file already stored (the content type is not known). */
    @JvmStatic
    @Throws(IOException::class)
    fun refusalOf(file: File): Refusal? = refusalOf(null, file.inputStream().use { readHead(it) })

    private fun readHead(input: InputStream): ByteArray {
        val head = ByteArray(HEAD_SIZE)
        var size = 0
        while (size < HEAD_SIZE) {
            val read = input.read(head, size, HEAD_SIZE - size)
            if (read < 0) break
            size += read
        }
        return head.copyOf(size)
    }

    /** True for an outcome that asking again will not change: a missing song, a refusal, a request the server will not take. */
    @JvmStatic
    fun isFinal(outcome: ApiOutcome): Boolean =
        outcome is ApiOutcome.NotFound || outcome is ApiOutcome.NotAuthorized ||
            outcome is ApiOutcome.WrongCredentials || outcome is ApiOutcome.MethodRefused ||
            outcome is ApiOutcome.AuthConflict || outcome is ApiOutcome.MissingParameter ||
            outcome is ApiOutcome.VersionMismatch || outcome is ApiOutcome.NotSupported
}

/**
 * A media request the server answered with something that is not media: a Subsonic error, text, or
 * nothing. Thrown by [MediaResponseGuard] from `open`, so Media3 takes it as a failed load: the
 * player stops with [errorCode] and the download fails. Neither the text nor the code carries an
 * address or a credential.
 *
 * [errorCode] is the player's error code, so the screens' rules (see
 * [com.gesaracino.cithara.util.PlaybackFailure]) need nothing but the code and the message: 70 is
 * `ERROR_CODE_IO_FILE_NOT_FOUND`, a refusal (40 to 44, 50) is `ERROR_CODE_IO_NO_PERMISSION`, anything
 * else `ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE`; none of them is a network error, which the service
 * would retry. The message is `Subsonic error <code>` when the server gave a code, and the screens read the
 * code from it ([com.gesaracino.cithara.util.PlaybackFailure.subsonicCodeOf]), because only the
 * code, the message and the cause's class and message reach them over the media session.
 */
@UnstableApi
class MediaAnswerException private constructor(
    /** What the answer means. */
    val outcome: ApiOutcome,
    /** The code of the Subsonic error in the answer, when it had one. */
    val subsonicCode: Int?,
    message: String,
    cause: Throwable?,
    errorCode: Int,
) : DataSourceException(message, cause, errorCode) {

    companion object {
        fun of(outcome: ApiOutcome, subsonicCode: Int?, empty: Boolean): MediaAnswerException {
            val message = when {
                subsonicCode != null -> "Subsonic error $subsonicCode"
                empty -> "The server sent no data instead of audio"
                else -> "The server sent text instead of audio"
            }
            // Media3's load policy does not retry an exception with a FileNotFoundException among
            // its causes. A refusal or a missing song will not change by asking again at once; a
            // server error or an empty answer may be a passing fault, so those keep the retries.
            val final = MediaAnswerCheck.isFinal(outcome)
            val errorCode = when (outcome) {
                is ApiOutcome.NotFound -> PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
                is ApiOutcome.NotAuthorized, is ApiOutcome.WrongCredentials,
                is ApiOutcome.MethodRefused, is ApiOutcome.AuthConflict -> PlaybackException.ERROR_CODE_IO_NO_PERMISSION
                else -> PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE
            }
            val cause = if (final) FileNotFoundException("The server answered with an error instead of audio") else null
            return MediaAnswerException(outcome, subsonicCode, message, cause, errorCode)
        }
    }
}
