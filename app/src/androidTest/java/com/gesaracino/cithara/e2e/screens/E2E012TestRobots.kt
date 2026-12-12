package com.gesaracino.cithara.e2e.screens

import android.content.Context
import android.graphics.Point
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiObject2
import com.bumptech.glide.Glide
import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.gesaracino.cithara.R
import com.gesaracino.cithara.e2e.support.PlaybackProbe
import com.gesaracino.cithara.glide.IPv6StringLoader
import com.gesaracino.cithara.ui.dialog.TrackInfoDialog
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/*
 * E2E-012: the helpers of the playback and artwork suite that the shared robots do not have. They live
 * here, in a file of their own, so that the suite adds nothing to `e2e/screens` and `e2e/support`
 * (another end-to-end suite is written at the same time).
 *
 * - [CoverRecorder]: what the app asks the server for as a cover, seen on the wire's side of Glide.
 * - [queueOf], [QueueEntry]: the live queue of the player, with each item's metadata.
 * - robot extensions: the queue sheet, the cover pager, the time bar, the format chip and the track
 *   info, the artist and album line of the player, a song row's menu, a Settings list option.
 *
 * Nothing here puts an address, a user name, a secret or a token in a message: the recorder keeps
 * the cover id and the size of a request and never its query string.
 */

// ---- Covers on the wire

/**
 * One request for an image that the app made to a server: the operation (`getCoverArt`), the `id` and
 * `size` it carried (the credentials of the query are never kept), and how it ended.
 */
internal class CoverFetch(val operation: String, val id: String?, val size: String?) {
    @Volatile
    var result: String = "pending"

    val succeeded: Boolean get() = result == "ok"

    override fun toString(): String = "$operation id=${id ?: "none"} size=${size ?: "original"} -> $result"
}

/**
 * Records every image the app fetches from a server, as it goes to the network. It takes the place of
 * Glide's `String` to `InputStream` loader (the one the app registers, [IPv6StringLoader]) with a
 * wrapper around a loader built in the same way, and notes a request when the fetcher runs. Glide
 * calls a fetcher only when the image is not in its disk cache, so a cached cover is not a request,
 * as on the wire. Both the lists and pages and the media session's artwork (the notification, the
 * lock screen) load through it.
 *
 * [install] before the screens start, [remove] at the end (the app's loader is put back). The
 * recorder sees the whole process, which is the app's: another test's requests are not in it.
 */
internal class CoverRecorder {
    private val all = CopyOnWriteArrayList<CoverFetch>()
    private var installed = false

    fun install() {
        if (installed) return
        val registry = Glide.get(context()).registry
        registry.replace(String::class.java, InputStream::class.java, RecordingFactory(IPv6StringLoader.Factory()))
        installed = true
    }

    fun remove() {
        if (!installed) return
        installed = false
        Glide.get(context()).registry.replace(String::class.java, InputStream::class.java, IPv6StringLoader.Factory())
    }

    fun clear() = all.clear()

    /** Every image request since [clear], in order. */
    fun fetches(): List<CoverFetch> = all.toList()

    /** The `getCoverArt` requests since [clear]. */
    fun covers(): List<CoverFetch> = all.filter { it.operation == "getCoverArt" }

    /** Waits until a `getCoverArt` request that [matches] has ended well; fails with [what] and the requests seen. */
    fun awaitCover(what: String, timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS, matches: (CoverFetch) -> Boolean): CoverFetch {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            covers().firstOrNull { matches(it) && it.succeeded }?.let { return it }
            if (SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("timed out after $timeoutMs ms waiting for $what; the covers asked for: ${summary()}; ${detail()}")
            }
            Thread.sleep(POLL_MS)
        }
    }

    /** The requests in one line: how many, and the sizes they carried. No ids, no addresses. */
    fun summary(): String {
        val covers = covers()
        val sizes = covers.groupingBy { it.size ?: "original" }.eachCount()
        return "${covers.size} requests, sizes $sizes, ${covers.count { it.result.startsWith("failed") }} failed"
    }

    /** The requests one by one (cover ids are not secrets): for a failure message. */
    fun detail(): String = covers().takeLast(12).joinToString("; ") { "${it.id}/${it.size ?: "orig"}/${it.result}" }

    private fun context(): Context = InstrumentationRegistry.getInstrumentation().targetContext

    private inner class RecordingFactory(private val inner: ModelLoaderFactory<String, InputStream>) : ModelLoaderFactory<String, InputStream> {
        override fun build(multiFactory: MultiModelLoaderFactory): ModelLoader<String, InputStream> =
            RecordingLoader(inner.build(multiFactory))

        override fun teardown() = inner.teardown()
    }

    private inner class RecordingLoader(private val inner: ModelLoader<String, InputStream>) : ModelLoader<String, InputStream> {
        override fun handles(model: String): Boolean = inner.handles(model)

        override fun buildLoadData(model: String, width: Int, height: Int, options: Options): ModelLoader.LoadData<InputStream>? {
            val data = inner.buildLoadData(model, width, height, options) ?: return null
            val url = model.toHttpUrlOrNull()
            val fetch = CoverFetch(
                operation = url?.pathSegments?.lastOrNull() ?: "unknown",
                id = url?.queryParameter("id"),
                size = url?.queryParameter("size"),
            )
            return ModelLoader.LoadData(data.sourceKey, data.alternateKeys, RecordingFetcher(data.fetcher, fetch))
        }
    }

    private inner class RecordingFetcher(private val inner: DataFetcher<InputStream>, private val fetch: CoverFetch) : DataFetcher<InputStream> {
        override fun loadData(priority: Priority, callback: DataFetcher.DataCallback<in InputStream>) {
            all += fetch
            inner.loadData(
                priority,
                object : DataFetcher.DataCallback<InputStream> {
                    override fun onDataReady(data: InputStream?) {
                        fetch.result = "ok"
                        callback.onDataReady(data)
                    }

                    override fun onLoadFailed(e: Exception) {
                        // The exception's message holds an HTTP status or the refusal's code, never the query.
                        val status = Regex("status code: (\\d+)").find(e.message.orEmpty())?.groupValues?.get(1)
                        fetch.result = "failed ${e.javaClass.simpleName}${status?.let { " http=$it" }.orEmpty()}"
                        callback.onLoadFailed(e)
                    }
                },
            )
        }

        override fun cleanup() = inner.cleanup()

        override fun cancel() {
            if (fetch.result == "pending") fetch.result = "cancelled"
            inner.cancel()
        }

        override fun getDataClass(): Class<InputStream> = inner.dataClass

        override fun getDataSource(): DataSource = inner.dataSource
    }

    private companion object {
        const val POLL_MS = 100L
    }
}

// ---- The live queue

/** One item of the player's queue as a controller sees it (no address, no token). */
internal data class QueueEntry(
    val mediaId: String,
    val title: String?,
    val artist: String?,
    val album: String?,
    /** The `coverArtId` extra of the item: the id the app asks the server for. */
    val coverArtId: String?,
    /** The id at the end of the item's artwork address (the media session's artwork, `content://<app>.albumart.provider/albumArt/<id>`). */
    val artworkId: String?,
    val type: String?,
)

/** The queue of the player the probe is connected to, in play order (read on the main thread). */
internal fun PlaybackProbe.queueOf(): List<QueueEntry> {
    var result: List<QueueEntry> = emptyList()
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val browser = future.get()
        result = (0 until browser.mediaItemCount).map { index ->
            val item = browser.getMediaItemAt(index)
            val metadata = item.mediaMetadata
            QueueEntry(
                mediaId = item.mediaId,
                title = metadata.title?.toString(),
                artist = metadata.artist?.toString(),
                album = metadata.albumTitle?.toString(),
                coverArtId = metadata.extras?.getString("coverArtId"),
                artworkId = metadata.artworkUri?.lastPathSegment,
                type = metadata.extras?.getString("type"),
            )
        }
    }
    return result
}

/** The artwork address of the item that plays: the scheme and authority only, with its id (never a query). */
internal fun PlaybackProbe.currentArtworkUri(): Uri? {
    var result: Uri? = null
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        result = future.get().mediaMetadata.artworkUri
    }
    return result
}

/** The repeat mode and the shuffle flag of the player (Player.REPEAT_MODE_*), for the controls' checks. */
internal fun PlaybackProbe.shuffleEnabled(): Boolean {
    var result = false
    InstrumentationRegistry.getInstrumentation().runOnMainSync { result = future.get().shuffleModeEnabled }
    return result
}

// ---- The player screen

private val queueButton get() = Ui.id("player_open_queue_button")

/** Opens the Up next sheet from the expanded player and waits for its title. */
internal fun PlayerRobot.openQueue(): PlayerRobot {
    expand()
    Ui.tap("the queue button", queueButton)
    Ui.await("the Up next sheet", queueSheet())
    return this
}

/** The sheet is told from the queue button (which says "Up next" too) by its "Shuffle upcoming" button. */
private fun queueSheet(): BySelector = By.desc(Ui.string(R.string.player_queue_shuffle_upcoming)).pkg(Ui.packageName)

/** True when the Up next sheet is on screen. */
internal fun PlayerRobot.isQueueOpen(): Boolean = Ui.isShown(queueSheet())

/** Closes the Up next sheet with the back key. */
internal fun PlayerRobot.closeQueue(): PlayerRobot {
    if (isQueueOpen()) {
        Ui.back()
        Ui.awaitGone("the Up next sheet", queueSheet())
    }
    return this
}

/** Waits for the Up next sheet to show a row with [title]. */
internal fun PlayerRobot.waitForQueueRow(title: String): PlayerRobot {
    Ui.await("the row \"$title\" in the queue", By.pkg(Ui.packageName).text(title))
    return this
}

/** Taps the row with [title] in the Up next sheet. */
internal fun PlayerRobot.tapQueueRow(title: String): PlayerRobot {
    Ui.tap("the queue row \"$title\"", By.pkg(Ui.packageName).text(title))
    return this
}

/** The sheet's own line of numbers ("4 songs • 1 minute"), shown under its title. */
internal fun PlayerRobot.queueSummary(): String =
    Ui.textsOf(By.pkg(Ui.packageName).textContains(" • ")).firstOrNull().orEmpty()

/** Opens the Up next sheet's more menu (the three dots) and waits for [entry]. */
internal fun PlayerRobot.openQueueMenu(@StringRes entry: Int): PlayerRobot {
    Ui.tap("the queue's more button", By.desc(Ui.string(R.string.content_description_more_options)).pkg(Ui.packageName))
    Ui.await("the queue menu entry", By.text(Ui.string(entry)))
    return this
}

/** Swipes the cover of the expanded player: [next] goes to the following song (a swipe to the left). */
internal fun PlayerRobot.swipeCover(next: Boolean): PlayerRobot {
    val pager = Ui.await("the cover pager", Ui.id("now_playing_artwork_pager"))
    pager.swipe(if (next) Direction.LEFT else Direction.RIGHT, 0.7f, 600)
    return this
}

/** The bounds of the time bar of the expanded player. */
private fun timeBar(): UiObject2 = Ui.await("the time bar", Ui.id("exo_progress"))

/** Touches the time bar at [fraction] of its width and lets go: a seek to that point of the item. */
internal fun PlayerRobot.seekToFraction(fraction: Float): PlayerRobot {
    require(fraction in 0f..1f) { "a fraction of the time bar" }
    val bounds = timeBar().visibleBounds
    val x = bounds.left + (bounds.width() * fraction).toInt()
    Ui.device.click(x, bounds.centerY())
    return this
}

/** The text of the format chip of the expanded player ("FLAC · 900 kbps"). */
internal fun PlayerRobot.formatChipText(): String = Ui.textOf("the format chip", Ui.id("player_media_extension"))

/** Taps the format chip, which opens the track info. */
internal fun PlayerRobot.openTrackInfo(): PlayerRobot {
    Ui.tap("the format chip", Ui.id("player_media_extension"))
    Ui.await("the track info", Ui.id("trak_title_info_text_view"))
    return this
}

/** Closes the track info with its button. */
internal fun PlayerRobot.closeTrackInfo(): PlayerRobot {
    Ui.tap("the Close button of the track info", By.res("android:id/button1"))
    Ui.awaitGone("the track info", Ui.id("trak_title_info_text_view"))
    return this
}

/** What the track info dialog shows, read from its views (the dialog is taller than the screen). */
internal fun readTrackInfo(scenario: ActivityScenario<*>): Map<String, String> {
    val values = LinkedHashMap<String, String>()
    scenario.onActivity { activity ->
        val dialog = (activity as AppCompatActivity).supportFragmentManager.fragments
            .filterIsInstance<TrackInfoDialog>().firstOrNull()?.dialog
        if (dialog != null) {
            for ((key, id) in TRACK_INFO_FIELDS) {
                val text = dialog.findViewById<TextView>(id)?.text?.toString()
                if (text != null) values[key] = text
            }
        }
    }
    return values
}

private val TRACK_INFO_FIELDS = linkedMapOf(
    "title" to R.id.title_value_sector,
    "album" to R.id.album_value_sector,
    "artist" to R.id.artist_value_sector,
    "track" to R.id.track_number_value_sector,
    "year" to R.id.year_value_sector,
    "genre" to R.id.genre_value_sector,
    "size" to R.id.size_value_sector,
    "contentType" to R.id.content_type_value_sector,
    "suffix" to R.id.suffix_value_sector,
    "duration" to R.id.duration_value_sector,
    "bitrate" to R.id.bitrate_value_sector,
    "samplingRate" to R.id.sampling_rate_value_sector,
    "bitDepth" to R.id.bit_depth_value_sector,
    "path" to R.id.path_value_sector,
)

/**
 * The centre of the artist (or of the album) in the "Artist · Album" line under the player's title,
 * on the screen. The line is one text view whose two parts are links, so a robot cannot find them by
 * id: the position of a character of the part is measured in the view.
 */
internal fun playerLinePoint(scenario: ActivityScenario<*>, album: Boolean): Point {
    var point: Point? = null
    scenario.onActivity { activity ->
        val label = activity.findViewById<TextView>(R.id.player_artist_name_label)
        val text = label.text.toString()
        val separator = text.indexOf(" · ")
        check(separator > 0) { "the player's line is not 'artist · album'" }
        val offset = if (album) separator + 3 + (text.length - separator - 3) / 2 else separator / 2
        val layout = label.layout
        val line = layout.getLineForOffset(offset)
        val x = layout.getPrimaryHorizontal(offset).toInt()
        val y = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2
        val location = IntArray(2)
        label.getLocationOnScreen(location)
        point = Point(location[0] + label.totalPaddingLeft + x, location[1] + label.totalPaddingTop + y)
    }
    return point ?: Ui.fail("the player's artist and album line is not on screen")
}

/** Taps the artist (or, with [album], the album) of the player's line; [hold] presses it long. */
internal fun PlayerRobot.tapPlayerLine(scenario: ActivityScenario<*>, album: Boolean, hold: Boolean = false): PlayerRobot {
    expand()
    val point = playerLinePoint(scenario, album)
    if (hold) {
        // A drag that stays on one point for longer than the long-press time.
        Ui.device.swipe(point.x, point.y, point.x + 1, point.y, 250)
    } else {
        Ui.device.click(point.x, point.y)
    }
    return this
}

/**
 * Brings a chip of the expanded player on screen and taps it. The chips sit in a row that scrolls
 * sideways (the shared robot swipes up and down, which does not move it), so the row is dragged
 * to the left until the chip shows.
 */
internal fun PlayerRobot.tapChipInRow(chip: PlayerChip): PlayerRobot {
    val selector = Ui.id(chip.id)
    repeat(6) {
        if (Ui.isShown(selector)) {
            Ui.tap("the chip ${chip.name}", selector)
            return this
        }
        val row = Ui.await("the row of chips", Ui.id("player_action_scroll")).visibleBounds
        val y = row.centerY()
        Ui.device.swipe(row.left + (row.width() * 0.85f).toInt(), y, row.left + (row.width() * 0.15f).toInt(), y, 25)
        Ui.device.waitForIdle(500)
    }
    Ui.fail("the chip ${chip.name} did not come on screen")
}

/** True when the next button of the mini player is enabled (it is not on the last item). */
internal fun PlayerRobot.isMiniNextEnabled(): Boolean =
    Ui.await("the next button of the mini player", Ui.id("player_header_next_media_button")).isEnabled

// ---- Song rows and menus

/**
 * Presses the row of the song [title] long (the song menu opens) and waits for the menu. The row is
 * on screen (an album page, a playlist, search results).
 */
internal fun openSongMenu(title: String) {
    val row = Ui.await("the song \"$title\"", Ui.id("search_result_song_title_text_view", title))
    row.longClick()
    Ui.await("the song menu", Ui.id("play_next_text_view"))
}

/** Taps an entry of an open item menu by its id (`play_next_text_view`, `add_to_queue_text_view`, `play_radio_text_view`). */
internal fun tapMenuEntry(id: String) {
    Ui.tap("the menu entry $id", Ui.id(id))
}

/** The selector of a message (a snackbar) with exactly this text. */
internal fun messageWith(text: String): BySelector = By.pkg(Ui.packageName).text(text)

// ---- Settings

/**
 * Picks an option of a list setting of the open Settings page: taps the row with [title], then the
 * option with [option] as its text in the dialog.
 */
internal fun SettingsRobot.chooseOption(@StringRes title: Int, option: String): SettingsRobot {
    tapRow(title)
    Ui.tap("the option \"$option\"", By.res("android:id/text1").text(option))
    Ui.awaitGone("the options of ${Ui.string(title)}", By.res("android:id/text1").text(option))
    return this
}

/** The summary of the cover-size row [title] (its chosen option: "High", "Medium" or "Low"). */
internal fun SettingsRobot.chosenOption(@StringRes title: Int): String = summaryOf(title)

// ---- The device

/** Rotates the screen to landscape, waits for the app to show, and returns; call [restoreOrientation] after. */
internal fun rotateToLandscape() {
    Ui.device.setOrientationLeft()
    Ui.device.waitForIdle()
}

/** Puts the screen back to natural and gives the rotation back to the system. */
internal fun restoreOrientation() {
    runCatching { Ui.device.setOrientationNatural() }
    runCatching { Ui.device.unfreezeRotation() }
    Ui.device.waitForIdle()
}

/** True on Android 13 and later (`POST_NOTIFICATIONS`), where a media notification needs it granted. */
internal fun notificationsNeedPermission(): Boolean = Build.VERSION.SDK_INT >= 33

/**
 * The title of every notification the app has up (the notification manager's list for the app, API 23 and later). A media
 * notification's title is the song's.
 */
internal fun appNotificationTitles(): List<String> {
    val manager = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
    return manager.activeNotifications.mapNotNull { it.notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString() }
}

/**
 * Waits until the media notification carries [title]. On Android 11 and later through the notification shade, as the user
 * sees it. On older versions the shade does not give UI Automator its notifications (API 24: only the quick settings are in
 * the tree, whatever the swipe), so the app's own list of notifications is read instead.
 */
internal fun awaitMediaNotificationTitled(title: String) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
        Ui.until("the media notification with the song's title") { appNotificationTitles().any { it.contains(title) } }
        return
    }
    Ui.device.openNotification()
    try {
        Ui.await("the media notification with the song's title", By.pkg("com.android.systemui").textContains(title))
    } finally {
        // The shade stays open over the app when the wait fails, and every later case would fail at its first screen.
        runCatching { Ui.device.pressBack() }
    }
}
