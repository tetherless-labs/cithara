package com.gesaracino.cithara.testutil.subsonic

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.time.Clock
import java.time.LocalDate

/*
 * TEST-004: the recorder's sanitiser and fixture writer. The forwarding dispatcher that feeds them
 * is RecordingDispatcher.kt; the fixture format is app/src/test/resources/subsonic/README.md.
 *
 * Nothing here ever prints a secret: toString() of the raw types names no value, and a message
 * names a field or a file, never a value.
 */

/**
 * What the recorder must remove from every fixture, besides the credentials it sees in each
 * request (`u`, `p`, `t`, `s`, `apiKey`, which it learns by itself): the account's [user] name,
 * its [password] (plain; the `enc:` hex form is derived), an [apiKey], and any [others] (a second
 * account, a share password, ...). All are replaced wherever they appear in a body, a header or
 * a parameter value: in a `getUser` answer, in an error message that echoes the user name, in a
 * URL inside a JSON value.
 *
 * Not a data class, and [toString] prints nothing, so that a secret never lands in a log or an
 * assertion message.
 */
class Secrets(
    val user: String? = null,
    val password: String? = null,
    val apiKey: String? = null,
    val others: List<String> = emptyList(),
) {
    override fun toString(): String = "Secrets(redacted)"
}

/** What Cithara sent. [encodedQuery] is the raw query, [formBody] the raw `x-www-form-urlencoded` body. */
class RawRequest(
    val method: String,
    val encodedPath: String,
    val encodedQuery: String?,
    val formBody: String? = null,
) {
    override fun toString(): String = "RawRequest($method $encodedPath)" // never the query
}

/** What the live server answered, decoded (no transfer or content encoding). */
class RawResponse(val status: Int, val headers: List<Pair<String, String>>, val body: ByteArray) {
    override fun toString(): String = "RawResponse($status, ${body.size} bytes)"
}

class RawExchange(val request: RawRequest, val response: RawResponse) {
    override fun toString(): String = "RawExchange($request, $response)"
}

/** The body of a sanitised answer, in the shape the fixture stores it. */
sealed interface SanitizedBody {
    data object Empty : SanitizedBody

    /** A text body that is not JSON (XML, plain text), stored as a JSON string. */
    data class Text(val text: String) : SanitizedBody

    /** A JSON body, stored as a JSON value (replayed compactly). */
    data class Json(val tree: JsonElement) : SanitizedBody

    /** A binary body: at most 64 bytes in hex, the SHA-256 of the whole body, its length. Never the whole. */
    data class Binary(val firstBytesHex: String, val sha256: String, val length: Long) : SanitizedBody
}

/** An exchange with every credential, host and address removed, ready for [FixtureWriter]. */
class SanitizedExchange(
    val operation: String,
    val method: String,
    val path: String,
    val query: Map<String, List<String>>,
    val form: Map<String, List<String>>,
    val status: Int,
    val headers: List<Pair<String, String>>,
    val body: SanitizedBody,
)

/**
 * Removes credentials, host names and addresses from a recorded exchange (TEST-004).
 *
 * Rule table (input -> output):
 *
 * | Input | Output |
 * |---|---|
 * | request query or form parameter `u`, `p` (plain or `enc:` hex), `t`, `s`, `apiKey` (any letter case) | `{{u}}`, `{{p}}`, `{{t}}`, `{{s}}`, `{{apiKey}}`, spelled as the parameter is |
 * | request parameter named `password`, `passwd`, `pwd`, `token`, `secret`, `salt`, `api_key`, `access_token`, `authorization`, `jwt`, `session_id` | `{{<name>}}` |
 * | the [Secrets] given, and the `u`, `p` (also decoded from `enc:`), `t`, `s`, `apiKey` values of the request itself, anywhere in a path, a parameter value, a header value, a body | `{{u}}`, `{{p}}`, `{{apiKey}}`, `{{t}}`, `{{s}}`, `{{secret}}`; also in URL-encoded, XML-escaped and (for the password) hex form |
 * | response header `Set-Cookie`, `Set-Cookie2`, `Cookie`, `Authorization`, `Proxy-Authorization`, or one whose name holds `token`, `api-key`, `secret`, `password` | `{{<Name>}}`, one per header name (`{{Set-Cookie}}`) |
 * | URL query parameter `u`, `p`, `t`, `s`, `apiKey`, `password`, `token`, `secret` inside any text (a JSON value, an XML attribute, a `Location` header) | the value becomes `{{<name>}}` |
 * | JSON member or XML attribute or element named like a credential (`password`, `token`, `salt`, `secret`, `apiKey`, `jwt`, ...) with a value | `{{<name>}}` |
 * | `Bearer` or `Basic` credential, JSON web token | `{{Authorization}}`, `{{token}}` |
 * | the live server's host, `host:port`, any `scheme://authority` in a body or header (userinfo and port included; the public XML namespaces `subsonic.org` and `www.w3.org` stay), any IPv4 or bracketed IPv6 address | `host.invalid` |
 * | response headers `Date`, `Content-Length`, `Content-Encoding`, `Transfer-Encoding`, `Connection`, `Keep-Alive` | dropped (volatile, or the body is stored decoded) |
 * | binary body (not text or JSON, or not UTF-8) | `{firstBytesHex (at most 64 bytes), sha256 of all of it, length}`, never the whole body |
 *
 * A secret of fewer than four characters is replaced only as a whole word, so that a user named
 * `a` does not tear every word of a body apart. A version such as `1.2.3.4` looks like an IPv4
 * address and is replaced: over-redacting is the safe side.
 *
 * One instance can be shared by threads: it keeps no state between exchanges.
 */
class Sanitizer(private val secrets: Secrets = Secrets(), hosts: Collection<String> = emptyList()) {

    private val hosts: List<String> = hosts.filter { it.isNotBlank() }.sortedByDescending { it.length }

    /**
     * Sanitises [exchange]. Throws [IllegalArgumentException] (without a value in the message) when
     * the path is not `.../rest/<operation>[.view]`.
     */
    fun sanitize(exchange: RawExchange): SanitizedExchange {
        val request = exchange.request
        val operation = operationOf(request.encodedPath)
            ?: throw IllegalArgumentException("not a /rest/<operation> request: the recorder only keeps Subsonic operations")
        val query = decodeParameters(request.encodedQuery)
        val form = decodeParameters(request.formBody)
        val rules = Rules(explicitEntries() + learnedEntries(query + form))

        val response = exchange.response
        val contentType = response.headers.firstOrNull { it.first.equals("Content-Type", ignoreCase = true) }?.second
        return SanitizedExchange(
            operation = operation,
            method = request.method,
            path = rules.clean(request.encodedPath),
            query = sanitizeParameters(query, rules),
            form = sanitizeParameters(form, rules),
            status = response.status,
            headers = sanitizeHeaders(response.headers, rules),
            body = sanitizeBody(contentType, response.body, rules),
        )
    }

    // ---- secrets ---------------------------------------------------------------------------

    private class Entry(val value: String, val placeholder: String, val hex: Boolean = false)

    private fun explicitEntries(): List<Entry> {
        val entries = ArrayList<Entry>()
        secrets.user?.let { entries += Entry(it, "u") }
        secrets.password?.let { entries += passwordEntries(it) }
        secrets.apiKey?.let { entries += Entry(it, "apiKey") }
        secrets.others.forEach { entries += Entry(it, "secret") }
        return entries
    }

    private fun passwordEntries(password: String): List<Entry> =
        listOf(Entry(password, "p", hex = true), Entry("enc:" + hexOf(password.toByteArray()), "p"))

    /** The credential values of the request itself: the answer may echo them (a salt, a token). */
    private fun learnedEntries(parameters: List<Pair<String, String>>): List<Entry> {
        val entries = ArrayList<Entry>()
        for ((name, value) in parameters) {
            if (value.isEmpty()) continue
            when {
                name.equals("p", ignoreCase = true) -> {
                    entries += Entry(value, "p")
                    if (value.startsWith("enc:")) {
                        val hex = value.removePrefix("enc:")
                        entries += Entry(hex, "p")
                        decodeHex(hex)?.let { entries += passwordEntries(it) }
                    } else {
                        entries += passwordEntries(value)
                    }
                }
                Fixture.isCredentialParameter(name) -> entries += Entry(value, name)
                CREDENTIAL_NAME.matches(name) -> entries += Entry(value, name)
            }
        }
        return entries
    }

    // ---- text rules ------------------------------------------------------------------------

    private inner class Rules(entries: List<Entry>) {
        private val byVariant = LinkedHashMap<String, String>()
        private val secretRegex: Regex?

        init {
            val variants = ArrayList<Pair<String, String>>()
            for (entry in entries) {
                if (entry.value.isEmpty()) continue
                for (variant in variantsOf(entry)) variants += variant to entry.placeholder
            }
            for ((variant, placeholder) in variants.sortedByDescending { it.first.length }) {
                byVariant.putIfAbsent(variant, "{{$placeholder}}")
            }
            secretRegex = if (byVariant.isEmpty()) null else Regex(
                byVariant.keys.joinToString("|") { variant ->
                    val quoted = Regex.escape(variant)
                    if (variant.length < MIN_SUBSTRING_LENGTH) "(?<![A-Za-z0-9])$quoted(?![A-Za-z0-9])" else quoted
                },
            )
        }

        private fun variantsOf(entry: Entry): Set<String> {
            val value = entry.value
            val variants = LinkedHashSet<String>()
            variants += value
            val encoded = URLEncoder.encode(value, "UTF-8")
            variants += encoded
            variants += encoded.replace("+", "%20")
            variants += value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")
            val jsonEscaped = GsonBuilder().disableHtmlEscaping().create().toJson(value).let { it.substring(1, it.length - 1) }
            variants += jsonEscaped
            if (entry.hex) {
                val hex = hexOf(value.toByteArray())
                variants += hex
                variants += hex.uppercase()
            }
            return variants.filter { it.isNotEmpty() }.toSet()
        }

        /** Applies every text rule of the table to [text]. */
        fun clean(text: String): String {
            var out = text
            secretRegex?.let { regex -> out = regex.replace(out) { byVariant.getValue(it.value) } }
            out = URL_CREDENTIAL.replace(out) { m -> m.groupValues[1] + m.groupValues[2] + "={{" + m.groupValues[2] + "}}" }
            out = AUTHORITY.replace(out) { m ->
                val host = hostOf(m.groupValues[2])
                if (host in KEPT_HOSTS) m.value else m.groupValues[1] + HOST_REPLACEMENT
            }
            for (host in hosts) out = out.replace(host, HOST_REPLACEMENT, ignoreCase = true)
            out = IPV4.replace(out, HOST_REPLACEMENT)
            out = IPV6.replace(out, HOST_REPLACEMENT)
            out = JWT.replace(out, "{{token}}")
            out = AUTH_SCHEME.replace(out, "{{Authorization}}")
            return out
        }

        /** [clean] plus the rules for credential-named attributes and elements of XML, and JSON members in plain text. */
        fun cleanMarkup(text: String): String {
            var out = clean(text)
            out = JSON_PAIR.replace(out) { m -> "\"" + m.groupValues[1] + "\"" + m.groupValues[2] + "\"{{" + m.groupValues[1] + "}}\"" }
            out = XML_ATTRIBUTE.replace(out) { m -> m.groupValues[1] + "=\"{{" + m.groupValues[1] + "}}\"" }
            out = XML_ELEMENT.replace(out) { m -> "<" + m.groupValues[1] + m.groupValues[2] + ">{{" + m.groupValues[1] + "}}</" + m.groupValues[1] + ">" }
            return out
        }

        /** Cleans every string and name of a JSON tree; credential-named members get their placeholder. */
        fun cleanJson(node: JsonElement): JsonElement = when {
            node.isJsonObject -> {
                val result = JsonObject()
                for ((name, value) in node.asJsonObject.entrySet()) {
                    val credential = CREDENTIAL_NAME.matches(name) && value.isJsonPrimitive &&
                        (value.asJsonPrimitive.isNumber || (value.asJsonPrimitive.isString && value.asString.isNotEmpty()))
                    result.add(clean(name), if (credential) JsonPrimitive("{{$name}}") else cleanJson(value))
                }
                result
            }
            node.isJsonArray -> JsonArray().also { array -> node.asJsonArray.forEach { array.add(cleanJson(it)) } }
            node.isJsonPrimitive && node.asJsonPrimitive.isString -> JsonPrimitive(clean(node.asString))
            node.isJsonPrimitive && node.asJsonPrimitive.isNumber -> {
                // A number equal to a secret (a numeric password) is turned into its placeholder text.
                val text = node.asString
                val cleaned = clean(text)
                if (cleaned == text) node else JsonPrimitive(cleaned)
            }
            else -> node
        }
    }

    // ---- parameters ------------------------------------------------------------------------

    private fun decodeParameters(raw: String?): List<Pair<String, String>> {
        if (raw.isNullOrEmpty()) return emptyList()
        return raw.split('&').filter { it.isNotEmpty() }.map { pair ->
            decode(pair.substringBefore('=')) to decode(pair.substringAfter('=', ""))
        }
    }

    private fun decode(text: String): String =
        try {
            URLDecoder.decode(text, "UTF-8")
        } catch (_: IllegalArgumentException) {
            text // a malformed escape: keep the text, it is cleaned like any other
        }

    private fun sanitizeParameters(parameters: List<Pair<String, String>>, rules: Rules): Map<String, List<String>> {
        val result = LinkedHashMap<String, MutableList<String>>()
        for ((name, value) in parameters) {
            val cleanName = rules.clean(name)
            val cleanValue = when {
                Fixture.isCredentialParameter(name) -> Fixture.placeholder(name)
                CREDENTIAL_NAME.matches(name) && value.isNotEmpty() -> Fixture.placeholder(name)
                else -> rules.clean(value)
            }
            result.getOrPut(cleanName) { ArrayList() } += cleanValue
        }
        return result
    }

    // ---- headers ---------------------------------------------------------------------------

    private fun sanitizeHeaders(headers: List<Pair<String, String>>, rules: Rules): List<Pair<String, String>> {
        val result = ArrayList<Pair<String, String>>()
        val placeholdersDone = HashSet<String>()
        for ((name, value) in headers) {
            val lower = name.lowercase()
            if (lower in DROPPED_HEADERS) continue
            if (lower in Fixture.CREDENTIAL_HEADERS || HEADER_NAME.containsMatchIn(name)) {
                val shown = CANONICAL_HEADERS[lower] ?: name
                val placeholder = if (SAFE_PLACEHOLDER_NAME.matches(shown)) shown else "header"
                if (placeholdersDone.add(lower)) result += shown to Fixture.placeholder(placeholder)
                continue
            }
            result += name to rules.clean(value)
        }
        return result
    }

    // ---- body ------------------------------------------------------------------------------

    private fun sanitizeBody(contentType: String?, body: ByteArray, rules: Rules): SanitizedBody {
        if (body.isEmpty()) return SanitizedBody.Empty
        val mediaType = contentType?.substringBefore(';')?.trim()?.lowercase()
        val text = if (mediaType == null || isTextType(mediaType)) strictUtf8(body) else null
        if (text == null || (mediaType == null && '\u0000' in text)) return binary(body)

        val looksJson = mediaType?.endsWith("json") == true || (mediaType == null && text.trimStart().firstOrNull() in setOf('{', '['))
        if (looksJson) {
            val tree = try {
                JsonParser.parseString(text)
            } catch (_: JsonParseException) {
                null
            }
            if (tree != null && (tree.isJsonObject || tree.isJsonArray)) return SanitizedBody.Json(rules.cleanJson(tree))
        }
        return SanitizedBody.Text(rules.cleanMarkup(text))
    }

    private fun isTextType(mediaType: String): Boolean =
        mediaType.startsWith("text/") || mediaType.endsWith("json") || mediaType.endsWith("xml") ||
            mediaType == "application/javascript" || mediaType == "application/x-www-form-urlencoded"

    private fun binary(body: ByteArray): SanitizedBody.Binary =
        SanitizedBody.Binary(
            firstBytesHex = hexOf(body.copyOf(minOf(body.size, MAX_BINARY_PREFIX))),
            sha256 = hexOf(MessageDigest.getInstance("SHA-256").digest(body)),
            length = body.size.toLong(),
        )

    companion object {
        /** Replaces every host name and address. A reserved name (RFC 2606): it never resolves. */
        const val HOST_REPLACEMENT = "host.invalid"

        /** The most bytes of a binary answer that a fixture keeps. */
        const val MAX_BINARY_PREFIX = 64

        private const val MIN_SUBSTRING_LENGTH = 4
        private const val CREDENTIAL_NAMES = "password|passwd|pwd|token|secret|salt|api_?key|access_?token|authorization|jwt|session_?id"

        private val CREDENTIAL_NAME = Regex("(?i)$CREDENTIAL_NAMES")
        private val HEADER_NAME = Regex("(?i)authorization|cookie|token|api-?key|secret|password")
        private val SAFE_PLACEHOLDER_NAME = Regex("[A-Za-z0-9_-]+")

        private val URL_CREDENTIAL = Regex("(?i)(&amp;|[?&;])(u|p|t|s|apiKey|password|token|secret)=([^&\"'\\s<]+)")
        private val AUTHORITY = Regex("(?i)([a-z][a-z0-9+.-]*:(?:\\\\?/){2})([^/\\\\\\s\"'<>?#]+)")
        private val IPV4 = Regex("(?<![0-9A-Za-z.])(?:(?:25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])\\.){3}(?:25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])(?::[0-9]{1,5})?(?![0-9A-Za-z])")
        private val IPV6 = Regex("\\[[0-9A-Fa-f:.]{2,}](?::[0-9]{1,5})?")
        private val JWT = Regex("eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]*")
        private val AUTH_SCHEME = Regex("(?i)\\b(?:bearer|basic)\\s+[A-Za-z0-9+/=._-]{16,}")
        private val JSON_PAIR = Regex("(?i)\"($CREDENTIAL_NAMES)\"(\\s*:\\s*)\"[^\"]+\"")
        private val XML_ATTRIBUTE = Regex("(?i)\\b($CREDENTIAL_NAMES)=\"[^\"]+\"")
        private val XML_ELEMENT = Regex("(?i)<($CREDENTIAL_NAMES)([^>]*)>[^<]+</\\1>")

        /** Public names that XML answers carry as a namespace, not a server: kept. */
        private val KEPT_HOSTS = setOf("subsonic.org", "www.subsonic.org", "www.w3.org")

        private val DROPPED_HEADERS = setOf("date", "content-length", "content-encoding", "transfer-encoding", "connection", "keep-alive")

        private val CANONICAL_HEADERS = mapOf(
            "set-cookie" to "Set-Cookie",
            "set-cookie2" to "Set-Cookie2",
            "cookie" to "Cookie",
            "authorization" to "Authorization",
            "proxy-authorization" to "Proxy-Authorization",
        )

        /** The operation of `.../rest/<operation>[.view]`, or null for any other path. */
        fun operationOf(encodedPath: String): String? {
            val segments = encodedPath.substringBefore('?').split('/').filter { it.isNotEmpty() }
            if (segments.size < 2 || segments[segments.size - 2] != "rest") return null
            return segments.last().removeSuffix(".view").takeIf { it.isNotEmpty() }
        }

        /** The host spellings of a live server's base URL that must not survive: `host:port`, `host`. */
        fun hostsOf(liveBaseUrl: okhttp3.HttpUrl): List<String> {
            val host = liveBaseUrl.host
            val shown = if (':' in host) "[$host]" else host
            return listOf("$shown:${liveBaseUrl.port}", shown, host).distinct()
        }

        /** A sanitiser for the live server at [liveBaseUrl] and the account in [secrets]. */
        fun forServer(liveBaseUrl: okhttp3.HttpUrl, secrets: Secrets): Sanitizer = Sanitizer(secrets, hostsOf(liveBaseUrl))

        private fun hostOf(authority: String): String =
            authority.substringAfterLast('@').substringBefore(':').lowercase()

        internal fun hexOf(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

        private fun decodeHex(hex: String): String? {
            if (hex.isEmpty() || hex.length % 2 != 0 || !hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
            val bytes = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            return strictUtf8(bytes)
        }

        private fun strictUtf8(bytes: ByteArray): String? =
            try {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: CharacterCodingException) {
                null
            }
    }
}

/**
 * Who and what a recording is for: the folder name `<server>-<serverVersion>`, the pinned
 * [imageDigest] (`sha256:` and 64 lower-case hex digits; a `recorded` fixture needs it) and the
 * recording date.
 */
data class RecordingTarget(
    val server: String,
    val serverVersion: String,
    val imageDigest: String,
    val recordedAt: LocalDate = LocalDate.now(Clock.systemDefaultZone()),
)

/** The hand-written part of a new fixture, used when there is no existing fixture to keep it from. */
data class FixtureDescription(val expected: String, val specRef: String) {
    companion object {
        /** `expected` of a fixture nobody has described yet: the integration task replaces it by hand. */
        const val EXPECTED_TO_WRITE = "To be written by hand: the behaviour the replay must show in Cithara."

        /** The default specification page of an operation. */
        fun forOperation(operation: String) = FixtureDescription(EXPECTED_TO_WRITE, "Endpoints/$operation.md")
    }
}

/**
 * Writes sanitised exchanges as fixture files under [outputRoot], in the layout the loader reads:
 * `<outputRoot>/<server>-<serverVersion>/<operation>/<scenario>.json`.
 *
 * [outputRoot] is explicit: the recorder's default is the source tree
 * (`RecordingSwitch.defaultOutputRoot()`), a unit test gives a temporary folder. The folder must
 * exist (a wrong working directory must not create a stray tree).
 *
 * Merge rule: when a fixture is already there, its hand-written `metadata.expected` and
 * `metadata.specRef` are kept as they are; every other field is replaced by the new recording
 * (`source` becomes `recorded`, `recordedAt` and `imageDigest` are the new ones, the request and the
 * answer are the new ones). A `response.bodyFile` of the existing fixture stays the way the body is
 * kept: its file is rewritten (or deleted when the new answer is binary). Without an existing
 * fixture the description comes from the caller, or from [FixtureDescription.forOperation].
 *
 * A file is written only after the text has been read back by [FixtureLoader.parse], so what the
 * recorder writes is always something the loader accepts unchanged (this includes: no credential
 * value in a credential parameter, a valid `imageDigest`, safe folder and file names).
 */
class FixtureWriter(private val outputRoot: File) {

    // Nulls are written: `"channel": null` and `{}` are different answers, and a replay has to send what the server sent.
    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create()

    /** Where the fixture for [target], [operation] and [scenario] lives (or would). */
    fun fileFor(target: RecordingTarget, operation: String, scenario: String): File =
        File(File(File(outputRoot, "${target.server}-${target.serverVersion}"), operation), "$scenario.json")

    /**
     * Writes the fixture and returns its file. Throws [FixtureFormatException] (naming a field, never
     * a value) when the result would not load, or [IllegalStateException] when an existing file at
     * the place cannot be read as a fixture (it is not overwritten).
     */
    fun write(
        target: RecordingTarget,
        scenario: String,
        exchange: SanitizedExchange,
        description: FixtureDescription? = null,
    ): File {
        check(outputRoot.isDirectory) { "The recording folder does not exist: ${outputRoot.path}" }
        val existing = readExisting(target, exchange.operation, scenario)
        val kept = existing?.let { keptDescription(it) }
        val chosen = kept ?: description ?: FixtureDescription.forOperation(exchange.operation)
        val keptBodyFile = existing?.let { bodyFileOf(it) }

        val bodyFiles = LinkedHashMap<String, ByteArray>()
        val root = render(target, scenario, exchange, chosen, keptBodyFile, bodyFiles)
        val text = gson.toJson(root) + "\n"

        val origin = "${FixtureLoader.ROOT}/${target.server}-${target.serverVersion}/${exchange.operation}/$scenario.json"
        val fixture = FixtureLoader.parse(text, origin) { name -> bodyFiles[name] }
        val file = fileFor(target, fixture.metadata.operation, fixture.metadata.scenario)
        check(file.relativeTo(outputRoot).path.replace(File.separatorChar, '/') == "${fixture.id}.json") {
            "The fixture would be filed outside its folder: $origin"
        }
        val folder = file.parentFile!!
        folder.mkdirs()
        file.writeText(text)
        for ((name, bytes) in bodyFiles) File(folder, name).writeBytes(bytes)
        if (keptBodyFile != null && keptBodyFile !in bodyFiles) File(folder, keptBodyFile).delete()
        return file
    }

    private fun readExisting(target: RecordingTarget, operation: String, scenario: String): JsonObject? {
        val file = fileFor(target, operation, scenario)
        if (!file.isFile) return null
        return try {
            JsonParser.parseString(file.readText()).asJsonObject
        } catch (e: RuntimeException) {
            throw IllegalStateException("The existing fixture ${file.name} cannot be read, so it is not overwritten: fix or delete it first", e)
        }
    }

    private fun keptDescription(existing: JsonObject): FixtureDescription? {
        val metadata = existing.get("metadata")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        fun text(key: String) = metadata.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.takeIf { it.isNotBlank() }
        val expected = text("expected")
        val specRef = text("specRef")
        if (expected == null && specRef == null) return null
        val defaults = FixtureDescription.forOperation(operationOfMetadata(metadata))
        return FixtureDescription(expected ?: defaults.expected, specRef ?: defaults.specRef)
    }

    private fun operationOfMetadata(metadata: JsonObject): String =
        metadata.get("operation")?.takeIf { it.isJsonPrimitive }?.asString ?: "ping"

    private fun bodyFileOf(existing: JsonObject): String? {
        val name = existing.get("response")?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("bodyFile")?.takeIf { it.isJsonPrimitive }?.asString ?: return null
        return name.takeIf { SAFE_FILE_NAME.matches(it) }
    }

    private fun render(
        target: RecordingTarget,
        scenario: String,
        exchange: SanitizedExchange,
        description: FixtureDescription,
        keptBodyFile: String?,
        bodyFiles: MutableMap<String, ByteArray>,
    ): JsonObject {
        val metadata = JsonObject().apply {
            addProperty("server", target.server)
            addProperty("serverVersion", target.serverVersion)
            addProperty("imageDigest", target.imageDigest)
            addProperty("operation", exchange.operation)
            addProperty("scenario", scenario)
            addProperty("recordedAt", target.recordedAt.toString())
            addProperty("expected", description.expected)
            addProperty("specRef", description.specRef)
            addProperty("source", Fixture.Source.RECORDED.json)
        }
        val request = JsonObject().apply {
            addProperty("method", exchange.method)
            addProperty("path", exchange.path)
            if (exchange.query.isNotEmpty()) add("query", parametersJson(exchange.query))
            if (exchange.form.isNotEmpty()) add("form", parametersJson(exchange.form))
        }
        val response = JsonObject().apply {
            addProperty("status", exchange.status)
            if (exchange.headers.isNotEmpty()) add("headers", headersJson(exchange.headers))
            when (val body = exchange.body) {
                SanitizedBody.Empty -> Unit
                is SanitizedBody.Text -> putBody(this, JsonPrimitive(body.text), body.text.toByteArray(), keptBodyFile, bodyFiles)
                is SanitizedBody.Json -> putBody(this, body.tree, body.tree.toString().toByteArray(), keptBodyFile, bodyFiles)
                is SanitizedBody.Binary -> add("binary", JsonObject().apply {
                    addProperty("firstBytesHex", body.firstBytesHex)
                    addProperty("sha256", body.sha256)
                    addProperty("length", body.length)
                })
            }
        }
        return JsonObject().apply {
            addProperty("formatVersion", Fixture.FORMAT_VERSION)
            add("metadata", metadata)
            add("request", request)
            add("response", response)
        }
    }

    private fun putBody(response: JsonObject, inline: JsonElement, bytes: ByteArray, bodyFile: String?, bodyFiles: MutableMap<String, ByteArray>) {
        if (bodyFile != null) {
            response.addProperty("bodyFile", bodyFile)
            bodyFiles[bodyFile] = bytes
        } else {
            response.add("body", inline)
        }
    }

    private fun parametersJson(parameters: Map<String, List<String>>): JsonObject = JsonObject().apply {
        for ((name, values) in parameters) {
            if (values.size == 1) addProperty(name, values.single())
            else add(name, JsonArray().also { array -> values.forEach { array.add(it) } })
        }
    }

    private fun headersJson(headers: List<Pair<String, String>>): JsonObject {
        val grouped = LinkedHashMap<String, MutableList<String>>()
        val spelling = HashMap<String, String>()
        for ((name, value) in headers) {
            val first = spelling.getOrPut(name.lowercase()) { name }
            grouped.getOrPut(first) { ArrayList() } += value
        }
        return parametersJson(grouped)
    }

    private companion object {
        val SAFE_FILE_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")
    }
}
