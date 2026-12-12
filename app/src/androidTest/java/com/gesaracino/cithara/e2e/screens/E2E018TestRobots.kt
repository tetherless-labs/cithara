package com.gesaracino.cithara.e2e.screens

import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.offline.Download
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.e2e.support.PlaybackProbe
import com.gesaracino.cithara.repository.DownloadRepository
import com.gesaracino.cithara.util.DownloadUtil
import java.util.concurrent.CopyOnWriteArrayList

/*
 * E2E-018: the helpers of the network interruption suite that the shared robots do not have. They live
 * here, in a file of their own, so that the suite adds nothing to `e2e/screens` and `e2e/support`.
 *
 * - [FirewallOutage]: a firewall rule on the emulator that makes one server unreachable in one of three ways
 *   (refused at once, silent, or cut after some bytes of a connection), put in through `su` from the
 *   instrumentation like E2E-013's `ServerBlocker`, and always taken out again;
 * - [ErrorWatch]: counts the player's errors, with their time, on a controller of its own;
 * - [DownloadProbe]: what the download manager and the download table hold for one song;
 * - [terminalNotificationTitle]: the title of the download service's closing notification.
 *
 * Nothing here puts an address, a user name, a secret, a token or a cache key in a message.
 */

// ---- The server, made unreachable

/** How a [FirewallOutage] makes the server unreachable. */
internal enum class OutageKind(val label: String) {
    /** The connection is refused at once (a reset): the server is "down". */
    RESET("refused"),

    /** The packets are dropped: nothing answers, a connection waits for its timeout (a server that "hangs"). */
    STALL("stalled"),

    /** A connection works until it has carried some bytes from the server, then it is reset: a stream cut in the middle. */
    CUT_AFTER_BYTES("cut after some bytes"),
}

/**
 * A firewall rule of the emulator for the TCP connections to one server port. [begin] puts it in, [end] takes it out
 * (every copy of it) and waits until the port accepts connections again, and does nothing when it is not in: a test calls
 * [end] in a `finally`, and again in its teardown, and the emulator is left with no rule.
 *
 * The rule goes in the OUTPUT chain, so it affects the app's own traffic only and it ends a connection that is open (a
 * stream that is being read is not cut by a rule that only drops new packets of the future: the reset reaches the socket).
 *
 * @param cutBytes for [OutageKind.CUT_AFTER_BYTES]: the bytes of a connection's answer after which it is reset
 */
internal class FirewallOutage(
    private val host: String,
    private val port: Int,
    val kind: OutageKind,
    private val cutBytes: Long = 0,
) {
    private val spec: String = when (kind) {
        OutageKind.RESET -> "-p tcp -d $host --dport $port -j REJECT --reject-with tcp-reset"
        OutageKind.STALL -> "-p tcp -d $host --dport $port -j DROP"
        OutageKind.CUT_AFTER_BYTES ->
            "-p tcp -d $host --dport $port -m connbytes --connbytes $cutBytes: --connbytes-dir reply --connbytes-mode bytes -j REJECT --reject-with tcp-reset"
    }

    /** How long the server took to accept a connection again after the last [end], in ms (null: no rule was in, or it did not). */
    var recoveredAfterMs: Long? = null
        private set

    /** Puts the rule in. Fails when the chain does not list it afterwards. */
    fun begin() {
        if (isActive()) return
        DeviceRoot.run("iptables -w -I OUTPUT $spec")
        check(isActive()) { "the firewall rule (${kind.label}) was not added" }
    }

    /**
     * Takes the rule out, as many times as it is in the chain, and waits (up to [waitMs]) until a connection to the port is
     * accepted again: the next test must not start while the server cannot be reached.
     */
    fun end(waitMs: Long = 60_000) {
        var removed = false
        repeat(MAX_RULES) {
            if (isActive()) {
                DeviceRoot.run("iptables -w -D OUTPUT $spec")
                removed = true
            }
        }
        if (!removed) return
        val begin = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - begin < waitMs) {
            if (accepts()) {
                recoveredAfterMs = SystemClock.elapsedRealtime() - begin
                return
            }
            Thread.sleep(250)
        }
    }

    /** True when the chain lists this rule. */
    fun isActive(): Boolean = DeviceRoot.run("iptables -S OUTPUT").lineSequence().any { matches(it.trim().split(' ')) }

    /**
     * How many packets this rule has matched (the counter of the chain's listing); 0 when it is not in. For
     * [OutageKind.CUT_AFTER_BYTES] it tells how many times a connection was cut.
     */
    fun hits(): Long {
        val listing = DeviceRoot.run("iptables -L OUTPUT -n -v -x")
        for (line in listing.lineSequence()) {
            val columns = line.trim().split(Regex("\\s+"))
            if (columns.size < 3 || columns[0].toLongOrNull() == null) continue
            val mine = when (kind) {
                OutageKind.CUT_AFTER_BYTES -> "connbytes" in line
                OutageKind.RESET -> "REJECT" in columns && "connbytes" !in line
                OutageKind.STALL -> "DROP" in columns
            }
            if (mine && "dpt:$port" in line && host in line) return columns[0].toLong()
        }
        return 0
    }

    private fun matches(tokens: List<String>): Boolean {
        if (tokens.firstOrNull() != "-A" || tokens.getOrNull(1) != "OUTPUT") return false
        val onPort = tokens.indexOf("--dport").let { it >= 0 && tokens.getOrNull(it + 1) == port.toString() }
        if (!onPort || tokens.none { it == host || it == "$host/32" }) return false
        val line = tokens.joinToString(" ")
        return when (kind) {
            OutageKind.CUT_AFTER_BYTES -> "connbytes" in line
            OutageKind.RESET -> "-j REJECT" in line && "connbytes" !in line
            OutageKind.STALL -> line.endsWith("-j DROP")
        }
    }

    private fun accepts(): Boolean = try {
        java.net.Socket().use { it.connect(java.net.InetSocketAddress(host, port), 2_000) }
        true
    } catch (_: java.io.IOException) {
        false
    }

    private companion object {
        const val MAX_RULES = 5
    }
}

// ---- The player's errors, counted

/**
 * Counts the errors the player reports on a controller of its own (added to the probe's browser), each with the time since
 * [start]. [start] and [stop] go through the main thread, the owner of the controller.
 */
internal class ErrorWatch(private val probe: PlaybackProbe) : Player.Listener {
    private val times = CopyOnWriteArrayList<Long>()
    private var begin = 0L
    private var watching = false

    /** How many errors were reported since [start]. */
    val count: Int get() = times.size

    /** The time of each error since [start], in ms. */
    fun timesMs(): List<Long> = times.toList()

    fun start() {
        begin = SystemClock.elapsedRealtime()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            probe.future.get().addListener(this)
            watching = true
        }
    }

    fun stop() {
        if (!watching) return
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            runCatching { probe.future.get().removeListener(this) }
            watching = false
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        times += SystemClock.elapsedRealtime() - begin
    }
}

// ---- Downloads

/** What the download manager (Media3) and the download table (Room) hold for one song, in numbers and names. */
internal object DownloadProbe {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** The manager's record of the song, or null when it has none. */
    fun record(id: String): Download? = runCatching {
        // Media3 knows the download by the active server and the song.
        val requestId = com.gesaracino.cithara.util.DownloadIds.requestId(com.gesaracino.cithara.library.server.ActiveServer.current() ?: "", id)
        DownloadUtil.getDownloadManager(context).downloadIndex.getDownload(requestId)
    }.getOrNull()

    /** The state of the song's download, in words; "none" when the manager has no record. */
    fun stateName(id: String): String = record(id)?.let { stateName(it.state) } ?: "none"

    fun stateName(state: Int): String = when (state) {
        Download.STATE_QUEUED -> "queued"
        Download.STATE_STOPPED -> "stopped"
        Download.STATE_DOWNLOADING -> "downloading"
        Download.STATE_COMPLETED -> "completed"
        Download.STATE_FAILED -> "failed"
        Download.STATE_REMOVING -> "removing"
        Download.STATE_RESTARTING -> "restarting"
        else -> "state $state"
    }

    fun isCompleted(id: String): Boolean = record(id)?.state == Download.STATE_COMPLETED

    fun isFailed(id: String): Boolean = record(id)?.state == Download.STATE_FAILED

    /** The bytes the download has stored (0 without a record). */
    fun bytesOf(id: String): Long = record(id)?.bytesDownloaded ?: 0L

    /** The length of the file as the download learnt it, or -1 when it does not know it yet. */
    fun lengthOf(id: String): Long = record(id)?.contentLength ?: -1L

    /** True when the download table has a row for the song (the Downloads screen lists these). */
    fun hasRow(id: String): Boolean = DownloadRepository().getDownload(id) != null

    /** The line for a failure message: names and numbers only. */
    fun describe(id: String): String =
        "manager: ${stateName(id)}, ${bytesOf(id)} of ${lengthOf(id)} bytes, failure reason ${record(id)?.failureReason ?: "-"}; table row: ${hasRow(id)}"

    /** Waits until the song's download is in [state] (a `Download.STATE_` value); fails with [describe] after [timeoutMs]. */
    fun waitForState(id: String, state: Int, timeoutMs: Long): Long {
        val begin = SystemClock.elapsedRealtime()
        while (record(id)?.state != state) {
            if (SystemClock.elapsedRealtime() - begin > timeoutMs) {
                throw AssertionError("timed out after $timeoutMs ms waiting for the download to be ${stateName(state)}; ${describe(id)}")
            }
            Thread.sleep(100)
        }
        return SystemClock.elapsedRealtime() - begin
    }
}

/**
 * The title of the download service's closing notification (id 2: "Downloads complete" or "Download failed"), or null when
 * none is up. The notification of the transfer in progress has another id.
 */
internal fun terminalNotificationTitle(): String? {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    return manager.activeNotifications.firstOrNull { it.id == TERMINAL_NOTIFICATION_ID }
        ?.notification?.extras?.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString()
}

/** `DownloaderService.TERMINAL_NOTIFICATION_ID`, which is package-private. */
private const val TERMINAL_NOTIFICATION_ID = 2

/** True when the Download entry of the open song menu is shown (the song is not on the device). */
internal fun songMenuOffersDownload(): Boolean = Ui.isShown(Ui.id("download_text_view"))
