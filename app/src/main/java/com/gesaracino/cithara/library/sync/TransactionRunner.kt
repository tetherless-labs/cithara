package com.gesaracino.cithara.library.sync

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.room.withTransaction
import com.gesaracino.cithara.database.AppDatabase

/**
 * Runs a block of DAO calls atomically. It is an interface so JVM tests can replace the Room
 * transaction with a pass-through.
 */
interface TransactionRunner {
    /** Runs [block] in one transaction. An exception thrown by [block] rolls everything back and is rethrown. */
    suspend fun <R> run(block: suspend () -> R): R
}

/** [TransactionRunner] backed by `AppDatabase.withTransaction`. */
@OptIn(markerClass = [UnstableApi::class])
class RoomTransactionRunner(private val db: AppDatabase) : TransactionRunner {
    override suspend fun <R> run(block: suspend () -> R): R = db.withTransaction { block() }
}
