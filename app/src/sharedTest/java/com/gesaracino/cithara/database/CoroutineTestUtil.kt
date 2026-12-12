package com.gesaracino.cithara.database

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Cancels this scope and waits until its job and every child have completed, so that no coroutine
 * is still inside a Room query when the test closes the database. `scope.cancel()` alone does not
 * wait: a child that is running a query then fails with "connection pool has been closed" while it
 * is cancelling, and on a device that uncaught exception kills the instrumentation process.
 * Fails the test if the scope does not finish within [timeoutMillis].
 */
internal fun CoroutineScope.cancelAndJoinBlocking(timeoutMillis: Long = DEVICE_WAIT_MILLIS) {
    val job = requireNotNull(coroutineContext[Job]) { "the scope has no Job to join" }
    val finished = runBlocking { withTimeoutOrNull(timeoutMillis) { job.cancelAndJoin() } }
    if (finished == null) throw AssertionError("the scope did not finish within $timeoutMillis ms of being cancelled")
}
