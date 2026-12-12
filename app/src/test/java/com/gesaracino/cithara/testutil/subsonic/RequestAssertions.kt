@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.testutil.subsonic

import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import okhttp3.HttpUrl
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/**
 * Assertions on the request Cithara sent to a mock server (TEST-003). Each check returns `this`,
 * so they chain, and fails with an [AssertionError].
 *
 * Secrets stay out of every message. A message names the method, the path (which never holds a
 * query), parameter names and the test's own expected values; it never prints the query string,
 * the request line, or the value of `p`, `t`, `s` or `apiKey` ([Fixture.CREDENTIAL_PARAMETERS]).
 * [parameter] and [parameterValues] refuse a credential parameter: use [tokenCredentials],
 * [passwordCredentials] or [apiKeyCredentials], which check the shape without exposing a value.
 *
 * Parameters are read from the URL query and, for a form-encoded body, from the body. Build it
 * with [of] from a mockwebserver3 request, or directly (the form body is the raw
 * `application/x-www-form-urlencoded` text).
 */
class RequestAssertions(
    private val method: String,
    private val url: HttpUrl,
    formBody: String? = null,
) {
    private enum class Where { QUERY, FORM }

    private class Param(val name: String, val raw: String, val value: String, val where: Where, val badEscape: Boolean)

    private val params: List<Param> =
        parse(url.encodedQuery.orEmpty(), Where.QUERY) + parse(formBody.orEmpty(), Where.FORM)

    /** The names of all parameters sent, in query then form order, without repeats. */
    val parameterNames: Set<String> get() = params.mapTo(LinkedHashSet()) { it.name }

    private val location get() = "$method ${url.encodedPath}"

    private fun fail(message: String): Nothing = throw AssertionError("$location: $message")

    private fun named(name: String) = params.filter { it.name == name }

    /** The request method is [expected] (for example `GET`). */
    fun method(expected: String) = apply {
        if (method != expected) fail("expected method $expected but the client sent $method")
    }

    /** The encoded path is exactly [expected], for example `/rest/ping`. */
    fun path(expected: String) = apply {
        if (url.encodedPath != expected) fail("expected path $expected but the client sent ${url.encodedPath}")
    }

    /**
     * The path ends with `/rest/<operation>`, or with `/rest/<operation>.view` when [viewSuffix].
     * Any prefix before `/rest/` (a server's base path) is accepted.
     */
    fun operation(name: String, viewSuffix: Boolean = false) = apply {
        val last = if (viewSuffix) "$name.view" else name
        val segments = url.pathSegments
        if (segments.size < 2 || segments[segments.size - 2] != "rest" || segments.last() != last) {
            fail("expected an operation path ending /rest/$last")
        }
    }

    /** Every name in [names] is sent. */
    fun hasParameters(vararg names: String) = apply {
        val missing = names.filter { named(it).isEmpty() }
        if (missing.isNotEmpty()) fail("missing required parameter(s): ${missing.joinToString()}")
    }

    /** None of [names] is sent. */
    fun lacksParameters(vararg names: String) = apply {
        val present = names.filter { named(it).isNotEmpty() }
        if (present.isNotEmpty()) fail("forbidden parameter(s) sent: ${present.joinToString()}")
    }

    /** Exactly the parameters in [names] are sent, no more, no fewer. */
    fun onlyParameters(vararg names: String) = apply {
        val sent = parameterNames
        val extra = sent - names.toSet()
        val missing = names.toSet() - sent
        if (extra.isNotEmpty() || missing.isNotEmpty()) {
            fail("parameters differ: unexpected [${extra.joinToString()}], missing [${missing.joinToString()}]")
        }
    }

    /** The non-secret parameter [name] is sent once, with the decoded value [expected]. */
    fun parameter(name: String, expected: String) = parameterValues(name, expected)

    /** The non-secret parameter [name] is sent with exactly these decoded [expected] values, in order. */
    fun parameterValues(name: String, vararg expected: String) = apply {
        refuseSecret(name)
        val actual = named(name).map { it.value }
        if (actual != expected.toList()) {
            fail(
                if (actual.isEmpty()) "parameter $name is not sent"
                else "parameter $name has ${actual.size} value(s) that differ from the expected ${expected.size}: expected ${expected.toList()}"
            )
        }
    }

    /**
     * The value of [name] is percent-encoded correctly: decoded, it equals [expectedDecoded], and
     * in the raw request no `&`, `#`, `+` (query) or space and no non-ASCII character appears
     * unescaped, and every `%` starts a valid UTF-8 escape. Use values such as `Beyoncé & Jay-Z #1 100%+`.
     * In a form body `+` is accepted as a space.
     */
    fun encodedValue(name: String, expectedDecoded: String) = apply {
        refuseSecret(name)
        val matching = named(name)
        if (matching.isEmpty()) fail("parameter $name is not sent")
        for (param in matching) {
            val plusIsSpace = param.where == Where.FORM
            val problems = buildList {
                if (param.badEscape) add("a '%' is not followed by two hex digits or the escapes are not UTF-8")
                if ('&' in param.raw) add("a literal '&' (must be %26)")
                if ('#' in param.raw) add("a literal '#' (must be %23)")
                if (!plusIsSpace && '+' in param.raw) add("a literal '+' (must be %2B, or %20 for a space)")
                if (' ' in param.raw) add("a literal space (must be %20)")
                if (param.raw.any { it.code > 0x7e || it.code < 0x20 }) add("a non-ASCII or control character left unescaped")
                if (param.value != expectedDecoded) add("it decodes to a different value than the expected '$expectedDecoded'")
            }
            if (problems.isNotEmpty()) fail("parameter $name is not encoded correctly: ${problems.joinToString("; ")}")
        }
    }

    /**
     * Token authentication: `u` is sent (and equals [user] when given), `t` is 32 lower-case hex
     * digits, `s` is a non-empty salt, and neither `p` nor `apiKey` is sent. With [password], `t`
     * must equal md5(password + salt).
     */
    fun tokenCredentials(user: String? = null, password: String? = null) = apply {
        hasParameters("u", "t", "s")
        lacksParameters("p", "apiKey")
        checkUser(user)
        val token = single("t")
        if (!Regex("[0-9a-f]{32}").matches(token)) fail("parameter t is not 32 lower-case hex digits")
        val salt = single("s")
        if (salt.isBlank()) fail("parameter s is empty")
        if (password != null && md5Hex(password + salt) != token) fail("parameter t is not md5(password + salt)")
    }

    /** Legacy password authentication: `u` and a non-empty `p`; no `t`, `s` or `apiKey`. */
    fun passwordCredentials(user: String? = null) = apply {
        hasParameters("u", "p")
        lacksParameters("t", "s", "apiKey")
        checkUser(user)
        if (single("p").isBlank()) fail("parameter p is empty")
    }

    /** API-key authentication: a non-empty `apiKey`; no `u`, `p`, `t` or `s`. */
    fun apiKeyCredentials() = apply {
        hasParameters("apiKey")
        lacksParameters("u", "p", "t", "s")
        if (single("apiKey").isBlank()) fail("parameter apiKey is empty")
    }

    /**
     * The request is the one [fixture] documents: same method and path, the same parameters (names
     * and order aside), the exact value of every non-credential parameter, and for a credential
     * placeholder the right shape (`u`, `p`, `s`, `apiKey` non-empty; `t` 32 hex digits).
     *
     * The path is compared from `/rest/` on, as [operation] and the fixture dispatcher do: a recorded fixture keeps the
     * server's base path (Nextcloud Music's `/index.php/apps/music/subsonic/rest/ping`), while a test serves it from a mock
     * server at its root, where the client sends `/rest/ping`.
     */
    fun matchesFixture(fixture: Fixture) = apply {
        method(fixture.request.method)
        val expectedTail = fromRest(fixture.request.path)
        val sentTail = fromRest(url.encodedPath)
        if (sentTail != expectedTail) fail("expected path ending $expectedTail but the client sent ${url.encodedPath}")
        for ((where, expected) in listOf(Where.QUERY to fixture.request.query, Where.FORM to fixture.request.form)) {
            val sent = params.filter { it.where == where }
            val extra = sent.map { it.name }.toSet() - expected.keys
            val missing = expected.keys - sent.map { it.name }.toSet()
            if (extra.isNotEmpty() || missing.isNotEmpty()) {
                fail("${where.name.lowercase()} parameters differ from fixture ${fixture.id}: unexpected [${extra.joinToString()}], missing [${missing.joinToString()}]")
            }
            for ((name, values) in expected) {
                val actual = sent.filter { it.name == name }.map { it.value }
                if (values.size == 1 && Fixture.isCredentialParameter(name)) {
                    if (actual.size != 1) fail("parameter $name is sent ${actual.size} times")
                    checkShape(name, actual.single())
                } else if (actual != values) {
                    fail("parameter $name differs from fixture ${fixture.id}: expected ${values}")
                }
            }
        }
    }

    /** [path] from its last `/rest/` on (the whole path when it has none): the part that does not depend on a server's base path. */
    private fun fromRest(path: String): String {
        val at = path.lastIndexOf("/rest/")
        return if (at < 0) path else path.substring(at)
    }

    private fun checkShape(name: String, value: String) {
        val ok = if (name == "t") Regex("[0-9a-f]{32}").matches(value) else value.isNotBlank()
        if (!ok) fail("parameter $name does not have the shape of a ${if (name == "t") "token (32 lower-case hex digits)" else "non-empty value"}")
    }

    private fun checkUser(user: String?) {
        if (user != null) parameter("u", user)
    }

    private fun single(name: String): String {
        val values = named(name)
        if (values.size != 1) fail("parameter $name is sent ${values.size} times, expected once")
        return values.single().value
    }

    private fun refuseSecret(name: String) {
        require(!Fixture.isCredentialParameter(name) || name == "u") {
            "Parameter '$name' is a credential: use tokenCredentials, passwordCredentials or apiKeyCredentials"
        }
    }

    companion object {
        /** Assertions on [request]; a form-encoded body is read as parameters too. */
        fun of(request: RecordedRequest): RequestAssertions {
            val url = request.requestUrl ?: throw AssertionError("the request has no parsable URL")
            val isForm = request.headers["Content-Type"]?.startsWith("application/x-www-form-urlencoded") == true
            val form = if (isForm) request.body.snapshot().utf8() else null
            val method = request.method ?: throw AssertionError("the request has no parsable request line")
            return RequestAssertions(method, url, form)
        }

        private fun parse(raw: String, where: Where): List<Param> {
            if (raw.isEmpty()) return emptyList()
            return raw.split('&').filter { it.isNotEmpty() }.map { pair ->
                val name = pair.substringBefore('=')
                val value = pair.substringAfter('=', "")
                val plusIsSpace = where == Where.FORM
                val decodedName = decode(name, plusIsSpace)
                val decoded = decode(value, plusIsSpace)
                Param(decodedName.first, value, decoded.first, where, decoded.second || decodedName.second)
            }
        }

        /** Percent-decodes [text] as UTF-8; the flag is true when an escape is malformed. */
        private fun decode(text: String, plusIsSpace: Boolean): Pair<String, Boolean> {
            val bytes = ByteArrayOutputStream()
            var bad = false
            var i = 0
            while (i < text.length) {
                val c = text[i]
                when {
                    c == '%' -> {
                        val hex = text.substring(i + 1, minOf(i + 3, text.length))
                        val code = hex.takeIf { it.length == 2 }?.toIntOrNull(16)
                        if (code == null) {
                            bad = true
                            bytes.write('%'.code)
                            i += 1
                        } else {
                            bytes.write(code)
                            i += 3
                        }
                    }
                    c == '+' && plusIsSpace -> { bytes.write(' '.code); i += 1 }
                    else -> { bytes.write(c.toString().toByteArray(Charsets.UTF_8)); i += 1 }
                }
            }
            val decoded = bytes.toByteArray()
            val text8 = String(decoded, Charsets.UTF_8)
            if (!text8.toByteArray(Charsets.UTF_8).contentEquals(decoded)) bad = true // invalid UTF-8
            return text8 to bad
        }

        private fun md5Hex(text: String): String =
            MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
