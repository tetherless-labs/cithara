package com.gesaracino.cithara.viewmodel

import com.gesaracino.cithara.repository.NoListReason
import com.gesaracino.cithara.repository.ListAnswer
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.remote.RemoteError
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.core.network.FailureCause
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import java.util.function.Consumer

/**
 * The rules of one pull to refresh (ADR-005): what the spinner, the message bar and an empty page say, and which parts are
 * asked, with the parts ended by the test and the main looper's clock as the only time.
 */
@RunWith(AndroidJUnit4::class)
class PullControllerTest {
    private var network = true
    private var account = "a"
    private var folder = 0
    private var answered = 0
    private var reconnects = 0L

    private val starts = mutableMapOf("one" to mutableListOf<Consumer<PullEnd>>(), "two" to mutableListOf<Consumer<PullEnd>>())

    private val pull = PullController(
        listOf("one", "two").map { name -> PullPart(name, { starts.getValue(name).add(it) }) },
        PullEnvironment(
            Handler(Looper.getMainLooper()),
            { SystemClock.uptimeMillis() },
            { network },
            { account },
            { answered++ },
            { reconnects },
        ),
        { folder },
    )

    private val now: PullState get() = pull.state.value!!

    private fun sent(part: String) = starts.getValue(part).size

    private fun end(part: String, end: PullEnd) = starts.getValue(part).last().accept(end)

    private fun endBoth(first: PullEnd, second: PullEnd = first) {
        end("one", first)
        end("two", second)
    }

    private fun after(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    private fun noAnswer(cause: FailureCause) = PullEnd.NoAnswer(cause)

    // Times after pull(), which the gesture calls when it has settled, 200 ms after the finger left.
    /** The spinner starts to hide, so that it is gone three seconds after the finger left. */
    private val spinnerHides = 2_500L
    /** Three seconds after the finger left: the earliest moment at which a server is called slow. */
    private val slowIsSaid = 2_800L

    // A tap on a button is reported at once: both moments count from it.
    private val spinnerHidesAfterATap = 2_700L
    private val slowIsSaidAfterATap = 3_000L

    /** Waits until [millis] after the finger left of a pull that was just made. */
    private fun untilAfterRelease(millis: Long) = after(millis - 200)

    /** Every message the state asked for from now on: empty means that none was asked, not even for a moment. */
    private fun messagesFromNowOn(): List<PullMessage> {
        val asked = mutableListOf<PullMessage>()
        pull.state.observeForever { state -> state.message?.let(asked::add) }
        return asked
    }

    @Test
    fun noMessageWhilePartsRunAlsoAfterThreeSecondsOnlyThePullIsCalledSlowThen() {
        val asked = messagesFromNowOn()
        pull.pull()
        end("one", noAnswer(FailureCause.CONNECT_REFUSED))

        after(spinnerHides - 1)
        assertTrue(now.spinner)
        after(1)
        assertFalse(now.spinner)
        assertFalse("not before three seconds", now.slow)
        after(slowIsSaid - spinnerHides - 1)
        assertFalse(now.slow)
        after(1)
        assertTrue(now.slow)
        assertTrue(now.running)
        after(7_200) // ten seconds

        assertEquals(emptyList<PullMessage>(), asked)
        assertNull(now.problem)
    }

    @Test
    fun aLateSuccessSaysNothing() {
        pull.pull()
        after(3_000)

        endBoth(PullEnd.Success)

        assertFalse(now.slow)
        assertNull(now.message)
        assertNull(now.problem)
        assertEquals(1, answered)
    }

    @Test
    fun aLateFailureIsSaidOnceWithTryAgain() {
        pull.pull()
        after(3_000)

        endBoth(noAnswer(FailureCause.MID_EXCHANGE))

        assertEquals(PullMessage.NO_ANSWER, now.message)
        assertTrue(now.message!!.offersRetry)
        assertEquals(PullMessage.NO_ANSWER, now.problem)
        assertFalse(now.slow)
    }

    @Test
    fun aMessageThatWasSeenIsGoneAndANewPullOrASuccessTakesOneAway() {
        pull.pull()
        endBoth(noAnswer(FailureCause.CONNECT_REFUSED))
        pull.messageShown()
        assertNull(now.message)
        assertEquals("the empty page still says it", PullMessage.UNREACHABLE, now.problem)

        pull.pull()
        assertNull(now.problem)
        endBoth(noAnswer(FailureCause.CONNECT_REFUSED))
        pull.pull()
        assertNull("a new pull takes the message away", now.message)
        endBoth(PullEnd.Success)
        assertNull(now.message)
    }

    @Test
    fun aServerThatRefusesAtOnceIsSaidAtOnce() {
        pull.pull()

        endBoth(noAnswer(FailureCause.CONNECT_REFUSED))

        assertFalse(now.spinner)
        assertEquals(PullMessage.UNREACHABLE, now.message)
        assertEquals(0, answered)
    }

    private fun messageFor(first: PullEnd, second: PullEnd = first): PullMessage? {
        pull.pull()
        endBoth(first, second)
        return now.message
    }

    @Test
    fun aServerThatDidNotAnswerIsNeverCalledOffline() {
        assertEquals(PullMessage.NO_ANSWER, messageFor(noAnswer(FailureCause.MID_EXCHANGE)))
        assertEquals(PullMessage.NO_ANSWER, messageFor(noAnswer(FailureCause.OTHER), noAnswer(FailureCause.CANCELLED)))
        // Only the cache answered, with a network: no answer of the server either.
        assertEquals(PullMessage.NO_ANSWER, messageFor(PullEnd.NoNetwork))
        // A connect that failed on one part says more than a stalled other one.
        assertEquals(PullMessage.UNREACHABLE, messageFor(noAnswer(FailureCause.MID_EXCHANGE), noAnswer(FailureCause.CONNECT_TIMEOUT)))
    }

    @Test
    fun aCertificateAndAHostNameThatIsNotFoundAreNamed() {
        assertEquals(PullMessage.CERTIFICATE, messageFor(noAnswer(FailureCause.TLS)))
        assertEquals(PullMessage.HOST_NOT_FOUND, messageFor(noAnswer(FailureCause.HOST_NOT_FOUND)))
    }

    @Test
    fun aNetworkThatWentAwayMeanwhileIsNoConnection() {
        pull.pull()
        network = false

        endBoth(noAnswer(FailureCause.MID_EXCHANGE))

        assertEquals(PullMessage.NO_CONNECTION, now.message)
    }

    @Test
    fun withoutADeviceNetworkNothingIsStartedAndItIsSaidAtOnce() {
        network = false

        pull.pull()

        assertEquals(0, sent("one") + sent("two"))
        assertFalse(now.spinner)
        assertFalse(now.running)
        assertEquals(PullMessage.NO_CONNECTION, now.message)

        network = true
        pull.retry()
        assertEquals(1, sent("one"))
        assertEquals(1, sent("two"))
        assertNull(now.message)
        assertTrue(now.spinner)
    }

    @Test
    fun anAnsweredPullThatIsNotWholeSaysSo() {
        assertEquals(PullMessage.PARTLY, messageFor(PullEnd.Success, noAnswer(FailureCause.MID_EXCHANGE)))
        assertEquals(PullMessage.PARTLY, messageFor(PullEnd.Success, PullEnd.Error))
        assertEquals(PullMessage.FAILED, messageFor(PullEnd.Error))
        assertEquals(PullMessage.FAILED, messageFor(PullEnd.NoList, noAnswer(FailureCause.CONNECT_REFUSED)))
        assertEquals("also when a part only got no list", PullMessage.PARTLY, messageFor(PullEnd.Success, PullEnd.NoList))
        assertEquals(PullMessage.PARTLY, now.problem)
        assertEquals(PullMessage.FAILED, messageFor(PullEnd.NoList, PullEnd.NoList))
        assertEquals(PullMessage.LIBRARY_BUSY, messageFor(PullEnd.Success, PullEnd.Incomplete))
        assertFalse("trying again does not help", now.message!!.offersRetry)
        assertEquals("every other message offers it", PullMessage.entries - PullMessage.LIBRARY_BUSY,
            PullMessage.entries.filter { it.offersRetry })
    }

    @Test
    fun aLibraryThatIsBeingScannedIsNeverASuccess() {
        pull.pull()
        after(3_000)

        endBoth(PullEnd.Incomplete)

        assertEquals(PullMessage.LIBRARY_BUSY, now.message)
        assertEquals(PullMessage.LIBRARY_BUSY, now.problem)
        assertEquals("the server answered", 1, answered)
    }

    @Test
    fun aSecondPullJoinsGivesTheSpinnerItsTimeAgainAndSendsNothing() {
        pull.pull()
        after(2_000)

        pull.pull()

        assertEquals(1, sent("one"))
        assertEquals(1, sent("two"))
        after(spinnerHides - 1)
        assertTrue(now.spinner)
        assertFalse(now.slow)
        after(1)
        assertFalse(now.spinner)
        assertFalse(now.slow)
        after(slowIsSaid - spinnerHides - 1)
        assertFalse(now.slow)
        after(1)
        assertTrue(now.slow)
    }

    // ---- between the two moments

    @Test
    fun aSuccessBeforeThreeSecondsSaysNothingAtAll() {
        val asked = messagesFromNowOn()
        for (millis in listOf(2_600L, 2_800L, 2_900L, 2_990L)) {
            pull.pull()
            untilAfterRelease(millis)

            endBoth(PullEnd.Success)
            after(5_000)

            assertEquals("success $millis ms after the release", emptyList<PullMessage>(), asked)
            assertFalse(now.slow)
            assertNull(now.problem)
            assertFalse(now.spinner)
        }
    }

    @Test
    fun aPullThatStillRunsAtThreeSecondsIsSlowThenAndASuccessAfterSaysNothing() {
        pull.pull()
        untilAfterRelease(2_999)
        assertFalse(now.slow)
        after(1)
        assertTrue(now.slow)
        after(100)

        endBoth(PullEnd.Success)

        assertFalse(now.slow)
        assertNull(now.message)
    }

    @Test
    fun aServerThatRefusesBeforeThreeSecondsIsSaidAtOnceAndNeverCalledSlow() {
        pull.pull()
        untilAfterRelease(2_800)

        endBoth(noAnswer(FailureCause.CONNECT_REFUSED))

        assertEquals(PullMessage.UNREACHABLE, now.message)
        after(5_000)
        assertEquals(PullMessage.UNREACHABLE, now.message)
        assertFalse(now.slow)
    }

    @Test
    fun anErrorBeforeThreeSecondsIsOnlyTheMessage() {
        pull.pull()
        untilAfterRelease(2_800)

        endBoth(PullEnd.Error)

        assertEquals(PullMessage.FAILED, now.message)
        after(5_000)
        assertFalse(now.slow)
    }

    @Test
    fun aSecondPullBeforeThreeSecondsRestartsBothMoments() {
        pull.pull()
        untilAfterRelease(2_800)

        pull.pull()
        assertTrue(now.spinner)
        after(200) // three seconds after the first release
        assertTrue(now.spinner)
        after(spinnerHides - 200 - 1)
        assertTrue(now.spinner)
        after(1)
        assertFalse(now.spinner)
        after(slowIsSaid - spinnerHides - 1)
        assertFalse("the first pull's three seconds say nothing", now.slow)
        after(1)
        assertTrue(now.slow)
    }

    @Test
    fun tryAgainHasItsOwnTwoMoments() {
        pull.pull()
        untilAfterRelease(2_800)
        endBoth(noAnswer(FailureCause.CONNECT_REFUSED))

        pull.retry()

        after(spinnerHidesAfterATap - 1)
        assertTrue(now.spinner)
        after(1)
        assertFalse(now.spinner)
        after(slowIsSaidAfterATap - spinnerHidesAfterATap - 1)
        assertFalse(now.slow)
        after(1)
        assertTrue(now.slow)
    }

    // ---- the three seconds of a tap

    /** The two buttons that start an attempt: "Try again" of the message and the Retry of an empty page. */
    private val taps = listOf<Pair<String, () -> Unit>>(
        "Try again" to {
            pull.pull()
            endBoth(noAnswer(FailureCause.CONNECT_REFUSED))
            pull.retry()
        },
        "the empty page's Retry" to { pull.pullByTap() },
    )

    @Test
    fun aSuccessBeforeThreeSecondsFromATapSaysNothingAtAll() {
        for ((name, tap) in taps) {
            for (millis in listOf(2_800L, 2_900L, 2_999L)) {
                tap()
                val asked = messagesFromNowOn()
                after(millis)
                assertFalse(now.slow)

                endBoth(PullEnd.Success)
                after(5_000)

                assertEquals("$name, success $millis ms after the tap", emptyList<PullMessage>(), asked)
                assertNull(now.problem)
                assertFalse(now.spinner)
            }
        }
    }

    @Test
    fun aRefreshThatStillRunsThreeSecondsAfterATapIsSlowThenAndNotBefore() {
        for ((name, tap) in taps) {
            tap()

            after(spinnerHidesAfterATap - 1)
            assertTrue(name, now.spinner)
            after(1)
            assertFalse(name, now.spinner)
            after(slowIsSaidAfterATap - spinnerHidesAfterATap - 1)
            assertFalse(name, now.slow)

            after(1)
            assertTrue(name, now.slow)
            endBoth(PullEnd.Success)
        }
    }

    @Test
    fun aTapWhileTheRefreshRunsGivesItThreeSecondsFromTheTap() {
        pull.pull()
        after(1_000)

        pull.pullByTap()

        assertEquals(1, sent("one"))
        after(slowIsSaidAfterATap - 1)
        assertFalse(now.slow)
        after(1)
        assertTrue(now.slow)
    }

    // ---- one part by tap

    @Test
    fun theRetryOfOneSectionAsksThatPartAndAPullMeanwhileStartsOnlyTheOther() {
        pull.pullByTap("one")
        assertEquals(1, sent("one"))
        assertEquals(0, sent("two"))
        assertTrue(now.spinner)

        pull.pull()

        assertEquals("joined", 1, sent("one"))
        assertEquals(1, sent("two"))
        pull.pull()
        assertEquals(1, sent("two"))
        end("one", PullEnd.Success)
        assertTrue(now.running)
        end("two", PullEnd.Success)
        assertNull(now.message)
    }

    @Test
    fun theRetryOfOneSectionThatFailsSaysSoAndItsTryAgainAsksOnlyThatPart() {
        pull.pullByTap("two")

        end("two", noAnswer(FailureCause.CONNECT_REFUSED))
        assertEquals(PullMessage.UNREACHABLE, now.message)
        pull.retry()

        assertEquals(0, sent("one"))
        assertEquals(2, sent("two"))
    }

    @Test
    fun aPullDoesNotAskAPartAgainThatHasAlreadyEndedAndJoinsNothingWithoutANetwork() {
        pull.pull()
        end("one", PullEnd.Success)

        pull.pull()
        assertEquals(1, sent("one"))

        network = false
        pull.pullByTap("one")
        assertTrue("the running part goes on", now.running)
        assertEquals(1, sent("one"))
    }

    @Test
    fun aPartThatIsNotWantedIsNeitherAskedNorRetried() {
        var wanted = false
        val asked = mutableListOf<String>()
        val ends = mutableListOf<Consumer<PullEnd>>()
        val hidden = PullController(
            listOf(
                PullPart("one", { asked.add("one"); ends.add(it) }),
                PullPart("two", { asked.add("two"); ends.add(it) }, { wanted }),
            ),
            pullEnvironment(),
        )

        hidden.pull()
        ends.single().accept(PullEnd.Error)
        wanted = true
        hidden.retry()

        assertEquals(listOf("one", "one"), asked)
    }

    // ---- a reconnect that the pull covers

    @Test
    fun aReconnectIsCoveredWhileThePartRunsAndWhenThePartSucceededSince() {
        assertFalse(pull.covers("one", 1))
        pull.pull()
        assertTrue(pull.covers("one", 1))
        reconnects = 1
        endBoth(PullEnd.Success, noAnswer(FailureCause.CONNECT_REFUSED))

        assertTrue("the answer that ended the offline state", pull.covers("one", 1))
        assertFalse("a later reconnect is not", pull.covers("one", 2))
        assertFalse("a part that failed is loaded again", pull.covers("two", 1))
    }

    // ---- one spinner from the gesture to the end

    /** Every state published from now on. */
    private fun statesFromNowOn(): List<PullState> {
        val states = mutableListOf<PullState>()
        pull.state.observeForever { states.add(it) }
        states.clear()
        return states
    }

    private fun List<PullState>.spinners() = map { it.spinner }

    @Test
    fun fromTheGestureUntilItsEndEveryStateHasTheSpinner() {
        pull.pull()
        endBoth(noAnswer(FailureCause.CONNECT_REFUSED))
        val states = statesFromNowOn()

        pull.pull()
        assertEquals("nothing of the pull before", PullState(pull = 2, spinner = true, running = true), states.first())
        pull.pull() // joins
        end("one", PullEnd.Success)
        assertEquals(List(states.size) { true }, states.spinners())
        end("two", PullEnd.Success)

        assertEquals("only the end stops it", List(states.size - 1) { true } + false, states.spinners())
    }

    @Test
    fun fromTryAgainUntilItsEndEveryStateHasTheSpinner() {
        pull.pull()
        endBoth(noAnswer(FailureCause.CONNECT_REFUSED))
        val states = statesFromNowOn()

        pull.retry()
        assertEquals(PullState(pull = 1, spinner = true, running = true), states.first())
        endBoth(PullEnd.Success)

        assertEquals(List(states.size - 1) { true } + false, states.spinners())
    }

    @Test
    fun aPullAfterTheAccountChangedShowsNoStateWithoutTheSpinner() {
        pull.pull()
        endBoth(PullEnd.Success)
        account = "b"
        val states = statesFromNowOn()

        pull.pull()

        assertEquals(listOf(true), states.spinners().distinct())
        assertEquals(2, sent("one"))
    }

    @Test
    fun aPullThatReplacesOneOfAnotherAccountStartsAgainAndIgnoresTheOldAnswers() {
        pull.pull()
        val old = starts.getValue("one").last()
        account = "b"
        val states = statesFromNowOn()

        pull.pull()
        old.accept(PullEnd.Success)

        assertEquals(listOf(true), states.spinners().distinct())
        assertEquals(2, sent("one"))
        assertTrue(pull.isRunning("one"))
    }

    @Test
    fun withoutANetworkEveryStateOfThePullSaysThatTheSpinnerStops() {
        pull.pull()
        endBoth(noAnswer(FailureCause.CONNECT_REFUSED))
        network = false
        val states = statesFromNowOn()

        pull.pull()
        assertEquals("a new pull with nothing of the one before", PullState(pull = 2), states.first())
        assertEquals(listOf(false), states.spinners().distinct())

        val before = states.size
        pull.pull()
        assertTrue("said again, though nothing else changed", states.size > before)
        assertEquals(listOf(false), states.spinners().distinct())
    }

    // ---- the network returns

    @Test
    fun whenTheDeviceHasANetworkAgainNoConnectionIsNoLongerSaidAndNothingElseIs() {
        network = false
        pull.pull()
        pull.checkNetwork()
        assertEquals("there is still none", PullMessage.NO_CONNECTION, now.message)
        assertEquals(PullMessage.NO_CONNECTION, now.problem)

        network = true
        pull.checkNetwork()

        assertEquals(PullState(pull = 1), now)
        assertEquals("nothing was asked", 0, sent("one") + sent("two"))
        assertEquals("and nothing counts as answered", 0, answered)
        network = false
        pull.checkNetwork()
        assertEquals("it does not come back", PullState(pull = 1), now)
    }

    @Test
    fun theEmptyPageStopsSayingNoConnectionAlsoAfterTheMessageWasSeen() {
        network = false
        pull.pull()
        pull.messageShown()

        network = true
        pull.checkNetwork()

        assertNull(now.problem)
    }

    @Test
    fun theReturnOfTheNetworkForgetsNothingElse() {
        for (end in listOf(noAnswer(FailureCause.CONNECT_REFUSED), noAnswer(FailureCause.MID_EXCHANGE), PullEnd.Incomplete)) {
            pull.pull()
            after(3_000)
            endBoth(end)
            val before = now

            pull.checkNetwork()

            assertEquals(end.toString(), before, now)
            assertTrue(end.toString(), now.message != null && now.problem != null)
        }
    }

    @Test
    fun leavingBeforeThreeSecondsSaysNothingAfterwards() {
        val asked = messagesFromNowOn()
        pull.pull()
        untilAfterRelease(2_800)

        pull.leave()
        after(5_000)
        assertTrue(now.running)
        endBoth(noAnswer(FailureCause.CONNECT_REFUSED))

        assertEquals(emptyList<PullMessage>(), asked)
    }

    @Test
    fun anotherAccountBeforeThreeSecondsEndsThePullWithoutAWord() {
        val asked = messagesFromNowOn()
        pull.pull()
        untilAfterRelease(2_800)

        account = "b"
        after(5_000)

        assertEquals(emptyList<PullMessage>(), asked)
        assertFalse(now.spinner)
        assertFalse(now.running)
        assertFalse(now.slow)
    }

    @Test
    fun retryAsksOnlyWhatDidNotSucceed() {
        pull.pull()
        endBoth(PullEnd.Success, noAnswer(FailureCause.CONNECT_REFUSED))

        pull.retry()

        assertEquals(1, sent("one"))
        assertEquals(2, sent("two"))
        assertTrue(now.spinner)
        end("two", PullEnd.Success)
        assertNull(now.message)
        assertNull(now.problem)

        pull.retry()
        assertEquals("nothing left to retry", 2, sent("two"))
    }

    @Test
    fun anIncompletePartIsAskedAgainByRetry() {
        pull.pull()
        endBoth(PullEnd.Incomplete, PullEnd.Success)

        pull.retry()

        assertEquals(2, sent("one"))
        assertEquals(1, sent("two"))
    }

    @Test
    fun anAnswerNotAppliedForTheUsersChangeIsSaidAsAnyOtherPartThatIsMissing() {
        pull.pull()
        endBoth(PullEnd.NotApplied, PullEnd.Success)

        assertEquals(PullMessage.PARTLY, now.message)
        assertEquals("the server answered", 1, answered)

        pull.retry()

        assertEquals(2, sent("one"))
        assertEquals(1, sent("two"))
    }

    @Test
    fun aPullWhoseAnswersWereAllNotAppliedCouldNotUpdate() {
        pull.pull()
        endBoth(PullEnd.NotApplied)

        assertEquals(PullMessage.FAILED, now.message)
        assertEquals(PullMessage.FAILED, now.problem)
        assertEquals("the server answered", 1, answered)
    }

    @Test
    fun onlyTheFirstEndOfAPartCounts() {
        pull.pull()
        end("one", PullEnd.Success)
        end("one", PullEnd.Error)
        assertEquals(mapOf("one" to PullEnd.Success), pull.ends)

        end("two", PullEnd.Success)

        assertNull(now.problem)
        assertEquals(1, answered)
    }

    @Test
    fun aPartThatCannotStartIsAnError() {
        val failing = PullController(
            listOf(PullPart("one", { throw IllegalStateException() })),
            pullEnvironment(),
        )

        failing.pull()

        assertEquals(mapOf("one" to PullEnd.Error), failing.ends)
        assertFalse(failing.state.value!!.running)
    }

    @Test
    fun aPullEndsSilentlyWhenTheAccountTheFolderOrThePartSaysItIsNoLongerItsOwn() {
        for (change in listOf<() -> Unit>({ account = "b" }, { folder++ })) {
            pull.pull()
            after(3_000)
            assertTrue(now.slow)

            change()
            endBoth(noAnswer(FailureCause.CONNECT_REFUSED))

            assertFalse(now.slow)
            assertNull(now.message)
            assertNull(now.problem)
            assertFalse(now.spinner)
            assertFalse(now.running)
        }
        pull.pull()
        endBoth(PullEnd.Void, noAnswer(FailureCause.CONNECT_REFUSED))
        assertNull(now.message)
        assertNull(now.problem)
        assertEquals("nothing to retry", 3, sent("one").also { pull.retry() })
        assertEquals(3, sent("one"))
        assertEquals(0, answered)
    }

    @Test
    fun aMessageOfAFinishedPullIsNotRetriedForAnotherAccountNorAfterLeaving() {
        pull.pull()
        endBoth(noAnswer(FailureCause.CONNECT_REFUSED))
        pull.leave()
        pull.retry()
        assertEquals("a tap after the screen was left does nothing", 1, sent("one"))

        pull.pull()
        endBoth(noAnswer(FailureCause.CONNECT_REFUSED))
        account = "b"
        pull.retry()

        assertEquals(2, sent("one"))
        assertNull(now.message)
    }

    @Test
    fun afterTheUserLeftNothingIsSaidAndAPullAgainIsHeardAgain() {
        pull.pull()
        after(3_000)

        pull.leave()
        assertNull(now.message)
        endBoth(noAnswer(FailureCause.CONNECT_REFUSED))
        assertNull(now.message)
        assertEquals("a page with nothing to show can still say what happened", PullMessage.UNREACHABLE, now.problem)

        pull.pull()
        assertNull(now.problem)
        endBoth(noAnswer(FailureCause.CONNECT_REFUSED))
        assertEquals(PullMessage.UNREACHABLE, now.message)
    }

    @Test
    fun aDeadlineOfAPullThatEndedSaysNothingToTheNextOne() {
        pull.pull()
        after(2_000)
        endBoth(PullEnd.Success)

        pull.pull()
        after(600)

        assertTrue(now.spinner)
        assertFalse(now.slow)
    }

    @Test
    fun theServerThatAnsweredIsToldOncePerPull() {
        pull.pull()
        endBoth(PullEnd.Success, PullEnd.Error)
        assertEquals(0, answered)
        pull.retry()
        end("two", PullEnd.Success)
        assertEquals(1, answered)
    }

    @Test fun aScreenWithNothingToAskSendsAndSaysNothing() {
        val local = PullController(
            listOf(PullPart("one", { starts.getValue("one").add(it) }, { false })),
            PullEnvironment(Handler(Looper.getMainLooper()), { SystemClock.uptimeMillis() }, { false }, { account }, { answered++ }, { reconnects }),
        )

        local.pull()

        assertEquals(0, sent("one"))
        assertFalse(local.isRunning("one"))
        assertEquals(false, local.state.value?.spinner)
        assertEquals(null, local.state.value?.message)
    }

    @Test fun aSkippedOrFailedSyncEndsItsPartByWhatHappened() {
        assertEquals(PullEnd.NoNetwork, pullEndOf(SyncOutcome.Skipped("offline")))
        for (reason in listOf("no-session", "no-server", "server-gone", "server-changed", "cancelled", "network-only")) {
            assertEquals(reason, PullEnd.Void, pullEndOf(SyncOutcome.Skipped(reason)))
        }
        for (reason in listOf("scan-in-progress", "changed-while-reading")) {
            assertEquals(reason, PullEnd.Incomplete, pullEndOf(SyncOutcome.Skipped(reason)))
        }
        for (reason in listOf("favorite-changed", "playlist-changed", "outdated", "cooldown", "fresh")) {
            assertEquals(reason, PullEnd.NotApplied, pullEndOf(SyncOutcome.Skipped(reason)))
        }
        assertEquals(noAnswer(FailureCause.CONNECT_REFUSED), pullEndOf(SyncOutcome.Failed(RemoteError.Network, FailureCause.CONNECT_REFUSED)))
        assertEquals(PullEnd.NoNetwork, pullEndOf(SyncOutcome.Failed(RemoteError.NotNetworkFresh)))
        assertEquals(PullEnd.Error, pullEndOf(SyncOutcome.Failed(RemoteError.Subsonic(70))))
    }

    @Test fun onAnItemsPageError70IsAnAnswer() {
        assertEquals(PullEnd.Success, pullEndOfItem(SyncOutcome.Failed(RemoteError.Subsonic(70))))
        assertEquals(PullEnd.Error, pullEndOfItem(SyncOutcome.Failed(RemoteError.Subsonic(40))))
        assertEquals(PullEnd.Success, pullEndOf(ListAnswer.NONE, NoListReason.Gone))
        assertEquals(PullEnd.NoNetwork, pullEndOf(ListAnswer.NONE, NoListReason.CacheOnly))
        assertEquals(PullEnd.Void, pullEndOf(ListAnswer.NONE, NoListReason.Void))
    }
}

