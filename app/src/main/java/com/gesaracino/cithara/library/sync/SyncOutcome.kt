package com.gesaracino.cithara.library.sync

import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.library.remote.RemoteError

/** Result of one sync run. */
sealed interface SyncOutcome {
    /** The data was synchronised. */
    data object Success : SyncOutcome

    /** Nothing was fetched, for example `"fresh"`, `"cooldown"`, `"no-server"`, `"change-token"` or `"cancelled"`. */
    data class Skipped(val reason: String) : SyncOutcome

    /** The sync failed with a classified [error]. */
    data class Failed(val error: RemoteError) : SyncOutcome {
        /** Why no answer came, when [error] is [RemoteError.Network] and it is known. Not part of equality. */
        var noAnswer: FailureCause? = null
            private set

        constructor(error: RemoteError, noAnswer: FailureCause?) : this(error) {
            this.noAnswer = noAnswer
        }
    }
}
