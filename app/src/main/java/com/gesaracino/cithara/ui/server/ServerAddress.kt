package com.gesaracino.cithara.ui.server

import com.gesaracino.cithara.ui.settings.AccountFormat
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * What the server form does with an address typed by the user.
 *
 * The rules to accept one are those the editor always had: an `http://` or `https://` address (the
 * scheme in any case, which is what `URLUtil.isValidUrl` allowed) that OkHttp can parse. Nothing
 * else about the address is changed or checked, and the address is saved as it is typed, apart
 * from the surrounding spaces and the case of the scheme, which a keyboard that capitalises the
 * first letter gets wrong (`Http://host`). [ServerIdentity][com.gesaracino.cithara.library.server.ServerIdentity]
 * already treats both spellings as the same library.
 */
object ServerAddress {
    private val SCHEMES = listOf("http://", "https://")

    /** The string that is saved for [typed]: no surrounding spaces, scheme in lower case. */
    @JvmStatic
    fun normalize(typed: String): String {
        val trimmed = typed.trim()
        val scheme = SCHEMES.firstOrNull { trimmed.regionMatches(0, it, 0, it.length, ignoreCase = true) }
            ?: return trimmed
        return scheme + trimmed.substring(scheme.length)
    }

    /** True when [typed] is an address the server form accepts. */
    @JvmStatic
    fun isValid(typed: String): Boolean {
        val address = normalize(typed)
        return SCHEMES.any { address.startsWith(it) } && address.toHttpUrlOrNull() != null
    }

    /**
     * The address to show in "Will be saved as", or null when it is saved as typed, or is not an
     * address yet.
     */
    @JvmStatic
    fun savedAs(typed: String): String? {
        if (typed.isEmpty() || !isValid(typed)) return null
        val saved = normalize(typed)
        return saved.takeIf { it != typed }
    }

    /** The name a server gets when none is typed: its host, with the port when there is one. */
    @JvmStatic
    fun defaultName(address: String): String = AccountFormat.hostPort(normalize(address))

    /**
     * True when the host of [address] is on the local network, which Android 17 only lets an app
     * reach with "Nearby devices": a private or link-local IPv4 address, a unique-local or
     * link-local IPv6 address, a `.local` (mDNS) name, or a name of one label such as `nas`.
     * Loopback (the device itself), carrier-grade NAT, public addresses, other names and what is
     * not an address are not. Nothing is looked up: only what is typed is read.
     */
    @JvmStatic
    fun isLocalNetwork(address: String): Boolean {
        val host = normalize(address).takeIf { isValid(it) }?.toHttpUrlOrNull()?.host ?: return false
        return when {
            ':' in host -> isLocalIpv6(host)
            isIpv4(host) -> isLocalIpv4(host)
            else -> host != "localhost" && ('.' !in host || host.endsWith(".local"))
        }
    }

    private fun ipv4Parts(host: String): List<Int>? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val numbers = parts.map { part ->
            if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return null
            part.toInt().takeIf { it <= 255 } ?: return null
        }
        return numbers
    }

    private fun isIpv4(host: String) = ipv4Parts(host) != null

    private fun isLocalIpv4(host: String): Boolean {
        val (a, b) = ipv4Parts(host) ?: return false
        return a == 10 ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 169 && b == 254)
    }

    private fun isLocalIpv6(host: String): Boolean {
        val first = host.substringBefore(':')
        if (first.isEmpty() || first.length > 4) return false
        val value = first.toIntOrNull(16) ?: return false
        return (value and 0xFE00) == 0xFC00 || (value and 0xFFC0) == 0xFE80
    }
}
