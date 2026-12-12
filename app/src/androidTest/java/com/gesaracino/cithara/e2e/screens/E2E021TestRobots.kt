package com.gesaracino.cithara.e2e.screens

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Player
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.App
import com.gesaracino.cithara.e2e.support.PlaybackProbe
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.PlayQueue
import java.util.concurrent.CopyOnWriteArrayList

/*
 * E2E-021 (offline playback, delivery, restarts and flapping): the helpers of the suite that the shared robots do not
 * have. They live in a file of their own, next to `E2E020TestRobots.kt` (`FaultProxy`, `StatusChip`, `Messages`),
 * `E2E018TestRobots.kt` (`FirewallOutage`) and `E2E015TestRobots.kt` (`ServerOutage`, `Airplane`), which stay as they are.
 *
 * - [CountedOutage]: the server's port refused on and off (as [ServerOutage] does) with a **count-only rule in front of
 *   the refusing one**, so that every new connection the app tries is counted, refused or not. The flapping case's bound on
 *   requests is read from it.
 * - [SynCounter]: the same count-only rule alone (no refusal), for "nothing was tried" checks.
 * - [QueueWatch]: when the queue's current item changed and where the previous one was left (a skip, a transition).
 * - [QueueAddresses]: what kind of address each queued item has (`stream`, `download`), never the address itself.
 * - [MediaNotice]: the texts and the buttons of the app's own notifications (the offline notice of OUX-3.04 is the media
 *   notification's content text).
 * - [MediaSessionDump]: the playback state of the app's media session as `dumpsys media_session` prints it (PLB-11).
 * - [RevalidatorLog]: the "back online" passes of the app's `ReconnectRevalidator`, from the device log (CON-20).
 * - [OutboxServer]: what a case reads and sets on the server through the app's own client (ratings, playlists, the saved
 *   queue, a star), for the cases that check delivery.
 *
 * Nothing here prints an address, a media item or a credential: a message names ids of views, counts, states and times.
 */

// ---- The server's port, refused and counted

/**
 * The server's port refused on and off, with a counter of the connections the app tries to open.
 *
 * Two rules in the `OUTPUT` chain, in this order: first a rule with no target (`--syn`: only the packet that opens a
 * connection) that counts, then, while the server is refused, the reset rule of [ServerOutage] (`REJECT --reject-with
 * tcp-reset`). A rule with no target counts the packet and lets it go on to the next rule, so a refused attempt is counted
 * once. [refuse] puts the refusing rule at position 2 (behind the counter), which [ServerOutage] cannot (it inserts at the
 * head); that is why this class exists. [remove] takes both rules out, safe to call twice: a case calls it in a `finally`
 * and the teardown calls it again.
 *
 * It counts **connections, not requests**: HTTP keep-alive reuses a connection for several requests, but a refusal
 * resets the connections that are open, so each pass of requests after a refusal opens new ones. The count is therefore a
 * floor for the number of requests of a burst and a good measure of how many times the app reached for the server.
 */
internal class CountedOutage(private val port: Int) {
    private val counterSpec = "-p tcp --syn -d $HOST --dport $port"
    private val refuseSpec = "-p tcp -d $HOST --dport $port -j REJECT --reject-with tcp-reset"

    /** Puts the counter in at the head of the chain (once). */
    fun install() {
        if (!counterListed()) DeviceRoot.run("iptables -w -I OUTPUT 1 $counterSpec")
        check(counterListed()) { "the counting rule was not accepted by the device" }
    }

    /** Refuses the server's port (behind the counter). */
    fun refuse() {
        check(counterListed()) { "install the counter before refusing the port: the refusing rule goes behind it" }
        if (!refusing()) DeviceRoot.run("iptables -w -I OUTPUT 2 $refuseSpec")
        check(refusing()) { "the rule that refuses the server was not accepted by the device" }
    }

    /** Lets the server's port through again; the counter stays. */
    fun allow() {
        var guard = 0
        while (refusing() && guard++ < MAX_RULES) DeviceRoot.run("iptables -w -D OUTPUT $refuseSpec")
    }

    /** Takes both rules out. */
    fun remove() {
        allow()
        var guard = 0
        while (counterListed() && guard++ < MAX_RULES) DeviceRoot.run("iptables -w -D OUTPUT $counterSpec")
    }

    fun isRefusing(): Boolean = refusing()

    /** The connections the app tried to open to the server since [install] (refused or not). */
    fun connections(): Long = packetsOf { columns, line -> columns.getOrNull(2) == "tcp" && "flags:" in line }

    /** The connections the refusing rule turned away since it was put in (it is a new rule at every [refuse]). */
    fun refused(): Long = packetsOf { columns, _ -> columns.getOrNull(2) == "REJECT" }

    private fun counterListed(): Boolean = listing().any { "--tcp-flags" in it && "--dport $port" in it && "-j" !in it }

    private fun refusing(): Boolean = listing().any { "--dport $port" in it && "-j REJECT" in it }

    private fun listing(): List<String> = DeviceRoot.run("iptables -S OUTPUT").lines().filter { HOST in it && "-A OUTPUT" in it }

    private fun packetsOf(mine: (List<String>, String) -> Boolean): Long {
        for (line in DeviceRoot.run("iptables -L OUTPUT -n -v -x").lineSequence()) {
            val columns = line.trim().split(Regex("\\s+"))
            if (columns.size < 8 || columns[0].toLongOrNull() == null) continue
            if ("dpt:$port" in line && HOST in line && mine(columns, line)) return columns[0].toLong()
        }
        return 0
    }

    private companion object {
        const val HOST = "10.0.2.2"
        const val MAX_RULES = 5
    }
}

/** The count-only rule alone: how many connections the app tries to open to the server's port while nothing is refused. */
internal class SynCounter(port: Int) {
    private val outage = CountedOutage(port)

    fun start() = outage.install()

    fun connections(): Long = outage.connections()

    fun stop() = outage.remove()
}

// ---- The queue: where it went and where it left

/** One change of the player's position that moved it between queue items or within one. */
internal data class QueueMove(
    val atMs: Long,
    val fromIndex: Int,
    val fromPositionMs: Long,
    val toIndex: Int,
    /** `Player.DISCONTINUITY_REASON_*`: AUTO_TRANSITION (0), SEEK (1), SKIP (4), REMOVE (5), INTERNAL (6). */
    val reason: Int,
)

/**
 * Records every position discontinuity of the probe's controller with its time since [start] (an item that ended into the
 * next one, a skip, a seek): which item was left at which position, and which one became current. A listener on the
 * controller, added and removed on the main thread (the controller's owner) like [ErrorWatch].
 */
internal class QueueWatch(private val probe: PlaybackProbe) : Player.Listener {
    private val moves = CopyOnWriteArrayList<QueueMove>()
    private var begin = 0L
    private var watching = false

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

    fun moves(): List<QueueMove> = moves.toList()

    /** Times (ms since [start]) at which the item at [index] became current. */
    fun arrivalsAt(index: Int): List<Long> = moves.filter { it.toIndex == index && it.fromIndex != index }.map { it.atMs }

    /** The moves that left the item at [index] for another one. */
    fun departuresFrom(index: Int): List<QueueMove> = moves.filter { it.fromIndex == index && it.toIndex != index }

    fun describe(): String = moves.joinToString("; ") { "${it.atMs}ms ${it.fromIndex}@${it.fromPositionMs}->${it.toIndex} reason ${it.reason}" }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        moves += QueueMove(
            atMs = SystemClock.elapsedRealtime() - begin,
            fromIndex = oldPosition.mediaItemIndex,
            fromPositionMs = oldPosition.positionMs,
            toIndex = newPosition.mediaItemIndex,
            reason = reason,
        )
    }
}

/** What kind of address each queued item carries: the last path segment of its `rest/<kind>` address, never the address. */
internal object QueueAddresses {
    fun kinds(probe: PlaybackProbe): List<String?> {
        var kinds: List<String?> = emptyList()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val browser = probe.future.get()
            kinds = (0 until browser.mediaItemCount).map { index ->
                val address = browser.getMediaItemAt(index).requestMetadata.mediaUri ?: browser.getMediaItemAt(index).localConfiguration?.uri
                address?.path?.substringAfterLast('/')?.removeSuffix(".view")
            }
        }
        return kinds
    }
}

// ---- The notification and the media session (the offline notice, PLB-11)

/** The app's own notifications, as the notification manager lists them for the app (API 23 and later). */
internal object MediaNotice {
    private val manager get() = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /** The content text of every notification the app has up. The media notification's is the artist, or the offline notice. */
    fun texts(): List<String> =
        manager.activeNotifications.mapNotNull { it.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() }

    fun isShown(text: String): Boolean = texts().any { it == text }

    /** Waits until a notification carries exactly [text]; fails with the texts it found (no media item: the artist and the notice only). */
    fun await(text: String, timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!isShown(text)) {
            if (SystemClock.elapsedRealtime() > deadline) Ui.fail("timed out after $timeoutMs ms waiting for the notification text \"${Ui.safe(text)}\"; the app's notifications say ${texts().map { Ui.safe(it) }}")
            Thread.sleep(POLL_MS)
        }
    }

    /** The titles of the buttons of the media notification (the one that carries a media session): "Pause" or "Play", "Next", ... */
    fun mediaActionTitles(): List<String> {
        val media = manager.activeNotifications.map { it.notification }.firstOrNull { it.extras.containsKey("android.mediaSession") } ?: return emptyList()
        return media.actions.orEmpty().mapNotNull { it.title?.toString() }
    }

    private const val POLL_MS = 250L
}

/** The playback state of the app's media session as the platform lists it (`dumpsys media_session`). */
internal object MediaSessionDump {
    /** `PlaybackState.STATE_*` by number, as `dumpsys` prints it. */
    private val NAMES = mapOf(0 to "NONE", 1 to "STOPPED", 2 to "PAUSED", 3 to "PLAYING", 4 to "FAST_FORWARDING", 5 to "REWINDING", 6 to "BUFFERING", 7 to "ERROR", 8 to "CONNECTING", 9 to "SKIPPING_TO_PREVIOUS", 10 to "SKIPPING_TO_NEXT", 11 to "SKIPPING_TO_QUEUE_ITEM")

    /** The state number of the app's session, or null when the dump has none for the app (no session, or the format is another). */
    fun stateOfApp(): Int? {
        val dump = Shell.run("dumpsys media_session")
        val own = dump.indexOf("package=${Ui.packageName}")
        if (own < 0) return null
        val window = dump.substring(own, minOf(dump.length, own + WINDOW))
        return Regex("PlaybackState \\{state=(?:[A-Z_]+\\()?(\\d+)").find(window)?.groupValues?.get(1)?.toIntOrNull()
    }

    fun nameOf(state: Int?): String = if (state == null) "none" else NAMES[state] ?: "state $state"

    /** True for the states in which a controller shows "Pause": the session says the player is, or is about to be, playing. */
    fun isPlayingLike(state: Int?): Boolean = state == 3 || state == 6

    private const val WINDOW = 4_000
}

// ---- The revalidation passes, from the device log (CON-20)

/**
 * The "back online" passes of `ReconnectRevalidator`: one debug line per rise of the reconnect count ("back online: keys=N
 * forced=F normal=M"), tag `ReconnectRevalidator`. A case writes a marker line with the same tag and counts the pass lines
 * after it, so the count does not depend on how much the log holds before. The log is read with the shell (the test's shell
 * user may read it); it is never cleared, the run's own per-test log is made from it.
 */
internal object RevalidatorLog {
    const val TAG = "ReconnectRevalidator"

    /** Writes a marker line and returns its text. */
    fun mark(label: String): String {
        val marker = "e2e021-mark-$label-${System.nanoTime()}"
        Log.d(TAG, marker)
        // The log is written asynchronously: wait until the marker can be read, so that nothing that follows lands before it.
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (SystemClock.elapsedRealtime() < deadline && marker !in lines()) Thread.sleep(100)
        if (marker !in lines()) throw AssertionError("the revalidation marker $marker could not be read back from the device log within 5 s")
        return marker
    }

    /**
     * The pass lines written after [marker] and before [until] (the end of the log when null): "back online: keys=N forced=F
     * normal=M", one per revalidator per rise. **A marker that is not in the log fails** (the log buffer lost it, or it was
     * never written): a count taken from nothing must not read as "no pass" (P4-J-09).
     */
    fun passesSince(marker: String, until: String? = null): List<String> {
        val all = lines()
        val at = all.lastIndexOf(marker)
        if (at < 0) throw AssertionError("the revalidation marker $marker is missing from the device log, so its passes cannot be counted")
        val end = if (until == null) all.size else all.lastIndexOf(until).also {
            if (it < 0) throw AssertionError("the revalidation marker $until is missing from the device log, so the passes before it cannot be counted")
        }
        return all.subList(at + 1, maxOf(at + 1, end)).filter { it.startsWith("back online") }
    }

    /** The number of keys of a pass line. */
    fun keysOf(pass: String): Int = Regex("keys=(\\d+)").find(pass)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    private fun lines(): List<String> = Shell.run("logcat -d -v raw -s $TAG:D").lines().map { it.trim() }.filter { it.isNotEmpty() }
}

// ---- What the case reads and sets on the server

/**
 * The server side of the delivery cases: the app's own client, signed in as the run's account by the provisioner, through
 * [ServerFacts]. A failure names the operation and the status, never a request. Used to read what a change made offline did
 * on the server after the network returned, and to put back what the case changed.
 */
internal class OutboxServer {
    private val facts = ServerFacts()
    private val client get() = App.getSubsonicClientInstance(false)

    fun songsOf(album: String): List<Child> = facts.songsOf(facts.albumNamed(album).id!!).sortedWith(compareBy({ it.discNumber ?: 1 }, { it.track ?: 0 }))

    /** The song with this title, preferring the one of [artist] when several share the title. */
    fun song(title: String, artist: String? = null): Child {
        val found = facts.ok("search3", client.searchingClient.search3(title, 20, 0, 0, 0, 0, 0)).searchResult3?.songs.orEmpty().filter { it.title == title }
        return found.firstOrNull { artist == null || it.artist == artist } ?: found.firstOrNull() ?: throw AssertionError("the dataset song is not on the server")
    }

    /**
     * The first song of the album called [albumTitle] among the artist's `getArtist` albums. A fixed title is used because
     * `getArtist` also lists compilations that Navidrome splits per track artist ("Appears On" on the artist page).
     */
    fun firstSongOfAlbumOf(artistId: String, albumTitle: String): Child {
        val album = facts.ok("getArtist", client.browsingClient.getArtist(artistId)).artist?.albums.orEmpty().firstOrNull { it.name == albumTitle }
            ?: throw AssertionError("the artist has no album \"$albumTitle\" on the server")
        return facts.songsOf(album.id!!).first()
    }

    fun artistNamed(name: String) = facts.artistNamed(name)

    // ---- ratings and stars

    fun rating(songId: String): Int = facts.ok("getSong", client.browsingClient.getSong(songId)).song?.userRating ?: 0

    fun setRating(songId: String, stars: Int) {
        facts.any(client.mediaAnnotationClient.setRating(songId, stars))
    }

    fun isArtistStarred(artistId: String): Boolean =
        facts.ok("getStarred2", client.albumSongListClient.getStarred2()).starred2?.artists.orEmpty().any { it.id == artistId }

    fun setArtistStarred(artistId: String, starred: Boolean) {
        val annotation = client.mediaAnnotationClient
        facts.any(if (starred) annotation.star(null, null, artistId) else annotation.unstar(null, null, artistId))
    }

    // ---- playlists

    fun createPlaylist(name: String, ids: List<String>): String {
        val answer = facts.ok("createPlaylist", client.playlistClient.createPlaylist(null, name, ArrayList(ids)))
        return answer.playlist?.id ?: playlistNamed(name) ?: throw AssertionError("the server lists no playlist after createPlaylist")
    }

    fun playlistNamed(name: String): String? =
        facts.ok("getPlaylists", client.playlistClient.getPlaylists()).playlists?.playlists.orEmpty().firstOrNull { it.name == name }?.id

    fun entryIds(playlistId: String): List<String> =
        facts.ok("getPlaylist", client.playlistClient.getPlaylist(playlistId)).playlist?.entries.orEmpty().map { it.id }

    fun deletePlaylistsStartingWith(prefix: String) {
        for (playlist in facts.ok("getPlaylists", client.playlistClient.getPlaylists()).playlists?.playlists.orEmpty()) {
            if (playlist.name.orEmpty().startsWith(prefix)) facts.any(client.playlistClient.deletePlaylist(playlist.id))
        }
    }

    // ---- the saved queue

    fun playQueue(): PlayQueue? = runCatching { facts.ok("getPlayQueue", client.bookmarksClient.getPlayQueue()).playQueue }.getOrNull()

    fun savePlayQueue(ids: List<String>, current: String?, positionMs: Long) {
        facts.any(client.bookmarksClient.savePlayQueue(ArrayList(ids), current, positionMs))
    }
}
