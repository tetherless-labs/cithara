package com.gesaracino.cithara.e2e.screens

import android.content.ComponentName
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.service.MediaService
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.MusicFolder
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import java.util.concurrent.TimeUnit
import retrofit2.Call

/*
 * Helpers of the browsing and search end-to-end suite (E2E-011, `e2e/E2E011Test.kt`). The robots of
 * E2E-004 are used as they are; what this suite needs beyond them is here, so that no shared file is
 * edited:
 *
 * - [Pages]: swipes that the shared `Ui` keeps private (horizontal carousels, a list to its top, the
 *   texts of a whole list), and a small nudge for a section near the screen's edge;
 * - [HomePart] and [HomeParts]: every section of Home's Music tab by the ids of its title, notice and
 *   list, and what it shows ([SectionShows]);
 * - [CataloguePage]: the common part of the album, artist and genre catalogues (the count line, the
 *   sort button and its menu, the search icon of the bar, pull to refresh);
 * - [QueueReader]: the play queue as the player holds it (ids, titles, artists), read through a
 *   controller of its own; nothing it returns carries an address;
 * - [ServerFacts]: what the server says, asked through the app's own client the way the app asks it,
 *   so a test compares what the screen shows with what the server holds, never with a number typed in;
 * - [Findings]: the servers the integration suites (INTEG-021, INTEG-022) measured as affected by an
 *   open finding, so that a case runs as a pair (the plain case, and its `@OpenFinding` twin).
 *
 * Nothing here prints or keeps a credential, an address or a request.
 */

/** The servers the integration suites found affected by an open finding (INTEG-021, INTEG-022, measured 2026-11-25). */
internal object Findings {
    /**
     * F-15: `getRandomSongs` ignores `fromYear` and `toYear`, so the decade page lists songs of any year. Still open
     * on LMS (documented limitation, LIB-005); its genre page was fixed by LIB-005 (it asks `getSongsByGenre`).
     */
    val F15 = setOf("lms")

    /** F-27, search: songs match on their title only (not on the artist's name). */
    val F27_SONGS_BY_ARTIST = setOf("lms", "gonic", "ampache")

    /** F-27, search: a later word of a name finds nothing. */
    val F27_LATER_WORD = setOf("ampache")

    /** F-27, search: the words of a query are joined with OR. */
    val F27_EVERY_WORD = setOf("ampache")

    /** F-27, search: the title as tagged (accents, Cyrillic) is not found, a transliterated form is. */
    val F27_UNICODE = setOf("gonic")

    /** F-20, fixed by LIB-002: the songs stored in the library root arrive under `child` of `getIndexes`. */
    val ROOT_SONGS_IN_INDEX = setOf("lms", "nextcloud", "ampache")
}

/** Swipes and reads that the shared `Ui` does not offer. */
internal object Pages {
    private const val SWIPE_STEPS = 30
    private const val SETTLE_MS = 500L
    private const val MAX_STEPS = 40
    private val ANY_TEXT = java.util.regex.Pattern.compile(".+")

    /** One slow drag along the list: [towardsEnd] moves the content towards its start (the finger goes right to left, bottom to top). */
    fun swipe(list: UiObject2, horizontal: Boolean, towardsEnd: Boolean, fraction: Float = 0.5f) {
        val b = list.visibleBounds
        val device = Ui.device
        if (horizontal) {
            val y = b.centerY()
            val a = b.left + (b.width() * (0.5f + fraction / 2)).toInt()
            val z = b.left + (b.width() * (0.5f - fraction / 2)).toInt()
            if (towardsEnd) device.swipe(a, y, z, y, SWIPE_STEPS) else device.swipe(z, y, a, y, SWIPE_STEPS)
        } else {
            // A list can reach under the bottom bar (its padding): drag only in the part of it that is above the bar.
            val bottom = minOf(b.bottom, (device.displayHeight * 0.86f).toInt())
            val height = bottom - b.top
            val x = b.centerX()
            val a = b.top + (height * (0.5f + fraction / 2)).toInt()
            val z = b.top + (height * (0.5f - fraction / 2)).toInt()
            if (towardsEnd) device.swipe(x, a, x, z, SWIPE_STEPS) else device.swipe(x, z, x, a, SWIPE_STEPS)
        }
        device.waitForIdle(SETTLE_MS)
    }

    /** What the app shows as text now, to tell whether a swipe moved anything. */
    private fun onScreen(): List<String> = Ui.textsOf(By.pkg(Ui.packageName).text(ANY_TEXT))

    /** Scrolls the horizontal list of [container] until [target] is on screen; fails with [what] after both ends were seen. */
    fun scrollHorizontallyTo(what: String, container: BySelector, target: BySelector, timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): UiObject2 {
        Ui.device.findObject(target)?.let { return it }
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        val list = Ui.await("the list that holds $what", container, timeoutMs)
        for (towardsEnd in listOf(true, false)) {
            var steps = 0
            var before = onScreen()
            while (steps++ < MAX_STEPS && SystemClock.elapsedRealtime() < deadline) {
                swipe(list, horizontal = true, towardsEnd = towardsEnd, fraction = 0.6f)
                Ui.device.findObject(target)?.let { return it }
                val after = onScreen()
                if (after == before) break
                before = after
            }
        }
        Ui.fail("$what is not in the list (scrolled to both ends)")
    }

    /**
     * `Ui.scrollTo` with this file's swipes (which stay above the bottom bar): a list whose view reaches under the
     * bar, such as the album page's tracks, does not scroll with the shared one. Looks down first, then up.
     */
    fun scrollTo(what: String, container: BySelector, target: BySelector, timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): UiObject2 {
        Ui.device.findObject(target)?.let { return it }
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        val list = scrollable(Ui.await("the list that holds $what", container, timeoutMs))
        for (towardsEnd in listOf(true, false)) {
            var steps = 0
            var before = onScreen()
            while (steps++ < MAX_STEPS && SystemClock.elapsedRealtime() < deadline) {
                swipe(list, horizontal = false, towardsEnd = towardsEnd, fraction = 0.45f)
                Ui.device.findObject(target)?.let { return it }
                val after = onScreen()
                if (after == before) break
                before = after
            }
        }
        Ui.fail("$what is not in the list (scrolled to both ends)")
    }

    /**
     * Scrolls the vertical list of [container] back to its top. A list is at its top when a swipe changes nothing
     * that shows; a page whose content moves by itself (Home's Discovery carousel) never stops changing, so it
     * gives [topMarker], a view that is at the top of the page: once that shows, two more swipes reach the top.
     */
    fun toTop(container: BySelector, topMarker: BySelector? = null) {
        val list = scrollable(Ui.await("the list", container))
        var before = onScreen()
        var extra = 0
        repeat(MAX_STEPS) {
            if (topMarker != null && Ui.device.hasObject(topMarker) && extra++ >= 2) return
            swipe(list, horizontal = false, towardsEnd = false, fraction = 0.6f)
            if (topMarker == null) {
                val after = onScreen()
                if (after == before) return
                before = after
            }
        }
    }

    /**
     * Every text of [item] in the vertical list of [container], from its top to its end: each
     * screenful is read and the list scrolled until nothing new shows. Order of first sight.
     */
    fun collectTexts(container: BySelector, item: BySelector): List<String> {
        toTop(container)
        val list = scrollable(Ui.await("the list", container))
        val seen = LinkedHashSet<String>()
        var stable = 0
        var steps = 0
        while (steps++ < MAX_STEPS && stable < 2) {
            val before = seen.size
            seen.addAll(Ui.textsOf(item))
            if (seen.size == before) stable++ else stable = 0
            swipe(list, horizontal = false, towardsEnd = true, fraction = 0.5f)
        }
        return seen.toList()
    }

    /**
     * Every text of [item] in the horizontal list of [container], from its start to its end, in order of
     * first sight (a carousel of cards, a row of decades).
     */
    fun collectHorizontally(container: BySelector, item: BySelector): List<String> {
        val list = Ui.await("the list", container)
        // To the start first.
        var before = onScreen()
        var back = 0
        while (back++ < MAX_STEPS) {
            swipe(list, horizontal = true, towardsEnd = false, fraction = 0.7f)
            val after = onScreen()
            if (after == before) break
            before = after
        }
        val seen = LinkedHashSet<String>()
        var stable = 0
        var steps = 0
        while (steps++ < MAX_STEPS && stable < 2) {
            val size = seen.size
            seen.addAll(Ui.textsOf(item))
            if (seen.size == size) stable++ else stable = 0
            swipe(list, horizontal = true, towardsEnd = true, fraction = 0.4f)
        }
        return seen.toList()
    }

    private fun scrollable(view: UiObject2): UiObject2 = if (view.isScrollable) view else view.findObject(By.scrollable(true)) ?: view

    /**
     * Waits until the view for [selector] stays where it is (two reads 400 ms apart): a list that still flings after a
     * swipe takes a tap as the touch that stops it, and the tap opens nothing.
     */
    fun waitForStill(selector: BySelector, timeoutMs: Long = 4_000L) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var last = Ui.device.findObject(selector)?.visibleBounds
        while (SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(400)
            val now = Ui.device.findObject(selector)?.visibleBounds
            if (now != null && now == last) return
            last = now
        }
    }

    /** Moves the screen so that the view for [selector] is in the upper half of the display (its sector below it is then on screen). */
    fun bringToUpperHalf(container: BySelector, selector: BySelector) {
        val list = scrollable(Ui.await("the page", container))
        repeat(4) {
            val view = Ui.device.findObject(selector) ?: return
            val y = view.visibleBounds.centerY()
            if (y <= Ui.device.displayHeight * 0.45f) return
            swipe(list, horizontal = false, towardsEnd = true, fraction = 0.25f)
        }
    }

    /** A pull from the top of the page: the refresh gesture. */
    fun pullToRefresh(container: BySelector) {
        val list = scrollable(Ui.await("the page", container))
        val b = list.visibleBounds
        val x = b.centerX()
        Ui.device.swipe(x, b.top + (b.height() * 0.15f).toInt(), x, b.top + (b.height() * 0.75f).toInt(), SWIPE_STEPS)
        Ui.device.waitForIdle(SETTLE_MS)
    }
}

/** What a Home section shows now. */
internal enum class SectionShows {
    /** The section is not on the page (switched off, or not scrolled to). */
    ABSENT,

    /** Its list is shown (a notice above it is possible: "Couldn't update"). */
    CONTENT,

    /** "No content". */
    EMPTY,

    /** "Couldn't update" without a list. */
    FAILED,

    /** the offline message. */
    OFFLINE,

    /** "Loading...". */
    LOADING,
}

/** A section of Home's Music tab: the ids of its title, notice and list in `fragment_home_tab_music`. */
internal enum class HomePart(
    @param:StringRes val title: Int,
    val titleId: String,
    val noticeId: String,
    val listId: String,
    val seeAllId: String? = null,
) {
    DISCOVERY(R.string.home_title_discovery, "discovery_title_text_view", "discover_notice", "discover_song_recycler_view", "discovery_text_view_clickable"),
    CONTINUE_LISTENING(R.string.home_title_continue_listening, "continue_listening_title", "continue_listening_notice", "continue_listening_recycler_view"),
    MADE_FOR_YOU(R.string.home_title_made_for_you, "similar_tracks_title_text_view", "similar_tracks_notice", "similar_tracks_recycler_view"),
    BEST_OF(R.string.home_title_best_of, "best_of_artist_title_text_view", "best_of_artist_notice", "best_of_artist_recycler_view"),
    TOP_SONGS(R.string.home_title_top_songs, "grid_tracks_text_view", "top_songs_notice", "top_songs_recycler_view"),
    STARRED_TRACKS(R.string.home_title_starred_tracks, "starred_tracks_title_text_view", "starred_tracks_notice", "starred_tracks_recycler_view", "starred_tracks_text_view_clickable"),
    STARRED_ALBUMS(R.string.home_title_starred_albums, "starred_albums_title_text_view", "starred_albums_notice", "starred_albums_recycler_view", "starred_albums_text_view_clickable"),
    STARRED_ARTISTS(R.string.home_title_starred_artists, "starred_artists_title_text_view", "starred_artists_notice", "starred_artists_recycler_view", "starred_artists_text_view_clickable"),
    NEW_RELEASES(R.string.home_title_new_releases, "new_releases_title", "new_releases_notice", "new_releases_recycler_view"),
    FLASHBACK(R.string.home_title_flashback, "flashback_title", "flashback_notice", "years_recycler_view"),
    MOST_PLAYED(R.string.home_title_most_played, "most_played_albums_title_text_view", "most_played_albums_notice", "most_played_albums_recycler_view", "most_played_albums_text_view_clickable"),
    LAST_PLAYED(R.string.home_title_last_played, "recently_played_albums_title_text_view", "recently_played_albums_notice", "recently_played_albums_recycler_view", "recently_played_albums_text_view_clickable"),
    RECENTLY_ADDED(R.string.home_title_recently_added, "recently_added_albums_title_text_view", "recently_added_albums_notice", "recently_added_albums_recycler_view", "recently_added_albums_text_view_clickable"),
    PINNED_PLAYLISTS(R.string.home_title_pinned_playlists, "pinned_playlists_text_view", "pinned_playlists_notice", "pinned_playlists_recycler_view", "playlist_catalogue_text_view_clickable"),
}

/** Reads and moves Home's Music tab by [HomePart]. The page scroll view is `fragment_home_nested_scroll_view`. */
internal object HomeParts {
    private val page get() = Ui.id("fragment_home_nested_scroll_view")

    private fun title(part: HomePart) = Ui.id(part.titleId)

    /** Scrolls until the section's title is on screen, and moves it up so that the section's list is on screen as well. */
    fun scrollTo(part: HomePart) {
        Ui.scrollTo("the Home section ${part.name}", page, title(part))
        Pages.bringToUpperHalf(page, title(part))
    }

    /** True when the title is on screen now. */
    fun isShown(part: HomePart): Boolean = Ui.isShown(title(part))

    /** The notice under the title, or null when none shows. */
    fun notice(part: HomePart): String? = Ui.device.findObject(Ui.id(part.noticeId))?.text

    /** What the section shows now (the section must be scrolled to). */
    fun shows(part: HomePart): SectionShows {
        if (!isShown(part)) return SectionShows.ABSENT
        val notice = notice(part)
        return when (notice) {
            null -> SectionShows.CONTENT
            Ui.string(R.string.section_empty) -> SectionShows.EMPTY
            Ui.string(R.string.section_offline_nothing_saved) -> SectionShows.OFFLINE
            Ui.string(R.string.section_loading) -> SectionShows.LOADING
            Ui.string(R.string.section_update_failed) -> if (Ui.isShown(Ui.id(part.listId))) SectionShows.CONTENT else SectionShows.FAILED
            else -> SectionShows.CONTENT
        }
    }

    /** Scrolls to the section and waits until it stops loading: content, "No content", or a failure notice. */
    fun settled(part: HomePart, timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): SectionShows {
        scrollTo(part)
        var last = SectionShows.ABSENT
        Ui.until("the Home section ${part.name} to load", timeoutMs) {
            last = shows(part)
            last != SectionShows.LOADING && last != SectionShows.ABSENT
        }
        return last
    }

    /**
     * Walks Home from its top to its end, one screenful at a time, and returns every text of the app seen
     * on the way (section titles, notices, card labels). A screenful that still shows "Loading…" is read
     * again once it stops.
     */
    fun walk(): Set<String> {
        Pages.toTop(page, title(HomePart.DISCOVERY))
        val list = Ui.await("Home", page)
        val seen = LinkedHashSet<String>()
        var stable = 0
        var steps = 0
        val loading = Ui.string(R.string.section_loading)
        while (steps++ < 40 && stable < 2) {
            runCatching { Ui.until("the sections on screen to load", 15_000L) { !Ui.isShown(By.text(loading)) } }
            val before = seen.size
            seen.addAll(Ui.textsOf(By.pkg(Ui.packageName).text(java.util.regex.Pattern.compile(".+"))))
            if (seen.size == before) stable++ else stable = 0
            Pages.swipe(list, horizontal = false, towardsEnd = true, fraction = 0.5f)
        }
        return seen
    }

    /** Taps the section's "see all" chevron. */
    fun seeAll(part: HomePart) {
        val id = part.seeAllId ?: Ui.fail("the Home section ${part.name} has no see all button")
        scrollTo(part)
        Ui.tap("the see all button of ${part.name}", Ui.id(id))
    }
}

/**
 * The part shared by the album, artist and genre catalogues and the list pages: the count line, the
 * sort button (a button whose text is the order in force), the sort menu and the search icon of the
 * bar. [countId], [sortId] and [listId] are the ids of the screen.
 */
internal class CataloguePage(val countId: String, val sortId: String, val listId: String) {
    /** The number in the count line ("21 albums"), or null while it shows none. */
    fun count(): Int? = Ui.device.findObject(Ui.id(countId))?.text?.let { Regex("\\d+").find(it)?.value?.toIntOrNull() }

    /** Waits for the count line and returns its number. */
    fun waitForCount(): Int {
        var found = 0
        Ui.until("the count line of the list ($countId)") { count()?.also { found = it } != null }
        return found
    }

    /** The order in force, as the sort button says it. */
    fun sortLabel(): String = Ui.textOf("the sort button", Ui.id(sortId))

    /** Opens the sort menu and picks the entry with this label. */
    fun chooseSort(@StringRes label: Int) {
        val text = Ui.string(label)
        Ui.tap("the sort button", Ui.id(sortId))
        Ui.tap("the sort entry $text", By.clazz("android.widget.TextView").text(text))
        Ui.until("the sort button to say $text") { sortLabel() == text }
    }

    /** The texts of [labelId] on screen now, in list order. */
    fun visibleLabels(labelId: String): List<String> = Ui.textsOf(Ui.id(labelId))

    /** Opens the search icon of the bar and types [text] (the list filters as it is typed). */
    fun search(text: String) {
        Ui.tap("the search icon of the bar", Ui.id("action_search"))
        // The bar's SearchView is AppCompat's: its field is `search_src_text` (a SearchAutoComplete, not a plain EditText).
        val field = Ui.await("the search field of the bar", By.res(java.util.regex.Pattern.compile(".*:id/search_src_text")))
        field.text = text
    }

    /** Closes the search field of the bar with the back key (the keyboard first, then the field). */
    fun closeSearch() {
        val field = By.res(java.util.regex.Pattern.compile(".*:id/search_src_text"))
        Ui.device.pressBack()
        // With the keyboard up the first back only hides it; the field closes with the second. Without it the first
        // closes the field already (a second would leave the page).
        val closed = Ui.device.wait(androidx.test.uiautomator.Until.gone(field), 2_000L) == true
        if (!closed) Ui.device.pressBack()
    }

    /** True when the list is on screen. */
    fun isShown(): Boolean = Ui.isShown(Ui.id(listId))
}

/** What the player's queue holds, in order, as the media items carry it: ids, titles, artists. No address, no token. */
internal data class QueueItem(val mediaId: String, val title: String?, val artist: String?, val album: String?)

/** The queue and the position in it. */
internal data class QueueState(val items: List<QueueItem>, val index: Int) {
    val titles: List<String?> get() = items.map { it.title }
    val current: QueueItem? get() = items.getOrNull(index)
}

/** Reads the play queue of the app's `MediaService` through a controller of its own. */
internal object QueueReader {
    private const val CONNECT_TIMEOUT_S = 20L

    @OptIn(UnstableApi::class)
    fun read(): QueueState {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val token = SessionToken(context, ComponentName(context, MediaService::class.java))
        val future = MediaBrowser.Builder(context, token).buildAsync()
        try {
            val browser = future.get(CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
            var state: QueueState? = null
            instrumentation.runOnMainSync {
                val items = (0 until browser.mediaItemCount).map { index ->
                    val item = browser.getMediaItemAt(index)
                    QueueItem(
                        mediaId = item.mediaId,
                        title = item.mediaMetadata.title?.toString(),
                        artist = item.mediaMetadata.artist?.toString(),
                        album = item.mediaMetadata.albumTitle?.toString(),
                    )
                }
                state = QueueState(items, browser.currentMediaItemIndex)
            }
            return state!!
        } finally {
            instrumentation.runOnMainSync { MediaBrowser.releaseFuture(future) }
        }
    }
}

/**
 * What the server holds, asked through the app's own client (`App.getSubsonicClientInstance`), with
 * the parameters the app sends, so that a test compares a screen with the server and never with a
 * number typed in. Calls are blocking: use them on the test thread. A failure names the operation
 * and the status or error code, never a request.
 */
internal class ServerFacts {
    private val client: Subsonic get() = App.getSubsonicClientInstance(false)

    /** The answer of [call]: HTTP 200 and an envelope with status ok; fails with [operation] otherwise. */
    fun ok(operation: String, call: Call<ApiResponse>): SubsonicResponse {
        val response = execute(call)
        val body = response.body() ?: throw AssertionError("$operation answered HTTP ${response.code()} without a body")
        val envelope = body.subsonicResponse
        if (envelope.status != ResponseStatus.OK) throw AssertionError("$operation answered status ${envelope.status}, error code ${envelope.error?.code}")
        return envelope
    }

    /** The answer of [call] whatever its status (an error envelope is an answer), or null on HTTP failure. */
    fun any(call: Call<ApiResponse>): SubsonicResponse? = execute(call).body()?.subsonicResponse

    /**
     * Runs [call]. A connection that could not be opened (a connect timeout or a refusal: the request never reached the server,
     * so asking again repeats nothing) is tried again, twice at most, after a pause: a shared server whose port is busy with other
     * suites drops a connection now and then (seen on LMS, "failed to connect ... after 20000ms", while the app's own calls were answered).
     */
    private fun execute(call: Call<ApiResponse>): retrofit2.Response<ApiResponse> {
        var attempt = 1
        var current = call
        while (true) {
            try {
                return current.execute()
            } catch (e: java.io.IOException) {
                val neverReachedTheServer = e is java.net.ConnectException ||
                    (e is java.net.SocketTimeoutException && e.message.orEmpty().startsWith("failed to connect"))
                if (!neverReachedTheServer || attempt >= CONNECT_ATTEMPTS) throw e
                attempt++
                Thread.sleep(CONNECT_PAUSE_MS)
                current = call.clone()
            }
        }
    }

    /** Every album of the catalogue in pages of 500, as the sync reads it. */
    fun albums(musicFolderId: String? = null): List<AlbumID3> {
        val all = ArrayList<AlbumID3>()
        var offset = 0
        while (true) {
            val page = ok("getAlbumList2", client.albumSongListClient.getAlbumList2("alphabeticalByName", PAGE, offset, null, null, musicFolderId))
                .albumList2?.albums.orEmpty()
            all += page
            if (page.size < PAGE) return all
            offset += PAGE
            check(offset < 10_000) { "the album catalogue does not end" }
        }
    }

    /** Every artist of the index, flattened in the server's order. */
    fun artists(musicFolderId: String? = null): List<ArtistID3> {
        val call = if (musicFolderId == null) client.browsingClient.getArtists() else client.browsingClient.getArtists(musicFolderId)
        return ok("getArtists", call).artists?.indices.orEmpty().flatMap { it.artists.orEmpty() }
    }

    fun genres(): List<String> = ok("getGenres", client.browsingClient.getGenres()).genres?.genres.orEmpty().mapNotNull { it.genre }

    fun musicFolders(): List<MusicFolder> = ok("getMusicFolders", client.browsingClient.getMusicFolders()).musicFolders?.musicFolders.orEmpty()

    fun playlistNames(): List<String> = ok("getPlaylists", client.playlistClient.getPlaylists()).playlists?.playlists.orEmpty().mapNotNull { it.name }

    /** The songs of the album with this id, in the server's order. */
    fun songsOf(albumId: String): List<Child> = ok("getAlbum", client.browsingClient.getAlbum(albumId)).album?.songs.orEmpty()

    fun albumNamed(name: String): AlbumID3 = albums().firstOrNull { it.name == name } ?: throw AssertionError("the catalogue has no album '$name'")

    fun artistNamed(name: String): ArtistID3 = artists().firstOrNull { it.name == name } ?: throw AssertionError("the artist index has no artist '$name'")

    fun songNamed(album: String, title: String): Child =
        songsOf(albumNamed(album).id!!).firstOrNull { it.title == title } ?: throw AssertionError("the album '$album' has no song '$title'")

    /**
     * What the app asks for the top songs of [artist]: by id where the server declares
     * `topSongsByArtistId`, by name otherwise; [count] songs at most.
     */
    fun topSongs(artist: ArtistID3, count: Int, byId: Boolean): List<Child> {
        val call = if (byId) client.browsingClient.getTopSongsByArtistId(artist.id!!, count) else client.browsingClient.getTopSongs(artist.name!!, count)
        return ok("getTopSongs", call).topSongs?.songs.orEmpty()
    }

    /** The songs of [directoryId] and every directory below it, as the app's "play folder" collects them. */
    fun songsBelow(directoryId: String): List<Child> {
        val songs = ArrayList<Child>()
        val pending = ArrayDeque(listOf(directoryId))
        var requests = 0
        while (pending.isNotEmpty()) {
            val directory = ok("getMusicDirectory", client.browsingClient.getMusicDirectory(pending.removeFirst())).directory
            check(++requests < 80) { "the folder walk does not end" }
            for (child in directory?.children.orEmpty()) {
                if (child.isDir) pending.addLast(child.id) else if (!child.isVideo) songs += child
            }
        }
        return songs
    }

    private companion object {
        const val PAGE = 500
        const val CONNECT_ATTEMPTS = 3
        const val CONNECT_PAUSE_MS = 3_000L
    }
}

/**
 * Types [query] in the search field and submits it by tapping the suggestion "See all results for ...", the way a
 * user with the on-screen keyboard reaches the results page, and waits for the results (their chips).
 *
 * Not `SearchRobot.search`: it submits with the Enter key, and a key event leaves touch mode, so a row of the
 * results takes the keyboard focus; the next search replaces the rows, and `NestedScrollView.onSizeChanged`
 * fails with "parameter must be a descendant of this view" and ends the app (found by this suite on
 * 2026-11-25 with the Enter key; the app's defect, reported in the task's hand-back). With [orEnter], a query
 * that has no suggestion to tap (nothing matches it) is submitted with Enter, which is safe when no row exists.
 */
internal fun SearchRobot.submit(query: String, orEnter: Boolean = false): SearchRobot {
    waitForLoaded()
    val field = Ui.id("open_search_view_edit_text")
    if (!Ui.appears(field)) Ui.tap("the search bar", Ui.id("search_bar"))
    Ui.type("the search field", field, query)
    val seeAll = By.text(Ui.string(R.string.search_suggestion_see_all, query))
    val noResults = By.text(Ui.string(R.string.search_suggestion_no_results, query))
    // "See all results" is the last row of a list that is longer than the screen above the keyboard: scroll to it.
    var which = -1
    val deadline = SystemClock.elapsedRealtime() + Ui.SCREEN_TIMEOUT_MS
    val device = Ui.device
    val x = device.displayWidth / 2
    // A search the server answers late or not at all (a shared server under load, seen on Ampache) leaves the list without its
    // suggestions: halfway through the wait the query is typed again, once, which asks the server again.
    val askAgainAt = SystemClock.elapsedRealtime() + Ui.SCREEN_TIMEOUT_MS / 2
    var askedAgain = false
    while (which < 0) {
        which = when {
            Ui.isShown(seeAll) -> 0
            Ui.isShown(noResults) -> 1
            else -> -1
        }
        if (which >= 0) break
        if (SystemClock.elapsedRealtime() > deadline) Ui.fail("timed out waiting for the suggestions for the query")
        if (!askedAgain && SystemClock.elapsedRealtime() > askAgainAt) {
            askedAgain = true
            Ui.type("the search field", field, "")
            Ui.type("the search field", field, query)
        }
        device.swipe(x, (device.displayHeight * 0.58f).toInt(), x, (device.displayHeight * 0.22f).toInt(), 30)
        device.waitForIdle(500)
    }
    if (which == 0) {
        tapSuggestion("See all results", seeAll)
    } else {
        check(orEnter) { "the server answered no suggestion for a query that must find something" }
        Ui.device.pressEnter()
    }
    Ui.await("the results of the search", Ui.id("search_chips_scroll").takeIf { which == 0 } ?: Ui.id("search_no_results_text"))
    return this
}

/**
 * Taps a row of the search suggestions. The list is rebuilt each time an answer of the server arrives (the previous
 * search's row for the same query can still be on screen while the new answers are on their way, and a loaded host or
 * a slow server delivers them one after another), so a row found a moment ago can be gone when the tap reaches it:
 * `Ui.tap` gives up after three immediate tries (E2E015 on Ampache, API 24, 2026-11-26: "kept changing under the
 * robot" with a tap that had found the row). Here the row is looked up and tapped again, after a pause for the screen
 * to settle, until [timeoutMs] has gone; the failure then names what the screen showed.
 */
private fun tapSuggestion(what: String, row: BySelector, timeoutMs: Long = Ui.ACTION_TIMEOUT_MS) {
    val deadline = SystemClock.elapsedRealtime() + timeoutMs
    var tries = 0
    while (true) {
        tries++
        val view = Ui.device.findObject(row)
        if (view != null) {
            try {
                view.click()
                return
            } catch (_: androidx.test.uiautomator.StaleObjectException) {
                // The list was rebuilt between the lookup and the tap: look it up again once the screen is still.
            }
        }
        if (SystemClock.elapsedRealtime() > deadline) {
            val shown = Ui.textsOf(By.pkg(Ui.packageName).text(java.util.regex.Pattern.compile(".+"))).take(8)
            Ui.fail("$what kept changing under the robot ($tries tries in ${timeoutMs / 1000} s; the screen shows $shown)")
        }
        Ui.device.waitForIdle(300)
        SystemClock.sleep(200)
    }
}

/** Scrolls [container] until [target] shows, then moves it to the upper half of the screen (the bottom bar covers the lower edge), and taps it. */
internal fun tapScrolled(what: String, container: BySelector, target: BySelector) {
    Ui.scrollTo(what, container, target)
    Pages.bringToUpperHalf(container, target)
    Pages.waitForStill(target)
    Ui.tap(what, target)
}

/**
 * The catalogues and cards of the Library tab, opened by a tap that does not land on the bottom bar: the shared
 * `LibraryRobot` taps what `Ui.scrollTo` found as soon as it is visible, and an item at the screen's lower edge is
 * covered by the bottom bar there (the tap then opens another tab).
 */
internal object LibraryNav {
    private val page get() = Ui.id("fragment_library_nested_scroll_view")

    private fun openSeeAll(chevron: String, list: String) {
        LibraryRobot().waitForLoaded()
        Ui.until("the see all button $chevron", Ui.SCREEN_TIMEOUT_MS) {
            runCatching { Ui.scrollTo("the see all button", page, Ui.id(chevron), 8_000L) }.isSuccess
        }
        Pages.bringToUpperHalf(page, Ui.id(chevron))
        Pages.waitForStill(Ui.id(chevron))
        Ui.tap("the see all button $chevron", Ui.id(chevron))
        Ui.await("the catalogue $list", Ui.id(list))
    }

    fun openAlbumCatalogue() = openSeeAll("album_catalogue_text_view_clickable", "album_catalogue_recycler_view")

    fun openArtistCatalogue() = openSeeAll("artist_catalogue_text_view_clickable", "artist_catalogue_recycler_view")

    fun openGenreCatalogue() = openSeeAll("genre_catalogue_text_view_clickable", "genre_catalogue_recycler_view")

    /** Opens the album with this title from the album catalogue (every album the app has is there). */
    fun openAlbum(title: String): AlbumRobot {
        openAlbumCatalogue()
        tapScrolled("the album \"$title\"", Ui.id("album_catalogue_recycler_view"), Ui.id("album_name_label", title))
        return AlbumRobot().waitForLoaded(title)
    }

    /** Opens the artist with this name from the artist catalogue. */
    fun openArtist(name: String): ArtistRobot {
        openArtistCatalogue()
        tapScrolled("the artist \"$name\"", Ui.id("artist_catalogue_recycler_view"), Ui.id("artist_name_label", name))
        return ArtistRobot().waitForLoaded()
    }
}

/** True when a text matches no letter case differences ([a] equals [b] ignoring case). */
internal fun sameIgnoringCase(a: String?, b: String?): Boolean = a != null && b != null && a.equals(b, ignoreCase = true)

/** Waits for the page of a list (a song list page) to show a toolbar title, by its text. */
internal fun awaitPageTitle(title: String): UiObject2 =
    Ui.device.wait(Until.findObject(By.pkg(Ui.packageName).text(title)), Ui.SCREEN_TIMEOUT_MS)
        ?: Ui.fail("timed out waiting for the page titled \"$title\"")
