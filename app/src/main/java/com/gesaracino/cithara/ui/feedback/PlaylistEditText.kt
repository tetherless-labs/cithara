package com.gesaracino.cithara.ui.feedback

import androidx.annotation.StringRes
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge
import java.util.function.IntConsumer

/**
 * The text after an edit of a playlist was saved on this phone: what [QueuedActionText] picks, except that online an
 * edit that will probably wait for the user's choice about the visibility says that instead of "done" (BS-000-740).
 */
object PlaylistEditText {
    /**
     * Gives [say] the text, on the main thread: at once when it is not [success] (offline, sign-in, a server problem),
     * else when the phone has answered whether the edit will probably wait. [action], [indices] and [switch] as in
     * [PlaylistMetadataBridge.willProbablyWait]; a rename is "append" with no indices and no switch.
     */
    @JvmStatic
    fun after(
        @StringRes success: Int,
        @StringRes pending: Int,
        playlistId: String?,
        action: String,
        indices: List<Int>,
        switch: Boolean,
        say: IntConsumer,
    ) {
        val text = QueuedActionText.now(success, pending)
        if (text != success || playlistId == null) {
            say.accept(text)
            return
        }
        PlaylistMetadataBridge.willProbablyWait(playlistId, action, indices, switch) { wait ->
            say.accept(if (wait) R.string.playlist_saved_may_ask else text)
        }
    }
}
