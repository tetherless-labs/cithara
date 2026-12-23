package com.gesaracino.cithara.database.userstate

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The read guard orders a rating read and a rating confirmation logically, by [RatingConfirmationVersion], not by two
 * wall-clock readings: the stamps passed as `now` below are deliberately in a misleading order.
 */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class RatingReadGuardTest {
    private lateinit var db: com.gesaracino.cithara.database.AppDatabase
    private val dao get() = db.userItemStateDao()

    @Before fun open() { db = TestDatabases.inMemory(InstrumentationRegistry.getInstrumentation().targetContext) }
    @After fun close() { db.close() }

    private fun readStart(server: String) = RatingConfirmationVersion.current(server)

    /** The clock stepped back: the acknowledgement of a newer rating is stamped 150, before the read's 200. */
    @Test fun aClockStepBackDoesNotLetAnOlderAnswerOverwriteAConfirmedRating() = runBlocking {
        val read = readStart("a") // the read starts at 200
        dao.confirm("a", "SONG", "s", 5, now = 150) // acknowledged after it, but stamped earlier
        dao.recordServerRatings("a", "SONG", listOf("s" to 2), read)
        assertEquals(5, dao.get("a", "SONG", "s")!!.rating)
    }

    @Test fun equalStampsDoNotLetAnOlderAnswerOverwriteAConfirmedRating() = runBlocking {
        val read = readStart("a")
        dao.confirm("a", "SONG", "s", 5, now = 200)
        dao.recordServerRatings("a", "SONG", listOf("s" to 2), read)
        assertEquals(5, dao.get("a", "SONG", "s")!!.rating)
    }

    @Test fun withTheClockInOrderTheGuardHolds() = runBlocking {
        val read = readStart("a")
        dao.confirm("a", "SONG", "s", 5, now = 201)
        dao.recordServerRatings("a", "SONG", listOf("s" to 2), read)
        assertEquals(5, dao.get("a", "SONG", "s")!!.rating)
    }

    @Test fun aReadStartedAfterTheConfirmationStillUpdatesTheValueWhateverTheClockSays() = runBlocking {
        dao.confirm("a", "SONG", "s", 5, now = 900) // stamped far in the future of the read
        val read = readStart("a")
        dao.recordServerRatings("a", "SONG", listOf("s" to 2), read)
        assertEquals(2, dao.get("a", "SONG", "s")!!.rating)
    }

    @Test fun aConfirmationBumpsTheVersionOfItsServerOnly() = runBlocking {
        val a = readStart("a")
        val b = readStart("b")
        dao.confirm("a", "SONG", "s", 5, now = 1)
        assertNotEquals(a, readStart("a"))
        assertEquals(b, readStart("b"))
    }

    @Test fun anotherServerOrAccountKeepsItsReadsAndItsRatings() = runBlocking {
        dao.confirm("b", "SONG", "s", 4, now = 1)
        val read = readStart("a")
        dao.confirm("b", "SONG", "s", 1, now = 2) // another server confirms while a's read is in flight
        dao.recordServerRatings("a", "SONG", listOf("s" to 3), read)
        assertEquals("the read of a applies: only b confirmed", 3, dao.get("a", "SONG", "s")!!.rating)
        assertEquals("b keeps its own confirmation", 1, dao.get("b", "SONG", "s")!!.rating)
    }

    @Test fun concurrentRatingChangesKeepTheLatestIntent() = runBlocking {
        val read = readStart("a")
        dao.confirm("a", "SONG", "s", 2, now = 10)
        dao.confirm("a", "SONG", "s", 4, now = 5) // the later change, stamped earlier by a clock step back
        dao.recordServerRatings("a", "SONG", listOf("s" to 1), read)
        assertEquals(4, dao.get("a", "SONG", "s")!!.rating)
    }

    @Test fun aPendingLocalRatingStaysProtectedWhenTheReadIsOlderAndWhenItIsNewer() = runBlocking {
        dao.confirm("a", "SONG", "s", 3, now = 10)
        dao.setPending("a", "SONG", "s", 5)
        dao.recordServerRatings("a", "SONG", listOf("s" to 1), readStart("a"))
        assertEquals(5, dao.get("a", "SONG", "s")!!.pendingRating)
        assertEquals(5, dao.get("a", "SONG", "s")!!.rating)
        assertEquals(1, dao.get("a", "SONG", "s")!!.confirmedRating)
    }

    @Test fun anIgnoredAnswerCreatesNoRow() = runBlocking {
        val read = readStart("a")
        dao.confirm("a", "SONG", "s", 5, now = 1)
        dao.recordServerRatings("a", "SONG", listOf("other" to 4), read)
        assertNull(dao.get("a", "SONG", "other"))
    }

    @Test fun anUnconfirmedCatalogueRefreshStillAppliesEveryRating() = runBlocking {
        dao.recordServerRatings("a", "ALBUM", listOf("x" to 4, "y" to 2), readStart("a"))
        dao.recordServerRatings("a", "ALBUM", listOf("x" to 1, "y" to null), readStart("a"))
        assertEquals(1, dao.get("a", "ALBUM", "x")!!.rating)
        assertNull(dao.get("a", "ALBUM", "y")!!.rating)
    }
}
