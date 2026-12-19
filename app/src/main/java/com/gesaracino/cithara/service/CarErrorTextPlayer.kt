package com.gesaracino.cithara.service

import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import com.gesaracino.cithara.util.PlaybackDiagnostics

/**
 * The player the media session is given. Media3 publishes the platform session's error state (what Android Auto
 * draws) with the player error's own message, which for a failed stream is ExoPlayer's raw "Source error". This
 * wrapper exposes, through the player's state, an error that keeps the code and the timestamp and replaces the
 * message with the sentence [text] gives, the one the phone shows for that failure. Data minimization: no host, URL
 * or credential crosses the session, so the exposed error carries no cause and, as extras, only the structured
 * classification fields of [PlaybackDiagnostics]; the original message, cause and extras stay with the raw player's
 * error inside the app. So [getPlayerError], the state and the listeners' `onPlayerError` / `onPlayerErrorChanged`
 * agree (Media3's documented way to customize a fatal error, a [ForwardingSimpleBasePlayer]). The rest of the state,
 * the audio session id included, is the wrapped player's, as [ForwardingSimpleBasePlayer] forwards it. Controllers
 * receive the wrapper's changes as Media3 merges them for the session.
 *
 * The wrapper follows [wrapped] through the listener the superclass adds to it; [refresh] asks the wrapper to read
 * [wrapped] again (`invalidateState()`, documented for "something changes independent of Player method calls").
 * Nothing in the app relies on when the wrapper's listeners or a controller observe a change: only on the state they
 * reach in the end. Main thread only. One instance per player for that player's lifetime. Never call `release()` on
 * it: it releases [wrapped]. The service keeps using [wrapped], never the wrapper, for its own checks.
 */
@UnstableApi
class CarErrorTextPlayer(
    val wrapped: Player,
    private val fallbackText: () -> String? = { null },
    private val text: (PlaybackException) -> String,
) : ForwardingSimpleBasePlayer(wrapped) {

    private var original: PlaybackException? = null
    private var translated: PlaybackException? = null

    override fun getState(): SimpleBasePlayer.State {
        // Once: the superclass consumes its one-time flags (a pending discontinuity, the first frame) while it builds.
        val state = super.getState()
        val error = state.playerError
        if (error == null) {
            original = null
            translated = null
            return state
        }
        if (error !== original) {
            // A translation that throws is replaced by the generic sentence: the original is never exposed.
            val sentence = runCatching { text(error) }.getOrElse { runCatching { fallbackText() }.getOrNull() }
            translated = Translated(sentence, error)
            original = error
        }
        return state.buildUpon().setPlayerError(translated).build()
    }

    /**
     * Asks the wrapper to read [wrapped] again, as `invalidateState()` is documented for. When the session and its
     * listeners see the result is up to Media3: nothing relies on it being immediate.
     */
    fun refresh() = invalidateState()

    /**
     * What controllers get for [original] (data minimization): the sentence, the code and the timestamp, and
     * the structured classification fields as extras. No cause: `PlaybackException.toBundle()` serializes a cause's
     * class name and message, and a cause of any kind may carry a URL or host, so none is exposed. Nothing of the
     * original's message or extras is copied. The raw error stays with the raw player, which the service reads.
     */
    private class Translated(message: String?, original: PlaybackException) : PlaybackException(
        message, null, original.errorCode, PlaybackDiagnostics.structuredExtrasOf(original), original.timestampMs
    )
}

/**
 * Gives [session] [newWrapper] in place of [oldWrapper]. Both wrappers are asked to read their players again
 * ([CarErrorTextPlayer.refresh], so a change the players made on their own is not left behind), then the session takes
 * over the new player. Which of the old state the session's other observers see before the swap is up to Media3: the
 * hand-over only ends with the session on the new player's state. [moveListeners] then moves the service's listener
 * from the old wrapper to the new one.
 */
@UnstableApi
internal fun handOverSession(
    session: MediaSession,
    oldWrapper: CarErrorTextPlayer?,
    newWrapper: CarErrorTextPlayer,
    moveListeners: (CarErrorTextPlayer?, CarErrorTextPlayer) -> Unit,
) {
    oldWrapper?.refresh()
    newWrapper.refresh()
    session.player = newWrapper
    moveListeners(oldWrapper, newWrapper)
}
