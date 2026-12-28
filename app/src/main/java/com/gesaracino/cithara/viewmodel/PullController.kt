package com.gesaracino.cithara.viewmodel

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.server.SignedInAccount
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.repository.ListAnswer
import com.gesaracino.cithara.repository.NoListReason
import com.gesaracino.cithara.ui.feedback.RefreshFeedback
import com.gesaracino.cithara.ui.fragment.MusicPullRefresh
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.LongSupplier
import java.util.function.Supplier

/** How one part of a pull ended. */
sealed interface PullEnd {
    /** The server sent what was asked for. */
    data object Success : PullEnd

    /** The server answered without a usable list. The part's section says so itself. */
    data object NoList : PullEnd

    /** The server answered with an error, or with an answer that could not be read. */
    data object Error : PullEnd

    /** No answer of the server. */
    data class NoAnswer(val cause: FailureCause) : PullEnd

    /** Nothing was sent, or only the HTTP cache answered. */
    data object NoNetwork : PullEnd

    /** The server answered, but the library was changing: what came is not whole. */
    data object Incomplete : PullEnd

    /** The server answered, but what came was not applied: the user had changed something meanwhile. */
    data object NotApplied : PullEnd

    /** Nothing had to be sent: this part says nothing about the server and does not count in the result. */
    data object NotAsked : PullEnd

    /** The server, account or library in use changed meanwhile: the pull has nothing to say. */
    data object Void : PullEnd
}

/** How a load of the library's sync ended, as a part of a pull. */
fun pullEndOf(outcome: SyncOutcome): PullEnd = when (outcome) {
    SyncOutcome.Success -> PullEnd.Success
    is SyncOutcome.Failed -> when (outcome.error) {
        RemoteError.Network -> PullEnd.NoAnswer(outcome.noAnswer ?: FailureCause.OTHER)
        RemoteError.NotNetworkFresh -> PullEnd.NoNetwork
        else -> PullEnd.Error
    }
    is SyncOutcome.Skipped -> when (outcome.reason) {
        "offline" -> PullEnd.NoNetwork
        // The server or account is not the one the pull was for: it has nothing to say.
        "no-session", "no-server", "server-gone", "server-changed", "cancelled", "network-only" -> PullEnd.Void
        // A scan, or a list that changed on the server while it was read: the library is not whole.
        "scan-in-progress", "changed-while-reading" -> PullEnd.Incomplete
        // The user's own change ("favorite-changed", "playlist-changed", "outdated"), which the answer must not undo.
        // Any other reason too: what cannot be told to be a scan is not called one.
        else -> PullEnd.NotApplied
    }
}

/** As [pullEndOf], for the page of one item: error 70 says that the server no longer has it, which is an answer. */
fun pullEndOfItem(outcome: SyncOutcome): PullEnd {
    val error = (outcome as? SyncOutcome.Failed)?.error
    return if ((error as? RemoteError.Subsonic)?.subsonicCode == NOT_FOUND) PullEnd.Success else pullEndOf(outcome)
}

private const val NOT_FOUND = 70

/** How a list load that reports a [ListAnswer], and why none came, ended as a part of a pull. */
fun pullEndOf(answer: ListAnswer, reason: NoListReason?): PullEnd = when {
    reason is NoListReason.NotAsked -> PullEnd.NotAsked
    answer == ListAnswer.LIST -> PullEnd.Success
    answer == ListAnswer.NO_LIST -> PullEnd.NoList
    reason is NoListReason.CacheOnly -> PullEnd.NoNetwork
    reason is NoListReason.Unreadable -> PullEnd.Error
    reason is NoListReason.Void -> PullEnd.Void
    reason is NoListReason.Gone -> PullEnd.Success
    else -> PullEnd.NoAnswer((reason as? NoListReason.NoAnswer)?.cause ?: FailureCause.OTHER)
}

/**
 * One content request of a screen's pull. [start] sends it (or joins the one that runs) and tells the consumer it gets
 * how it ended, on the main thread. Only the first end counts. A part that is not [wanted] when a pull is made (a
 * hidden section) is not asked.
 */
class PullPart @JvmOverloads constructor(
    val name: String,
    val start: Consumer<Consumer<PullEnd>>,
    val wanted: BooleanSupplier = BooleanSupplier { true },
)

/** What a pull that did not succeed says: in the message bar, and on a screen with nothing to show. */
enum class PullMessage(val offersRetry: Boolean = true) {
    NO_CONNECTION,
    UNREACHABLE,
    HOST_NOT_FOUND,
    CERTIFICATE,

    /** A connection was made and no answer came. Never said as "offline". */
    NO_ANSWER,

    /** Some of the screen was refreshed. */
    PARTLY,

    /** The server answered and nothing was refreshed. */
    FAILED,

    /** The server was scanning or changing its library: trying again now does not help. */
    LIBRARY_BUSY(offersRetry = false),
}

/**
 * What the screen shows of its pull.
 *
 * @property pull counts the pulls; a new value is a new pull
 * @property spinner whether the pull-to-refresh spinner turns for the pull
 * @property running whether a part of the pull has not ended
 * @property slow whether a part still runs three seconds after the user asked, for a screen with nothing to show
 * @property message what the message bar says, until it was seen, or null
 * @property problem what the last result was when it was not a success, for a screen with nothing to show
 */
data class PullState(
    val pull: Int = 0,
    val spinner: Boolean = false,
    val running: Boolean = false,
    val slow: Boolean = false,
    val message: PullMessage? = null,
    val problem: PullMessage? = null,
)

/** What a [PullController] needs from the app. */
class PullEnvironment(
    val handler: Handler,
    val clock: LongSupplier,
    val hasNetwork: BooleanSupplier,
    /** Who the app is signed in as; any change of it ends a pull silently. */
    val account: Supplier<Any?>,
    /** Sends the changes that wait for a retry: the server answered the user's pull. */
    val serverAnswered: Runnable,
    /** The count of reconnects (`OfflineMode.reconnects`), see [PullController.covers]. */
    val reconnects: LongSupplier = LongSupplier { 0L },
) {
    companion object {
        @JvmStatic
        fun production() = PullEnvironment(
            Handler(Looper.getMainLooper()),
            { SystemClock.uptimeMillis() },
            { NetworkGraph.manualRefresh.prepare() },
            { SignedInAccount.current() },
            { RefreshFeedback.onServerAnswered() },
            { NetworkGraph.offlineMode.currentReconnects() },
        )
    }
}

/**
 * The pull-to-refresh of one screen (ADR-005): which parts run, what the spinner does and which message waits. It lives
 * in the screen's view model and holds no view; the screen observes [state] and reports the user's gestures.
 *
 * - [pull] and [pullByTap] start every wanted part, or the one part named. A pull while parts run joins them: the
 *   spinner gets three seconds again, and only a part that was not part of the running pull is started. Without a device
 *   network nothing is sent at all.
 * - The three seconds count from what the user did: the release of the gesture, or the tap on a button. The spinner is
 *   gone when they are over; while a part still runs then, the state says [PullState.slow]. Requests are never cancelled
 *   here.
 * - From then until the pull ends, every published state has the spinner until its time is over, so the view never
 *   hides it and shows it again.
 * - No message while a part runs. When every part has ended, one message says what went wrong. It stays in the state
 *   until it was seen ([messageShown]); a new pull, the user leaving the screen and, for "no connection", the return of
 *   the network ([checkNetwork]) take it away.
 * - A pull ends silently when the account, or what [folder] returns, is not the one it started with.
 *
 * Main thread only.
 */
class PullController @JvmOverloads constructor(
    private val parts: List<PullPart>,
    private val environment: PullEnvironment,
    private val folder: Supplier<Any?> = Supplier { null },
) {
    private var current = PullState()
    private val live = MutableLiveData(current)
    val state: LiveData<PullState> = live

    private val ended = LinkedHashMap<String, PullEnd>()
    private val unfinished = HashMap<String, Any>()
    /** The count of reconnects when a part succeeded. */
    private val succeededAt = HashMap<String, Long>()
    private var startedIn: Any? = null

    /** The pull was ended because the account or folder changed: nothing of it can be retried. */
    private var dropped = true
    private var left = false
    private var delivered = false
    /** The two moments of a running pull: the spinner starts to hide, then the pull is slow. */
    private var spinnerDeadline: Runnable? = null
    private var slowDeadline: Runnable? = null

    /** What each ended part of the current pull ended with. */
    val ends: Map<String, PullEnd> get() = ended.toMap()

    fun isRunning(part: String): Boolean = part in unfinished

    /**
     * Whether a reload for the reconnect with this count is one too many for [part]: the pull is asking for it, or has
     * got it since that reconnect. The answer of a pull is often what ends the offline state.
     */
    fun covers(part: String, reconnect: Long): Boolean =
        isRunning(part) || (ended[part] == PullEnd.Success && reconnect <= (succeededAt[part] ?: -1L))

    /** The gesture, reported when the spinner has settled: starts a pull, or joins the running one. */
    fun pull() = pull(environment.clock.asLong - MusicPullRefresh.SETTLE_MILLIS, null)

    /** The same pull asked with a button, as the Retry of an empty page. A tap is reported at once. */
    fun pullByTap() = pull(environment.clock.asLong, null)

    /** The Retry of one section: a pull of that part only. */
    fun pullByTap(part: String) = pull(environment.clock.asLong, part)

    /** @param since when the user asked: the three seconds count from then */
    private fun pull(since: Long, only: String?) {
        // A pull of another account or folder is not joined. Nothing is published for it: this pull's first state is next.
        if (!dropped && startedIn != scope()) unfinished.clear()
        val selected = parts.filter { (only == null || it.name == only) && it.wanted.asBoolean }
        left = false
        if (unfinished.isNotEmpty()) {
            val more = if (!environment.hasNetwork.asBoolean) emptyList() else {
                selected.filter { it.name !in unfinished && it.name !in ended }
            }
            start(more, current, since)
            return
        }
        cancelDeadlines()
        ended.clear()
        dropped = false
        delivered = false
        startedIn = scope()
        attempt(selected, PullState(pull = current.pull + 1), since)
    }

    /** The message's "Try again": the parts that did not succeed are asked again, the others are not. */
    fun retry() {
        if (left || !checkScope() || dropped) return
        val again = parts.filter {
            it.name !in unfinished && ended[it.name].let { end -> end != null && end != PullEnd.Success && end != PullEnd.NotAsked }
        }
        if (again.isEmpty()) return
        again.forEach { ended.remove(it.name) }
        attempt(again, current.copy(message = null, problem = null), environment.clock.asLong)
    }

    /** The message was seen. */
    fun messageShown() {
        if (current.message != null) publish(current.copy(message = null))
    }

    /** The user left the screen: what was to be said is dropped. Answers that still come are applied. */
    fun leave() {
        left = true
        publish(current.copy(message = null, problem = null))
    }

    /**
     * The device may have a network again: "no connection" is then not true any more, neither in the message nor on an
     * empty page. Nothing else is known, so nothing else is said or asked.
     */
    fun checkNetwork() {
        val message = current.message
        val problem = current.problem
        if (message != PullMessage.NO_CONNECTION && problem != PullMessage.NO_CONNECTION) return
        if (!environment.hasNetwork.asBoolean) return
        publish(
            current.copy(
                message = message.takeUnless { it == PullMessage.NO_CONNECTION },
                problem = problem.takeUnless { it == PullMessage.NO_CONNECTION },
            ),
        )
    }

    /** The reason the page shows is out of date, for example after a reconnect. */
    fun forgetProblem() {
        if (current.problem != null) publish(current.copy(problem = null))
    }

    /** Ends the pull silently when the account or folder is no longer its own; false when it did. */
    fun checkScope(): Boolean {
        if (dropped || startedIn == scope()) return true
        drop()
        return false
    }

    /** The view model is cleared. */
    fun clear() {
        cancelDeadlines()
    }

    private fun scope(): Any = environment.account.get() to folder.get()

    /** Starts the parts, with [first] as the state the attempt begins with: published once, with or without a spinner. */
    private fun attempt(toStart: List<PullPart>, first: PullState, since: Long) {
        // A screen whose content is all on the phone has no part: nothing is sent and nothing is said.
        if (toStart.isEmpty()) {
            publish(first)
            return
        }
        if (!environment.hasNetwork.asBoolean) {
            publish(first)
            toStart.forEach { ended[it.name] = PullEnd.NoNetwork }
            finish(withoutNetwork = true)
            return
        }
        start(toStart, first, since)
    }

    private fun start(toStart: List<PullPart>, first: PullState, since: Long) {
        // All are marked before the first starts: a part may end at once.
        val tokens = toStart.associate { it.name to Any() }
        unfinished.putAll(tokens)
        spin(first, since)
        toStart.forEach { start(it, tokens.getValue(it.name)) }
    }

    private fun start(part: PullPart, token: Any) {
        if (unfinished[part.name] !== token) return
        val end = Consumer<PullEnd> { onEnd(part.name, token, it) }
        try {
            part.start.accept(end)
        } catch (e: Exception) {
            Log.d(TAG, "pull part ${part.name} did not start: ${e.javaClass.simpleName}")
            end.accept(PullEnd.Error)
        }
    }

    private fun spin(state: PullState, since: Long) {
        cancelDeadlines()
        publish(state.copy(spinner = true, running = true, slow = false))
        val limit = since + MusicPullRefresh.CAP_MILLIS
        // The spinner's own hiding ends at the limit, so it starts earlier.
        spinnerDeadline = postAt(limit - MusicPullRefresh.HIDE_MILLIS - MusicPullRefresh.FRAME_MARGIN_MILLIS) {
            publish(current.copy(spinner = false))
        }
        slowDeadline = postAt(limit) { publish(current.copy(slow = true)) }
    }

    /** Runs [then] at [time] if the pull still runs for the account and folder it was started with. */
    private fun postAt(time: Long, then: () -> Unit): Runnable {
        val task = Runnable { if (checkScope() && unfinished.isNotEmpty()) then() }
        environment.handler.postDelayed(task, (time - environment.clock.asLong).coerceAtLeast(0L))
        return task
    }

    private fun onEnd(part: String, token: Any, end: PullEnd) {
        // A second end of a part, and an end of a pull that is over, say nothing.
        if (unfinished[part] !== token) return
        unfinished.remove(part)
        ended[part] = end
        if (end == PullEnd.Success) succeededAt[part] = environment.reconnects.asLong
        if (checkScope() && unfinished.isEmpty()) finish()
    }

    /** @param withoutNetwork nothing of this attempt was sent for lack of a network: that is what is said */
    private fun finish(withoutNetwork: Boolean = false) {
        cancelDeadlines()
        val all = ended.values.filter { it != PullEnd.NotAsked }
        if (PullEnd.Void in all) {
            drop()
            return
        }
        if (!delivered && all.isNotEmpty() && all.all { it.isFromTheServer() }) {
            delivered = true
            environment.serverAnswered.run()
        }
        val result = if (withoutNetwork) PullMessage.NO_CONNECTION else resultOf(all)
        // Also when a part only got no list: its section says so, and only the bar offers to try again.
        val message = result?.takeUnless { left }
        publish(current.copy(spinner = false, running = false, slow = false, message = message, problem = result))
    }

    /** What the ends of all parts add up to, or null when every part succeeded. The first match wins. */
    private fun resultOf(all: List<PullEnd>): PullMessage? {
        if (all.all { it == PullEnd.Success }) return null
        if (all.all { it.isUnanswered() }) {
            if (!environment.hasNetwork.asBoolean) return PullMessage.NO_CONNECTION
            val causes = all.filterIsInstance<PullEnd.NoAnswer>().map { it.cause }.filter { it.isConnectPhase }
            return when {
                causes.isEmpty() -> PullMessage.NO_ANSWER
                FailureCause.TLS in causes -> PullMessage.CERTIFICATE
                FailureCause.HOST_NOT_FOUND in causes -> PullMessage.HOST_NOT_FOUND
                else -> PullMessage.UNREACHABLE
            }
        }
        if (all.all { it == PullEnd.Success || it == PullEnd.Incomplete }) return PullMessage.LIBRARY_BUSY
        return if (PullEnd.Success in all) PullMessage.PARTLY else PullMessage.FAILED
    }

    private fun PullEnd.isFromTheServer() =
        this == PullEnd.Success || this == PullEnd.NoList || this == PullEnd.Incomplete || this == PullEnd.NotApplied

    private fun PullEnd.isUnanswered() = this is PullEnd.NoAnswer || this == PullEnd.NoNetwork

    private fun drop() {
        cancelDeadlines()
        unfinished.clear()
        ended.clear()
        dropped = true
        publish(current.copy(spinner = false, running = false, slow = false, message = null, problem = null))
    }

    private fun cancelDeadlines() {
        spinnerDeadline?.let { environment.handler.removeCallbacks(it) }
        slowDeadline?.let { environment.handler.removeCallbacks(it) }
        spinnerDeadline = null
        slowDeadline = null
    }

    private fun publish(next: PullState) {
        current = next
        live.value = next
    }

    private companion object {
        const val TAG = "PullController"
    }
}
