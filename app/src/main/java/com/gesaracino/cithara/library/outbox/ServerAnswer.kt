package com.gesaracino.cithara.library.outbox

import com.gesaracino.cithara.library.sync.ServerChangeCounter
import java.util.function.Consumer

/**
 * The answer of a screen's write request. A screen that waits for it (the radio editor's Save, a rating control) is
 * always answered: with [result] when the server and its epoch are still the ones the request captured, and with
 * `false` when the active server or the epoch changed, so the screen is released instead of waiting forever.
 */
object ServerAnswer {
    /** Call on the thread the screen listens on. Exactly one call to [done]. */
    @JvmStatic fun deliver(
        changes: ServerChangeCounter, activeServer: () -> String?, server: String, epoch: Long, result: Boolean, done: Consumer<Boolean>,
    ) {
        if (activeServer() != server || !changes.deliverIfCurrent(server, epoch, Runnable { done.accept(result) })) done.accept(false)
    }
}
