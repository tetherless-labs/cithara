package com.gesaracino.cithara.subsonic.capability

import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.subsonic.profile.SupportedOperation
import com.gesaracino.cithara.subsonic.protocol.OperationVersions

/** Whether a server supports an operation: proven, known not to, or not known. */
enum class CapabilityState { SUPPORTED, NOT_SUPPORTED, UNKNOWN }

/**
 * Decides whether the server of a profile supports an operation, from conclusive evidence only.
 * A caller asks [state] and hands the evidence of each answer to [record].
 *
 * What callers may assume:
 * - [state] is [CapabilityState.SUPPORTED] when a positive record of the operation exists and was
 *   learnt under the server version the profile has now (an unknown version that later becomes
 *   known counts as a change); else [CapabilityState.NOT_SUPPORTED] when the server's reported API
 *   version predates the operation (see [OperationVersions]) or the server's own documentation
 *   says it lacks it ([declarations]); else [CapabilityState.UNKNOWN].
 * - Only [AnswerEvidence.Ok] is recorded. Every other evidence stores nothing and never removes a
 *   positive record, so a passing failure changes no decision. A failure is never read as "not
 *   supported".
 * - Nothing is inferred from one operation to another (a read never proves a write), and an API
 *   version never gives [CapabilityState.SUPPORTED].
 * - The records of the profile's older `unsupportedOperations` map for operations in [managed] are
 *   removed the first time this class reads or writes that server's profile and are never used;
 *   those of other operations are left alone. Positive records learnt under another server
 *   version are removed when read or written.
 * - Operation names are the ones sent on the wire, used trimmed and without a trailing `.view`
 *   (`getPodcasts` and `getPodcasts.view` are one operation); case matters. An operation that is not in [managed] is always
 *   [CapabilityState.UNKNOWN] and never recorded.
 * - Everything is kept per server id in the [ServerProfileStore]. With no server id, an unreadable
 *   profile or a blank name the state is [CapabilityState.UNKNOWN] and nothing is recorded.
 * - Safe from any thread (changes go through [ServerProfileStore.update]). Neither method throws.
 *
 * [serverId] gives the id of the server the answer belongs to; [clock] gives epoch milliseconds.
 */
class OperationCapabilities(
    private val store: ServerProfileStore = ServerProfileStore(),
    private val serverId: () -> String? = { ActiveServer.current() },
    private val clock: () -> Long = System::currentTimeMillis,
    managed: Set<String>,
    private val declarations: (ServerProfile, String) -> Boolean =
        { profile, operation -> ServerPolicies.documentsUnsupported(profile, operation) },
) {
    private val managed: Set<String> = managed.mapNotNull(::normalise).toSet()

    /**
     * The same evaluator bound to [server], for an answer that belongs to the server that was asked, whatever
     * server is active when the answer is read.
     */
    fun boundTo(server: String): OperationCapabilities =
        OperationCapabilities(store, { server }, clock, managed, declarations)

    /** The state of [operation] for the server of [serverId]. */
    fun state(operation: String): CapabilityState {
        val key = normalise(operation)?.takeIf { it in managed } ?: return CapabilityState.UNKNOWN
        return try {
            val id = serverId() ?: return CapabilityState.UNKNOWN
            val profile = tidied(id)
            when {
                profile.supportedOperations.containsKey(key) -> CapabilityState.SUPPORTED
                !OperationVersions.isAvailable(key, profile.apiVersion) || declarations(profile, key) -> CapabilityState.NOT_SUPPORTED
                else -> CapabilityState.UNKNOWN
            }
        } catch (_: Exception) {
            CapabilityState.UNKNOWN
        }
    }

    /** True unless [state] is [CapabilityState.NOT_SUPPORTED]: the operation may be sent. */
    fun allows(operation: String): Boolean = state(operation) != CapabilityState.NOT_SUPPORTED

    /** Stores a positive record of [operation] when [evidence] is [AnswerEvidence.Ok]; stores nothing for any other evidence. */
    fun record(operation: String, evidence: AnswerEvidence) {
        if (evidence !is AnswerEvidence.Ok) return
        val key = normalise(operation)?.takeIf { it in managed } ?: return
        try {
            val id = serverId() ?: return
            val now = clock()
            store.update(id) { profile ->
                val tidy = profile.tidy()
                tidy.copy(supportedOperations = tidy.supportedOperations + (key to SupportedOperation(now, tidy.serverVersion)))
            }
        } catch (_: Exception) {
            // Not recorded: the operation is simply decided again on the next answer.
        }
    }

    // The profile of [id] with the legacy and stale records gone; the store is written only when something had to go.
    private fun tidied(id: String): ServerProfile {
        val profile = store.get(id)
        if (profile.tidy() == profile) return profile
        return store.update(id) { it.tidy() }
    }

    private fun ServerProfile.tidy(): ServerProfile = copy(
        unsupportedOperations = unsupportedOperations.filterKeys { normalise(it) !in managed },
        supportedOperations = supportedOperations.filterValues { it.serverVersion == serverVersion },
    )

    private fun normalise(operation: String): String? =
        operation.trim().removeSuffix(".view").takeIf { it.isNotEmpty() }
}
