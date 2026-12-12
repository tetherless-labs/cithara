package com.gesaracino.cithara.util

import com.gesaracino.cithara.subsonic.models.Child
import java.util.function.Consumer

/**
 * What "Download" in an album sheet does when the sheet's tracks have not arrived yet (R2-3, P3-D-07).
 * Pure: every effect is a callback.
 *
 * There is only ever the sheet's own request: this class sends none. [answered] is called with what
 * that request delivers (the tracks, the saved ones when it failed, or an empty list).
 *
 * - Offline: the phone's copy is read (no request); with none saved the sheet says so.
 * - Online: "Loading tracks…" shows at once. An answer queues the tracks (empty: the failure text).
 *   With no answer after [ResumeStart.SERVER_WAIT_MILLIS], saved tracks are queued, since downloads
 *   wait for the server anyway; with none saved [showWaiting] says the server is not answering yet and
 *   the tap keeps waiting for the one request: its answer queues, its failure says so.
 */
@JvmSuppressWildcards
class DownloadAllStart(
    private val delayer: Delayer,
    private val showLoading: Runnable,
    private val loadSaved: ResumeStart.SavedAlbumLoader,
    private val queue: Consumer<List<Child>>,
    private val showWaiting: Runnable,
    /** Nothing to queue: [offline] picks the text. */
    private val showNoSongs: Consumer<Boolean>,
) {
    private var settled = false

    private fun settle(effect: Runnable) {
        if (settled) return
        settled = true
        effect.run()
    }

    fun start(offline: Boolean) {
        if (offline) {
            loadSaved.load({ tracks -> settle { queue.accept(tracks) } }, { settle { showNoSongs.accept(true) } })
            return
        }
        showLoading.run()
        delayer.after(ResumeStart.SERVER_WAIT_MILLIS) {
            if (settled) return@after
            loadSaved.load({ tracks -> settle { queue.accept(tracks) } }, { if (!settled) showWaiting.run() })
        }
    }

    /** The sheet's one request delivered [songs]. */
    fun answered(songs: List<Child>?) {
        settle {
            if (songs.isNullOrEmpty()) showNoSongs.accept(false) else queue.accept(songs)
        }
    }
}
