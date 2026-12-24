package com.gesaracino.cithara.ui.components

import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.PlayQueue
import com.gesaracino.cithara.util.Preferences
import java.io.File
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.Shadows.shadowOf

/**
 * FU-83: the "resume the saved queue" button is shown when the saved queue arrives and hidden
 * [VISIBLE_MS] after it was shown (not after the screen was created), the observer leaves the
 * LiveData it observes, and the pending hide goes when the view does.
 */
@RunWith(AndroidJUnit4::class)
class SavedQueueOfferTest {
    @get:Rule
    val instantTasks = InstantTaskExecutorRule()

    private val looper = Looper.getMainLooper()
    private val button = View(ApplicationProvider.getApplicationContext()).apply { visibility = View.GONE }
    private val answer = MutableLiveData<PlayQueue?>()
    private var remote = false
    private val resumed = mutableListOf<Triple<List<Child>, Int, Long>>()

    private class ScreenLifecycle : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    /** The view's lifecycle: resumed unless a test says the activity is still launching. */
    private val screen = ScreenLifecycle().apply { registry.currentState = Lifecycle.State.RESUMED }

    private fun launching() {
        screen.registry.currentState = Lifecycle.State.STARTED
    }

    private fun resumeScreen() {
        screen.registry.currentState = Lifecycle.State.RESUMED
    }

    private fun offer() = SavedQueueOffer(
        button = button,
        lifecycle = screen.lifecycle,
        queue = answer,
        isRemoteActive = { remote },
        onResume = { entries, index, position -> resumed += Triple(entries, index, position) },
        visibleMs = VISIBLE_MS,
        handler = Handler(looper),
    )

    private fun advance(ms: Long) = shadowOf(looper).idleFor(Duration.ofMillis(ms))

    /** No hide is waiting: a button made visible by hand stays visible however long the looper runs. */
    private fun assertNoHideIsPending() {
        button.visibility = View.VISIBLE
        advance(VISIBLE_MS * 3)
        assertEquals("a hide was still pending", View.VISIBLE, button.visibility)
    }

    private fun queue(current: String? = "b", position: Long? = 4_000L) = PlayQueue().apply {
        entries = listOf("a", "b", "c").map { Child(id = it) }
        this.current = current
        this.position = position
    }

    /** A tap on the button shown for the answer, after [meanwhile]; signed in as "user" when it was asked for. */
    private fun tapAfter(meanwhile: () -> Unit) {
        val address = Preferences.getServer()
        val user = Preferences.getUser()
        Mockito.mockStatic(ActiveServer::class.java).use { active ->
            active.`when`<String?> { ActiveServer.current() }.thenReturn("server-1")
            try {
                Preferences.setServer("http://library.invalid")
                Preferences.setUser("user")
                offer().start()
                answer.value = queue()
                meanwhile()
                button.performClick()
            } finally {
                Preferences.setServer(address)
                Preferences.setUser(user)
            }
        }
    }

    @Test
    fun aTapForTheSameAccountResumesTheSavedQueue() {
        tapAfter { }

        assertEquals(1, resumed.size)
        assertEquals(View.GONE, button.visibility)
    }

    @Test
    fun aTapAfterAChangeOfAccountStartsNothingAndTheButtonGoes() {
        tapAfter { Preferences.setUser("another-user") }

        assertEquals(emptyList<Any>(), resumed)
        assertEquals(View.GONE, button.visibility)
    }

    @Test
    fun aLateAnswerStillShowsTheButtonForTheWholeTime() {
        offer().start()
        // The answer comes long after the screen was created (a slow start): nothing is shown, nothing hides.
        advance(20_000)
        assertEquals(View.GONE, button.visibility)

        answer.value = queue()
        assertEquals(View.VISIBLE, button.visibility)

        advance(VISIBLE_MS - 1)
        assertEquals("not hidden before its time", View.VISIBLE, button.visibility)
        advance(1)
        assertEquals(View.GONE, button.visibility)
    }

    @Test
    fun anAnswerBeforeTheScreenIsResumedCountsTheTimeFromTheResume() {
        launching()
        offer().start()

        // The answer comes while the activity is still launching (5 s and more on Android 7).
        answer.value = queue()
        assertEquals(View.VISIBLE, button.visibility)
        advance(30_000)
        assertEquals("nobody could see it yet: it stays", View.VISIBLE, button.visibility)

        resumeScreen()
        advance(VISIBLE_MS - 1)
        assertEquals(View.VISIBLE, button.visibility)
        advance(1)
        assertEquals(View.GONE, button.visibility)
    }

    @Test
    fun anAnswerAfterTheResumeCountsTheTimeFromTheAnswer() {
        launching()
        offer().start()
        resumeScreen()
        advance(20_000)

        answer.value = queue()
        advance(VISIBLE_MS - 1)
        assertEquals(View.VISIBLE, button.visibility)
        advance(1)
        assertEquals(View.GONE, button.visibility)
    }

    @Test
    fun cancelBeforeTheResumePostsNothingAndLaterResumesDoNotTouchTheButton() {
        launching()
        val offer = offer()
        offer.start()
        answer.value = queue()
        assertEquals(View.VISIBLE, button.visibility)

        offer.cancel()
        resumeScreen()
        // A hide made visible by hand would show up as a pending message.
        assertNoHideIsPending()
    }

    @Test
    fun aTapOrLongPressBeforeTheResumeHidesAndNothingRunsAtTheResume() {
        launching()
        offer().start()
        answer.value = queue()
        button.performClick()
        assertEquals(View.GONE, button.visibility)

        resumeScreen()
        assertNoHideIsPending()
        assertEquals(1, resumed.size)
    }

    @Test
    fun anAnswerAlreadyThereShowsTheButtonAtOnce() {
        answer.value = queue()
        offer().start()

        assertEquals(View.VISIBLE, button.visibility)
        advance(VISIBLE_MS)
        assertEquals(View.GONE, button.visibility)
    }

    @Test
    fun theObserverLeavesTheLiveDataItObservedAfterOneAnswer() {
        val offer = offer()
        offer.start()
        assertTrue(answer.hasObservers())

        answer.value = queue()
        assertFalse(answer.hasObservers())

        // A second value is not heard: the button is not shown again after it was hidden.
        advance(VISIBLE_MS)
        answer.value = queue()
        assertEquals(View.GONE, button.visibility)
    }

    @Test
    fun startingTwiceObservesOnce() {
        val offer = offer()
        offer.start()
        offer.start()
        answer.value = queue()
        advance(VISIBLE_MS - 1)

        assertEquals(View.VISIBLE, button.visibility)
        advance(1)
        assertEquals(View.GONE, button.visibility)
    }

    @Test
    fun aTapStartsTheQueueAtTheSavedSongAndPositionAndHidesTheButton() {
        offer().start()
        answer.value = queue(current = "c", position = 12_345L)

        button.performClick()

        assertEquals(1, resumed.size)
        assertEquals(listOf("a", "b", "c"), resumed[0].first.map { it.id })
        assertEquals(2, resumed[0].second)
        assertEquals(12_345L, resumed[0].third)
        assertEquals(View.GONE, button.visibility)
        assertNoHideIsPending()
    }

    @Test
    fun aMissingSavedPositionStartsFromZero() {
        offer().start()
        answer.value = queue(position = null)

        button.performClick()

        assertEquals(0L, resumed.single().third)
    }

    @Test
    fun aLongPressHidesTheButtonAndItsPendingHide() {
        offer().start()
        answer.value = queue()

        assertTrue(button.performLongClick())

        assertEquals(View.GONE, button.visibility)
        assertNoHideIsPending()
        assertTrue(resumed.isEmpty())
    }

    @Test
    fun cancelRemovesTheObserverAndThePendingHide() {
        val offer = offer()
        offer.start()
        answer.value = queue()
        assertEquals(View.VISIBLE, button.visibility)

        offer.cancel()

        assertFalse(answer.hasObservers())
        assertNoHideIsPending()
    }

    @Test
    fun cancelBeforeTheAnswerLeavesNothingBehindAndTheAnswerIsIgnored() {
        val offer = offer()
        offer.start()
        offer.cancel()

        assertFalse(answer.hasObservers())
        answer.value = queue()
        assertEquals(View.GONE, button.visibility)
        assertNoHideIsPending()
    }

    @Test
    fun anAnswerArrivingAfterCancelNeverTouchesTheView() {
        val offer = offer()
        offer.start()
        // The view is destroyed while the request is in flight; the observer is taken off first.
        offer.cancel()
        answer.value = queue()

        assertEquals(View.GONE, button.visibility)
        assertFalse(button.hasOnClickListeners())
    }

    @Test
    fun aLanRemoteSessionOffersNothing() {
        remote = true
        offer().start()
        answer.value = queue()

        assertEquals(View.GONE, button.visibility)
        assertNoHideIsPending()
    }

    @Test
    fun noQueueOrAnEmptyOneOrAMissingCurrentSongShowsNothing() {
        for (value in listOf(
            null,
            PlayQueue(),
            PlayQueue().apply { entries = emptyList() },
            queue(current = "not in the list"),
            queue(current = null),
        )) {
            val view = View(ApplicationProvider.getApplicationContext()).apply { visibility = View.GONE }
            val live = MutableLiveData<PlayQueue?>()
            SavedQueueOffer(view, screen.lifecycle, live, { false }, { _, _, _ -> }, VISIBLE_MS, Handler(looper)).start()
            live.value = value

            assertEquals(View.GONE, view.visibility)
            assertFalse(live.hasObservers())
        }
    }

    @Test
    fun theFragmentMakesOneRequestAndHasNoHandlerOfItsOwn() {
        val root = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
        val source = File(root, "src/main/java/com/gesaracino/cithara/ui/fragment/PlayerBottomSheetFragment.java").readText()
        val start = source.indexOf("private void setHeaderBookmarksButton()")
        assertTrue(start >= 0)
        val method = source.substring(start)

        assertEquals("one play queue request per setup", 1, Regex("""getPlayQueue\(\)""").findAll(source).count())
        assertTrue(method.contains("new SavedQueueOffer("))
        assertTrue("the time counts from the resume of the view", method.contains("getViewLifecycleOwner().getLifecycle()"))
        assertFalse("the hide is the offer's, counted from the answer", source.contains("new Handler("))
        assertFalse(source.contains("LOAD_BUTTON_VISIBLE_MS);"))
        val destroy = source.substring(source.indexOf("public void onDestroyView()"))
        assertTrue(destroy.substringBefore("bind = null").contains("savedQueueOffer.cancel()"))
    }

    private companion object {
        const val VISIBLE_MS = 5_000L
    }
}
