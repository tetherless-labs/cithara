package com.gesaracino.cithara.library.outbox

import android.util.Log
import kotlinx.coroutines.flow.Flow
import kotlin.coroutines.cancellation.CancellationException

/**
 * Puts the changes that were paused for sign-in (state `auth`) back to `pending` and asks for
 * delivery, with no manual sign-in. The rule: rows in `auth` of the active server resume
 *
 * - when its sign-in flag clears (a ping answered `ok`, a successful sync, a successful sign-in),
 *   which is what [signInCleared] reports, and
 * - once at each process start ([resumeAtStart]), because the flag is not kept across processes.
 *
 * Likes and plays have no `auth` state: they stay queued while sign-in is needed. So each clearing
 * of the active server's flag also requests delivery of every kind of queued change
 * ([requestDelivery]), whether or not an outbox row resumed. The start-up resume does not: the
 * runtime already requests every flush when the active server is set at start.
 *
 * If the server still refuses, the delivery pass sets the rows back to `auth` and the flag again.
 * Nothing retries by itself after that: only an authenticated answer clears the flag, so there is
 * no loop. Rows of another server are never touched.
 *
 * @param signInCleared the id of the active server each time its flag goes from set to cleared
 * @param activeServerId the active server now
 * @param resume `OutboxStore.resumeAuthentication` for a server; it requests delivery when a row resumed
 * @param requestDelivery requests delivery of outbox rows, likes and plays; called once per clearing for the active server
 */
class OutboxAuthResume(
    private val signInCleared: Flow<String>,
    private val activeServerId: () -> String?,
    private val resume: suspend (String) -> Unit,
    private val requestDelivery: () -> Unit,
) {
    /** Resumes the active server's paused rows once, then again for every clearing of its flag. Never returns. */
    suspend fun run() {
        resumeAtStart()
        signInCleared.collect { serverId ->
            if (serverId == activeServerId()) {
                resumeSafely(serverId)
                requestDeliverySafely()
            }
        }
    }

    private fun requestDeliverySafely() {
        try {
            requestDelivery()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "delivery request after sign-in failed: ${e.javaClass.simpleName}")
        }
    }

    /** The start-up resume: the active server's rows only. */
    suspend fun resumeAtStart() {
        val serverId = activeServerId() ?: return
        resumeSafely(serverId)
    }

    private suspend fun resumeSafely(serverId: String) {
        try {
            resume(serverId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "resume of paused changes failed: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "OutboxAuthResume"
    }
}
