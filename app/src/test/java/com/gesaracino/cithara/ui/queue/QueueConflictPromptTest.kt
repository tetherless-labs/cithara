package com.gesaracino.cithara.ui.queue

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.queue.QueueConflict
import com.gesaracino.cithara.library.queue.QueueSnapshotOutbox
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class QueueConflictPromptTest {
    @get:Rule val instant = InstantTaskExecutorRule()
    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test fun aConflictIsNotOfferedWhilePlayQueueSyncIsOff() {
        val owner = Owner().apply { registry.currentState = Lifecycle.State.RESUMED }
        val active = MutableLiveData<String?>("a")
        val rows = MutableLiveData<QueueConflict?>()
        var syncOn = false
        val prompt = QueueConflictPrompt(owner, active, { active.value }, { rows },
            { _, _, action -> action(); true }, { _, _, _, _, _ -> }, { syncOn })
        prompt.start()
        rows.value = QueueConflict("r1", 1, 4, 2)
        assertNull(prompt.conflict.value)
        assertFalse(prompt.reopen())
        syncOn = true
        rows.value = QueueConflict("r2", 1, 4, 2)
        assertEquals("r2", prompt.conflict.value?.revision)
        prompt.cancel()
    }

    @Test fun choiceIsRevisionAndServerScopedAndCannotBeTappedTwice() {
        val owner = Owner().apply { registry.currentState = Lifecycle.State.RESUMED }
        val active = MutableLiveData<String?>("a")
        val rowsA = MutableLiveData<QueueConflict?>()
        val rowsB = MutableLiveData<QueueConflict?>()
        var epoch = 5L
        val choices = mutableListOf<String>()
        val completions = mutableListOf<(Boolean) -> Unit>()
        val prompt = QueueConflictPrompt(owner, active, { active.value }, { if (it == "a") rowsA else rowsB },
            { server, captured, action -> if (server == active.value && captured == epoch) { action(); true } else false },
            { server, captured, revision, keep, done -> choices += "$server:$captured:$revision:$keep"; completions += done })
        prompt.start()
        assertTrue(prompt.reopen()) // initial durable answer has not arrived
        val first = QueueConflict("r1", epoch, 4, 2)
        rowsA.value = first
        assertTrue(prompt.reopen())
        prompt.choose(first, true)
        prompt.choose(first, false)
        assertEquals(listOf("a:5:r1:true"), choices)
        assertTrue(prompt.reopen()) // stay gated until the durable answer changes
        completions.single()(false)
        prompt.choose(first, false)
        assertEquals(2, choices.size)
        val second = QueueConflict("r2", epoch, 5, 2)
        rowsA.value = second
        prompt.choose(first, false)
        prompt.choose(second, false)
        assertEquals(listOf("a:5:r1:true", "a:5:r1:false", "a:5:r2:false"), choices)
        active.value = "b"
        prompt.choose(second, true)
        assertNull(prompt.conflict.value)
        assertTrue(prompt.reopen())
        rowsB.value = null
        assertFalse(prompt.reopen())
        epoch = 6
        rowsB.value = QueueConflict("stale", 5, 3, 2)
        assertNull(prompt.conflict.value)
        assertEquals(3, choices.size)
        prompt.cancel()
    }

    // The message about a conflict, said wherever the person is (OUX-3.09): one per conflict.
    private class MemoryStore : com.gesaracino.cithara.ui.feedback.ShownKeyStore {
        var keys: List<String> = emptyList()
        override fun load() = keys
        override fun save(keys: List<String>) { this.keys = keys }
    }

    private val store = MemoryStore()

    /** One activity's announcer; a new one is a recreation or a restart, with the same preferences. */
    private fun activity() = Session()

    private inner class Session {
        val shown = com.gesaracino.cithara.ui.feedback.ShownRefusals(store)
        val announcer = QueueConflictAnnouncer(shown)

        /** True when a message is due; it is marked as the presenter does once it was on screen. */
        fun shouldAnnounce(serverId: String?, conflict: QueueConflict?): Boolean {
            val key = announcer.announcementKey(serverId, conflict) ?: return false
            shown.markShown(key)
            return true
        }
    }

    @Test fun aMessageThatWasNotOnScreenIsAskedForAgainByTheNextActivity() {
        val first = activity()
        // Due, but never marked (the activity was destroyed before it appeared).
        assertNotNull(first.announcer.announcementKey("a", QueueConflict("r1", 5, 4, 2)))

        // A rotation: the announcer outlives the activity (it is held by the ViewModel), the next one asks again.
        // It is the same key, so a message still waiting in a presenter is not added twice.
        val again = first.announcer.announcementKey("a", QueueConflict("r1", 5, 4, 2))
        assertEquals("a|${QueueSnapshotOutbox.OPERATION}|r1", again)
        // A snapshot while the conflict is open and the message was never shown: still the key of the first revision.
        assertEquals(again, first.announcer.announcementKey("a", QueueConflict("r2", 5, 4, 3)))
    }

    @Test fun onceShownTheMessageIsNotAskedForAgainByARotation() {
        val first = activity()
        assertTrue(first.shouldAnnounce("a", QueueConflict("r1", 5, 4, 2)))

        // The same announcer (ViewModel) in the new activity.
        assertNull(first.announcer.announcementKey("a", QueueConflict("r1", 5, 4, 2)))
        assertNull(first.announcer.announcementKey("a", QueueConflict("r2", 5, 4, 3)))
    }

    @Test fun aMessageTakenBackBecauseAnotherBarReplacedItIsDueAgain() {
        val first = activity()
        assertTrue(first.shouldAnnounce("a", QueueConflict("r1", 5, 4, 2)))

        first.shown.forget("a|${QueueSnapshotOutbox.OPERATION}|r1")

        assertNotNull(first.announcer.announcementKey("a", QueueConflict("r2", 5, 4, 3)))
    }

    @Test fun aRestartWithTheConflictStillOpenAnnouncesItOnceMore() {
        assertTrue(activity().shouldAnnounce("a", QueueConflict("r1", 5, 4, 2)))

        // A new process: new announcer, the conflict's revision moved on with the snapshots; announced once, not again.
        val restarted = activity()
        assertTrue(restarted.shouldAnnounce("a", QueueConflict("r4", 5, 4, 5)))
        assertFalse(restarted.shouldAnnounce("a", QueueConflict("r5", 5, 4, 6)))
    }

    @Test fun aConflictIsAnnouncedOnceHoweverOftenItIsObservedAndWhateverItsRevision() {
        val announcer = activity()
        assertFalse(announcer.shouldAnnounce("a", null))

        assertTrue(announcer.shouldAnnounce("a", QueueConflict("r1", 5, 4, 2)))
        // The same conflict again (observed again, or a new snapshot while it is open): nothing.
        assertFalse(announcer.shouldAnnounce("a", QueueConflict("r1", 5, 4, 2)))
        assertFalse(announcer.shouldAnnounce("a", QueueConflict("r2", 5, 4, 3)))
    }

    @Test fun aConflictThatWasResolvedAndComesBackIsANewOne() {
        val announcer = activity()
        assertTrue(announcer.shouldAnnounce("a", QueueConflict("r1", 5, 4, 2)))

        assertFalse(announcer.shouldAnnounce("a", null))
        assertTrue(announcer.shouldAnnounce("a", QueueConflict("r3", 5, 6, 2)))
    }

    @Test fun aRecreationDoesNotAnnounceTheSameConflictAgain() {
        assertTrue(activity().shouldAnnounce("a", QueueConflict("r1", 5, 4, 2)))

        // A rotation or a restart: a new announcer, the same preferences, the same revision.
        assertFalse(activity().shouldAnnounce("a", QueueConflict("r1", 5, 4, 2)))
    }

    @Test fun eachServerHasItsOwnConflict() {
        val announcer = activity()
        assertTrue(announcer.shouldAnnounce("a", QueueConflict("r1", 5, 4, 2)))

        assertTrue(announcer.shouldAnnounce("b", QueueConflict("r1", 7, 3, 1)))
        assertFalse(announcer.shouldAnnounce("b", QueueConflict("r1", 7, 3, 1)))
    }

    @Test fun noServerOrNoConflictAnnouncesNothing() {
        val announcer = activity()

        assertFalse(announcer.shouldAnnounce(null, QueueConflict("r1", 5, 4, 2)))
        assertFalse(announcer.shouldAnnounce("a", null))
    }
}
