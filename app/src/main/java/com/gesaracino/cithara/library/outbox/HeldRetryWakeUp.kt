package com.gesaracino.cithara.library.outbox

/**
 * What one `outbox-held-retry` wake-up does (COR-42). It first asks the server once, through the single-flight
 * background probe ([probe]: true when the server answered, whatever the status). Only then does it request the outbox
 * work and the likes' flush. When the server does not answer nothing else runs: [postpone] moves the backed-off rows on
 * by their next backoff (within the attempt cap) and announces the next wake-up, so a silent server costs one ping per
 * wake-up and the wake-ups end by themselves. A held uncertain play is sent at its hour only when the server answers;
 * otherwise at the next wake-up or trigger.
 */
class HeldRetryWakeUp(
    private val activeServer: suspend () -> String?,
    private val probe: suspend () -> Boolean,
    private val requestOutbox: () -> Unit,
    private val requestLikes: () -> Unit,
    private val postpone: suspend (String) -> Unit,
) {
    suspend fun run() {
        val server = activeServer() ?: return
        if (!probe()) {
            postpone(server)
            return
        }
        requestOutbox()
        requestLikes()
    }
}
