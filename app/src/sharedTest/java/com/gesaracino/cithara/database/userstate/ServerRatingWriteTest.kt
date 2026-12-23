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

    /** The version a read takes before its request. */
    private fun readStart(server: String) = RatingConfirmationVersion.current(server)

    @Test fun aServerAnswerCreatesTheRowAndSetsTheRating() = runBlocking {
        dao.recordServerRatings("a", "SONG", listOf("s" to 4), readStart("a"))
        assertEquals(4, dao.get("a", "SONG", "s")!!.rating)
        assertNull(dao.get("b", "SONG", "s"))
        assertNull(dao.get("a", "ALBUM", "s"))
    }

    @Test fun anAnswerRequestedBeforeAnAcknowledgementDoesNotOverwriteIt() = runBlocking {
        val read = readStart("a")
        dao.confirm("a", "SONG", "s", 5, now = 200)
        dao.recordServerRatings("a", "SONG", listOf("s" to 2), read)
        assertEquals(5, dao.get("a", "SONG", "s")!!.rating)
        dao.recordServerRatings("a", "SONG", listOf("s" to null), read)
        assertEquals(5, dao.get("a", "SONG", "s")!!.rating)
    }

    @Test fun anAnswerRequestedAfterAnAcknowledgementReplacesIt() = runBlocking {
        dao.confirm("a", "SONG", "s", 5, now = 200)
        dao.recordServerRatings("a", "SONG", listOf("s" to 2), readStart("a"))
        assertEquals(2, dao.get("a", "SONG", "s")!!.rating)
    }

    /** Was "equal: not older, applies": a tie of the two wall-clock stamps no longer decides; the order of the operations does. */
    @Test fun anOlderAnswerDoesNotApplyEvenWhenTheStampsAreEqual() = runBlocking {
        val read = readStart("a") // taken "at 200"
        dao.confirm("a", "SONG", "t", 5, now = 200) // acknowledged "at 200"
        dao.recordServerRatings("a", "SONG", listOf("t" to 3), read)
        assertEquals(5, dao.get("a", "SONG", "t")!!.rating)
    }

    @Test fun aPendingRatingIsNeverTouchedAndStaysShown() = runBlocking {
        dao.confirm("a", "SONG", "s", 3, now = 10)
        dao.setPending("a", "SONG", "s", 5)
        dao.recordServerRatings("a", "SONG", listOf("s" to 1), readStart("a"))
        val row = dao.get("a", "SONG", "s")!!
        assertEquals(1, row.confirmedRating)
        assertEquals(5, row.pendingRating)
        assertEquals(5, row.rating)
    }

    @Test fun aNullOrZeroRatingCreatesNoRowButClearsAnExistingOne() = runBlocking {
        dao.recordServerRatings("a", "ALBUM", listOf("x" to null, "y" to 0), readStart("a"))
        assertEquals(0, db.countRows("user_item_state", "a"))

        dao.recordServerRatings("a", "ALBUM", listOf("x" to 4, "y" to 2), readStart("a"))
        dao.recordServerRatings("a", "ALBUM", listOf("x" to null, "y" to 0), readStart("a"))
        assertNull(dao.get("a", "ALBUM", "x")!!.rating)
        assertEquals(0, dao.get("a", "ALBUM", "y")!!.rating)
        assertEquals(2, db.countRows("user_item_state", "a"))
    }
}
