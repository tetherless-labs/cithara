package com.gesaracino.cithara.ui.feedback

import android.content.Context
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.rating.RatingIntent
import com.google.gson.Gson

/**
 * The message for a rating the server refused, said once per refused revision wherever the person is (OUX-3.09),
 * not only while a screen observes the item. [messages] takes the rows that are refused now and gives the texts
 * not shown before:
 *
 * - a zero rating on a server that cannot clear ratings: "This server can't clear the rating of <title>.";
 * - any other: "Couldn't save the rating of <title>: the server refused it."
 *
 * Each fits the message bar's two lines with a title of about 30 characters (OfflineMessageFitTest).
 *
 * <title> is the song, album or artist (the phone's saved name); without a name the texts say "the rating" alone.
 *
 * The key of a message is `serverId|operationId|revision` in [shown], which keeps it (durable in the app) once the
 * message was on screen, so a rotation, a new activity or a restart does not repeat it, and a new tap on the item
 * (a new revision) that is refused again is announced again.
 */
class RatingRefusalPrompt(
    private val context: Context,
    private val shown: ShownRefusals,
    private val itemName: suspend (serverId: String, intent: RatingIntent) -> String?,
    private val isUnsupportedZero: (serverId: String, desired: Int) -> Boolean,
) {
    private val gson = Gson()

    /** A message due, with the key the presenter marks once it was on screen. */
    class Due(val key: String, val text: String)

    companion object {
        /** The key of a refused row's message; a Retry gives the row a new revision, so a new refusal has a new key. */
        fun keyOf(row: OutboxEntry) = "${row.serverId}|${row.operationId}|${row.revision}"
    }

    /** The messages due now. Nothing is marked here (see [AttentionMessagePresenter]); a message still due is returned again. */
    suspend fun messages(refused: List<OutboxEntry>): List<Due> {
        val texts = mutableListOf<Due>()
        for (row in refused) {
            val key = keyOf(row)
            if (shown.isShown(key)) continue
            val intent = try { gson.fromJson(row.payload, RatingIntent::class.java) } catch (_: RuntimeException) { null }
            val name = intent?.let { itemName(row.serverId, it) }
            val unsupportedZero = intent != null && isUnsupportedZero(row.serverId, intent.desired)
            texts += Due(key, when {
                unsupportedZero && name != null -> context.getString(R.string.rating_clear_unsupported_named, name)
                unsupportedZero -> context.getString(R.string.rating_clear_unsupported)
                name != null -> context.getString(R.string.rating_refused_named, name)
                else -> context.getString(R.string.rating_refused)
            })
        }
        return texts
    }
}
