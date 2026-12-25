package com.gesaracino.cithara.library.outbox

import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.bookmark.BookmarkDeletionOutbox
import com.gesaracino.cithara.library.bookmark.BookmarkPositionOutbox
import com.gesaracino.cithara.library.playlist.PlaylistMetadataOutbox
import com.gesaracino.cithara.library.plays.PlayReportOutbox
import com.gesaracino.cithara.library.podcast.PodcastOutbox
import com.gesaracino.cithara.library.queue.QueueSnapshotOutbox
import com.gesaracino.cithara.library.radio.RadioOutbox
import com.gesaracino.cithara.library.rating.RatingOutbox
import com.gesaracino.cithara.library.shares.ShareRevocation

/** What a person can do with a change that waits: send it again, or drop it. Each goes to the outbox that owns the change. */
interface PendingChangeActions {
    /** Hands a stuck change back for sending. False when it is not offered ([PendingChange.canRetry]), is gone or was replaced. */
    suspend fun retry(change: PendingChange): Boolean

    /** Drops the change and reverts what it showed. False when it was gone, replaced, or is being sent right now. */
    suspend fun discard(change: PendingChange): Boolean
}

/** The actions of the running app: the owning outboxes of [LibraryGraph], each inside the epoch fence of the change's server. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
object LibraryPendingChangeActions : PendingChangeActions {
    override suspend fun retry(change: PendingChange): Boolean {
        if (!change.canRetry) return false
        (change.source as? PendingChangeSource.Like)?.let {
            return LibraryGraph.favoriteIntentWriter.retry(change.serverId, LibraryGraph.serverChangeCounter.current(change.serverId), it.itemKey)
        }
        val entry = (change.source as? PendingChangeSource.Outbox)?.entry ?: return false
        val epoch = LibraryGraph.serverChangeCounter.current(entry.serverId)
        return when (entry.kind) {
            PlaylistMetadataOutbox.KIND, PlaylistMetadataOutbox.DELETE -> LibraryGraph.playlistMetadataOutbox.retry(entry, epoch)
            ShareRevocation.EDIT_KIND -> LibraryGraph.shareMetadataOutbox.retry(entry, epoch)
            else -> LibraryGraph.outboxStore.retry(entry.serverId, entry.operationId, entry.revision, System.currentTimeMillis())
        }
    }

    override suspend fun discard(change: PendingChange): Boolean {
        val epoch = LibraryGraph.serverChangeCounter.current(change.serverId)
        return when (val source = change.source) {
            is PendingChangeSource.Like -> LibraryGraph.favoriteIntentWriter.discard(change.serverId, epoch, source.itemKey)
            is PendingChangeSource.LegacyPlay -> LibraryGraph.playReportOutbox.discardLegacy(change.serverId, epoch, source.id)
            is PendingChangeSource.Outbox -> {
                val entry = source.entry
                when (entry.kind) {
                    RatingOutbox.KIND -> LibraryGraph.ratingOutbox.discard(entry, epoch)
                    BookmarkPositionOutbox.KIND -> LibraryGraph.bookmarkPosition.discard(entry, epoch)
                    BookmarkDeletionOutbox.KIND -> LibraryGraph.bookmarkDeletion.discard(entry, epoch)
                    PlayReportOutbox.KIND -> LibraryGraph.playReportOutbox.discard(entry, epoch)
                    QueueSnapshotOutbox.KIND -> LibraryGraph.queueSnapshotOutbox.discard(entry, epoch)
                    RadioOutbox.KIND -> LibraryGraph.radioOutbox.discard(entry, epoch)
                    ShareRevocation.KIND -> LibraryGraph.shareRevocation.discard(entry, epoch)
                    ShareRevocation.EDIT_KIND -> LibraryGraph.shareMetadataOutbox.discard(entry, epoch)
                    PodcastOutbox.KIND -> LibraryGraph.podcastOutbox.discard(entry, epoch)
                    PlaylistMetadataOutbox.CREATE, PlaylistMetadataOutbox.DELETE, PlaylistMetadataOutbox.KIND,
                    PlaylistMetadataOutbox.TRACKS, PlaylistMetadataOutbox.TRACKS_BLOCKED ->
                        LibraryGraph.playlistMetadataOutbox.discard(entry, epoch)
                    else -> false
                }
            }
        }
    }
}
