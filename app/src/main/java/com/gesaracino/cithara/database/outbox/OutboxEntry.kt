package com.gesaracino.cithara.database.outbox

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

/** Durable delivery intent. Payloads must not contain credentials or request URLs. */
@Entity(tableName = "outbox_entry", primaryKeys = ["server_id", "operation_id"],
    indices = [Index(value = ["server_id", "ordering_key", "created_at"])])
data class OutboxEntry(
    @ColumnInfo(name = "server_id") val serverId: String,
    @ColumnInfo(name = "operation_id") val operationId: String,
    @ColumnInfo(name = "revision") val revision: String,
    @ColumnInfo(name = "kind") val kind: String,
    @ColumnInfo(name = "ordering_key") val orderingKey: String,
    @ColumnInfo(name = "payload") val payload: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "next_attempt_at") val nextAttemptAt: Long,
    @ColumnInfo(name = "attempts") val attempts: Int,
    @ColumnInfo(name = "state") val state: String,
)
