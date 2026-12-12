package com.gesaracino.cithara.ui.section

/** Main-thread, ViewModel-owned cursor over the per-server change counts. */
class ServerChangeGate(serverId: String?, counts: Map<String, Long>) {
    var server = serverId
        private set
    private var seen = serverId?.let { counts[it] } ?: 0L

    /** A newly selected server starts at its current count; old events do not replay. */
    fun changed(serverId: String?, counts: Map<String, Long>): Boolean {
        val current = serverId?.let { counts[it] } ?: 0L
        if (server != serverId) {
            server = serverId
            seen = current
            return false
        }
        if (current <= seen) return false
        seen = current
        return true
    }
}

/** Main-thread coalescer. Selection invalidates all tokens from the previous server. */
class ServerChangeLoadQueue {
    private var server: String? = null
    private var generation = 0L
    private var nextId = 0L
    private val running = mutableSetOf<Long>()
    private var queued = false
    private var activeServer: java.util.function.Supplier<String?>? = null

    fun setActiveServerProvider(provider: java.util.function.Supplier<String?>) {
        activeServer = provider
        select(provider.get())
    }

    private fun followActiveServer() { activeServer?.let { select(it.get()) } }

    class Token internal constructor(internal val generation: Long, internal val id: Long)

    fun select(serverId: String?) {
        if (server == serverId) return
        server = serverId
        generation++
        running.clear()
        queued = false
    }

    fun started(): Token {
        followActiveServer()
        return Token(generation, ++nextId).also { running.add(it.id) }
    }
    fun request(): Boolean {
        followActiveServer()
        if (running.isEmpty()) return true
        queued = true
        return false
    }
    fun finished(token: Token): Boolean {
        followActiveServer()
        if (token.generation != generation || !running.remove(token.id)) return false
        if (running.isNotEmpty() || !queued) return false
        queued = false
        return true
    }
}
