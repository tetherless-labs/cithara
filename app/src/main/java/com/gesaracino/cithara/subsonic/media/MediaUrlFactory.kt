package com.gesaracino.cithara.subsonic.media

import java.net.URLDecoder

/**
 * Builds the media URLs (stream, download, transcoded download, cover art) as plain text.
 *
 * It holds no Android type and reads no preference or session: the caller gives it the base address
 * (the client's `getUrl()`, ending in `/rest/`) and the common parameters (the client's
 * `getParams()`: `u`, `p` or `s` and `t`, `v`, `c`), and, per call, the transcoding choice already
 * made from the settings. `MusicUtil` and `CustomGlideRequest` keep their signatures, read the
 * session and the settings, call this class and wrap the text in a `Uri` where they need one.
 *
 * Every parameter value is percent-encoded (see [encode]), so a user name, a password, an id or a
 * client name with `&`, `#`, `+`, `%`, a space or a non-ASCII character reaches the server as it
 * was. The password arrives from `getParams()` already as `enc:<hex>` in Legacy mode; it is
 * encoded like any other value (the `:` becomes `%3A`) and never encoded a second time here.
 *
 * Parameter order is kept (stored download URLs are reused verbatim, so a new URL must look like
 * the old ones): the operation, then `u`, `p`, `s`, `t`, `v`, `c` in this order and only when the
 * value is set, then the operation's own parameters, then `id` last.
 *
 * @param baseUrl the address up to and including `/rest/`.
 * @param params the common parameters; a missing key or a null value is left out.
 */
class MediaUrlFactory(
    private val baseUrl: String,
    private val params: Map<String, String?>,
) {

    /**
     * The transcoding values of a stream or a transcoded download, as the settings gave them. Both
     * are appended as they are (a `null` would be written as `null`, as it always was). A call with
     * no [Transcoding] sends neither parameter: the server decides.
     */
    class Transcoding(val maxBitRate: String?, val format: String?)

    /**
     * The `stream` URL: the transcoding parameters (none when [transcoding] is null), then
     * `timeOffset` when [timeOffset] is above zero, then the id.
     */
    fun stream(id: String?, timeOffset: Int, transcoding: Transcoding?): String {
        val uri = operation("stream")
        appendTranscoding(uri, transcoding)
        if (timeOffset > 0) append(uri, "timeOffset", timeOffset.toString())
        append(uri, "id", id)
        return uri.toString()
    }

    /** The `download` URL (the original file, no transcoding parameter). */
    fun download(id: String?): String {
        val uri = operation("download")
        append(uri, "id", id)
        return uri.toString()
    }

    /**
     * The `stream` URL of a transcoded download: the transcoding parameters (none when
     * [transcoding] is null), then the id.
     */
    fun transcodedDownload(id: String?, transcoding: Transcoding?): String {
        val uri = operation("stream")
        appendTranscoding(uri, transcoding)
        append(uri, "id", id)
        return uri.toString()
    }

    /** The `getCoverArt` URL: `size` when [size] is not -1, then the id. */
    fun cover(id: String?, size: Int): String {
        val uri = operation("getCoverArt")
        if (size != -1) append(uri, "size", size.toString())
        append(uri, "id", id)
        return uri.toString()
    }

    // The base address, the operation and the common parameters. A missing `u` leaves the next
    // parameter starting with `&` instead of `?`, as before.
    private fun operation(name: String): StringBuilder {
        val uri = StringBuilder()
        uri.append(baseUrl)
        uri.append(name)

        params["u"]?.let { uri.append("?u=").append(encode(it)) }
        for (key in COMMON_AFTER_USER) {
            params[key]?.let { append(uri, key, it) }
        }
        return uri
    }

    private fun appendTranscoding(uri: StringBuilder, transcoding: Transcoding?) {
        if (transcoding == null) return
        append(uri, "maxBitRate", transcoding.maxBitRate)
        append(uri, "format", transcoding.format)
    }

    // A null is written as the text "null", as it always was.
    private fun append(uri: StringBuilder, name: String, value: String?) {
        uri.append('&').append(name).append('=').append(encode(value ?: "null"))
    }

    companion object {
        private val COMMON_AFTER_USER = listOf("p", "s", "t", "v", "c")
        private val TRANSCODING_NAMES = setOf("maxBitRate", "format")
        private const val HEX = "0123456789ABCDEF"

        /**
         * Rewrites the transcoding of an already built stream URL: removes every `maxBitRate` and
         * `format` parameter (wherever it sits) and, when [transcoding] is not null, appends the new
         * ones at the end, after the id. With null, the server decides and none is left.
         *
         * The query is read as a list of parameters. The ones that stay are copied as they are (not
         * decoded and encoded again), so the id, the credentials and the order do not change; the new
         * values are percent-encoded. A URL with no query gets one.
         */
        @JvmStatic
        fun withTranscoding(url: String, transcoding: Transcoding?): String {
            val queryStart = url.indexOf('?')
            val head = if (queryStart < 0) url else url.substring(0, queryStart)
            val kept = ArrayList<String>()
            if (queryStart >= 0) {
                for (pair in url.substring(queryStart + 1).split('&')) {
                    if (pair.isNotEmpty() && nameOf(pair) !in TRANSCODING_NAMES) kept.add(pair)
                }
            }
            if (transcoding != null) {
                kept.add("maxBitRate=" + encode(transcoding.maxBitRate ?: "null"))
                kept.add("format=" + encode(transcoding.format ?: "null"))
            }
            return if (kept.isEmpty()) head else head + "?" + kept.joinToString("&")
        }

        private val CREDENTIAL_NAMES = setOf("u", "p", "s", "t", "apiKey")

        /**
         * The same address with the credentials of [params] (`u`, `p`, `s`, `t`, `apiKey`) in place of
         * the ones it carries, everything else (the operation, the id, the transcoding, `v`, `c`) as it
         * was. For a request built earlier whose token no longer holds (a changed password, a new
         * sign-in). Returns [url] unchanged when [params] has no secret to offer (neither `p`, nor `t`
         * with `s`, nor `apiKey`), so a missing session never strips a pair that may still work.
         */
        @JvmStatic
        fun withCredentials(url: String, params: Map<String, String?>): String {
            val hasSecret = params["p"] != null || (params["t"] != null && params["s"] != null) || params["apiKey"] != null
            if (!hasSecret) return url
            val queryStart = url.indexOf('?')
            val head = if (queryStart < 0) url else url.substring(0, queryStart)
            val fresh = ArrayList<String>()
            for (name in listOf("u", "p", "s", "t", "apiKey")) {
                params[name]?.let { fresh.add(name + "=" + encode(it)) }
            }
            val kept = ArrayList<String>()
            if (queryStart >= 0) {
                for (pair in url.substring(queryStart + 1).split('&')) {
                    if (pair.isNotEmpty() && nameOf(pair) !in CREDENTIAL_NAMES) kept.add(pair)
                }
            }
            return head + "?" + (fresh + kept).joinToString("&")
        }

        // The decoded name of a `name=value` pair (a name may itself be percent-encoded).
        private fun nameOf(pair: String): String {
            val raw = pair.substringBefore('=')
            return try {
                URLDecoder.decode(raw, "UTF-8")
            } catch (_: IllegalArgumentException) {
                raw // a malformed escape: compare the text as it is
            }
        }

        /**
         * Percent-encodes [value] for a query parameter: the UTF-8 bytes of every character other
         * than the unreserved ones of RFC 3986 (`A-Z a-z 0-9 - . _ ~`) become `%XX` in upper case,
         * so `&`, `#`, `+`, `%`, `=`, `:`, `/`, a space and any non-ASCII character are all
         * escaped, and a space is `%20`, never `+`.
         */
        @JvmStatic
        fun encode(value: String): String {
            val out = StringBuilder(value.length + 8)
            for (b in value.toByteArray(Charsets.UTF_8)) {
                val v = b.toInt() and 0xff
                val c = v.toChar()
                if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '.' || c == '_' || c == '~') {
                    out.append(c)
                } else {
                    out.append('%').append(HEX[v ushr 4]).append(HEX[v and 0x0f])
                }
            }
            return out.toString()
        }
    }
}
