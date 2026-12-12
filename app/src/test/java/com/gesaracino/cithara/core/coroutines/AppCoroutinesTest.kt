package com.gesaracino.cithara.core.coroutines

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AppCoroutines.applicationScope] is a process-wide singleton on real dispatchers, so these tests
 * wait with a timeout and never cancel it.
 */
class AppCoroutinesTest {

    private val scope = AppCoroutines.applicationScope

    @Test
    fun failingChildDoesNotCancelScope() = runBlocking {
        val child = scope.launch { throw IllegalStateException("expected test failure") }
        withTimeout(TIMEOUT_MS) { child.join() }

        assertTrue(child.isCancelled)
        assertTrue(scope.isActive)
        val scopeJob = scope.coroutineContext[Job]
        assertNotNull(scopeJob)
        assertFalse(scopeJob!!.isCancelled)
    }

    @Test
    fun laterLaunchStillRunsAfterFailure() = runBlocking {
        val failing = scope.launch { throw IllegalStateException("expected test failure") }
        withTimeout(TIMEOUT_MS) { failing.join() }

        val result = CompletableDeferred<Int>()
        scope.launch { result.complete(42) }

        assertEquals(42, withTimeout(TIMEOUT_MS) { result.await() })
    }

    @Test
    fun siblingLaunchedBeforeFailureKeepsRunning() = runBlocking {
        val siblingStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val sibling = scope.launch {
            siblingStarted.complete(Unit)
            release.await()
        }
        withTimeout(TIMEOUT_MS) { siblingStarted.await() }

        val failing = scope.launch { throw IllegalStateException("expected test failure") }
        withTimeout(TIMEOUT_MS) { failing.join() }

        assertTrue(sibling.isActive)
        assertFalse(sibling.isCancelled)

        release.complete(Unit)
        withTimeout(TIMEOUT_MS) { sibling.join() }
        assertTrue(sibling.isCompleted)
        assertFalse(sibling.isCancelled)
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
