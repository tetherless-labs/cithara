package com.gesaracino.cithara.database.userstate

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * What the user says about one item of one server. Today only the rating: [rating] is the last
 * acknowledged write or the last server answer (`NULL` = none), [pendingRating] is a queued write
 * that the server has not acknowledged yet. [itemType] holds `RatingItemType.name`.
 */
@Entity(tableName = "user_item_state", primaryKeys = ["server_id", "item_type", "item_id"])
data class UserItemStateEntity(
    @ColumnInfo(name = "server_id") val serverId: String,
    @ColumnInfo(name = "item_type") val itemType: String,
    @ColumnInfo(name = "item_id") val itemId: String,
    @ColumnInfo(name = "rating") val rating: Int? = null,
    @ColumnInfo(name = "rating_confirmed_at", defaultValue = "0") val ratingConfirmedAt: Long = 0,
    @ColumnInfo(name = "pending_rating") val pendingRating: Int? = null,
)
