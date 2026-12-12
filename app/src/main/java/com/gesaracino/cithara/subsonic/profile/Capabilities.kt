package com.gesaracino.cithara.subsonic.profile

import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.OperationVersions
import java.util.concurrent.TimeUnit

/**
 * What the active server cannot do, learnt from its own answers. A caller asks [shouldCall] before
 * it sends an operation and hands the outcome of the answer to [record]; when the server answered
 * "not supported", the operation is not sent again until the record expires. Nothing else changes:
 * screens stay as they are, only the repeated requests stop.
 *
 * What callers may assume:
 * - Only [ApiOutcome.NotSupported] is recorded. Every other outcome, a plain Subsonic error 0
 *   included, records nothing, so a passing failure never switches a working feature off.
 * - Operations are keyed by the name sent on the wire without a trailing `.view` (`getPodcasts` and
 *   `getPodcasts.view` are one operation); the name is otherwise used as given (case matters).
 * - A record counts for [EXPIRY_MILLIS] (7 days) and only while the server version in the profile is
 *   the one it was learnt under (an upgrade may add the operation). A version that was unknown at
 *   record time and is known later counts as a change. A record that no longer counts is removed
 *   when it is read or when another operation is recorded, never by a background job.
 * - Everything is kept per server id in the [ServerProfileStore]. With no active server [shouldCall]
 *   is true and nothing is recorded. An unknown or unreadable profile gives true.
 * - Safe from any thread: [record] changes the profile through [ServerProfileStore.update].
 * - Neither method throws. A failure to read or write the profile gives "send it" and "not recorded".
 *
 * [serverId] gives the id of the server the answer belongs to (production: the active server); [clock]
 * gives epoch milliseconds.
 */
class Capabilities(
    private val store: ServerProfileStore = ServerProfileStore(),
    private val serverId: () -> String? = { ActiveServer.current() },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * True when [operation] may be sent to the active server: the server's reported API version is not
     * lower than the one that introduced it (see [OperationVersions]), and it is not recorded as
     * unsupported, or its record has expired or belongs to another server version. Also true for a
     * blank name, with no active server, when the profile cannot be read, and when the API version is
     * unknown (never refreshed, not reported, not readable) or the operation is not in the version table.
     *
     * A refusal by version is answered on the fly from the profile and never recorded: the refresher
     * updates `apiVersion` when the server is upgraded, so the next call sees it at once. [forget] does
     * not lift it.
     */
    fun shouldCall(operation: String): Boolean {
        val id = serverId() ?: return true
        val key = normalise(operation) ?: return true
        try {
            val profile = store.get(id)
            // Newer than the server's reported API version: answered here, never recorded (EXT-006).
            if (!OperationVersions.isAvailable(key, profile.apiVersion)) return false
            val record = profile.unsupportedOperations[key] ?: return true
            if (counts(record, profile.serverVersion, clock())) return false
            // Expired, or learnt under another version: remove it (re-checked under the store's lock).
            store.update(id) { current -> current.copy(unsupportedOperations = current.pruned(clock())) }
            return true
        } catch (_: Exception) {
            return true
        }
    }

    /**
     * Records [operation] as unsupported by the active server when [outcome] is
     * [ApiOutcome.NotSupported], and does nothing for every other outcome. An operation already
     * recorded and still counting keeps its time (the expiry is not pushed back). Records that no
     * longer count are removed at the same time.
     */
    fun record(operation: String, outcome: ApiOutcome) {
        if (outcome !is ApiOutcome.NotSupported) return
        val id = serverId() ?: return
        val key = normalise(operation) ?: return
        try {
            val now = clock()
            store.update(id) { profile ->
                val kept = profile.pruned(now)
                if (key in kept) {
                    profile.copy(unsupportedOperations = kept)
                } else {
                    profile.copy(unsupportedOperations = kept + (key to UnsupportedOperation(now, profile.serverVersion)))
                }
            }
        } catch (_: Exception) {
            // Not recorded: the operation is simply tried again.
        }
    }

    /**
     * Drops the record of [operation] for the active server, so the next [shouldCall] says yes (a
     * user's explicit refresh must be able to retry a record that came from a transient answer).
     * Nothing happens when there is no such record, no active server or a blank name. Never throws.
     */
    fun forget(operation: String) {
        val id = serverId() ?: return
        val key = normalise(operation) ?: return
        try {
            if (key !in store.get(id).unsupportedOperations) return
            store.update(id) { profile -> profile.copy(unsupportedOperations = profile.unsupportedOperations - key) }
        } catch (_: Exception) {
            // Not forgotten: the record stays until it expires.
        }
    }

    /** The records of this profile that still count at [now]. */
    private fun ServerProfile.pruned(now: Long): Map<String, UnsupportedOperation> =
        unsupportedOperations.filterValues { counts(it, serverVersion, now) }

    /**
     * A record counts while it is younger than [EXPIRY_MILLIS] and was learnt under the version the
     * profile has now. A record from the future (the clock was set back) does not count.
     */
    private fun counts(record: UnsupportedOperation, currentVersion: String?, now: Long): Boolean {
        val age = now - record.learntAt
        return age in 0 until EXPIRY_MILLIS && record.serverVersion == currentVersion
    }

    private fun normalise(operation: String): String? =
        operation.trim().removeSuffix(".view").takeIf { it.isNotEmpty() }

    companion object {
        /** How long a record counts: 7 days. */
        val EXPIRY_MILLIS: Long = TimeUnit.DAYS.toMillis(7)
    }
}
