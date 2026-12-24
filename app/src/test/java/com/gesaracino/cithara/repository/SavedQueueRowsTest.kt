package com.gesaracino.cithara.repository

import androidx.media3.common.MediaItem
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** What the saved queue's rows keep through an edit, with songs that are in it more than once. */
@RunWith(AndroidJUnit4::class)
class SavedQueueRowsTest {
    /** Rows of [ids]; the one at [current] was played last, at 500 ms. */
    private fun rows(ids: String, current: Int? = null) = ids.split(" ").mapIndexed { i, id ->
        Queue(id, i, if (i == current) 100 else 0, if (i == current) 500 else 0, null, "s")
    }

    private fun edited(rows: List<Queue>, change: MutableList<Child>.() -> Unit): List<Queue> {
        val shown = rows.toList<Child>()
        return SavedQueueRows.edited(rows, shown, shown.toMutableList().apply(change), 1_000, "s")
    }

    private fun state(rows: List<Queue>) = rows.joinToString(" ") { if (it.lastPlay > 0) "${it.id}*${it.playingChanged}" else it.id }

    @Test
    fun aMovedOccurrenceTakesItsOwnTimesWithIt() {
        assertEquals("A*500 A B", state(edited(rows("A B A", current = 2)) { add(0, removeAt(2)) }))
        assertEquals("A A*500 B", state(edited(rows("A B A", current = 0)) { add(0, removeAt(2)) }))
    }

    @Test
    fun removingOneOccurrenceLeavesTheOthersAndTheCurrentOne() {
        assertEquals("B A*500", state(edited(rows("A B A", current = 2)) { removeAt(0) }))
        assertEquals("A*500 B", state(edited(rows("A B A", current = 0)) { removeAt(2) }))
    }

    @Test
    fun theCurrentEntryRemovedGivesTheNextThatStays_elseTheOneBefore_fromTheStart() {
        assertEquals("A C*0 D", state(edited(rows("A B C D", current = 1)) { removeAt(1) }))
        assertEquals("A D*0", state(edited(rows("A B C D", current = 1)) { subList(1, 3).clear() }))
        assertEquals("A B*0", state(edited(rows("A B C", current = 2)) { removeAt(2) }))
        assertEquals("A C", state(edited(rows("A B C")) { removeAt(1) }))
    }

    @Test
    fun aListThatIsNotTheRowsKeepsTheTimesByTheOrderOfTheOccurrences() {
        val rows = rows("A B A", current = 2)
        val after = listOf(Child("B"), Child("A"), Child("A"), Child("C"))

        assertEquals("B A A*500 C", state(SavedQueueRows.edited(rows, listOf(Child("B")), after, 1_000, "s")))
    }

    @Test
    fun theSongToComeBackToIsTheRowPlayedLast_orTheFirstOne() {
        val played = SavedQueueRows.snapshot(rows("A B A", current = 2))!!
        assertEquals(listOf("A", "B", "A"), played.ids)
        assertEquals("A" to 500L, played.current to played.position)
        val never = SavedQueueRows.snapshot(rows("B A"))!!
        assertEquals("B" to 0L, never.current to never.position)
        assertNull(SavedQueueRows.snapshot(emptyList()))
    }

    @Test
    fun aLongQueueIsCutAroundTheCurrentOccurrence() {
        val ids = MutableList(1500) { "s$it" }.also { it[1400] = it[10] }
        val rows = rows(ids.joinToString(" "), current = 1400)

        assertEquals(ids.subList(500, 1500), SavedQueueRows.snapshot(rows)!!.ids)
    }

    @Test
    fun theRowNamedByThePlayersIndexIsTheOccurrence_elseTheOnePlayedLast() {
        val rows = rows("A B A", current = 2)

        assertEquals(0, SavedQueueRows.occurrence(rows, "A", 0))
        assertEquals(2, SavedQueueRows.occurrence(rows, "A", 1))
        assertEquals(-1, SavedQueueRows.occurrence(rows, "C", 0))
    }

    @Test
    fun theSameOccurrenceIsFoundAmongTheItemsThatCanBePlayed() {
        val rows = rows("B A C A")
        val items = listOf("A", "C", "A").map { MediaItem.Builder().setMediaId(it).build() }

        assertEquals(2, SavedQueueRows.indexOfSaved(items, rows, rows[3]))
        assertEquals(0, SavedQueueRows.indexOfSaved(items, rows, rows[1]))
        assertEquals(-1, SavedQueueRows.indexOfSaved(items, rows, rows[0]))
    }
}
