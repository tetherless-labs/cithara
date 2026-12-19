package com.gesaracino.cithara.subsonic.profile

/**
 * What the app has learnt from one saved server. It is rebuildable (the refresher fills it from
 * the server's own answers), belongs to exactly one server id and is never copied between servers.
 * Every field has a safe value for "not known yet", so an empty profile is "not OpenSubsonic, no
 * extensions, nothing blocked".
 */
data class ServerProfile(
    /** The server's `openSubsonic` flag from `ping`. */
    val openSubsonic: Boolean = false,
    /** The server's `type` from `ping` (for example the product name), or null when it did not say. */
    val type: String? = null,
    /** The server's own version from `ping` (`serverVersion`), or null when it did not say. */
    val serverVersion: String? = null,
    /** The Subsonic API version the server reports (`version` in the `ping` envelope), or null. */
    val apiVersion: String? = null,
    /** OpenSubsonic extensions by name, each with the versions the server supports. */
    val extensions: Map<String, List<Int>> = emptyMap(),
    /** Operations the server answered "not supported" to, by operation name. */
    val unsupportedOperations: Map<String, UnsupportedOperation> = emptyMap(),
    /** When the profile was last filled from the network, in epoch milliseconds; 0 when never. */
    val refreshedAt: Long = 0L,
    /**
     * Operations the server was seen to run, by operation name: each record says when it was learnt
     * and under which server version, and counts only under that version.
     */
    val supportedOperations: Map<String, SupportedOperation> = emptyMap(),
) {
    /** True once the refresher has stored something; false for the profile of an unknown server. */
    val isRefreshed: Boolean get() = refreshedAt > 0L

    companion object {
        /** The profile of a server nothing is known about. */
        val EMPTY = ServerProfile()
    }
}

/**
 * An operation a server refused as unsupported: when this was learnt (epoch milliseconds) and the
 * server version at that time, so the record can expire or be reset when the server is upgraded.
 */
data class UnsupportedOperation(
    val learntAt: Long,
    val serverVersion: String? = null,
)

/**
 * An operation the server answered successfully: when this was learnt (epoch milliseconds) and the
 * server version at that time. The record counts only while the profile has that same version.
 */
data class SupportedOperation(
    val learntAt: Long,
    val serverVersion: String? = null,
)
