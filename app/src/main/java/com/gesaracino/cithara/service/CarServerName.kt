package com.gesaracino.cithara.service

import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.ui.server.ServerAddress
import com.gesaracino.cithara.util.Preferences
import com.gesaracino.cithara.database.AppDatabase

/**
 * The server name an Android Auto text may carry (session notices, browse message rows, offline-search
 * headings). The server form stores the host (and port) of the address as the display name when the user
 * types none, so such a name would put a host name, an IP address or a port on the car's screen. The car
 * therefore gets the name only when the user chose it; otherwise it gets null and the texts use the phone's
 * wording for a server without a known name (the `..._no_server` strings).
 *
 * A name the user typed that equals the derived one cannot be told apart and is treated as derived. The
 * stored name, the server form and the phone's screens are not touched.
 *
 * The name may also have outlived its address: it was derived from an address the server no longer has (the
 * address was edited, or a redirect replaced it and kept the name), or the server was duplicated, which
 * prefixes the name with the localized `server_form_copy_of` ("Copy of ..."), any number of times and in any
 * language. The current address therefore cannot tell a derived name; [AddressLikeName] reads the text of the
 * name instead, and the car gets no name that is, or contains, a network address (a heuristic: it cannot know
 * where a name came from, and a name that is itself an address is replaced by the user's explicit acceptance).
 *
 * It lives in the service package (not in the UI) so both providers of the name, [BaseSessionCallback] and
 * the Full flavour's `CarBrowseFallback`, share it; it only reads [ServerAddress.defaultName], a pure
 * function, and does not depend on any screen.
 */
object CarServerName {

    /** [displayName] for the car, or null when it is blank, is the name derived from [address], or is or contains a network address. */
    @JvmStatic
    fun of(displayName: String?, address: String?): String? {
        val name = displayName?.trim().orEmpty()
        if (name.isEmpty()) return null
        val derived = ServerAddress.defaultName(address.orEmpty()).trim()
        if (name.equals(derived, ignoreCase = true)) return null
        return if (AddressLikeName.isOrContainsAddress(name)) null else displayName
    }

    @JvmStatic
    fun of(server: Server?): String? = server?.let { of(it.serverName, it.address) }

    /** The active server's name for the car (reads the database: call off the session's thread). */
    @JvmStatic
    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    fun active(): String? =
        Preferences.getServerId()?.let { of(AppDatabase.getInstance().serverDao().getById(it)) }
}

/**
 * Whether a server display name is, or contains, a recognizable network address. Pure text analysis: nothing is
 * resolved, looked up or parsed by a network class (no `InetAddress`), so it is safe on the session's thread.
 *
 * The name is cut at white space into tokens and each token is judged alone. This finds an address after any
 * duplication prefix in any language ("Copy of ", "Kopie von ", "... nüsxəsi", "... 的副本") and at any number
 * of levels without parsing the prefixes, so it keeps working when a translation changes. The trade-off: a name
 * that merely contains an address token ("Music (nas.local)") is replaced too, which is what the requirement
 * asks ("is, or contains"). Leading `( < " ' , ;` and trailing `) > " ' , ; ! ?` and dots of a token are ignored.
 *
 * A token is address-like when it is:
 *  - anything `scheme://something` (http, https, others; credentials, path, query allowed);
 *  - an IPv4 literal: four groups of one to three digits. Out-of-range groups ("300.1.1.1") count: it is still
 *    recognizably an address (a mistyped one) and hiding it is the safe side. Anything with a letter ("v1.2.3.4")
 *    or other than four groups ("1.2.3", "v1.2") is a version, not an address;
 *  - an IPv6 literal (full, compressed, with an embedded IPv4 tail, with a `%zone`), bare or in brackets;
 *  - a host name of at least two non-empty labels whose last label is two or more letters (`.com`, `.lan`,
 *    `.local`, case ignored) or punycode (`xn--...`), alone or with a port, path, query or `user:pass@`;
 *  - a host (any of the above, or a single label that contains a letter) with an explicit port 1 to 65535
 *    ("nas:4533", "192.0.2.10:4533", "[2001:db8::1]:4533"). An all-digit label with a port ("12:30") is a time.
 *
 * Not recognized, so it can still reach the car: a single-label host without a port ("NAS"), an address spelled
 * out or split by spaces, an address with a non-ASCII separator. A phrase like "Mr.Smith" (no space after the
 * period) reads as a host name and is replaced.
 */
internal object AddressLikeName {

    private const val MAX_PORT = 65535

    fun isOrContainsAddress(name: String): Boolean {
        var start = -1
        for (i in 0..name.length) {
            val space = i == name.length || name[i].isWhitespace() || Character.isSpaceChar(name[i])
            if (space) {
                if (start >= 0 && isAddressToken(name.substring(start, i))) return true
                start = -1
            } else if (start < 0) start = i
        }
        return false
    }

    private fun isAddressToken(raw: String): Boolean {
        val token = raw.trimStart(*LEADING).trimEnd(*TRAILING).trimEnd('.')
        if (token.isEmpty()) return false
        val scheme = token.indexOf("://")
        if (scheme > 0 && scheme + 3 < token.length) return true
        val authorityEnd = token.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val withCredentials = if (authorityEnd >= 0) token.substring(0, authorityEnd) else token
        val authority = withCredentials.substringAfterLast('@')
        return authority.isNotEmpty() && isAuthority(authority)
    }

    private val LEADING = charArrayOf('(', '<', '"', '\'', ',', ';', '\u201C', '\u2018')
    private val TRAILING = charArrayOf(')', '>', '"', '\'', ',', ';', '!', '?', '\u201D', '\u2019')

    private fun isAuthority(a: String): Boolean {
        if (a.startsWith('[')) {
            val close = a.indexOf(']')
            if (close < 0) return false
            val after = a.substring(close + 1)
            return isIpv6(a.substring(1, close)) && (after.isEmpty() || (after[0] == ':' && isPort(after.substring(1))))
        }
        val colons = a.count { it == ':' }
        return when {
            colons >= 2 -> isIpv6(a)
            colons == 1 -> {
                val host = a.substringBefore(':')
                isPort(a.substringAfter(':')) && (isIpv4(host) || isDomain(host) || isLabelWithLetter(host))
            }
            else -> isIpv4(a) || isDomain(a)
        }
    }

    private fun isPort(s: String) =
        s.length in 1..5 && s.all { it in '0'..'9' } && s.toInt() in 1..MAX_PORT

    private fun isIpv4(s: String): Boolean {
        val parts = s.split('.')
        return parts.size == 4 && parts.all { it.length in 1..3 && it.all { c -> c in '0'..'9' } }
    }

    private fun isLabelChar(c: Char) = c == '-' || c == '_' || Character.isLetterOrDigit(c)

    private fun isLabel(s: String) =
        s.isNotEmpty() && s.all(::isLabelChar) && !s.startsWith('-') && !s.endsWith('-')

    private fun isLabelWithLetter(s: String) = isLabel(s) && s.any { Character.isLetter(it) }

    private fun isDomain(s: String): Boolean {
        val labels = s.split('.')
        if (labels.size < 2 || !labels.all(::isLabel)) return false
        val tld = labels.last()
        return (tld.length >= 2 && tld.all { Character.isLetter(it) }) ||
            (tld.startsWith("xn--", ignoreCase = true) && tld.length > 4)
    }

    private fun isIpv6(literal: String): Boolean {
        val zoneAt = literal.indexOf('%')
        val s = if (zoneAt >= 0) literal.substring(0, zoneAt) else literal
        if (zoneAt >= 0 && (zoneAt == literal.length - 1 || literal.substring(zoneAt + 1).any { it.isWhitespace() })) return false
        if (s.isEmpty() || ':' !in s) return false
        val gap = s.indexOf("::")
        if (gap >= 0 && s.indexOf("::", gap + 1) >= 0) return false
        val sides = if (gap >= 0) listOf(s.substring(0, gap), s.substring(gap + 2)) else listOf(s)
        var groups = 0
        for ((index, side) in sides.withIndex()) {
            if (side.isEmpty()) continue
            val parts = side.split(':')
            for ((i, part) in parts.withIndex()) {
                val last = index == sides.lastIndex && i == parts.lastIndex
                when {
                    last && '.' in part -> { if (!isIpv4(part)) return false; groups += 2 }
                    part.length in 1..4 && part.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } -> groups++
                    else -> return false
                }
            }
        }
        return if (gap >= 0) groups <= 7 else groups == 8
    }
}
