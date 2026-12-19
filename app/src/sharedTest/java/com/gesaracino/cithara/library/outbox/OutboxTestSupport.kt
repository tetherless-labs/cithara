package com.gesaracino.cithara.library.outbox

import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.model.Server
import kotlinx.coroutines.Dispatchers

/** Shared helpers of the claim, send and commit tests. */
internal object OutboxTestSupport {
    fun server(id: String) = Server(id, id, "user", "secret", "https://example.test", 0, false, null)

    val io = object : DispatcherProvider {
        override val main = Dispatchers.IO
        override val default = Dispatchers.IO
        override val io = Dispatchers.IO
    }

    /** Elapsed times are evidence only; the assertions wait on barriers. */
    fun measure(line: String) = println("OUTBOX-MEASURE $line")
}
