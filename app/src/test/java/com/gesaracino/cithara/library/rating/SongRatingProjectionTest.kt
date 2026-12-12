package com.gesaracino.cithara.library.rating

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** REM-009: the song ratings the rows show follow the active server and drop deliveries that are not current. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class SongRatingProjectionTest {
    @get:Rule val instant = InstantTaskExecutorRule()

    @Test fun serverChangeEmptiesTheMapAndNotCurrentDeliveriesAreDropped() = runBlocking {
        val db = TestDatabases.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            for (id in listOf("a", "b")) db.serverDao().insertNew(Server(id, id, "user", "secret", "https://example.test", 0, false, null))
            val dao = db.userItemStateDao()
            dao.confirm("a", "SONG", "x", 4, 1)
            dao.confirm("b", "SONG", "y", 2, 1)
            val active = MutableStateFlow<String?>("a")
            var current: String? = "a"
            val live = SongRatingProjection.observe(db, ServerChangeCounter(), active) { current }
            val observer = androidx.lifecycle.Observer<Map<String, Int?>> { }
            live.observeForever(observer)
            try {
                waitFor { live.value == mapOf("x" to 4) }
                active.value = "b"
                current = "b"
                waitFor { live.value == mapOf("y" to 2) }
                dao.confirm("b", "SONG", "z", 1, 2)
                waitFor { live.value == mapOf("y" to 2, "z" to 1) }
                // The UI's active server is no longer the one the query was for: the delivery is dropped.
                current = "a"
                dao.confirm("b", "SONG", "w", 5, 3)
                Thread.sleep(300)
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                assertFalse(live.value!!.containsKey("w"))
                active.value = null
                waitFor { live.value == emptyMap<String, Int?>() }
                assertEquals(emptyMap<String, Int?>(), live.value)
            } finally { live.removeObserver(observer) }
        } finally { db.close() }
    }

    private fun withProjection(
        block: (live: androidx.lifecycle.LiveData<Map<String, Int?>>, seen: MutableList<Map<String, Int?>>,
                active: MutableStateFlow<String?>, changes: ServerChangeCounter, setCurrent: (String?) -> Unit) -> Unit,
    ) = runBlocking {
        val db = TestDatabases.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            for (id in listOf("a", "b")) db.serverDao().insertNew(Server(id, id, "user", "secret", "https://example.test", 0, false, null))
            db.userItemStateDao().confirm("a", "SONG", "x", 4, 1)
            db.userItemStateDao().confirm("b", "SONG", "y", 2, 1)
            val active = MutableStateFlow<String?>("a")
            var current: String? = "a"
            val changes = ServerChangeCounter()
            val live = SongRatingProjection.observe(db, changes, active) { current }
            block(live, mutableListOf(), active, changes) { current = it }
        } finally { db.close() }
    }

    @Test fun reactivationForTheSameServerAndEpochNeverShowsAnEmptyMap() = withProjection { live, seen, _, _, _ ->
        val observer = androidx.lifecycle.Observer<Map<String, Int?>> { seen.add(it) }
        live.observeForever(observer)
        waitFor { live.value == mapOf("x" to 4) }
        live.removeObserver(observer)
        live.observeForever(observer)
        try {
            Thread.sleep(300)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            val firstMap = seen.indexOf(mapOf("x" to 4))
            assertTrue(seen.toString(), firstMap >= 0)
            assertTrue(seen.toString(), seen.drop(firstMap).none { it.isEmpty() })
            assertEquals(mapOf("x" to 4), live.value)
        } finally { live.removeObserver(observer) }
    }

    @Test fun serverChangeShowsTheEmptyMapBeforeTheNewServersMap() = withProjection { live, seen, active, _, setCurrent ->
        val observer = androidx.lifecycle.Observer<Map<String, Int?>> { seen.add(it) }
        live.observeForever(observer)
        try {
            waitFor { live.value == mapOf("x" to 4) }
            val before = seen.size
            setCurrent("b")
            active.value = "b"
            waitFor { live.value == mapOf("y" to 2) }
            val after = seen.drop(before)
            assertEquals(after.toString(), listOf(emptyMap<String, Int?>(), mapOf("y" to 2)), after.distinct())
        } finally { live.removeObserver(observer) }
    }

    @Test fun epochChangeForTheSameServerShowsTheEmptyMapFirst() = withProjection { live, seen, _, changes, _ ->
        val observer = androidx.lifecycle.Observer<Map<String, Int?>> { seen.add(it) }
        live.observeForever(observer)
        try {
            waitFor { live.value == mapOf("x" to 4) }
            val before = seen.size
            changes.changed("a")
            waitFor { seen.size > before && live.value == mapOf("x" to 4) }
            val after = seen.drop(before)
            assertEquals(after.toString(), emptyMap<String, Int?>(), after.first())
            assertEquals(mapOf("x" to 4), after.last())
        } finally { live.removeObserver(observer) }
    }

    @Test fun purgeForTheSameServerShowsTheEmptyMapFirstAndAStaleDeliveryIsDropped() = withProjection { live, seen, _, changes, setCurrent ->
        val observer = androidx.lifecycle.Observer<Map<String, Int?>> { seen.add(it) }
        live.observeForever(observer)
        try {
            waitFor { live.value == mapOf("x" to 4) }
            val before = seen.size
            runBlocking { changes.beginPurge("a"); changes.endPurge("a") }
            waitFor { seen.size > before && live.value == mapOf("x" to 4) }
            assertEquals(emptyMap<String, Int?>(), seen.drop(before).first())
            // Stale delivery: the UI's active server is no longer the one the query is for.
            val mark = seen.size
            setCurrent("b")
            changes.changed("a")
            Thread.sleep(300)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            assertTrue(seen.drop(mark).toString(), seen.drop(mark).all { it.isEmpty() })
        } finally { live.removeObserver(observer) }
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5000
        while (!condition()) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            check(System.currentTimeMillis() < deadline) { "condition not reached" }
            Thread.sleep(20)
        }
    }
}
