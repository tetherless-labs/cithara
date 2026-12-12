package com.gesaracino.cithara.diagnostics

/** A server as the exported log needs it: its id, the name the user gave it, and its addresses. */
data class NamedServer(val id: String, val name: String?, val addresses: List<String?>)

/**
 * The names servers go by in the exported server log, which must not give an address away. A
 * server left without a name is named after its address (ServerForm), and a name can be an
 * address the user typed, so such a name becomes "Server 1", "Server 2"… in the order of the
 * server list. A name such as "Home" is kept. Pure.
 */
object ServerLogNames {
    private val IPV4 = Regex("""\b\d{1,3}(\.\d{1,3}){3}\b""")
    private val IPV6 = Regex("""\[?[0-9a-fA-F]{0,4}(:[0-9a-fA-F]{0,4}){2,7}]?""")
    private val HOST_LIKE = Regex("""^[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)+(:\d+)?(/.*)?$""")

    /** Each server's label by id. */
    @JvmStatic
    fun labels(servers: List<NamedServer>): Map<String, String> {
        var numbered = 0
        return servers.associate { server ->
            val name = server.name?.trim().orEmpty()
            server.id to if (isSafe(name, server.addresses)) name else "Server ${++numbered}"
        }
    }

    /** Whether [name] says nothing about where the server is. */
    @JvmStatic
    fun isSafe(name: String, addresses: List<String?>): Boolean {
        if (name.isEmpty()) return false
        if ("://" in name || IPV4.containsMatchIn(name) || HOST_LIKE.matches(name)) return false
        if (IPV6.containsMatchIn(name) && name.count { it == ':' } >= 2) return false
        val lower = name.lowercase()
        return addresses.mapNotNull { host(it) }.none { it in lower }
    }

    /** The host of an address such as "https://music.example.org:4533/navidrome", lower case. */
    private fun host(address: String?): String? {
        val withoutScheme = address?.trim()?.substringAfter("://")?.takeIf { it.isNotEmpty() } ?: return null
        val hostAndPort = withoutScheme.substringBefore('/')
        val host = if (hostAndPort.startsWith("[")) hostAndPort.substringBefore(']').removePrefix("[") else hostAndPort.substringBefore(':')
        return host.lowercase().takeIf { it.isNotEmpty() }
    }
}
