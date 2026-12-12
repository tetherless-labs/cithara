package com.gesaracino.cithara.ui.settings

/** The text of the account card and of the sign out button. */
object AccountFormat {
    /** The letter in the avatar: the first character of the name, upper case, or "?" without one. */
    @JvmStatic
    fun initial(username: String?): String {
        val name = username?.trim().orEmpty()
        if (name.isEmpty()) return "?"
        return name.substring(0, name.offsetByCodePoints(0, 1)).uppercase()
    }

    /** `host` or `host:port` of a server address, without scheme, credentials or path. */
    @JvmStatic
    fun hostPort(address: String?): String {
        var rest = address?.trim().orEmpty()
        val scheme = rest.indexOf("://")
        if (scheme >= 0) rest = rest.substring(scheme + 3)
        val end = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
        if (end >= 0) rest = rest.substring(0, end)
        return rest.substringAfterLast('@')
    }

    /** `name · host:port`, or whichever of the two there is. Empty when there is neither. */
    @JvmStatic
    fun serverLine(name: String?, address: String?, format: (String, String) -> String): String {
        val server = name?.trim().orEmpty()
        val host = hostPort(address)
        // A server saved without a name is named after its address: show the address once.
        val sameAsAddress = server.trimEnd('/').equals(host, ignoreCase = true) ||
            server.trimEnd('/').equals(address?.trim().orEmpty().trimEnd('/'), ignoreCase = true)
        return when {
            server.isEmpty() -> host
            host.isEmpty() -> server
            sameAsAddress -> host
            else -> format(server, host)
        }
    }
}
