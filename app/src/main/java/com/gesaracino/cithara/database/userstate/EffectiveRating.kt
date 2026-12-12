package com.gesaracino.cithara.database.userstate

import androidx.room.ColumnInfo
import androidx.room.DatabaseView

/**
 * The one rule that decides which rating a screen shows: the queued value while it is waiting,
 * the confirmed value when the write was refused or nothing is queued.
 */
@DatabaseView(
    viewName = "effective_rating",
    value = "SELECT u.server_id, u.item_type, u.item_id, " +
        "u.rating AS confirmed_rating, " +
        "CASE WHEN o.state = 'refused' THEN NULL ELSE u.pending_rating END AS pending_rating, " +
        "CASE WHEN o.state = 'refused' OR u.pending_rating IS NULL THEN u.rating ELSE u.pending_rating END AS rating, " +
        "o.state AS outbox_state, o.revision AS outbox_revision " +
        "FROM user_item_state u " +
        "LEFT JOIN outbox_entry o " +
        "ON o.server_id = u.server_id AND o.operation_id = 'rating:' || u.item_type || ':' || u.item_id",
)
data class EffectiveRating(
    @ColumnInfo(name = "server_id") val serverId: String,
    @ColumnInfo(name = "item_type") val itemType: String,
    @ColumnInfo(name = "item_id") val itemId: String,
    @ColumnInfo(name = "confirmed_rating") val confirmedRating: Int?,
    @ColumnInfo(name = "pending_rating") val pendingRating: Int?,
    @ColumnInfo(name = "rating") val rating: Int?,
    @ColumnInfo(name = "outbox_state") val outboxState: String?,
    @ColumnInfo(name = "outbox_revision") val outboxRevision: String?,
)

/** One queued song and the rating to show for it. */
data class QueueRating(val id: String, val rating: Int?)
