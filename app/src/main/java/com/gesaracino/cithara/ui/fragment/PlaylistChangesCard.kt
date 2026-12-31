package com.gesaracino.cithara.ui.fragment

import android.content.res.Resources
import androidx.annotation.StringRes
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.playlist.PlaylistMetadataOutbox
import com.gesaracino.cithara.library.playlist.PlaylistPendingState
import com.gesaracino.cithara.library.playlist.PlaylistVisibilityQuestion
import com.gesaracino.cithara.library.playlist.PlaylistVisibilityReason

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
    enum class Button {
        NONE, REVIEW_CANDIDATES, USE_SERVER_VERSION, APPLY_MY_EDIT, SIGN_IN_AGAIN, DISCARD_CHANGES,
        APPLY_AND_MAKE_PRIVATE, APPLY_AND_MAKE_PUBLIC,
    }

    /**
     * The card: [title], the [message] under it (null for a creation or deletion that is blocked,
     * which says all it has in the title) and the [primary] and [secondary] buttons.
     * [deleting] tells a creation review that its candidate adoption also deletes. With a [question] (the edits wait
     * for the user's choice about the visibility, BS-000-740) the message is composed by [message] and the buttons,
     * [tertiary] included, are choices of equal weight.
     */
    data class Text(
        @StringRes val title: Int,
        @StringRes val message: Int?,
        val primary: Button,
        val secondary: Button,
        val deleting: Boolean,
        val tertiary: Button = Button.NONE,
        val question: PlaylistVisibilityQuestion? = null,
    )

    /**
     * The text under the title, or null for none. With a question: what the visibility was, why the edits wait, what
     * follows from a choice and how many changes it covers.
     */
    @JvmStatic
    fun message(resources: Resources, text: Text): CharSequence? {
        val body = text.message?.let(resources::getString) ?: return null
        val question = text.question ?: return body
        return listOf(
            body,
            resources.getString(reason(question.reason)),
            resources.getString(R.string.playlist_visibility_consequences),
            resources.getQuantityString(R.plurals.playlist_visibility_covers, question.changes, question.changes),
        ).joinToString("\n\n")
    }

    @StringRes
    private fun shownState(shown: Boolean?): Int = when (shown) {
        true -> R.string.playlist_visibility_state_public
        false -> R.string.playlist_visibility_state_private
        null -> R.string.playlist_visibility_state_unknown
    }

    @StringRes
    private fun reason(reason: PlaylistVisibilityReason): Int = when (reason) {
        PlaylistVisibilityReason.EVERY_CHANGE -> R.string.playlist_visibility_reason_every_change
        PlaylistVisibilityReason.NOT_GUARANTEED -> R.string.playlist_visibility_reason_not_guaranteed
        PlaylistVisibilityReason.WHOLE_LIST -> R.string.playlist_visibility_reason_whole_list
        PlaylistVisibilityReason.WOULD_PUBLISH -> R.string.playlist_visibility_reason_would_publish
        PlaylistVisibilityReason.WOULD_MAKE_PRIVATE -> R.string.playlist_visibility_reason_would_make_private
    }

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
        val question = conflict?.question?.takeIf { conflict.state == "conflict_visibility" && !create && !delete }
        if (question != null) {
            val choices = listOfNotNull(
                Button.APPLY_AND_MAKE_PRIVATE.takeIf { question.mayMakePrivate },
                Button.APPLY_AND_MAKE_PUBLIC,
                Button.USE_SERVER_VERSION,
            )
            return Text(
                R.string.playlist_metadata_attention, shownState(question.shown), choices[0], choices[1],
                deleting = false, tertiary = choices.getOrElse(2) { Button.NONE }, question = question,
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
