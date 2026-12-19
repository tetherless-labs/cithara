package com.gesaracino.cithara.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.media3contract.KnownUpstreamDefect
import com.gesaracino.cithara.media3contract.Media3ContractRule
import com.gesaracino.cithara.util.PlaybackRecoveryPolicy
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/**
 * The controller side on a device, with the real [PlaybackRecovery] and no workaround: every controller of the
 * session (two in-process, or one in-process and one in another process) is told the fatal error once, with the sentence,
 * then the cleared error once. The session's player is the [CarErrorTextPlayer]. Each scenario runs [ITERATIONS] times in
 * one test, every iteration asserted.
 *  - persistent error (the delayed retry: the error stays in the player for a second): blocking, it is Media3's documented
 *    contract;
 *  - immediate retry (the error is cleared in the next message): [KnownUpstreamDefect] UD-1, the Media3 controllers are
 *    not told an error cleared before the session's coalesced dispatch. Cithara does not depend on it.
 */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class CarErrorTextControllerRetryTest {
    @get:Rule
    val contract = Media3ContractRule()

    private companion object {
        const val ITERATIONS = 10
        const val SENTENCE = "the sentence"

        /** Logcat tag of each controller's received events, per iteration (event names only), readable when the test is skipped. */
        const val EVIDENCE_TAG = "UD1-EVIDENCE"
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val main = Looper.getMainLooper()

    private class LivePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        var state = Player.STATE_IDLE
        var wantsToPlay = false
        var error: PlaybackException? = null
        var uri = "https://example.org/a"

        override fun getState(): State = State.Builder()
            .setAvailableCommands(
                Player.Commands.Builder().addAll(
                    Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP, Player.COMMAND_GET_TIMELINE,
                    Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_METADATA,
                ).build(),
            )
            .setPlaylist(listOf(MediaItemData.Builder("song").setMediaItem(MediaItem.Builder().setMediaId("song").setUri(uri).build()).build()))
            .setPlaybackState(state)
            .setPlayWhenReady(wantsToPlay, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlayerError(error)
            .build()

        override fun handlePrepare(): ListenableFuture<*> {
            error = null
            state = Player.STATE_BUFFERING
            return Futures.immediateVoidFuture()
        }

        override fun handleStop(): ListenableFuture<*> {
            state = Player.STATE_IDLE
            return Futures.immediateVoidFuture()
        }

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            wantsToPlay = playWhenReady
            return Futures.immediateVoidFuture()
        }

        fun commit(block: LivePlayer.() -> Unit) {
            block()
            invalidateState()
        }
    }

    /** One observer's events, in arrival order. */
    private class Observer(val name: String) {
        val log = CopyOnWriteArrayList<String>()
    }

    private val sessionId = "controller-retry-${UUID.randomUUID()}"
    private var session: MediaSession? = null
    private val controllers = mutableListOf<MediaController>()
    private var remoteConnection: ServiceConnection? = null
    private var remote: Messenger? = null

    private fun <T> onMain(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }

    private fun until(timeoutMs: Long = 10_000, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(10)
        }
        return condition()
    }

    private fun inProcessObserver(name: String): Observer {
        val observer = Observer(name)
        val future = onMain { MediaController.Builder(context, session!!.token).buildAsync() }
        check(until { future.isDone }) { "$name connects" }
        val controller = future.get()
        controllers += controller
        onMain {
            controller.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) { observer.log += "state:$playbackState" }
                override fun onPlayerError(error: PlaybackException) { observer.log += "onError:${error.message}/${error.errorCode}" }
                override fun onPlayerErrorChanged(error: PlaybackException?) {
                    observer.log += if (error == null) "changed:null" else "changed:${error.message}/${error.errorCode}"
                }
            })
        }
        return observer
    }

    /** A controller in the `:remote` process, whose events come back as messages. Null when the process cannot be started. */
    private fun remoteObserver(): Observer? {
        val observer = Observer("remote")
        val replies = Messenger(Handler(Looper.getMainLooper()) { msg ->
            if (msg.what == RemoteControllerService.MSG_EVENT) {
                observer.log += msg.data.getString(RemoteControllerService.KEY_EVENT)!!
            }
            true
        })
        val bound = AtomicReference<Messenger?>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) { bound.set(Messenger(service)) }
            override fun onServiceDisconnected(name: ComponentName) {}
        }
        val testContext = instrumentation.context
        // Signature-protected service of the test package: this (instrumented) process holds the test manifest's permission.
        // The service finds the APKs to load by itself; the intent carries only the component.
        val intent = Intent().setComponent(ComponentName(testContext, RemoteControllerService::class.java))
        if (!testContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)) return null
        remoteConnection = connection
        if (!until(15_000) { bound.get() != null }) return null
        remote = bound.get()
        val message = Message.obtain(null, RemoteControllerService.MSG_CONNECT).apply {
            replyTo = replies
            data = android.os.Bundle().apply { putBundle(RemoteControllerService.KEY_TOKEN, session!!.token.toBundle()) }
        }
        remote!!.send(message)
        if (!until(15_000) { "connected" in observer.log }) return null
        observer.log.clear()
        return observer
    }

    /**
     * One failure and its recovery by the real [PlaybackRecovery] (network up, `Handler(mainLooper)`), no workaround.
     * [delayed] spends the policy's immediate first retry, so this error gets the delayed retry and stays in the player for
     * a second; otherwise the retry is the immediate one, posted from the error callback. Returns each observer's events.
     */
    private fun drive(
        live: LivePlayer, observers: List<Observer>, iteration: Int, delayed: Boolean,
    ): List<Pair<Observer, List<String>>> {
        observers.forEach { it.log.clear() }
        val failure = PlaybackException("Source error", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        lateinit var listener: Player.Listener
        lateinit var recovery: PlaybackRecovery
        onMain {
            val policy = PlaybackRecoveryPolicy(SystemClock::elapsedRealtime)
            if (delayed) check(policy.nextRetry() is PlaybackRecoveryPolicy.Verdict.RetryNow) { "the first retry is spent" }
            recovery = PlaybackRecovery(Handler(main), { true }, policy = policy)
            listener = object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) = recovery.onPlayerError(live, error)
                override fun onPlaybackStateChanged(playbackState: Int) = recovery.onPlaybackStateChanged(live, playbackState)
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = recovery.onPlayWhenReadyChanged(live)
            }
            live.addListener(listener)
            live.commit { state = Player.STATE_IDLE; error = failure }
        }
        if (delayed) {
            // The error persists until the delayed retry: every controller is told it while it is still there.
            assertTrue("iteration $iteration: the error reaches every controller", until { observers.all { o -> o.log.any { it.startsWith("onError:") } } })
        }
        // The retry's BUFFERING arrives by itself; READY is the player's own, later.
        assertTrue("iteration $iteration: BUFFERING after the error", until { observers.all { o -> o.log.any { it == "state:${Player.STATE_BUFFERING}" } } })
        Thread.sleep(50)
        onMain { live.commit { state = Player.STATE_READY } }
        assertTrue("iteration $iteration: READY", until { observers.all { o -> o.log.lastOrNull() == "state:${Player.STATE_READY}" } })
        Thread.sleep(50)
        onMain { live.removeListener(listener); recovery.release() }

        return observers.map { it to it.log.toList() }
    }

    private fun scenario(live: LivePlayer, observers: List<Observer>, delayed: Boolean) {
        repeat(ITERATIONS) { i ->
            // Both controllers' records are collected first (and logged), then checked: the other process's controller first,
            // so a failure of the in-process one cannot hide what the remote one received.
            val records = drive(live, observers, i, delayed)
            for ((o, log) in records) Log.i(EVIDENCE_TAG, "${if (delayed) "persistent" else "immediate"} iteration $i ${o.name}: $log")
            for ((o, log) in records.sortedBy { it.first.name != "remote" }) assertIteration(o.name, log, i)
        }
    }

    private fun assertIteration(name: String, log: List<String>, iteration: Int) {
        val code = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        val who = "iteration $iteration, $name: $log"
        assertEquals("$who one onPlayerError", listOf("onError:$SENTENCE/$code"), log.filter { it.startsWith("onError:") })
        assertEquals("$who one non-null change", listOf("changed:$SENTENCE/$code"), log.filter { it.startsWith("changed:") && it != "changed:null" })
        assertEquals("$who cleared once", 1, log.count { it == "changed:null" })
        val error = log.indexOf("onError:$SENTENCE/$code")
        val buffering = log.indexOf("state:${Player.STATE_BUFFERING}")
        assertTrue("$who the error comes before BUFFERING", error in 0 until buffering)
        assertTrue("$who the cleared error follows the error", log.indexOf("changed:null") > error)
        assertTrue("$who READY last", log.last() == "state:${Player.STATE_READY}")
    }

    private fun start(): LivePlayer {
        val live = LivePlayer()
        onMain {
            val wrapper = CarErrorTextPlayer(live) { SENTENCE }
            session = MediaSession.Builder(context, wrapper).setId(sessionId).build()
            live.commit { wantsToPlay = true; state = Player.STATE_BUFFERING }
            live.commit { state = Player.STATE_READY }
        }
        return live
    }

    private fun inProcessPair(): List<Observer> = listOf(inProcessObserver("controller-1"), inProcessObserver("controller-2"))

    private fun remotePair(): List<Observer> {
        val local = inProcessObserver("controller-1")
        val remote = remoteObserver()
        check(remote != null) { "the :remote controller connected" }
        return listOf(local, remote)
    }

    /** Blocking: a persistent error (the delayed retry) reaches both in-process controllers once, in every iteration. */
    @Test
    fun persistentError_inProcessControllers_everyIterationGetsTheErrorOnce() {
        val live = start()
        val observers = inProcessPair()
        Thread.sleep(300)
        scenario(live, observers, delayed = true)
    }

    /** Blocking: the same for an in-process controller and a controller of another process. */
    @Test
    fun persistentError_aControllerInAnotherProcess_everyIterationGetsTheErrorOnce() {
        val live = start()
        val observers = remotePair()
        Thread.sleep(300)
        scenario(live, observers, delayed = true)
    }

    @KnownUpstreamDefect(
        id = "UD-1",
        issue = "androidx/media issue not yet filed",
        affectedMedia3Versions = ["1.9.2", "1.11.1"],
        summary = "fatal error not reported to MediaControllers when cleared before the session's coalesced dispatch",
        // assertIteration(): the controller was not told the error (its first assertion); every other check blocks.
        expectedFailureMessage = "^iteration \\d+, \\S+: .* one onPlayerError expected:<\\[onError:.*\\]> but was:<\\[\\]>$",
    )
    @Test
    fun immediateRetry_inProcessControllers_everyIterationGetsTheErrorOnceBeforeBufferingThenTheClearedError() {
        val live = start()
        val observers = inProcessPair()
        Thread.sleep(300)
        scenario(live, observers, delayed = false)
    }

    @KnownUpstreamDefect(
        id = "UD-1",
        issue = "androidx/media issue not yet filed",
        affectedMedia3Versions = ["1.9.2", "1.11.1"],
        summary = "fatal error not reported to MediaControllers when cleared before the session's coalesced dispatch",
        // assertIteration(): the controller was not told the error (its first assertion); every other check blocks.
        expectedFailureMessage = "^iteration \\d+, \\S+: .* one onPlayerError expected:<\\[onError:.*\\]> but was:<\\[\\]>$",
    )
    @Test
    fun immediateRetry_aControllerInAnotherProcess_everyIterationGetsTheErrorOnceBeforeBufferingThenTheClearedError() {
        val live = start()
        val observers = remotePair()
        Thread.sleep(300)
        scenario(live, observers, delayed = false)
    }

    @After
    fun release() {
        onMain {
            controllers.forEach { runCatching { it.release() } }
            session?.release()
        }
        runCatching { remote?.send(Message.obtain(null, RemoteControllerService.MSG_RELEASE)) }
        remoteConnection?.let { runCatching { instrumentation.context.unbindService(it) } }
    }
}
