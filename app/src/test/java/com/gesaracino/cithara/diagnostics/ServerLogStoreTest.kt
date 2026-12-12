package com.gesaracino.cithara.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The server log keeps 7 days and at most 1,000 entries, and merges the same error within a minute. */
class ServerLogStoreTest {
    private val minute = 60_000L
    private val day = 24 * 60 * minute

    private fun event(at: Long, request: String = "getCoverArt", result: String = "No answer: connection timed out", server: String? = "s1", address: String = "remote") =
        ServerEvent(at, server, address, request, result, 20_000)

    @Test
    fun theSameErrorWithinAMinuteOfItsLastRepeatIsOneEntry() {
        val store = ServerLogStore()
        store.add(event(0))
        store.add(event(30_000))
        store.add(event(80_000)) // 50 s after the last repeat, 80 s after the first
        val only = store.snapshot().single()
        assertEquals(3, only.count)
        assertEquals(0, only.firstAt)
        assertEquals(80_000, only.lastAt)
    }

    @Test
    fun aRepeatMoreThanAMinuteLaterIsANewEntry() {
        val store = ServerLogStore()
        store.add(event(0))
        store.add(event(minute + 1))
        assertEquals(listOf(1, 1), store.snapshot().map { it.count })
    }

    @Test
    fun aDifferentRequestResultServerOrAddressIsANewEntry() {
        val store = ServerLogStore()
        store.add(event(0))
        store.add(event(1, request = "getAlbum"))
        store.add(event(2, result = "HTTP 502 Bad Gateway"))
        store.add(event(3, server = "s2"))
        store.add(event(4, address = "local"))
        assertEquals(5, store.size())
    }

    @Test
    fun anErrorMergesIntoItsEntryEvenWithOthersInBetween() {
        // Covers keep failing while other requests fail too: the cover entry keeps counting.
        val store = ServerLogStore()
        store.add(event(0))
        store.add(event(1000, request = "getAlbum"))
        store.add(event(2000))
        assertEquals(listOf("getCoverArt" to 2, "getAlbum" to 1), store.snapshot().map { it.request to it.count })
    }

    @Test
    fun entriesOlderThanSevenDaysGo() {
        val store = ServerLogStore()
        store.add(event(0, request = "old"))
        store.add(event(6 * day, request = "recent"))
        store.trim(7 * day + 1)
        assertEquals(listOf("recent"), store.snapshot().map { it.request })
    }

    @Test
    fun anEntryStaysWhileItsLastRepeatIsRecent() {
        val store = ServerLogStore(mergeWindowMs = 2 * day)
        store.add(event(0))
        store.add(event(day + 1)) // merged: first 0, last day + 1
        store.trim(7 * day + 10)
        assertEquals(1, store.size())
    }

    @Test
    fun aboveOneThousandEntriesTheOldestGo() {
        val store = ServerLogStore()
        for (i in 0 until 1005) store.add(event(i * 2 * minute, request = "r$i"))
        assertEquals(1000, store.size())
        assertEquals("r5", store.snapshot().first().request)
        assertEquals("r1004", store.snapshot().last().request)
    }

    @Test
    fun anEntryGoesToTheFileAndBack() {
        val entry = ServerLogEntry(1, 2, "s1", "local", "getAlbum", "Subsonic error 70: \"Album\" not found", 85, 3)
        assertEquals(entry, ServerLogStore.decode(ServerLogStore.encode(entry)))
        val noServer = entry.copy(serverId = null)
        assertEquals(noServer, ServerLogStore.decode(ServerLogStore.encode(noServer)))
    }

    @Test
    fun aBrokenLineIsSkipped() {
        assertNull(ServerLogStore.decode("{\"first\":1,\"last\""))
        assertNull(ServerLogStore.decode(""))
        assertNull(ServerLogStore.decode("{}"))
    }

    @Test
    fun loadedEntriesAreSortedOldestFirst() {
        val store = ServerLogStore()
        store.replaceAll(listOf(
            ServerLogEntry(20, 20, null, "-", "b", "x", 1, 1),
            ServerLogEntry(10, 10, null, "-", "a", "x", 1, 1),
        ))
        assertEquals(listOf("a", "b"), store.snapshot().map { it.request })
        store.clear()
        assertTrue(store.snapshot().isEmpty())
    }
}
