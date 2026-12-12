package com.gesaracino.cithara.library.outbox

/** Foreground/reconnect path permits LAN-only servers; WorkManager remains the durable fallback. */
internal suspend fun runOutboxInProcess(
    activeServer: () -> String?,
    isOffline: () -> Boolean,
    processor: OutboxProcessor,
) {
    val server = activeServer() ?: return
    if (!processor.hasKnownWork(server) || isOffline() || activeServer() != server) return
    processor.run(server)
}
