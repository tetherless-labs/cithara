package com.gesaracino.cithara.database.userstate

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.countRows
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The guarded write of the ratings a server reports (`recordServerRatings`). */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class ServerRatingWriteTest {
    private lateinit var db: com.gesaracino.cithara.database.AppDatabase
    private val dao get() = db.userItemStateDao()

    @Before fun open() { db = TestDatabases.inMemory(InstrumentationRegistry.getInstrumentation().targetContext) }
    @After fun close() { db.close() }

    @Test fun aServerAnswerCreatesTheRowAndSetsTheRating() = runBlocking {
        dao.recordServerRatings("a", "SONG", listOf("s" to 4), requestedAt = 100)
        assertEquals(4, dao.get("a", "SONG", "s")!!.rating)
        assertNull(dao.get("b", "SONG", "s"))
        assertNull(dao.get("a", "ALBUM", "s"))
    }

    @Test fun anAnswerRequestedBeforeAnAcknowledgementDoesNotOverwriteIt() = runBlocking {
        dao.confirm("a", "SONG", "s", 5, now = 200)
        dao.recordServerRatings("a", "SONG", listOf("s" to 2), requestedAt = 100)
        assertEquals(5, dao.get("a", "SONG", "s")!!.rating)
        dao.recordServerRatings("a", "SONG", listOf("s" to null), requestedAt = 100)
        assertEquals(5, dao.get("a", "SONG", "s")!!.rating)
    }

    @Test fun anAnswerRequestedAfterAnAcknowledgementReplacesIt() = runBlocking {
        dao.confirm("a", "SONG", "s", 5, now = 200)
        dao.recordServerRatings("a", "SONG", listOf("s" to 2), requestedAt = 300)
        assertEquals(2, dao.get("a", "SONG", "s")!!.rating)
        dao.confirm("a", "SONG", "t", 5, now = 200)
        dao.recordServerRatings("a", "SONG", listOf("t" to 3), requestedAt = 200) // equal: not older, applies
        assertEquals(3, dao.get("a", "SONG", "t")!!.rating)
    }

    @Test fun aPendingRatingIsNeverTouchedAndStaysShown() = runBlocking {
        dao.confirm("a", "SONG", "s", 3, now = 10)
        dao.setPending("a", "SONG", "s", 5)
        dao.recordServerRatings("a", "SONG", listOf("s" to 1), requestedAt = 500)
        val row = dao.get("a", "SONG", "s")!!
        assertEquals(1, row.confirmedRating)
        assertEquals(5, row.pendingRating)
        assertEquals(5, row.rating)
    }

    @Test fun aNullOrZeroRatingCreatesNoRowButClearsAnExistingOne() = runBlocking {
        dao.recordServerRatings("a", "ALBUM", listOf("x" to null, "y" to 0), requestedAt = 100)
        assertEquals(0, db.countRows("user_item_state", "a"))

        dao.recordServerRatings("a", "ALBUM", listOf("x" to 4, "y" to 2), requestedAt = 100)
        dao.recordServerRatings("a", "ALBUM", listOf("x" to null, "y" to 0), requestedAt = 200)
        assertNull(dao.get("a", "ALBUM", "x")!!.rating)
        assertEquals(0, dao.get("a", "ALBUM", "y")!!.rating)
        assertEquals(2, db.countRows("user_item_state", "a"))
    }
}
