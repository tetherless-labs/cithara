package com.gesaracino.cithara.library.server

import com.gesaracino.cithara.model.Server
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object ServerIdentity {
    /**
     * True when [old] and [new] address the same library: same normalized public address and same username.
     * Normalization: trim, lower-case scheme and host, drop trailing '/'. Changes to name, password,
     * custom headers, client certificate or low-security mode do not change the library.
     */
    @JvmStatic
    fun isSameLibrary(old: Server, new: Server): Boolean =
        old.username == new.username && normalize(old.address) == normalize(new.address)

    /**
     * [isSameLibrary] for an edit the person makes to fix an address that redirects (COR-34): the same library is also
     * - a change of only the scheme (`http` and `https`) of the same host, port and path, where two default ports count
     *   as the same port, and
     * - an address whose scheme, host and port are the recorded [redirectOrigin] (what a write was redirected to,
     *   whatever the old host was; an origin without a port has the scheme's default one), with the same path and
     *   the same username.
     * Every other change of address is another library, as in [isSameLibrary]. Not used for backups or profiles.
     */
    @JvmStatic
    fun isSameLibraryAfterEdit(old: Server, new: Server, redirectOrigin: String? = null): Boolean {
        if (isSameLibrary(old, new)) return true
        if (old.username != new.username) return false
        val before = old.address.trim().toHttpUrlOrNull() ?: return false
        val after = new.address.trim().toHttpUrlOrNull() ?: return false
        if (before.encodedPath.trimEnd('/') != after.encodedPath.trimEnd('/')) return false
        if (before.host == after.host && before.scheme != after.scheme) {
            val samePort = before.port == after.port ||
                (before.port == HttpUrl.defaultPort(before.scheme) && after.port == HttpUrl.defaultPort(after.scheme))
            if (samePort) return true
        }
        val origin = redirectOrigin?.trim()?.toHttpUrlOrNull() ?: return false
        // An origin without a port means the scheme's default port (80 or 443), so the ports are compared.
        return after.scheme == origin.scheme && after.host == origin.host && after.port == origin.port
    }

    /**
     * [address] with its scheme, host and port replaced by [redirectOrigin] (`scheme://host[:port]`, the port only
     * when it is not the scheme's default): the same path, no query. Null when either does not parse, so the caller
     * keeps the saved address. For the edit that opens from the redirect sheet.
     */
    @JvmStatic
    fun addressAtOrigin(address: String, redirectOrigin: String): String? {
        val before = address.trim().toHttpUrlOrNull() ?: return null
        val origin = redirectOrigin.trim().toHttpUrlOrNull() ?: return null
        val host = origin.host.let { if (':' in it) "[$it]" else it }
        val port = if (origin.port == HttpUrl.defaultPort(origin.scheme)) "" else ":${origin.port}"
        return "${origin.scheme}://$host$port${before.encodedPath.trimEnd('/')}"
    }

    /** One-way identity marker for pending resume data; no address or username is persisted. */
    @JvmStatic
    fun fingerprint(server: Server): String {
        val input = normalize(server.address) + "\u0000" + server.username
        return java.security.MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun normalize(address: String): String {
        val trimmed = address.trim()
        val url = trimmed.toHttpUrlOrNull()
        if (url != null) {
            // HttpUrl lower-cases scheme and host and resolves the default port.
            return "${url.scheme}://${url.host}:${url.port}${url.encodedPath.trimEnd('/')}"
        }
        // Not parseable: lower-case the scheme and host part only (the path is case sensitive).
        val withoutSlash = trimmed.trimEnd('/')
        val schemeEnd = withoutSlash.indexOf("://")
        if (schemeEnd < 0) return withoutSlash
        val pathStart = withoutSlash.indexOf('/', schemeEnd + 3).let { if (it < 0) withoutSlash.length else it }
        return withoutSlash.substring(0, pathStart).lowercase() + withoutSlash.substring(pathStart)
    }
}
