package com.gesaracino.cithara.ui.feedback

import android.os.Handler
import android.os.Looper
import androidx.annotation.StringRes

/**
 * Shows the messages that need the person (a refused rating, a conflicting play queue) so that they are read
 * (OUX-3.09), for one activity. Main thread only.
 *
 * - One message is on screen at a time and each stays for its usual length; the next one comes when it is gone.
 *   A message already on screen or waiting (same key) is not added again.
 * - Connection notices ([status], "Playback saved for sync") do not replace an attention message: they wait and come after the
 *   last one (a notice with the same text waiting is kept once).
 * - A message counts as shown ([Message.onDisplayed], where the key is stored) once it was on screen. If another bar
 *   replaces it before its time ([ActionFeedback.Tracking.onDismissed] with `replaced`), [Message.onNotRead] takes
 *   the mark back and the message comes again after [retryDelayMillis], after the longest bar that replaced it.
 * - When the activity is destroyed ([destroy]) nothing more is shown: messages that were waiting stay unmarked, so
 *   the next activity shows them.
 */
class AttentionMessagePresenter(
    private val surface: Surface,
    private val showStatus: (CharSequence) -> Unit,
    private val retryDelayMillis: Long = ActionFeedback.UNDO_DURATION_MS + 250L,
) {
    /** Where a message goes: false when the activity cannot show it now (it is closing). */
    fun interface Surface {
        fun show(message: Message, tracking: ActionFeedback.Tracking): Boolean
    }

    class Message(
        val key: String,
        val text: CharSequence,
        @StringRes val actionLabel: Int = 0,
        val action: Runnable? = null,
        /** The message was on screen: store its key. */
        val onDisplayed: () -> Unit,
        /** It was replaced before it could be read: take the key back. */
        val onNotRead: () -> Unit,
    )

    private val handler = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Message>()
    private val statuses = LinkedHashMap<String, CharSequence>()
    private var current: Message? = null
    private var retrying: Message? = null
    private var retry: Runnable? = null
    private var destroyed = false

    /** An attention message is on screen or waiting. */
    val busy: Boolean get() = current != null || retrying != null || queue.isNotEmpty()

    fun enqueue(message: Message) {
        if (destroyed) return
        if (current?.key == message.key || retrying?.key == message.key || queue.any { it.key == message.key }) return
        queue.addLast(message)
        pump()
    }

    /** Keeps a connection notice for after the attention messages; false when none is on screen or waiting (show it now). */
    fun status(text: CharSequence): Boolean {
        if (destroyed || !busy) return false
        statuses[text.toString()] = text
        return true
    }

    fun destroy() {
        destroyed = true
        retry?.let(handler::removeCallbacks)
        retry = null
        retrying = null
        current = null
        queue.clear()
        statuses.clear()
    }

    private fun pump() {
        if (destroyed || current != null || retrying != null) return
        val next = queue.removeFirstOrNull()
        if (next == null) {
            val due = statuses.values.toList()
            statuses.clear()
            due.forEach(showStatus)
            return
        }
        current = next
        var onScreen = false
        val tracking = object : ActionFeedback.Tracking {
            override fun onShown() {
                if (destroyed || current !== next || onScreen) return
                onScreen = true
                next.onDisplayed()
            }

            override fun onDismissed(replaced: Boolean) {
                if (destroyed || current !== next) return
                current = null
                if (!replaced) {
                    if (!onScreen) next.onDisplayed()
                    pump()
                    return
                }
                if (onScreen) next.onNotRead()
                retrying = next
                val again = Runnable {
                    retry = null
                    retrying = null
                    queue.addFirst(next)
                    pump()
                }
                retry = again
                handler.postDelayed(again, retryDelayMillis)
            }
        }
        if (!surface.show(next, tracking)) {
            // The activity cannot show a bar: the message stays unmarked, for the next activity.
            current = null
            queue.clear()
            pump()
        }
    }
}
