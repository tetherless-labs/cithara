package com.gesaracino.cithara.ui.fragment

import androidx.annotation.StringRes
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.playlist.PlaylistMetadataOutbox
import com.gesaracino.cithara.library.playlist.PlaylistPendingState

/**
 * The text and the buttons of the card that the playlist page shows when a queued change needs
 * attention. Pure: the page only maps [Text] to views, so every state is testable without hosting
 * the page.
 *
 * When the first queued change waits for sign-in (state `auth`) the card says that, with "Sign in
 * again", and not a conflict text: the server did not refuse the change, it refused the saved
 * password.
 */
object PlaylistChangesCard {
    /** What a button does. */
    enum class Button { NONE, REVIEW_CANDIDATES, USE_SERVER_VERSION, APPLY_MY_EDIT, SIGN_IN_AGAIN, DISCARD_CHANGES }

    /**
     * The card: [title], the [message] under it (null for a creation or deletion that is blocked,
     * which says all it has in the title) and the [primary] and [secondary] buttons.
     * [deleting] tells a creation review that its candidate adoption also deletes.
     */
    data class Text(
        @StringRes val title: Int,
        @StringRes val message: Int?,
        val primary: Button,
        val secondary: Button,
        val deleting: Boolean,
    )

    /** The card for a [state] that needs attention. [review] is true when the first queued change is in review. */
    @JvmStatic
    fun textFor(state: PlaylistPendingState, review: Boolean): Text {
        val conflict = state.conflict
        if (conflict != null && conflict.state == AUTH) {
            return Text(
                R.string.playlist_sign_in_title, R.string.playlist_sign_in_message,
                Button.SIGN_IN_AGAIN, Button.NONE, deleting = !review && state.delete,
            )
        }
        val create = !review && state.create
        val delete = !review && state.delete
        // The server said the playlist no longer exists: nothing can be applied, only discarded.
        if (conflict != null && state.missingOnServer && !create && !delete) {
            return Text(
                R.string.playlist_deleted_on_server_title, R.string.playlist_deleted_on_server_message,
                Button.DISCARD_CHANGES, Button.NONE, deleting = false,
            )
        }
        var message = when {
            create && delete -> R.string.playlist_create_delete_blocked
            delete -> R.string.playlist_delete_attention
            create -> R.string.playlist_create_blocked
            else -> R.string.playlist_conflict_message
        }
        var primary = Button.NONE
        var secondary = Button.NONE
        val canReviewCreate = conflict != null && conflict.kind == PlaylistMetadataOutbox.CREATE && conflict.state == "conflict"
        if (canReviewCreate) {
            primary = Button.REVIEW_CANDIDATES
        } else if (conflict != null && !create && !delete) {
            val unsafeVisibility = conflict.state == "conflict_visibility"
            val unsafeEmpty = conflict.state == "conflict_empty"
            message = when {
                unsafeVisibility -> R.string.playlist_conflict_visibility
                unsafeEmpty -> R.string.playlist_conflict_empty
                else -> R.string.playlist_conflict_message
            }
            primary = Button.USE_SERVER_VERSION
            if (!unsafeVisibility && !unsafeEmpty) secondary = Button.APPLY_MY_EDIT
        }
        val title = when {
            create && delete -> R.string.playlist_create_delete_blocked
            delete -> R.string.playlist_delete_attention
            create -> R.string.playlist_create_blocked
            else -> R.string.playlist_metadata_attention
        }
        return Text(title, if (create || delete) null else message, primary, secondary, delete)
    }

    private const val AUTH = "auth"
}
