package com.gesaracino.cithara.subsonic.models

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.utils.EmptyDateTypeAdapter
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

/**
 * PLAYLIST-003 (F-07, FU-47, Q-04, U-06, SUB-QUEUE-001): `getPlayQueue` is read leniently. A
 * missing `playQueue`, `[]` (Nextcloud Music before any save) and `{}` are "no queue"; a position
 * sent as a string is a number; a normal object reads as before.
 *
 * The adapter is attached to the class, so it works with the app's Gson and with a plain one.
 */
class PlayQueueDeserializerTest {
    private val appGson: Gson = GsonBuilder()
        .registerTypeAdapter(Date::class.java, EmptyDateTypeAdapter())
        .registerTypeAdapter(Bookmarks::class.java, BookmarksDeserializer())
        .setLenient()
        .create()

    private val plainGson = Gson()

    private fun envelope(member: String?) =
        """{"subsonic-response":{"status":"ok","version":"1.16.1"${member?.let { ",\"playQueue\":$it" } ?: ""}}}"""

    private fun playQueue(gson: Gson, member: String?): PlayQueue? =
        gson.fromJson(envelope(member), ApiResponse::class.java).subsonicResponse.playQueue

    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun missingPlayQueue_isNoQueue() {
        assertNull(playQueue(appGson, null))
    }

    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun emptyArray_isNoQueue() {
        assertNull(playQueue(appGson, "[]"))
        assertNull(playQueue(plainGson, "[]"))
    }

    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun emptyObject_isNoQueue() {
        assertNull(playQueue(appGson, "{}"))
        assertNull(playQueue(plainGson, "{}"))
    }

    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun nullAndOtherShapes_areNoQueue() {
        assertNull(playQueue(appGson, "null"))
        assertNull(playQueue(appGson, """[{"id":"1"}]"""))
        assertNull(playQueue(appGson, "\"\""))
    }

    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun positionAsAString_isANumber() {
        val queue = playQueue(appGson, """{"current":"s1","position":"93500","entry":[{"id":"s1","isDir":false,"title":"T"}]}""")!!

        assertEquals(93500L, queue.position)
        assertEquals("s1", queue.current)
        assertEquals(listOf("s1"), queue.entries!!.map { it.id })
    }

    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun positionThatIsNotANumber_isNoPosition() {
        assertNull(playQueue(appGson, """{"current":"s1","position":"soon"}""")!!.position)
        assertNull(playQueue(appGson, """{"current":"s1","position":""}""")!!.position)
        assertNull(playQueue(appGson, """{"current":"s1","position":null}""")!!.position)
    }

    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun positionAsANumberAboveTheIntRangeOrWithADecimal_isKept() {
        assertEquals(5_000_000_000L, playQueue(appGson, """{"current":"s1","position":5000000000}""")!!.position)
        assertEquals(1000L, playQueue(appGson, """{"current":"s1","position":1000.0}""")!!.position)
        assertEquals(1000L, playQueue(appGson, """{"current":"s1","position":"1000.0"}""")!!.position)
    }

    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun aNumericCurrent_isReadAsTheId() {
        assertEquals("1234", playQueue(appGson, """{"current":1234,"position":1}""")!!.current)
    }

    @Test
    @SpecRequirement("SUB-QUEUE-001", "SUB-RESP-005")
    fun normalObject_isReadAsBefore() {
        val queue = playQueue(
            appGson,
            """{"current":"2","position":1000,"username":"user","changed":"2023-03-10T02:19:35.784Z","changedBy":"Cithara",
               "entry":[{"id":"1","isDir":false,"title":"A"},{"id":"2","isDir":false,"title":"B"}]}"""
        )!!

        assertEquals("2", queue.current)
        assertEquals(1000L, queue.position)
        assertEquals("user", queue.username)
        assertEquals("Cithara", queue.changedBy)
        assertEquals(EmptyDateTypeAdapter.parse("2023-03-10T02:19:35.784Z"), queue.changed)
        assertEquals(listOf("1", "2"), queue.entries!!.map { it.id })
        assertEquals("B", queue.entries!![1].title)
    }

    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun singleEntryAsAnObject_isAListOfOne() {
        val queue = playQueue(appGson, """{"current":"1","entry":{"id":"1","isDir":false,"title":"A"}}""")!!

        assertEquals(listOf("1"), queue.entries!!.map { it.id })
    }

    @Test
    @SpecRequirement("SUB-QUEUE-001", "SUB-RESP-003")
    fun emptyDateAndEmptyEntryList_areAnEmptyQueue() {
        val queue = playQueue(appGson, """{"username":"user","changed":"","changedBy":"","entry":[]}""")!!

        assertNotNull(queue.entries)
        assertTrue(queue.entries!!.isEmpty())
        assertNull(queue.changed)
    }

    @Test
    @SpecRequirement("SUB-QUEUE-001", "SUB-RESP-002")
    fun explicitNulls_areNoValue() {
        val queue = playQueue(appGson, """{"current":null,"position":null,"username":null,"changed":null,"changedBy":null,"entry":null}""")!!

        assertNull(queue.current)
        assertNull(queue.position)
        assertNull(queue.username)
        assertNull(queue.changed)
        assertNull(queue.changedBy)
        assertNull(queue.entries)
    }
}
