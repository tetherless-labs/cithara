package com.gesaracino.cithara.viewmodel

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.rating.RatingIntent
import com.gesaracino.cithara.library.rating.RatingItemType
import com.gesaracino.cithara.ui.feedback.RatingRefusalPrompt
import com.gesaracino.cithara.ui.feedback.ShownKeyStore
import com.gesaracino.cithara.ui.feedback.ShownRefusals
import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** A refused rating is said once per revision, naming the item, wherever the person is (OUX-3.09). */
@RunWith(AndroidJUnit4::class)
class RatingRefusalPromptTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    /** What the preferences hold: it outlives the "activities" below, as the real store outlives a recreation. */
    private class MemoryStore : ShownKeyStore {
        var keys: List<String> = emptyList()
        override fun load() = keys
        override fun save(keys: List<String>) { this.keys = keys }
    }

    private val store = MemoryStore()
    private val titles = mapOf("s1" to "So What", "a1" to "Kind of Blue")
    private var zeroUnsupported = false

    /** One activity's prompt: a new one is a recreation or a new activity. */
    private fun activity() = Session()

    private inner class Session {
        val shown = ShownRefusals(store)
        val prompt = RatingRefusalPrompt(
            context, shown,
            itemName = { _, intent -> titles[intent.itemId] },
            isUnsupportedZero = { _, desired -> zeroUnsupported && desired == 0 },
        )

        /** The texts due now, as if each had been on screen (its key marked, as the presenter does). */
        suspend fun messages(rows: List<OutboxEntry>): List<String> {
            val due = prompt.messages(rows)
            due.forEach { shown.markShown(it.key) }
            return due.map { it.text }
        }

        /** The texts due now, with nothing marked: the message did not reach the screen. */
        suspend fun dueOnly(rows: List<OutboxEntry>): List<String> = prompt.messages(rows).map { it.text }
    }

    @Test fun aMessageThatWasNotOnScreenIsDueAgain() = runBlocking {
        val first = activity()
        assertEquals(listOf("Couldn't save the rating of So What: the server refused it."), first.dueOnly(listOf(refused("s1"))))
        // Observed again, or by the next activity: still due, since nothing was marked.
        assertEquals(1, first.dueOnly(listOf(refused("s1"))).size)
        assertEquals(1, activity().dueOnly(listOf(refused("s1"))).size)
        assertEquals(emptyList<String>(), store.keys)
    }

    private fun refused(
        id: String, type: RatingItemType = RatingItemType.SONG, desired: Int = 4, revision: String = "rev-1", server: String = "A",
    ) = OutboxEntry(server, "rating:${type.name}:$id", revision, "rating", "rating:${type.name}:$id",
        Gson().toJson(RatingIntent(type, id, desired)), 1L, 1L, 0, "refused")

    @Test fun aRefusedRatingIsSaidOnceNamingTheItem() = runBlocking {
        val prompt = activity()

        assertEquals(listOf("Couldn't save the rating of So What: the server refused it."), prompt.messages(listOf(refused("s1"))))
        // The same revision, observed again (the list is re-emitted on every change of the table): nothing.
        assertEquals(emptyList<String>(), prompt.messages(listOf(refused("s1"))))
    }

    @Test fun aRecreationOrANewActivityDoesNotSayItAgain() = runBlocking {
        assertEquals(1, activity().messages(listOf(refused("s1"))).size)

        // Rotation: a new activity with the same preferences.
        assertEquals(emptyList<String>(), activity().messages(listOf(refused("s1"))))
        assertEquals(emptyList<String>(), activity().messages(listOf(refused("s1"))))
    }

    @Test fun aNewTapThatIsRefusedAgainIsAnnouncedAgain() = runBlocking {
        val prompt = activity()
        assertEquals(1, prompt.messages(listOf(refused("s1", revision = "rev-1"))).size)

        assertEquals(listOf("Couldn't save the rating of So What: the server refused it."), prompt.messages(listOf(refused("s1", revision = "rev-2"))))
    }

    @Test fun aRetryThatIsRefusedAgainIsAnnouncedAgain() = runBlocking {
        // The list's Retry gives the row a new revision, hence a new key (OutboxStore.retry); the refusal says so again.
        val prompt = activity()
        val firstRefusal = refused("s1", revision = "before-retry")
        assertEquals(1, prompt.messages(listOf(firstRefusal)).size)
        assertEquals(emptyList<String>(), prompt.messages(listOf(firstRefusal)))

        val afterRetry = firstRefusal.copy(revision = "after-retry")
        assertEquals(1, prompt.messages(listOf(afterRetry)).size)
    }

    @Test fun oneMessagePerRevisionAmongSeveralRefusedRatings() = runBlocking {
        val prompt = activity()

        val first = prompt.messages(listOf(refused("s1"), refused("a1", RatingItemType.ALBUM)))
        assertEquals(listOf(
            "Couldn't save the rating of So What: the server refused it.",
            "Couldn't save the rating of Kind of Blue: the server refused it."), first)

        val second = prompt.messages(listOf(refused("s1"), refused("a1", RatingItemType.ALBUM), refused("s2", revision = "rev-9")))
        // An item the phone has no name for gets the sentence without it.
        assertEquals(listOf("Couldn't save the rating: the server refused it."), second)
    }

    @Test fun aZeroRatingTheServerCannotClearNamesTheItemAndTheReasonInOneText() = runBlocking {
        zeroUnsupported = true

        assertEquals(listOf("This server can't clear the rating of Kind of Blue."),
            activity().messages(listOf(refused("a1", RatingItemType.ALBUM, desired = 0))))
        // Without a name for the item the reason still comes in the same text.
        assertEquals(listOf("This server can't clear ratings."),
            activity().messages(listOf(refused("unknown", desired = 0))))
        // Another refusal on the same server is an ordinary one.
        assertEquals(listOf("Couldn't save the rating of So What: the server refused it."),
            activity().messages(listOf(refused("s1", desired = 3))))
    }

    @Test fun openRefusalsAreNeverForgottenForTheBoundSoNoMessageRepeats() {
        val shown = ShownRefusals(store)
        val open = (1..60).map { "A|op|$it" }.toSet()
        shown.setLive("ratings", open)
        for (key in open) shown.markShown(key)

        // All 60 open ones are kept (more than the limit of 50), so none is due again after a restart.
        assertEquals(60, store.keys.size)
        assertEquals(true, open.all { ShownRefusals(store).isShown(it) })

        // Once the rows are gone their keys are the ones forgotten when the bound is exceeded.
        shown.setLive("ratings", emptySet())
        shown.markShown("A|op|61")
        assertEquals(50, store.keys.size)
        assertEquals("A|op|61", store.keys.last())
    }

    @Test fun theSameOperationOnAnotherServerIsAnotherMessage() = runBlocking {
        val prompt = activity()
        assertEquals(1, prompt.messages(listOf(refused("s1", server = "A"))).size)

        assertEquals(1, prompt.messages(listOf(refused("s1", server = "B"))).size)
    }

    @Test fun onlyTheLastFiftyKeysAreKept() {
        val shown = ShownRefusals(store)
        for (i in 1..60) shown.firstTime("A|op|$i")

        assertEquals(50, store.keys.size)
        assertEquals("A|op|11", store.keys.first())
        assertEquals("A|op|60", store.keys.last())
        // The oldest were forgotten; the newest are still remembered after a restart.
        assertEquals(false, ShownRefusals(store).firstTime("A|op|60"))
        assertEquals(true, ShownRefusals(store).firstTime("A|op|1"))
    }
}
