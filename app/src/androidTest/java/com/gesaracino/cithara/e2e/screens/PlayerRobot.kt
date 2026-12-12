package com.gesaracino.cithara.e2e.screens

import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import com.gesaracino.cithara.R

/** The length of a threadtime logcat line's timestamp, `MM-dd HH:mm:ss.SSS`. */
private const val TIMESTAMP_LENGTH = 18

/** The action chips of the expanded player (`view_player_action_chips`), by id. */
internal enum class PlayerChip(val id: String) {
    LIKE("player_chip_like"),
    RATE("player_chip_rate"),
    LYRICS("player_chip_lyrics"),
    ADD_TO_PLAYLIST("player_chip_add_to_playlist"),
    DOWNLOAD("player_chip_download"),
    INSTANT_MIX("player_chip_instant_mix"),
    EQUALIZER("player_chip_equalizer"),
}

/**
 * The player: the mini player over the bottom bar (`player_header_bottom_sheet`) and the expanded
 * sheet (`player_body_bottom_sheet`, with `view_player_playback_controls` and
 * `view_player_progress`).
 *
 * Handles:
 * - mini player: `player_header_media_title_label`, `player_header_media_artist_label`,
 *   `player_header_button` (a toggle: checked while playing; its description is "Pause" while
 *   playing and "Play" while paused), `player_header_next_media_button`;
 * - expanded: `player_play_pause` (its description follows the state), `exo_prev`, `exo_next`,
 *   `exo_rew`, `exo_ffwd`, `exo_shuffle`, `exo_repeat_toggle`, `exo_position` and `exo_duration`
 *   (texts such as `0:05`), `exo_progress` (the time bar), the chips of [PlayerChip],
 *   `player_queue_compose_view` (the queue).
 *
 * Out of reach: the queue is Compose without test tags, so its rows can be read only as texts
 * ([queueShows]); drag and drop in it is not driven (manual).
 *
 * "Playing" is what the screen shows: the mini player's toggle or the expanded play/pause button. It
 * is the user's view of playback; the position and the audio come from the probe of E2E-003.
 */
internal class PlayerRobot {
    private val miniToggle get() = Ui.id("player_header_button")
    private val miniTitle get() = Ui.id("player_header_media_title_label")
    private val expandedToggle get() = Ui.id("player_play_pause")

    // ---- The mini player

    /** Waits for the mini player to show a track (playback was started and the sheet is up). */
    fun waitForMiniPlayer(): PlayerRobot {
        Ui.await("the mini player", miniTitle)
        return this
    }

    /** True when the mini player is on screen. */
    fun isMiniPlayerShown(): Boolean = Ui.isShown(miniTitle)

    /** Waits for the mini player to show the track with this title. */
    fun waitForTitle(title: String): PlayerRobot {
        Ui.await("the mini player to show \"$title\"", Ui.id("player_header_media_title_label", title))
        return this
    }

    /** The title the mini player shows. */
    fun title(): String = Ui.textOf("the title in the mini player", miniTitle)

    /** The artist line the mini player shows. */
    fun artist(): String = Ui.textOf("the artist in the mini player", Ui.id("player_header_media_artist_label"))

    // ---- Playing, paused

    /** True when the screen shows the player as playing. */
    fun isPlaying(): Boolean = when {
        Ui.isShown(miniToggle) -> Ui.isChecked("the play button of the mini player", miniToggle)
        Ui.isShown(expandedToggle) -> descriptionOf(expandedToggle) == Ui.string(R.string.exo_controls_pause_description)
        else -> false
    }

    /** Waits until the player shows as playing. */
    fun waitForPlaying(timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): PlayerRobot {
        val started = System.currentTimeMillis()
        try {
            Ui.until("the player to show playing", timeoutMs) { isPlaying() }
        } catch (timeout: AssertionError) {
            val errors = playerErrorsSince(started)
            if (errors.isEmpty()) throw timeout
            val audio = if ("ERROR_CODE_AUDIO_TRACK_INIT_FAILED" in errors) {
                " (the device could not create an audio track: its audio output is out of tracks or stalled, not a defect of the screen)"
            } else {
                ""
            }
            throw AssertionError("${timeout.message}; the app's player reported $errors since the wait began$audio", timeout)
        }
        return this
    }

    /**
     * The codes of the player errors the app logged (`onPlayerError: ERROR_CODE_...`, tag BaseMediaService) since [sinceMs],
     * read from the device log with the shell. Empty when there are none or the log cannot be read.
     */
    private fun playerErrorsSince(sinceMs: Long): List<String> = runCatching {
        val from = java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date(sinceMs))
        // executeShellCommand splits on spaces and has no quoting, so no `-t '<time>'`: the whole log of the tag is read and the
        // lines older than [from] are dropped here (threadtime lines start with `MM-dd HH:mm:ss.SSS`, 18 characters).
        Ui.device.executeShellCommand("logcat -d -v threadtime -s BaseMediaService:W")
            .lineSequence()
            .filter { it.length >= TIMESTAMP_LENGTH && it.substring(0, TIMESTAMP_LENGTH) >= from }
            .mapNotNull { Regex("onPlayerError: (ERROR_CODE_\\w+)").find(it)?.groupValues?.get(1) }
            .distinct()
            .toList()
    }.getOrDefault(emptyList())

    /** Waits until the player shows as paused (a player is there, and it is not playing). */
    fun waitForPaused(timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): PlayerRobot {
        Ui.until("the player to show paused", timeoutMs) {
            (Ui.isShown(miniToggle) || Ui.isShown(expandedToggle)) && !isPlaying()
        }
        return this
    }

    /** Taps the play/pause button that is on screen (the mini player's, else the expanded one's). */
    fun togglePlayPause(): PlayerRobot {
        val toggle = if (Ui.isShown(miniToggle)) miniToggle else expandedToggle
        Ui.tap("the play/pause button", toggle)
        return this
    }

    /** Pauses: taps the button when the player is playing, waits for the paused state. */
    fun pause(): PlayerRobot {
        if (isPlaying()) togglePlayPause()
        return waitForPaused()
    }

    /** Resumes: taps the button when the player is paused, waits for the playing state. */
    fun resume(): PlayerRobot {
        if (!isPlaying()) togglePlayPause()
        return waitForPlaying()
    }

    private fun descriptionOf(selector: BySelector): String =
        Ui.await("a button of the player", selector).contentDescription.orEmpty()

    // ---- Next, previous

    /** Taps "next" (the mini player's, else the expanded one's). */
    fun next(): PlayerRobot {
        val button = if (Ui.isShown(Ui.id("player_header_next_media_button"))) Ui.id("player_header_next_media_button") else Ui.id("exo_next")
        Ui.tap("the next button", button)
        return this
    }

    /** Taps "previous" (expanded player only). */
    fun previous(): PlayerRobot {
        Ui.tap("the previous button", Ui.id("exo_prev"))
        return this
    }

    // ---- The expanded sheet

    /** True when the expanded player's controls are on screen. */
    fun isExpanded(): Boolean = Ui.isShown(expandedToggle)

    /** Opens the expanded player by tapping the mini player, and waits for its controls. */
    fun expand(): PlayerRobot {
        if (!isExpanded()) {
            Ui.tap("the mini player", miniTitle)
            Ui.await("the expanded player", expandedToggle)
        }
        return this
    }

    /** Closes the expanded player with the back key, and waits for the mini player. */
    fun collapse(): PlayerRobot {
        if (isExpanded()) {
            Ui.back()
            Ui.awaitGone("the expanded player", expandedToggle)
        }
        return waitForMiniPlayer()
    }

    /** The position the expanded player shows, in seconds (`m:ss` or `h:mm:ss`). */
    fun positionSeconds(): Int = seconds(Ui.textOf("the position of the player", Ui.id("exo_position")))

    /** The duration the expanded player shows, in seconds. */
    fun durationSeconds(): Int = seconds(Ui.textOf("the duration of the player", Ui.id("exo_duration")))

    /** Waits until the expanded player shows a position of at least [seconds]. */
    fun waitForPosition(seconds: Int, timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): PlayerRobot {
        Ui.until("the position to show at least $seconds s", timeoutMs) { positionSeconds() >= seconds }
        return this
    }

    /** Taps an action chip of the expanded player. */
    fun tapChip(chip: PlayerChip): PlayerRobot {
        Ui.scrollTo("the chip ${chip.name}", Ui.id("player_action_scroll"), Ui.id(chip.id))
        Ui.tap("the chip ${chip.name}", Ui.id(chip.id))
        return this
    }

    /** True when the chip is on screen. */
    fun hasChip(chip: PlayerChip): Boolean = Ui.isShown(Ui.id(chip.id))

    /**
     * True when the queue (Compose, no test tags) shows a row with this title. Reads texts only.
     * The queue is below the controls: expand the player first.
     */
    fun queueShows(title: String): Boolean = Ui.isShown(By.pkg(Ui.packageName).text(title))

    // ---- E2E-010 additions: the lyrics sheet (`bottom_sheet_player_lyrics`, opened by the Lyrics chip).
    // Handles: `player_lyrics_sheet_root`, the lyrics text `now_playing_song_lyrics_text_view`, the empty
    // state's `title_empty_description_label`.

    /** Opens the lyrics sheet with the chip of the expanded player and waits for it. */
    fun openLyrics(): PlayerRobot {
        tapChip(PlayerChip.LYRICS)
        Ui.await("the lyrics sheet", Ui.id("player_lyrics_sheet_root"))
        return this
    }

    /** Waits until the lyrics sheet shows a text that contains [fragment] (a line of the dataset's lyrics). */
    fun waitForLyricsContaining(fragment: String, timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): PlayerRobot {
        Ui.until("the lyrics to show the expected line", timeoutMs) { lyricsText().contains(fragment) }
        return this
    }

    /** The text of the lyrics view (the whole text of plain lyrics; the sheet may show the line in sync for timed ones). */
    fun lyricsText(): String = Ui.device.findObject(Ui.id("now_playing_song_lyrics_text_view"))?.text.orEmpty()

    /** The title in the header of the lyrics sheet (`player_lyrics_title`): the track the sheet is about; empty when it knows none. */
    fun lyricsSheetTitle(): String = Ui.device.findObject(Ui.id("player_lyrics_title"))?.text.orEmpty()

    /** True when the lyrics sheet is open. */
    fun isLyricsShown(): Boolean = Ui.isShown(Ui.id("player_lyrics_sheet_root"))

    /** Closes the lyrics sheet with the back key. */
    fun closeLyrics(): PlayerRobot {
        if (isLyricsShown()) {
            Ui.back()
            Ui.awaitGone("the lyrics sheet", Ui.id("player_lyrics_sheet_root"))
        }
        return this
    }

    private fun seconds(text: String): Int {
        val parts = text.trim().split(':').map { it.toIntOrNull() ?: Ui.fail("the player shows a time that is not m:ss") }
        return parts.fold(0) { total, part -> total * 60 + part }
    }
}
