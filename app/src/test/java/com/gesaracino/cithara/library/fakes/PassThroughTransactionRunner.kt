package com.gesaracino.cithara.library.fakes

import com.gesaracino.cithara.library.sync.TransactionRunner

/** [TransactionRunner] that just runs the block (no rollback), counting the transactions. */
class PassThroughTransactionRunner : TransactionRunner {
    var runs = 0
        private set

    override suspend fun <R> run(block: suspend () -> R): R {
        runs++
        return block()
    }
}
