package com.gesaracino.cithara.testutil.subsonic

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import okio.ByteString
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.encodeUtf8
import java.time.LocalDate
import java.time.format.DateTimeParseException

/**
 * One recorded, specification-derived or source-derived server answer, with the request Cithara is
 * expected to send for it (TEST-003). The JSON format, every field and its rules are documented in
 * `app/src/test/resources/subsonic/README.md`; [FixtureLoader] reads and validates it,
 * [FixtureDispatcher] replays it through a mock server and [RequestAssertions] checks the request.
 *
 * A fixture never holds a credential: the loader refuses one (see [CREDENTIAL_PARAMETERS]).
 *
 * @property formatVersion the version of the JSON format this fixture was written in.
 * @property origin where it was read from (a classpath resource path, or the label given to
 *   [FixtureLoader.parse]); used in messages.
 */
data class Fixture(
    val formatVersion: Int,
    val metadata: Metadata,
    val request: Request,
    val response: Response,
    val origin: String,
) {
    /** `<server>-<serverVersion>/<operation>/<scenario>`: the fixture's folder and file name, without `.json`. */
    val id: String get() = "${metadata.server}-${metadata.serverVersion}/${metadata.operation}/${metadata.scenario}"

    /** Where an answer comes from. The JSON spelling is [json]. */
    enum class Source(val json: String) {
        RECORDED("recorded"),
        SPECIFICATION_EXAMPLE("specification-example"),
        SOURCE_DERIVED("source-derived");

        companion object {
            fun fromJson(value: String): Source? = entries.firstOrNull { it.json == value }
        }
    }

    /**
     * The hand-readable description of the fixture. Every field is required; [imageDigest] is
     * `n/a` when the answer does not come from a container image.
     */
    data class Metadata(
        val server: String,
        val serverVersion: String,
        val imageDigest: String,
        val operation: String,
        val scenario: String,
        val recordedAt: LocalDate,
        val expected: String,
        val specRef: String,
        val source: Source,
    )

    /**
     * The request Cithara is expected to send. [query] (the URL query) and [form] (a form-encoded
     * body, `POST` only) map each parameter to its values, in order; credentials hold
     * placeholders ([placeholder]).
     */
    data class Request(
        val method: String,
        val path: String,
        val query: Map<String, List<String>>,
        val form: Map<String, List<String>>,
    )

    /**
     * The answer to replay. [body] is the whole body of a text answer; for a binary answer
     * [binary] describes it and [body] is empty.
     */
    data class Response(
        val status: Int,
        val headers: List<Pair<String, String>>,
        val body: ByteString,
        val binary: Binary?,
    )

    /** A binary answer (stream, download, cover): its first bytes (at most 64) and its SHA-256. */
    data class Binary(
        val firstBytes: ByteString,
        val sha256: String,
        val length: Long?,
    )

    companion object {
        /** The only format version this loader reads. */
        const val FORMAT_VERSION = 1

        /** The request parameters that carry a credential; their values must be placeholders. */
        val CREDENTIAL_PARAMETERS: Set<String> = setOf("u", "p", "t", "s", "apiKey")

        /** Response headers that carry a credential; their values must be placeholders. */
        val CREDENTIAL_HEADERS: Set<String> =
            setOf("set-cookie", "set-cookie2", "cookie", "authorization", "proxy-authorization")

        /** The placeholder that stands for the value of the credential [name]: `{{name}}`. */
        fun placeholder(name: String): String = "{{$name}}"

        /** Whether [value] is the placeholder for [name]. */
        fun isPlaceholder(name: String, value: String): Boolean = value == placeholder(name)

        /** Whether [name] names a credential parameter (case-insensitive). */
        fun isCredentialParameter(name: String): Boolean =
            CREDENTIAL_PARAMETERS.any { it.equals(name, ignoreCase = true) }
    }
}

/** A fixture that cannot be loaded. The message names the fixture and the field, never a value. */
class FixtureFormatException(val origin: String, detail: String, cause: Throwable? = null) :
    IllegalArgumentException("Fixture $origin: $detail", cause)

/**
 * Reads fixtures from the test classpath (`app/src/test/resources/subsonic/`) and validates them.
 *
 * A fixture is rejected, with a [FixtureFormatException], when it: is not valid JSON; has an
 * unsupported or missing `formatVersion`; has no `metadata`, misses any of the nine metadata
 * fields or has an unknown `source` (the message lists every missing field); carries a
 * credential value (`u`, `p`, `t`, `s`, `apiKey`) that is not its placeholder; is filed under a
 * folder or name that its metadata does not give; has unknown keys; or points `bodyFile` outside
 * its folder or at a file that does not exist.
 */
object FixtureLoader {
    /** The classpath folder that holds all fixtures. */
    const val ROOT = "subsonic"

    private val METADATA_FIELDS = listOf(
        "server", "serverVersion", "imageDigest", "operation", "scenario",
        "recordedAt", "expected", "specRef", "source",
    )
    private val SAFE_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")
    private val OPERATION = Regex("[A-Za-z][A-Za-z0-9]*")
    private val RECORDED_DIGEST = Regex("sha256:[0-9a-f]{64}")
    private val HEX_SHA256 = Regex("[0-9a-f]{64}")
    private val REQUEST_METHODS = setOf("GET", "POST", "HEAD")

    /** Loads `subsonic/<server>-<serverVersion>/<operation>/<scenario>.json`. */
    fun load(server: String, serverVersion: String, operation: String, scenario: String): Fixture =
        load("$server-$serverVersion/$operation/$scenario.json")

    /**
     * Loads the fixture at [relativePath] under `subsonic/` (for example
     * `spec-dfbfccf/ping/ok.json`) and checks that the path agrees with its metadata.
     */
    fun load(
        relativePath: String,
        classLoader: ClassLoader = FixtureLoader::class.java.classLoader!!,
    ): Fixture {
        val origin = "$ROOT/$relativePath"
        requireSafeRelativePath(origin, relativePath, "fixture path")
        val text = readResource(classLoader, origin)
            ?: throw FixtureFormatException(origin, "not found on the test classpath")
        val folder = origin.substringBeforeLast('/')
        val fixture = parse(text.decodeToString(), origin) { name -> readResource(classLoader, "$folder/$name") }
        val expectedPath = "${fixture.id}.json"
        if (relativePath != expectedPath) {
            throw FixtureFormatException(
                origin,
                "is filed as '$relativePath' but its metadata (server, serverVersion, operation, scenario) says '$expectedPath'",
            )
        }
        return fixture
    }

    /**
     * Parses and validates [json]. [origin] labels messages. [readBodyFile] returns the bytes of a
     * `bodyFile` name (relative to the fixture), or null when there is none.
     */
    fun parse(
        json: String,
        origin: String = "<inline>",
        readBodyFile: (String) -> ByteArray? = { null },
    ): Fixture = Parser(origin, readBodyFile).parse(json)

    private fun readResource(classLoader: ClassLoader, path: String): ByteArray? =
        classLoader.getResourceAsStream(path)?.use { it.readBytes() }

    private fun requireSafeRelativePath(origin: String, path: String, what: String) {
        val segments = path.split('/')
        if (path.isEmpty() || path.startsWith("/") || segments.any { it.isEmpty() || it == "." || it == ".." || '\\' in it }) {
            throw FixtureFormatException(origin, "$what must be a relative path without empty, '.' or '..' segments")
        }
    }

    private class Parser(val origin: String, val readBodyFile: (String) -> ByteArray?) {

        fun fail(detail: String): Nothing = throw FixtureFormatException(origin, detail)

        fun parse(json: String): Fixture {
            val root = try {
                JsonParser.parseString(json)
            } catch (e: JsonParseException) {
                throw FixtureFormatException(origin, "is not valid JSON", e)
            }
            if (!root.isJsonObject) fail("must be a JSON object")
            val top = root.asJsonObject
            noUnknownKeys(top, "", setOf("formatVersion", "metadata", "request", "response"))

            val version = top.get("formatVersion")
            if (version == null || !version.isJsonPrimitive || !version.asJsonPrimitive.isNumber) {
                fail("has no integer 'formatVersion' (this loader reads ${Fixture.FORMAT_VERSION})")
            }
            if (version.asInt != Fixture.FORMAT_VERSION) {
                fail("has formatVersion ${version.asInt}, this loader reads ${Fixture.FORMAT_VERSION}")
            }

            val metadata = parseMetadata(top)
            val request = parseRequest(top, metadata.operation)
            val response = parseResponse(top)
            return Fixture(Fixture.FORMAT_VERSION, metadata, request, response, origin)
        }

        private fun noUnknownKeys(node: JsonObject, where: String, allowed: Set<String>) {
            val unknown = node.keySet() - allowed
            if (unknown.isNotEmpty()) {
                fail("has unknown ${if (where.isEmpty()) "key" else "key under '$where'"}(s): ${unknown.sorted().joinToString()}")
            }
        }

        private fun objectAt(node: JsonObject, key: String): JsonObject {
            val value = node.get(key) ?: fail("has no '$key'")
            if (!value.isJsonObject) fail("'$key' must be an object")
            return value.asJsonObject
        }

        private fun parseMetadata(top: JsonObject): Fixture.Metadata {
            if (top.get("metadata") == null || top.get("metadata").isJsonNull) {
                fail("has no metadata: server, serverVersion, imageDigest, operation, scenario, recordedAt, expected, specRef and source are required")
            }
            val node = objectAt(top, "metadata")
            noUnknownKeys(node, "metadata", METADATA_FIELDS.toSet())
            val missing = METADATA_FIELDS.filter { key ->
                val value = node.get(key)
                value == null || !value.isJsonPrimitive || !value.asJsonPrimitive.isString || value.asString.isBlank()
            }
            if (missing.isNotEmpty()) {
                fail("metadata is missing or has a blank or non-text value for: ${missing.joinToString()}")
            }
            fun text(key: String) = node.get(key).asString

            val source = Fixture.Source.fromJson(text("source"))
                ?: fail("metadata.source must be one of ${Fixture.Source.entries.joinToString { it.json }}")
            val recordedAt = try {
                LocalDate.parse(text("recordedAt"))
            } catch (e: DateTimeParseException) {
                throw FixtureFormatException(origin, "metadata.recordedAt must be an ISO date (yyyy-MM-dd)", e)
            }
            val digest = text("imageDigest")
            if (source == Fixture.Source.RECORDED && !RECORDED_DIGEST.matches(digest)) {
                fail("metadata.imageDigest of a recorded fixture must be 'sha256:' followed by 64 lower-case hex digits")
            }
            for (key in listOf("server", "serverVersion", "scenario")) {
                if (!SAFE_NAME.matches(text(key))) {
                    fail("metadata.$key must be letters, digits, '.', '_' or '-' (it names a folder or a file)")
                }
            }
            if (!OPERATION.matches(text("operation"))) fail("metadata.operation must be an operation name such as getAlbum")
            return Fixture.Metadata(
                server = text("server"),
                serverVersion = text("serverVersion"),
                imageDigest = digest,
                operation = text("operation"),
                scenario = text("scenario"),
                recordedAt = recordedAt,
                expected = text("expected"),
                specRef = text("specRef"),
                source = source,
            )
        }

        private fun parseRequest(top: JsonObject, operation: String): Fixture.Request {
            val node = objectAt(top, "request")
            noUnknownKeys(node, "request", setOf("method", "path", "query", "form"))
            val method = node.get("method")?.takeIf { it.isJsonPrimitive }?.asString
            if (method == null || method !in REQUEST_METHODS) fail("request.method must be one of ${REQUEST_METHODS.joinToString()}")
            val path = node.get("path")?.takeIf { it.isJsonPrimitive }?.asString
                ?: fail("request.path is required")
            if ('?' in path || '#' in path) fail("request.path must not hold a query or a fragment: put parameters in request.query")
            if (!Regex("(/.*)?/rest/$operation(\\.view)?").matches(path)) {
                fail("request.path must end with /rest/<operation> or /rest/<operation>.view for the operation in metadata.operation")
            }
            val query = parseParameters(node, "query")
            val form = parseParameters(node, "form")
            if (form.isNotEmpty() && method != "POST") fail("request.form is only allowed for POST")
            return Fixture.Request(method, path, query, form)
        }

        private fun parseParameters(request: JsonObject, key: String): Map<String, List<String>> {
            val element = request.get(key) ?: return emptyMap()
            if (!element.isJsonObject) fail("request.$key must be an object")
            val result = LinkedHashMap<String, List<String>>()
            for ((name, value) in element.asJsonObject.entrySet()) {
                val values = stringValues(value, "request.$key.$name")
                if (Fixture.isCredentialParameter(name) && values.any { !Fixture.isPlaceholder(name, it) }) {
                    // Never print the value.
                    fail("request.$key.$name is a credential and must be the placeholder ${Fixture.placeholder(name)}")
                }
                result[name] = values
            }
            return result
        }

        private fun stringValues(value: JsonElement, where: String): List<String> = when {
            value.isJsonPrimitive -> listOf(value.asString)
            value is JsonArray && value.all { it.isJsonPrimitive } -> value.map { it.asString }
            else -> fail("$where must be a string, a number, or an array of them")
        }

        private fun parseResponse(top: JsonObject): Fixture.Response {
            val node = objectAt(top, "response")
            noUnknownKeys(node, "response", setOf("status", "headers", "body", "bodyFile", "binary"))
            val status = node.get("status")
            if (status == null || !status.isJsonPrimitive || !status.asJsonPrimitive.isNumber || status.asInt !in 100..599) {
                fail("response.status must be an HTTP status code (100 to 599)")
            }

            val headers = ArrayList<Pair<String, String>>()
            node.get("headers")?.let { element ->
                if (!element.isJsonObject) fail("response.headers must be an object")
                for ((name, value) in element.asJsonObject.entrySet()) {
                    for (v in stringValues(value, "response.headers.$name")) {
                        if (name.lowercase() in Fixture.CREDENTIAL_HEADERS && !Fixture.isPlaceholder(name, v)) {
                            fail("response.headers.$name is a credential and must be the placeholder ${Fixture.placeholder(name)}")
                        }
                        headers += name to v
                    }
                }
            }

            val given = listOf("body", "bodyFile", "binary").filter { node.get(it) != null && !node.get(it).isJsonNull }
            if (given.size > 1) fail("response has more than one of body, bodyFile and binary: ${given.joinToString()}")

            var body = ByteString.EMPTY
            var binary: Fixture.Binary? = null
            when (given.singleOrNull()) {
                "body" -> {
                    val element = node.get("body")
                    body = when {
                        element.isJsonPrimitive && element.asJsonPrimitive.isString -> element.asString.encodeUtf8()
                        element.isJsonObject || element.isJsonArray -> element.toString().encodeUtf8()
                        else -> fail("response.body must be a string, or a JSON object or array")
                    }
                }
                "bodyFile" -> {
                    val name = node.get("bodyFile").takeIf { it.isJsonPrimitive }?.asString
                        ?: fail("response.bodyFile must be a file name")
                    requireSafeRelativePath(origin, name, "response.bodyFile")
                    val bytes = readBodyFile(name)
                        ?: fail("response.bodyFile '$name' does not exist next to the fixture")
                    body = bytes.toByteString()
                }
                "binary" -> binary = parseBinary(node.get("binary"))
            }
            return Fixture.Response(status.asInt, headers, body, binary)
        }

        private fun parseBinary(element: JsonElement): Fixture.Binary {
            if (!element.isJsonObject) fail("response.binary must be an object")
            val node = element.asJsonObject
            noUnknownKeys(node, "response.binary", setOf("firstBytesHex", "sha256", "length"))
            val hex = node.get("firstBytesHex")?.takeIf { it.isJsonPrimitive }?.asString
            val bytes = hex?.takeIf { it.length % 2 == 0 && it.length <= 128 }
                ?.let { runCatching { it.decodeHex() }.getOrNull() }
            if (bytes == null) fail("response.binary.firstBytesHex must be at most 64 bytes in hex")
            val sha = node.get("sha256")?.takeIf { it.isJsonPrimitive }?.asString
            if (sha == null || !HEX_SHA256.matches(sha)) fail("response.binary.sha256 must be 64 lower-case hex digits")
            val length = node.get("length")?.let {
                if (!it.isJsonPrimitive || !it.asJsonPrimitive.isNumber) fail("response.binary.length must be a number")
                it.asLong
            }
            return Fixture.Binary(bytes, sha, length)
        }
    }
}

private fun ByteArray.toByteString(): ByteString = ByteString.of(*this)
