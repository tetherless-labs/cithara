package com.gesaracino.cithara.ui.queue

/**
 * A message the Up next sheet shows in its own snackbar host while it is open (it covers the
 * screen, so a snackbar of the activity would be hidden; see ActionFeedback.OverlayHost). Each instance is one message:
 * two with the same text are still two, so the same text twice shows again.
 */
class QueueNotice(
    val text: CharSequence,
    val actionLabel: CharSequence? = null,
    val action: (() -> Unit)? = null,
    /** The bar stays as long as an Undo ([ActionFeedback.UNDO_DURATION_MS]) and not the short duration. */
    val long: Boolean = false,
)
