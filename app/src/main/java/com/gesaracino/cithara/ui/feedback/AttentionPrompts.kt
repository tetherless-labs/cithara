package com.gesaracino.cithara.ui.feedback

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.asLiveData
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.switchMap
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.queue.QueueConflict
import com.gesaracino.cithara.library.rating.RatingItemType
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.ui.activity.MainActivity
import kotlinx.coroutines.launch

/**
 * The messages the app says wherever the person is, about changes that need them (OUX-3.09), observed from the
 * main activity and shown through [ActionFeedback]:
 *
 * - a rating the server refused: once per refused revision, naming the item ([RatingRefusalPrompt]);
 * - a play queue that conflicts with the server's: once per conflict, with "Review", which opens the queue sheet
 *   ([com.gesaracino.cithara.ui.queue.QueueConflictAnnouncer]).
 *
 * What was already shown is kept in the preferences (see [ShownRefusals]), so a rotation, a new activity or a
 * restart does not repeat a message. Observation is bound to the activity's started state: a refusal that
 * arrives in the background is said when the app is next in front.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
object AttentionPrompts {
    /**
     * Starts both prompts and returns the presenter that shows them: the activity hands it its connection notices
     * ([ActionFeedback.showStatus]) so they do not replace an attention message, and destroys it with the activity.
     */
    @JvmStatic
    fun attach(activity: MainActivity): AttentionMessagePresenter {
        val messages = ViewModelProvider(activity)[RefusalMessagesViewModel::class.java]
        val presenter = AttentionMessagePresenter(
            surface = { message, tracking ->
                ActionFeedback.showTracked(activity, message.text, message.actionLabel, message.action, tracking)
            },
            showStatus = { text -> ActionFeedback.show(activity, text) },
        )
        attachRatings(activity, messages, presenter)
        attachQueueConflicts(activity, messages, presenter)
        return presenter
    }

    private fun attachRatings(activity: MainActivity, messages: RefusalMessagesViewModel, presenter: AttentionMessagePresenter) {
        val prompt = RatingRefusalPrompt(
            activity, messages.durable,
            itemName = { serverId, intent -> itemName(serverId, intent.itemType, intent.itemId) },
            isUnsupportedZero = { serverId, desired -> LibraryGraph.ratingOutbox.isUnsupportedZero(serverId, desired) },
        )
        ActiveServer.serverIdLiveData().switchMap { id ->
            if (id == null) MutableLiveData<List<OutboxEntry>>(emptyList())
            else AppDatabase.getInstance().outboxDao().observeRefusedRatings(id).asLiveData()
        }.observe(activity) { rows ->
            // The keys of the rows still refused are never forgotten for the store's bound, so more than 50 open refusals
            // are announced once each and not again and again.
            messages.durable.setLive("ratings", rows.orEmpty().mapTo(HashSet()) { RatingRefusalPrompt.keyOf(it) })
            if (rows.isNullOrEmpty()) return@observe
            activity.lifecycleScope.launch {
                for (due in prompt.messages(rows)) presenter.enqueue(message(messages.durable, due.key, due.text))
            }
        }
    }

    private fun attachQueueConflicts(activity: MainActivity, messages: RefusalMessagesViewModel, presenter: AttentionMessagePresenter) {
        val server: LiveData<String?> = ActiveServer.serverIdLiveData()
        server.switchMap { id ->
            if (id == null) MutableLiveData<QueueConflict?>(null) else LibraryGraph.queueSnapshotOutbox.observeConflict(id)
        }.observe(activity) { emitted ->
            // "Play queue sync" off: no prompt about a queue that is not being synced.
            val conflict = if (com.gesaracino.cithara.util.Preferences.isSyncronizationEnabled()) emitted else null
            val key = messages.queueConflicts.announcementKey(server.value, conflict) ?: return@observe
            presenter.enqueue(
                message(
                    messages.durable, key, activity.getString(R.string.queue_conflict_prompt),
                    R.string.queue_conflict_review, Runnable { activity.reviewQueueConflict() },
                )
            )
        }
    }

    /** A message whose key is stored once it was on screen, and taken back if another bar replaced it unread. */
    private fun message(
        shown: ShownRefusals, key: String, text: CharSequence, actionLabel: Int = 0, action: Runnable? = null,
    ) = AttentionMessagePresenter.Message(
        key, text, actionLabel, action,
        onDisplayed = { shown.markShown(key) },
        onNotRead = { shown.forget(key) },
    )

    private suspend fun itemName(serverId: String, type: RatingItemType, id: String): String? {
        val db = AppDatabase.getInstance()
        return when (type) {
            RatingItemType.SONG -> db.librarySongDao().getSong(serverId, id)?.title
            RatingItemType.ALBUM -> db.libraryAlbumDao().getAlbum(serverId, id)?.name
            RatingItemType.ARTIST -> db.libraryArtistDao().getArtist(serverId, id)?.name
        }?.takeIf { it.isNotBlank() }
    }
}
