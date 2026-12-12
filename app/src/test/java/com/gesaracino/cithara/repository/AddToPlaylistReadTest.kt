package com.gesaracino.cithara.repository

import com.gesaracino.cithara.repository.AddToPlaylistRead.Decision
import com.gesaracino.cithara.repository.AddToPlaylistRead.Fetch
import com.gesaracino.cithara.repository.AddToPlaylistRead.Next
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When an add reads the playlist first, and what each way the read can end does next. */
class AddToPlaylistReadTest {
    private fun read(allow: Boolean, id: String, hasBase: Boolean, online: Boolean) =
        AddToPlaylistRead.shouldReadFirst(allow, id, hasBase, online)

    @Test fun readsOnlyWhenDuplicatesAreOffTheIdIsAServerIdThereIsNoCopyAndItIsOnline() {
        for (allow in listOf(false, true)) for (local in listOf(false, true))
            for (hasBase in listOf(false, true)) for (online in listOf(false, true)) {
                val id = if (local) "local-playlist:1" else "pl-1"
                val expected = !allow && !local && !hasBase && online
                assertEquals("allow=$allow local=$local hasBase=$hasBase online=$online", expected, read(allow, id, hasBase, online))
            }
    }

    @Test fun theOneCombinationThatReads() = assertTrue(read(allow = false, id = "pl-1", hasBase = false, online = true))

    @Test fun duplicatesAllowedNeverReads() = assertFalse(read(true, "pl-1", false, true))

    @Test fun aLocalPlaylistNeverReads() = assertFalse(read(false, "local-playlist:abc", false, true))

    @Test fun aPlaylistWithACopyNeverReads() = assertFalse(read(false, "pl-1", true, true))

    @Test fun offlineNeverReads() = assertFalse(read(false, "pl-1", false, false))

    @Test fun aPlaylistAnswerQueuesTheAddForTheOutboxToFilter() = assertEquals(Next.ENQUEUE, Decision().onFetch(Fetch.ANSWER))

    @Test fun noAnswerInTimeQueuesTheAddUnchecked() = assertEquals(Next.ENQUEUE_UNCHECKED, Decision().onTimeout())

    @Test fun aFailedReadQueuesTheAddUnchecked() = assertEquals(Next.ENQUEUE_UNCHECKED, Decision().onFetch(Fetch.FAILURE))

    @Test fun error70QueuesNothing() = assertEquals(Next.MISSING, Decision().onFetch(Fetch.NOT_FOUND))

    @Test fun aLateAnswerAfterTheTimeoutDecidesNothing() {
        val decision = Decision()
        assertEquals(Next.ENQUEUE_UNCHECKED, decision.onTimeout())
        assertNull(decision.onFetch(Fetch.ANSWER))
    }

    @Test fun aLateError70AfterTheTimeoutDecidesNothing() {
        val decision = Decision()
        decision.onTimeout()
        assertNull(decision.onFetch(Fetch.NOT_FOUND))
    }

    @Test fun aTimeoutAfterTheAnswerDecidesNothing() {
        val decision = Decision()
        assertEquals(Next.ENQUEUE, decision.onFetch(Fetch.ANSWER))
        assertNull(decision.onTimeout())
    }

    @Test fun aFailureAfterTheAnswerDecidesNothing() {
        val decision = Decision()
        decision.onFetch(Fetch.ANSWER)
        assertNull(decision.onFetch(Fetch.FAILURE))
    }

    @Test fun theWaitIsFiveSeconds() = assertEquals(5_000L, AddToPlaylistRead.WAIT_MILLIS)
}
