package com.gesaracino.cithara.library.radio

import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
import com.gesaracino.cithara.subsonic.capability.ServerOperations
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore

/**
 * The four internet radio operations whose support is decided by [OperationCapabilities]. Every radio decision (the
 * list read, a save, a delivery) uses these; the evaluator is the one of [ServerOperations].
 */
object RadioCapabilities {
    const val LIST = "getInternetRadioStations"
    const val CREATE = "createInternetRadioStation"
    const val UPDATE = "updateInternetRadioStation"
    const val DELETE = "deleteInternetRadioStation"

    @JvmField
    val OPERATIONS: Set<String> = setOf(LIST, CREATE, UPDATE, DELETE)

    /** The evaluator for [server], whatever server is active. */
    @JvmStatic
    @JvmOverloads
    fun forServer(server: String, store: ServerProfileStore = ServerProfileStore()): OperationCapabilities =
        ServerOperations.forServer(server, store)

    /** The evaluator for the server that is active when it is asked. */
    @JvmStatic
    @JvmOverloads
    fun forActiveServer(store: ServerProfileStore = ServerProfileStore()): OperationCapabilities =
        ServerOperations.forActiveServer(store)
}
