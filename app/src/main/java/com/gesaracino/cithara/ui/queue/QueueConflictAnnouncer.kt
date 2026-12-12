package com.gesaracino.cithara.ui.queue

import com.gesaracino.cithara.library.queue.QueueConflict
import com.gesaracino.cithara.library.queue.QueueSnapshotOutbox
import com.gesaracino.cithara.ui.feedback.ShownRefusals

/**
 * Decides when the app says that the saved play queue conflicts with the server's: once per conflict, wherever
 * the person is (OUX-3.09). Pure; the activity shows the message and its "Review" action.
 *
 * While the queue stays in conflict every new snapshot is a new revision of the same row, so one conflict is
 * announced once: a conflict that is still open is not announced again, however the revision changes, and one that
 * was resolved and appears again is a new conflict. Its key (`serverId|operationId|revision`) is kept in [shown]
 * (durable in the app), so a new activity does not repeat a message already shown. After a restart of the process
 * the conflict is announced once more if it is still open (its revision has moved on with the snapshots).
 */
class QueueConflictAnnouncer(private val shown: ShownRefusals) {
    private var openFor: String? = null
    private var announced: String? = null

    /**
     * [conflict] is the queue conflict of [serverId] right now (null when there is none). The key of the message to
     * show for it now, or null when there is none. The key is not marked here: the presenter marks it once the
     * message was on screen. While the conflict stays open the same key (the one of the revision it was first seen
     * at) is returned for as long as it was not displayed, so a message that never reached the screen is not lost
     * when the activity is recreated (the presenter does not add a key already waiting twice); once displayed, the
     * conflict is not announced again in this process. A new process announces a conflict still open once more, at
     * its then current revision: a restart may repeat the message once, never more.
     */
    @Synchronized
    fun announcementKey(serverId: String?, conflict: QueueConflict?): String? {
        if (serverId == null || conflict == null) {
            openFor = null
            announced = null
            shown.setLive(LIVE_OWNER, emptySet())
            return null
        }
        if (openFor != serverId) {
            openFor = serverId
            announced = "$serverId|${QueueSnapshotOutbox.OPERATION}|${conflict.revision}"
        }
        val key = announced ?: return null
        shown.setLive(LIVE_OWNER, setOf(key))
        return key.takeUnless { shown.isShown(it) }
    }

    private companion object {
        const val LIVE_OWNER = "queue-conflict"
    }
}
