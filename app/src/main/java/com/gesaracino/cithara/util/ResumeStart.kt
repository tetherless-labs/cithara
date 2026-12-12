package com.gesaracino.cithara.util

import com.gesaracino.cithara.subsonic.models.Child
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.LongSupplier

/** Runs [task] once, [millis] from now, on the thread that the answers arrive on (the main thread). */
fun interface Delayer {
    fun after(millis: Long, task: Runnable)
}

/**
 * What a tap on a Continue listening card does (OUX-3.03): progress at once, then playback or a
 * message within [SERVER_WAIT_MILLIS], also while the app does not yet know that the server is not
 * answering (packets dropped). Pure: every effect is a callback, so the decision is testable.
 *
 * - The card's progress is shown first, whatever happens next.
 * - Offline (nothing to wait for): the saved tracks of the album start; with none saved, the song
 *   alone starts if the phone can play it, else the offline message shows.
 * - Online: the album is asked for with the client's normal timeouts. The request is never cut short
 *   and never repeated, so a slow but healthy server is not taken for a silent one. An answer within
 *   [SERVER_WAIT_MILLIS] starts the album (an empty or gone album plays the song alone).
 * - Online, no answer by then: if the resume song itself plays from the phone, it starts at once with
 *   the saved tracks that play from the phone (or alone). The late answer is ignored. If it does not,
 *   the tap keeps waiting and [showWaiting] says that the server is not answering yet (a slow server's
 *   answer then plays the resume song at its position), unless the app is offline at that point: then
 *   the phone's other tracks start. A failure while waiting starts what plays from the phone, else
 *   shows the offline message; it never starts a queue that cannot play.
 * - Every outcome after the tap is dropped when the player's queue or current item changed since the
 *   tap, or another tap came: [claimTap] marks the tap, [currentGeneration] tells if it moved.
 * - A song with no album plays alone.
 */
@JvmSuppressWildcards
class ResumeStart(
    private val delayer: Delayer,
    private val showProgress: Runnable,
    private val loadAlbum: AlbumLoader,
    private val loadSavedAlbum: SavedAlbumLoader,
    private val loadPlayable: PhoneLoader,
    private val playAlbum: Consumer<List<Child>>,
    /** The song alone, streamed or from the phone, with no check. */
    private val playSong: Runnable,
    /** The song alone if the phone can play it, else the offline message. */
    private val playSongIfSaved: Runnable,
    /** "The server isn't answering yet" (or the offline text, when the network is gone): the tap keeps waiting. */
    private val showWaiting: Runnable,
    /** The id of the card's song. */
    private val resumeSongId: String,
    /** Marks this tap (a new generation of the player's queue) and returns it. */
    private val claimTap: LongSupplier,
    /** The generation now: it differs from the tap's once the queue or current item changed or another tap came. */
    private val currentGeneration: LongSupplier,
    /** Whether the app knows now that the server is away. */
    private val isOffline: BooleanSupplier,
) {
    /**
     * Asks for the album: the server's tracks, "gone" (the server said so), the saved copy that stands in
     * for a failed request ([onSaved]), or "failed" (the request failed and none are saved).
     */
    fun interface AlbumLoader {
        fun load(onTracks: Consumer<List<Child>>, onGone: Runnable, onSaved: Consumer<List<Child>>, onFailed: Runnable)
    }

    /** The phone's copy of the album's tracks, with no request; [onNone] runs when none is saved. */
    fun interface SavedAlbumLoader {
        fun load(onTracks: Consumer<List<Child>>, onNone: Runnable)
    }

    /**
     * What the phone can play of this card: [onTracks] gets the saved tracks that play from the phone
     * (never empty); else [onSong] runs if the card's own song plays from the phone; else [onNone].
     */
    fun interface PhoneLoader {
        fun load(onTracks: Consumer<List<Child>>, onSong: Runnable, onNone: Runnable)
    }

    fun start(hasAlbum: Boolean, offline: Boolean) {
        val tap = claimTap.asLong
        showProgress.run()
        if (!hasAlbum || offline) {
            // Nothing to wait for. The saved copy is read off the main thread, so its outcome is checked too.
            fun fresh(effect: Runnable) = Runnable { if (currentGeneration.asLong == tap) effect.run() }
            when {
                !hasAlbum -> if (offline) playSongIfSaved.run() else playSong.run()
                else -> loadSavedAlbum.load({ tracks -> fresh { playAlbum.accept(tracks) }.run() }, fresh(playSongIfSaved))
            }
            return
        }
        startOnline(tap)
    }

    private fun startOnline(tap: Long) {
        // True once something started or was decided: later answers do not replace it.
        var settled = false
        // True once the 2 s point has passed with no answer: from then on the tap is "waiting".
        var waiting = false
        fun stale() = currentGeneration.asLong != tap
        fun settle(effect: Runnable) {
            if (settled) return
            settled = true
            // The user started something else since the tap: this late outcome is not theirs any more.
            if (stale()) return
            effect.run()
        }
        fun resumeSongIn(tracks: List<Child>) = tracks.any { it.id == resumeSongId }

        // The request failed while the tap was waiting: what plays from the phone, else the text.
        // Never the saved list as it is, which may hold nothing that plays without the server.
        fun phoneOrText() {
            loadPlayable.load(
                { tracks -> settle { playAlbum.accept(tracks) } },
                { settle(playSong) },
                { settle(playSongIfSaved) },
            )
        }

        delayer.after(SERVER_WAIT_MILLIS) {
            if (settled) return@after
            if (stale()) {
                settled = true
                return@after
            }
            waiting = true
            loadPlayable.load(
                { tracks ->
                    // The resume song is on the phone: play it now. Otherwise only a server that is known to
                    // be away justifies other tracks from their start; a slow one is waited for.
                    if (resumeSongIn(tracks) || isOffline.asBoolean) settle { playAlbum.accept(tracks) }
                    else if (!settled && !stale()) showWaiting.run()
                },
                { settle(playSong) },
                { if (!settled && !stale()) showWaiting.run() },
            )
        }
        loadAlbum.load(
            { tracks -> settle { if (tracks.isEmpty()) playSong.run() else playAlbum.accept(tracks) } },
            { settle(playSong) },
            { tracks ->
                // Before the 2 s point the saved copy starts as it always did; after it, only what plays.
                if (waiting) phoneOrText() else settle { playAlbum.accept(tracks) }
            },
            { settle(playSongIfSaved) },
        )
    }

    companion object {
        /** The longest a tap waits for the server before it plays what the phone has, or says it is still waiting. */
        const val SERVER_WAIT_MILLIS = 2_000L
    }
}
