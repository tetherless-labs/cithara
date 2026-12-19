package com.gesaracino.cithara.library.radio

import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore

/**
 * The four internet radio operations whose support is decided by [OperationCapabilities], and the one place that
 * builds the evaluator for them. Every radio decision (the list read, a save, a delivery) uses these.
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
        OperationCapabilities(store = store, serverId = { server }, managed = OPERATIONS)

    /** The evaluator for the server that is active when it is asked. */
    @JvmStatic
    @JvmOverloads
    fun forActiveServer(store: ServerProfileStore = ServerProfileStore()): OperationCapabilities =
        OperationCapabilities(store = store, serverId = { ActiveServer.current() }, managed = OPERATIONS)
}
