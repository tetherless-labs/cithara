package com.gesaracino.cithara.e2e.support

import android.app.Instrumentation
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import com.gesaracino.cithara.service.MediaService
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.util.PlaybackFailure
import com.gesaracino.cithara.util.PlaybackFailureReason
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/*
 * E2E-003: the playback probe. What an end-to-end test needs to say "the track really plays":
 * waits with timeouts, a stuck-position check, a seek check, the player error in words, the format
 * the player selected. Pressing Play or an HTTP 200 is not evidence of playback.
 *
 * Every message carries names, numbers and event names, never an address, a media item or a
 * request line (a media item and a stream address carry the account's token), and never the
 * exception's message (a transport error's message can name the host). Media ids are fine.
 */

/**
 * Why a player error happened, in the words of the app's own error card (`PlaybackFailure`, the
 * MEDIA-003 rules): the error code, the reason the card would show, and the numbers read from the
 * error's text (HTTP status, Subsonic error code). The text itself is not kept.
 */
data class PlayerFailure(
    val code: Int,
    val codeName: String,
    val reason: PlaybackFailureReason,
    val httpStatus: Int?,
    val subsonicCode: Int?,
) {
    fun describe(): String =
        "$codeName($code) reason=$reason" +
            (httpStatus?.let { " http=$it" } ?: "") +
            (subsonicCode?.let { " subsonic=$it" } ?: "")

    companion object {
        /**
         * Reads [error] as the status tracker of the player screen does. [deviceOnline] decides
         * "no connection" against "the server stopped responding".
         */
        fun of(error: PlaybackException, deviceOnline: Boolean = NetworkGraph.offlineMode.isDeviceConnected()): PlayerFailure {
            // through PlaybackFailure: it reads the structured fields of an exposed error, never the sentence a wrapper put in message
            val subsonic = PlaybackFailure.subsonicCodeOf(error)
            val http = PlaybackFailure.httpStatusOf(error)
            return PlayerFailure(
                code = error.errorCode,
                codeName = error.errorCodeName,
                reason = PlaybackFailure.reasonOf(error, deviceOnline),
                httpStatus = http,
                subsonicCode = subsonic,
            )
        }
    }
}

/**
 * The audio format of the current item that the player selected, as its tracks report it. A field
 * the player does not know is null.
 */
data class DecodedFormat(
    val sampleMimeType: String?,
    val containerMimeType: String?,
    val sampleRateHz: Int?,
    val channelCount: Int?,
    val bitrate: Int?,
) {
    fun describe(): String =
        "sampleMime=$sampleMimeType container=$containerMimeType sampleRate=$sampleRateHz channels=$channelCount bitrate=$bitrate"

    companion object {
        /** The audio format of the selected audio track, or null when none is marked selected. */
        fun of(tracks: Tracks): DecodedFormat? {
            for (group in tracks.groups) {
                if (group.type != C.TRACK_TYPE_AUDIO) continue
                for (i in 0 until group.length) {
                    if (group.isTrackSelected(i)) return of(group.getTrackFormat(i))
                }
            }
            return null
        }

        /**
         * What the player decodes, as the app itself reads it (`MusicUtil.getCurrentAudioFormat`, issue 579): the selected
         * audio track's format, and on API 24 the first audio track's, because there the controller never reports an audio
         * track as selected (observed on the API 24 emulator: "tracks changed" arrives and the item plays, yet no selected
         * audio format shows within 10 s, in 6 cases of E2E012 and E2E013). Newer versions keep [of]'s rule.
         */
        fun ofPlaying(tracks: Tracks): DecodedFormat? {
            of(tracks)?.let { return it }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return null
            val first = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.length > 0 } ?: return null
            return of(first.getTrackFormat(0))
        }

        private fun of(format: Format) = DecodedFormat(
            sampleMimeType = format.sampleMimeType,
            containerMimeType = format.containerMimeType,
            sampleRateHz = format.sampleRate.known(),
            channelCount = format.channelCount.known(),
            bitrate = format.bitrate.known(),
        )

        private fun Int.known(): Int? = takeIf { it != Format.NO_VALUE }
    }
}

/** What a [MediaBrowser] reported at one instant. Carries no media item and no address. */
internal data class PlayerSnapshot(
    val state: Int,
    val playWhenReady: Boolean,
    val isPlaying: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val mediaId: String?,
    val index: Int,
    val itemCount: Int,
    /** How far the buffer reaches; not before [positionMs] when the item is loaded. */
    val bufferedPositionMs: Long = 0,
    val error: PlayerFailure? = null,
    val audio: DecodedFormat? = null,
) {
    val errorName: String? get() = error?.codeName

    /** How much is buffered ahead of the position (0 when behind it). */
    val bufferedAheadMs: Long get() = (bufferedPositionMs - positionMs).coerceAtLeast(0)

    fun describe(): String =
        "state=${stateName(state)} playWhenReady=$playWhenReady isPlaying=$isPlaying positionMs=$positionMs " +
            "bufferedAheadMs=$bufferedAheadMs durationMs=$durationMs mediaId=$mediaId index=$index/$itemCount " +
            "error=${error?.describe()}" + (audio?.let { " audio=[${it.describe()}]" } ?: "")

    companion object {
        fun stateName(state: Int): String = when (state) {
            Player.STATE_IDLE -> "IDLE"
            Player.STATE_BUFFERING -> "BUFFERING"
            Player.STATE_READY -> "READY"
            Player.STATE_ENDED -> "ENDED"
            else -> "UNKNOWN($state)"
        }
    }
}

/** One look at the position: the wall clock (`SystemClock.elapsedRealtime`) and what the controller said. */
internal data class PositionSample(val atMs: Long, val positionMs: Long)

/** What the position did over a window of samples. */
internal data class Progress(val advancedMs: Long, val wallMs: Long)

/**
 * The stuck-position rule, with no Android in it so it can be tested with made-up samples.
 *
 * A controller's `currentPosition` is extrapolated from the last report of the session while the
 * player `isPlaying`, so it advances at the speed of the clock even when the real player is stuck.
 * The session corrects it with a report of the real position at every state change and, while
 * playing, every [SESSION_UPDATE_MS] (Media3's default period). A stuck player therefore shows a
 * saw-tooth: up to 3 s of extrapolation, then back to where it really is. Over a window the
 * position has advanced by at most [SESSION_UPDATE_MS] when the player does not move, and by about
 * the window when it does. [minAdvanceFraction] of a window longer than
 * `SESSION_UPDATE_MS / minAdvanceFraction` therefore tells them apart.
 */
internal object ProgressRule {
    /** Media3's default `sessionPositionUpdateDelayMs`: how often a playing session reports its position. */
    const val SESSION_UPDATE_MS = 3_000L

    /** The stuck window of the acceptance criterion: a stuck position is reported within this. */
    const val MAX_WINDOW_MS = 10_000L

    /** The window [PlaybackProbe.assertAdvancing] uses by default. */
    const val DEFAULT_WINDOW_MS = 6_000L

    /** Half of a window is not enough for a player that works: it advances by about all of it. */
    const val DEFAULT_MIN_ADVANCE_FRACTION = 0.6

    /** Fails when a window and a fraction cannot tell a stuck player from a working one. */
    fun requireDistinguishing(windowMs: Long, minAdvanceFraction: Double) {
        require(windowMs <= MAX_WINDOW_MS) { "the window ($windowMs ms) is longer than the $MAX_WINDOW_MS ms a stuck position must be reported in" }
        require(minAdvanceFraction in 0.0..1.0) { "minAdvanceFraction $minAdvanceFraction is not a fraction" }
        require(windowMs * minAdvanceFraction > SESSION_UPDATE_MS) {
            "window $windowMs ms with $minAdvanceFraction cannot tell a stuck player (up to $SESSION_UPDATE_MS ms of extrapolation) " +
                "from a working one: use a longer window or a higher fraction"
        }
    }

    fun progress(samples: List<PositionSample>): Progress {
        if (samples.size < 2) return Progress(0, 0)
        return Progress(
            advancedMs = samples.last().positionMs - samples.first().positionMs,
            wallMs = samples.last().atMs - samples.first().atMs,
        )
    }

    /** Whether the samples show a position that did not advance by [minAdvanceFraction] of the wall time. */
    fun stuck(samples: List<PositionSample>, minAdvanceFraction: Double = DEFAULT_MIN_ADVANCE_FRACTION): Boolean {
        val progress = progress(samples)
        return progress.wallMs > 0 && progress.advancedMs < progress.wallMs * minAdvanceFraction
    }
}

/** Why a position is not advancing, from what the controller says. */
internal enum class StallCause {
    /** `playWhenReady` is false: the playback is paused (or never started). */
    PAUSED,

    /** The player waits for data. */
    BUFFERING,

    /** The queue is over. */
    ENDED,

    /** Nothing is loaded. */
    IDLE,

    /** The player says it is playing and the position does not move. */
    PLAYING_BUT_NOT_ADVANCING,
    ;

    companion object {
        fun of(snapshot: PlayerSnapshot): StallCause = when {
            snapshot.state == Player.STATE_IDLE -> IDLE
            snapshot.state == Player.STATE_ENDED -> ENDED
            !snapshot.playWhenReady -> PAUSED
            snapshot.state == Player.STATE_BUFFERING -> BUFFERING
            else -> PLAYING_BUT_NOT_ADVANCING
        }
    }
}

/** The result of [PlaybackProbe.assertAdvancing]. */
internal data class AdvanceResult(val startPositionMs: Long, val endPositionMs: Long, val wallMs: Long)

/** The result of [PlaybackProbe.seek]. */
internal data class SeekResult(
    val targetMs: Long,
    /** From the seek call to the player being ready and playing. */
    val resumedAfterMs: Long,
    val positionAfterMs: Long,
    val advance: AdvanceResult?,
)

/**
 * A second controller on the app's exported [MediaService], the same way `BaseActivity` builds its
 * browser. It sees what any controller sees: the session's state, position, errors and tracks; it
 * can seek, pause and start a queue through `MediaManager` (take [future] to it).
 *
 * Media3 controllers belong to the thread of the looper they were built on (the main thread here),
 * so every call, [close] included, goes through [onMain]; the test thread only polls. Every wait
 * has a timeout and polls a condition; none sleeps for a fixed time.
 *
 * ```
 * val probe = PlaybackProbe(instrumentation).also { probe = it }   // closed in @After
 * probe.connect()
 * MediaManager.startQueue(probe.future, songs, 0)
 * probe.waitForPlaying(songs[0].id)            // state READY, isPlaying, that track
 * probe.assertAdvancing()                       // real progress, or "position stuck at ..."
 * probe.seek(60_000)                            // lands, resumes, keeps advancing
 * probe.awaitAudioFormat()                      // what the player selected
 * probe.pauseAndSettle(); probe.assertHeld()
 * ```
 *
 * A controller's `currentPosition` is extrapolated while the player `isPlaying` ([ProgressRule]),
 * so judge progress with [assertAdvancing], never with one position read.
 */
internal class PlaybackProbe(private val instrumentation: Instrumentation) : Player.Listener, AutoCloseable {
    private val context: Context = instrumentation.targetContext
    private val started = SystemClock.elapsedRealtime()
    private val log = ConcurrentLinkedQueue<String>()

    /** Every event with its time on the probe's clock, never trimmed: what [firstEventAfter] and [lastEventAt] read. */
    private val timedEvents = ConcurrentLinkedQueue<Pair<Long, String>>()
    private lateinit var browser: MediaBrowser
    private var closed = false

    /** How many errors the player reported since [connect]. */
    private val errorEvents = AtomicInteger()

    /** The future that `MediaManager.startQueue` and the other `MediaManager` entry points take. */
    lateinit var future: ListenableFuture<MediaBrowser>
        private set

    /** Builds the browser and waits for the service to accept it. */
    fun connect(timeoutMs: Long = CONNECT_TIMEOUT_MS) {
        val token = SessionToken(context, ComponentName(context, MediaService::class.java))
        future = MediaBrowser.Builder(context, token).buildAsync()
        browser = future.get(timeoutMs, TimeUnit.MILLISECONDS)
        onMain { browser.addListener(this) }
        note("connected")
    }

    fun snapshot(): PlayerSnapshot = onMain {
        PlayerSnapshot(
            state = browser.playbackState,
            playWhenReady = browser.playWhenReady,
            isPlaying = browser.isPlaying,
            positionMs = browser.currentPosition,
            durationMs = browser.duration,
            mediaId = browser.currentMediaItem?.mediaId,
            index = browser.currentMediaItemIndex,
            itemCount = browser.mediaItemCount,
            bufferedPositionMs = browser.bufferedPosition,
            // Only an error that happened while this probe was connected: a service that an earlier
            // test left with an error (the player stays in it until a new queue is prepared) would
            // otherwise fail the next test's first wait.
            error = browser.playerError?.takeIf { errorEvents.get() > 0 }?.let { PlayerFailure.of(it) },
            audio = DecodedFormat.ofPlaying(browser.currentTracks),
        )
    }

    /**
     * E2E-010 addition. The `host:port` the current item streams from, when the controller's copy of
     * the item carries its address; null otherwise (a controller may receive the item without it).
     * Only the authority is returned, never the address: the stream address carries the account's token.
     */
    fun currentItemAuthority(): String? = onMain { browser.currentMediaItem?.localConfiguration?.uri?.authority }

    fun seekTo(positionMs: Long) {
        note("seekTo $positionMs")
        onMain { browser.seekTo(positionMs) }
    }

    fun pause() {
        note("pause")
        onMain { browser.pause() }
    }

    fun play() {
        note("play")
        onMain { browser.play() }
    }

    /**
     * Polls until [condition] holds. Fails fast on a player error (unless [failOnError] is false,
     * for a test that expects one), and on timeout with the last state and the events.
     */
    fun waitFor(
        what: String,
        timeoutMs: Long,
        failOnError: Boolean = true,
        condition: (PlayerSnapshot) -> Boolean,
    ): PlayerSnapshot {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            val last = snapshot()
            if (failOnError && last.error != null) throw AssertionError("player error while waiting for $what: ${last.describe()}; events: ${events()}")
            if (condition(last)) return last
            if (SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("timed out after $timeoutMs ms waiting for $what; last: ${last.describe()}; events: ${events()}")
            }
            Thread.sleep(POLL_MS)
        }
    }

    /** Waits for the state to be ready, the player playing and (when given) that item current. */
    fun waitForPlaying(mediaId: String? = null, timeoutMs: Long = START_TIMEOUT_MS): PlayerSnapshot =
        waitFor("${mediaId ?: "the track"} to play", timeoutMs) {
            it.state == Player.STATE_READY && it.isPlaying && (mediaId == null || it.mediaId == mediaId)
        }

    /**
     * Waits for the position to reach [positionMs] while playing. A position that is stuck is
     * reported as such, with its cause, as soon as the stuck window has passed, not at the timeout.
     */
    fun waitForPosition(positionMs: Long, timeoutMs: Long = ADVANCE_TIMEOUT_MS, stuckWindowMs: Long = ProgressRule.DEFAULT_WINDOW_MS): PlayerSnapshot {
        ProgressRule.requireDistinguishing(stuckWindowMs, ProgressRule.DEFAULT_MIN_ADVANCE_FRACTION)
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        val samples = ArrayList<PositionSample>()
        var item: String? = null
        while (true) {
            val last = snapshot()
            val now = SystemClock.elapsedRealtime()
            if (last.error != null) throw AssertionError("player error while waiting for position $positionMs ms: ${last.describe()}; events: ${events()}")
            if (last.isPlaying && last.positionMs >= positionMs) return last
            if (last.mediaId != item) {
                samples.clear()
                item = last.mediaId
            }
            samples += PositionSample(now, last.positionMs)
            while (samples.size > 1 && now - samples[1].atMs >= stuckWindowMs) samples.removeAt(0)
            if (samples.size > 1 && now - samples.first().atMs >= stuckWindowMs && ProgressRule.stuck(samples)) {
                throw AssertionError(stuckMessage("while waiting for position $positionMs ms", samples, last))
            }
            if (now > deadline) {
                throw AssertionError("timed out after $timeoutMs ms waiting for position $positionMs ms; last: ${last.describe()}; events: ${events()}")
            }
            Thread.sleep(POLL_MS)
        }
    }

    /**
     * Watches the position for [windowMs] of wall time (the first sample opens the window) and fails
     * when it advanced by less than [minAdvanceFraction] of it: "position stuck at X ms", with the
     * cause (paused, buffering, ended, playing but not advancing), the buffer ahead and the events.
     * A change of item restarts the window. Do not seek during the window. Fails on a player error.
     *
     * The window must be at most 10 s ([ProgressRule.MAX_WINDOW_MS]) and long enough to tell a stuck
     * player from a working one ([ProgressRule.requireDistinguishing]).
     */
    fun assertAdvancing(
        windowMs: Long = ProgressRule.DEFAULT_WINDOW_MS,
        minAdvanceFraction: Double = ProgressRule.DEFAULT_MIN_ADVANCE_FRACTION,
    ): AdvanceResult {
        ProgressRule.requireDistinguishing(windowMs, minAdvanceFraction)
        val limit = SystemClock.elapsedRealtime() + windowMs * 3
        val samples = ArrayList<PositionSample>()
        var item: String? = null
        while (true) {
            val last = snapshot()
            val now = SystemClock.elapsedRealtime()
            if (last.error != null) throw AssertionError("player error while checking the position advances: ${last.describe()}; events: ${events()}")
            if (last.mediaId != item) {
                samples.clear()
                item = last.mediaId
            }
            samples += PositionSample(now, last.positionMs)
            if (now - samples.first().atMs >= windowMs) {
                if (ProgressRule.stuck(samples, minAdvanceFraction)) throw AssertionError(stuckMessage("over a $windowMs ms window", samples, last))
                val progress = ProgressRule.progress(samples)
                return AdvanceResult(samples.first().positionMs, samples.last().positionMs, progress.wallMs)
            }
            if (now > limit) throw AssertionError("the item kept changing: no $windowMs ms window in ${windowMs * 3} ms; last: ${last.describe()}; events: ${events()}")
            Thread.sleep(POLL_MS)
        }
    }

    /**
     * Seeks to [targetMs], waits for the player to be ready and playing again, then (when
     * [verifyMs] is above 0) checks the position goes on advancing from there with
     * [assertAdvancing]. After a seek the controller shows the target at once, so only the player's
     * own state and the advancing check are evidence that the seek landed. A seek that stalls or
     * fails is reported with the state, the buffer and the error.
     */
    fun seek(targetMs: Long, verifyMs: Long = ProgressRule.DEFAULT_WINDOW_MS, timeoutMs: Long = SEEK_TIMEOUT_MS): SeekResult {
        val before = SystemClock.elapsedRealtime()
        seekTo(targetMs)
        val resumed = waitFor("the player to play again after a seek to $targetMs ms", timeoutMs) {
            it.state == Player.STATE_READY && it.isPlaying && it.positionMs >= targetMs - SEEK_SLACK_MS
        }
        val resumedAfter = SystemClock.elapsedRealtime() - before
        val advance = if (verifyMs > 0) assertAdvancing(verifyMs) else null
        return SeekResult(targetMs, resumedAfter, resumed.positionMs, advance)
    }

    /**
     * Pauses and waits until the pause is real and the position stops changing for [settleMs]. After
     * a pause the controller shows the position the session reported, not an extrapolation, so the
     * returned snapshot is what the real player reached.
     */
    fun pauseAndSettle(settleMs: Long = SETTLE_MS, timeoutMs: Long = SEEK_TIMEOUT_MS): PlayerSnapshot {
        pause()
        waitFor("the pause", timeoutMs) { !it.playWhenReady && !it.isPlaying }
        var reference = snapshot().positionMs
        var since = SystemClock.elapsedRealtime()
        return waitFor("the position to settle after the pause", timeoutMs + settleMs) {
            if (it.positionMs != reference) {
                reference = it.positionMs
                since = SystemClock.elapsedRealtime()
            }
            SystemClock.elapsedRealtime() - since >= settleMs
        }
    }

    /** Fails when the position moves by more than [toleranceMs], or the player plays, during [forMs]. */
    fun assertHeld(forMs: Long = HOLD_MS, toleranceMs: Long = 100): PlayerSnapshot {
        val first = snapshot()
        val end = SystemClock.elapsedRealtime() + forMs
        var last = first
        while (SystemClock.elapsedRealtime() < end) {
            last = snapshot()
            if (last.isPlaying) throw AssertionError("playing although it should be held: ${last.describe()}; events: ${events()}")
            if (kotlin.math.abs(last.positionMs - first.positionMs) > toleranceMs) {
                throw AssertionError("the position moved while held: ${first.positionMs} ms then ${last.positionMs} ms; ${last.describe()}")
            }
            Thread.sleep(POLL_MS)
        }
        return last
    }

    /** Waits until the player has buffered at least [aheadMs] beyond the position (or to the end of the item). */
    fun waitForBuffered(aheadMs: Long, timeoutMs: Long = BUFFER_TIMEOUT_MS): PlayerSnapshot =
        waitFor("$aheadMs ms to be buffered ahead", timeoutMs) {
            it.bufferedAheadMs >= aheadMs || (it.durationMs > 0 && it.bufferedPositionMs >= it.durationMs)
        }

    /** Waits for the current item's selected audio track and returns its format. */
    fun awaitAudioFormat(timeoutMs: Long = FORMAT_TIMEOUT_MS): DecodedFormat =
        waitFor("the selected audio format", timeoutMs) { it.audio != null }.audio!!

    /** Waits for a player error and returns it with its reason. For tests that expect a failure. */
    fun waitForError(timeoutMs: Long = ERROR_TIMEOUT_MS): PlayerFailure =
        waitFor("a player error", timeoutMs, failOnError = false) { it.error != null }.error!!

    /** Fails when the player holds an error. */
    fun assertNoError() {
        val last = snapshot()
        if (last.error != null) throw AssertionError("the player reported an error: ${last.describe()}; events: ${events()}")
    }

    /** The recorded events, newest last, each `<ms since start> <name>`; names and numbers only. */
    fun events(): String = log.toList().takeLast(MAX_EVENTS).joinToString("; ")

    fun note(event: String) {
        val at = SystemClock.elapsedRealtime() - started
        log += "${at}ms $event"
        timedEvents += at to event
    }

    /** The probe's clock now: the unit of the times in [events], [firstEventAfter] and [lastEventAt]. */
    fun nowMs(): Long = SystemClock.elapsedRealtime() - started

    /** When the first event that starts with [prefix] happened at or after [afterMs] on the probe's clock, or null. */
    fun firstEventAfter(prefix: String, afterMs: Long = 0): Long? =
        timedEvents.firstOrNull { it.first >= afterMs && it.second.startsWith(prefix) }?.first

    /** When the last event that starts with [prefix] happened, on the probe's clock, or null. */
    fun lastEventAt(prefix: String): Long? = timedEvents.lastOrNull { it.second.startsWith(prefix) }?.first

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = note("playWhenReady $playWhenReady")

    override fun onPlaybackStateChanged(playbackState: Int) = note("state ${PlayerSnapshot.stateName(playbackState)}")

    override fun onIsPlayingChanged(isPlaying: Boolean) = note("isPlaying $isPlaying")

    override fun onPlayerError(error: PlaybackException) {
        errorEvents.incrementAndGet()
        note("error ${error.errorCodeName}")
    }

    override fun onTracksChanged(tracks: Tracks) = note("tracks changed")

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) = note("discontinuity reason=$reason from=${oldPosition.positionMs} to=${newPosition.positionMs}")

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) =
        note("transition reason=$reason mediaId=${mediaItem?.mediaId}")

    /**
     * Stops playback and releases the controller, both on the main thread (Media3 throws
     * `IllegalStateException`, "called from a wrong thread", otherwise). Safe when [connect] never
     * completed and when called twice. A service that is already gone (the state reset stops it) is
     * not an error: the calls are skipped on a controller that is not connected.
     */
    override fun close() {
        if (!::browser.isInitialized || closed) return
        closed = true
        try {
            onMain {
                browser.removeListener(this)
                if (browser.isConnected) {
                    browser.stop()
                    browser.clearMediaItems()
                }
            }
        } finally {
            onMain { MediaBrowser.releaseFuture(future) }
        }
    }

    private fun stuckMessage(context: String, samples: List<PositionSample>, last: PlayerSnapshot): String {
        val progress = ProgressRule.progress(samples)
        val positions = samples.map { it.positionMs }
        return "position stuck at ${last.positionMs} ms $context: advanced ${progress.advancedMs} ms in ${progress.wallMs} ms " +
            "(positions seen ${positions.min()} to ${positions.max()} ms); cause=${StallCause.of(last)}; ${last.describe()}; events: ${events()}"
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 20_000L
        const val START_TIMEOUT_MS = 45_000L
        const val ADVANCE_TIMEOUT_MS = 20_000L
        const val SEEK_TIMEOUT_MS = 10_000L
        const val BUFFER_TIMEOUT_MS = 20_000L
        const val FORMAT_TIMEOUT_MS = 10_000L
        const val ERROR_TIMEOUT_MS = 30_000L
        const val SEEK_SLACK_MS = 500L
        const val SETTLE_MS = 1_000L
        const val HOLD_MS = 1_500L
        const val POLL_MS = 100L
        const val MAX_EVENTS = 40
    }
}
