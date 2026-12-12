package com.gesaracino.cithara.ui.feedback

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * Attention messages are read, not overwritten (OUX-3.09, COR-30): one at a time, connection notices after them,
 * and a key counts as shown only once the message was on screen.
 */
@RunWith(AndroidJUnit4::class)
class AttentionMessagePresenterTest {
    private class MemoryStore : ShownKeyStore {
        var keys: List<String> = emptyList()
        override fun load() = keys
        override fun save(keys: List<String>) { this.keys = keys }
    }

    /** A screen that shows one bar at a time and reports to the presenter as the real snackbar does. */
    private class FakeSurface(var canShow: Boolean = true) : AttentionMessagePresenter.Surface {
        val shownTexts = mutableListOf<String>()
        var tracking: ActionFeedback.Tracking? = null

        override fun show(message: AttentionMessagePresenter.Message, tracking: ActionFeedback.Tracking): Boolean {
            if (!canShow) return false
            shownTexts += message.text.toString()
            this.tracking = tracking
            return true
        }

        /** The enter animation ended. */
        fun appear() = tracking!!.onShown()

        /** The bar timed out, was swiped or its action was tapped. */
        fun timeOut() = tracking!!.onDismissed(false)

        /** Another bar took its place. */
        fun replaced() = tracking!!.onDismissed(true)
    }

    private val store = MemoryStore()
    private val surface = FakeSurface()
    private val statuses = mutableListOf<String>()

    /** One activity: a new one is a rotation or a new activity, with the same preferences. */
    private inner class Activity(val surface: FakeSurface = this@AttentionMessagePresenterTest.surface) {
        val shown = ShownRefusals(store)
        val presenter = AttentionMessagePresenter(surface, { statuses += it.toString() }, retryDelayMillis = 5250)

        fun say(key: String, text: String) = presenter.enqueue(
            AttentionMessagePresenter.Message(key, text, onDisplayed = { shown.markShown(key) }, onNotRead = { shown.forget(key) })
        )
    }

    @Test fun aBackOnlineNoticeDoesNotReplaceAnAttentionMessage() {
        val activity = Activity()
        activity.say("A|rating|1", "Couldn't save the rating of Format Sampler")
        surface.appear()

        // "Back online" arrives while the message is on screen: kept, not shown.
        assertTrue(activity.presenter.status("Back online"))
        assertEquals(listOf("Couldn't save the rating of Format Sampler"), surface.shownTexts)
        assertEquals(emptyList<String>(), statuses)

        // After the message: the notice, once.
        surface.timeOut()
        assertEquals(listOf("Back online"), statuses)
        assertFalse(activity.presenter.busy)
    }

    @Test fun aNoticeWithNothingOnScreenIsNotKept() {
        assertFalse(Activity().presenter.status("Back online"))
    }

    @Test fun aNoticeWaitingTwiceIsShownOnce() {
        val activity = Activity()
        activity.say("k1", "one")
        activity.presenter.status("Back online")
        activity.presenter.status("Back online")
        surface.timeOut()

        assertEquals(listOf("Back online"), statuses)
    }

    @Test fun twoRefusedRatingsAreShownInTurnAndTheNoticeComesLast() {
        val activity = Activity()
        activity.say("A|r1|1", "Couldn't save the rating of Kind of Blue")
        activity.say("A|r2|1", "Couldn't save the rating of So What")
        activity.presenter.status("Back online")

        assertEquals(listOf("Couldn't save the rating of Kind of Blue"), surface.shownTexts)
        surface.appear()
        surface.timeOut()
        assertEquals(listOf("Couldn't save the rating of Kind of Blue", "Couldn't save the rating of So What"), surface.shownTexts)
        assertEquals(emptyList<String>(), statuses)
        surface.appear()
        surface.timeOut()
        assertEquals(listOf("Back online"), statuses)
    }

    @Test fun theSameKeyIsNotQueuedTwice() {
        val activity = Activity()
        activity.say("k1", "one")
        activity.say("k1", "one") // observed again while it is on screen
        activity.say("k2", "two")
        activity.say("k2", "two") // observed again while it waits
        surface.timeOut()
        surface.timeOut()

        assertEquals(listOf("one", "two"), surface.shownTexts)
    }

    @Test fun theKeyIsStoredOnlyOnceTheMessageWasOnScreen() {
        val activity = Activity()
        activity.say("k1", "one")
        assertEquals("handed to the screen, not yet on it", emptyList<String>(), store.keys)

        surface.appear()
        assertEquals(listOf("k1"), store.keys)
    }

    @Test fun aMessageThatNeverAppearedIsNotMarkedAndComesAgainInTheNextActivity() {
        val first = Activity()
        first.say("k1", "one")
        first.say("k2", "two")
        // The activity is destroyed before anything appeared.
        first.presenter.destroy()
        surface.appear()
        surface.timeOut()

        assertEquals(emptyList<String>(), store.keys)
        assertFalse(ShownRefusals(store).isShown("k1"))
        assertFalse(ShownRefusals(store).isShown("k2"))
        assertEquals(listOf("one"), surface.shownTexts)
    }

    @Test fun aMessageReplacedByAnotherBarIsNotMarkedAndComesBack() {
        val activity = Activity()
        activity.say("k1", "one")
        surface.appear()
        assertEquals(listOf("k1"), store.keys)

        // An action's own bar takes its place before it could be read.
        surface.replaced()
        assertEquals(emptyList<String>(), store.keys)
        assertTrue("still pending, so notices wait", activity.presenter.busy)
        assertTrue(activity.presenter.status("Back online"))

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5300))
        assertEquals(listOf("one", "one"), surface.shownTexts)
        surface.appear()
        assertEquals(listOf("k1"), store.keys)
        surface.timeOut()
        assertEquals(listOf("Back online"), statuses)
    }

    @Test fun aMessageReplacedBeforeItAppearedComesBackToo() {
        val activity = Activity()
        activity.say("k1", "one")
        surface.replaced()
        assertEquals(emptyList<String>(), store.keys)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5300))
        assertEquals(listOf("one", "one"), surface.shownTexts)
    }

    @Test fun aRotationAfterTheMessageWasShownDoesNotShowItAgain() {
        val first = Activity()
        first.say("k1", "one")
        surface.appear()
        surface.timeOut()
        first.presenter.destroy()

        // A new activity asks again; the key is already stored, so the prompt has nothing due.
        assertTrue(Activity().shown.isShown("k1"))
        assertEquals(listOf("one"), surface.shownTexts)
    }

    @Test fun anActivityThatCannotShowABarLeavesTheMessageUnmarked() {
        val closing = FakeSurface(canShow = false)
        val activity = Activity(closing)
        activity.say("k1", "one")

        assertEquals(emptyList<String>(), closing.shownTexts)
        assertEquals(emptyList<String>(), store.keys)
        assertFalse(activity.presenter.busy)
    }
}
