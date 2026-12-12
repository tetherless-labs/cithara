package com.gesaracino.cithara.viewmodel

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.ui.section.ReconnectGate
import com.gesaracino.cithara.util.LyricsRequestMark
import java.util.function.BooleanSupplier
import java.util.function.Consumer

/** What the lyrics pane says when it has no lyrics or description to show. */
enum class LyricsState {
    /** Nothing to say yet: no song, or the request is on its way. The pane shows no text. */
    PENDING,

    /** Lyrics are on show (saved or just loaded). */
    LOADED,

    /** The server answered and has none: "No lyrics available". */
    EMPTY,

    /** The app is offline and the song's lyrics are not saved: "Lyrics aren't saved for offline use". */
    OFFLINE_NOT_SAVED,

    /** The request failed: "Couldn't load the lyrics". */
    FAILED,
}

/** How a lyrics request ended. */
enum class LyricsAnswer {
    FOUND, EMPTY, FAILED;

    companion object {
        /**
         * How the request ends when the getLyrics fallback has nothing to show. If the extension
         * request had failed, the pane must not say "No lyrics available": the failed request
         * never said there were none, so it is [FAILED] ("Couldn't load the lyrics"). If the
         * extension answered with nothing, the server really has none: [EMPTY].
         */
        @JvmStatic
        fun whenFallbackHasNone(primaryFailed: Boolean): LyricsAnswer = if (primaryFailed) FAILED else EMPTY
    }
}

/**
 * When the player asks the server for the lyrics of the song, and what the lyrics pane says about it
 * (OUX-2.07). The decisions are here; the player's view model sends the requests.
 *
 * - **The gate is the app's offline state** ([isOffline], `NetworkGraph.offlineMode.current()`), not
 *   the device's validated internet: a server on a LAN-only Wi-Fi is asked.
 * - **Offline**: nothing is sent; with no saved lyrics the state is [LyricsState.OFFLINE_NOT_SAVED].
 * - **The song is marked as asked only after an answer** (found, empty or failed), never before.
 *   While a request is in flight the same song and owner are not asked again either.
 * - **A failure** is [LyricsState.FAILED], not "no lyrics"; [LyricsState.EMPTY] only for a real empty answer.
 * - **A reconnect re-asks once** for the current song when its last attempt failed or it was offline
 *   with nothing saved ([onReconnects]).
 * - An answer of a request that was cancelled or replaced is ignored.
 *
 * Main thread only.
 *
 * @param send sends the request of a song, and calls `answered` once when it ends
 * @param reconnectsAtStart `OfflineMode.currentReconnects()` when the view model was created
 */
class PlayerLyricsRequests(
    private val isOffline: BooleanSupplier,
    private val send: Sender,
    reconnectsAtStart: Long,
) {
    fun interface Sender {
        fun send(songId: String, owner: Any, answered: Consumer<LyricsAnswer>)
    }

    private val mark = LyricsRequestMark()
    private val gate = ReconnectGate(reconnectsAtStart)
    private val stateLiveData = MutableLiveData(LyricsState.PENDING)
    private var generation = 0
    private var inFlightSong: String? = null
    private var inFlightOwner: java.lang.ref.WeakReference<Any>? = null
    private var needsRetry = false
    private var answeredSong: String? = null

    val state: LiveData<LyricsState> get() = stateLiveData

    /** True when [songId] was asked by [owner] and answered, or is being asked now: nothing to ask again. */
    fun isCovered(songId: String?, owner: Any?): Boolean =
        mark.isRequested(songId, owner) ||
            (songId != null && owner != null && songId == inFlightSong && inFlightOwner?.get() === owner)

    /** As [isCovered] for any screen: [songId] is being asked or was answered (a failure counts), and nothing cleared it. */
    fun isSongCovered(songId: String?): Boolean =
        songId != null && (songId == inFlightSong || songId == answeredSong)

    /** The lyrics on show were cleared or the song changed: forget everything about the last request. */
    fun cancel() {
        generation++
        mark.forget()
        answeredSong = null
        inFlightSong = null
        inFlightOwner = null
        needsRetry = false
        stateLiveData.value = LyricsState.PENDING
    }

    /**
     * Asks for the lyrics of [songId] for [owner] unless the app is offline. [hasSaved]: lyrics of
     * this song are already saved and on show. Returns true when a request was sent.
     */
    fun start(songId: String, owner: Any, hasSaved: Boolean): Boolean {
        generation++
        val mine = generation
        if (isOffline.asBoolean) {
            inFlightSong = null
            inFlightOwner = null
            needsRetry = !hasSaved
            stateLiveData.value = if (hasSaved) LyricsState.LOADED else LyricsState.OFFLINE_NOT_SAVED
            return false
        }
        needsRetry = false
        inFlightSong = songId
        inFlightOwner = java.lang.ref.WeakReference(owner)
        stateLiveData.value = if (hasSaved) LyricsState.LOADED else LyricsState.PENDING
        send.send(songId, owner, Consumer { answer ->
            if (mine != generation) return@Consumer
            inFlightSong = null
            inFlightOwner = null
            mark.mark(songId, owner)
            answeredSong = songId
            when (answer) {
                LyricsAnswer.FOUND -> stateLiveData.value = LyricsState.LOADED
                LyricsAnswer.EMPTY -> stateLiveData.value = if (hasSaved) LyricsState.LOADED else LyricsState.EMPTY
                LyricsAnswer.FAILED -> {
                    needsRetry = !hasSaved
                    stateLiveData.value = if (hasSaved) LyricsState.LOADED else LyricsState.FAILED
                }
            }
        })
        return true
    }

    /**
     * Feed every value of `OfflineMode.reconnectsLiveData()`. True once when the app came back
     * online and the current song needs its lyrics asked again; the mark is forgotten so the caller's
     * next [start] sends.
     */
    fun onReconnects(reconnects: Long): Boolean {
        if (!gate.backOnline(reconnects) || !needsRetry) return false
        needsRetry = false
        mark.forget()
        answeredSong = null
        return true
    }
}
