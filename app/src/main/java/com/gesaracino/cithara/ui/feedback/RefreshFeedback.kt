package com.gesaracino.cithara.ui.feedback

import androidx.annotation.VisibleForTesting
import com.gesaracino.cithara.library.LibraryRuntime

/** What a pull that the server answered also does. The pull itself says what it has to say (ADR-005). */
object RefreshFeedback {
    /**
     * The server answered the person's pull: what waits for a retry is made due and sent, as after a reconnect (a 502,
     * 503, 504, 429 or redirect never takes the app offline, so no reconnect would send it; COR-34). Tests replace it,
     * since the real one needs the application.
     */
    @Volatile
    @VisibleForTesting
    internal var onServerAnswered: () -> Unit = { LibraryRuntime.deliverNow() }
}
