package com.gesaracino.cithara.viewmodel

import androidx.annotation.StringRes
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.R
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import java.util.function.BiConsumer
import java.util.function.BiFunction
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.UnaryOperator

/** What a tap on a Home mix ends in: songs to play, or the reason nothing plays. */
sealed interface MixStart {
    /** Replace the queue with [songs] (never empty). */
    data class Play(val songs: List<Child>) : MixStart

    /** Nothing plays: say [message] (a string resource). */
    data class Say(@StringRes val message: Int) : MixStart
}

/**
 * What the three Home mixes do when tapped (AOS-12): Best of, the artist's top songs, and Discovery
 * and Made for you, the instant mix of a song. The screen only shows the message and starts the
 * queue; every decision is here.
 *
 * - **Best of, offline:** the first [SAVED_COUNT] top songs the artist page saved for that artist,
 *   with no request; none saved says the offline sentence.
 * - **Best of, online:** the server's top songs (the reporting call, so a failure is known). When it
 *   fails (a server without the operation included) or answers with none, the saved top songs play
 *   instead; with none saved the screen says why: a failure sentence (the offline one if the
 *   failure made the app offline), or "no top songs" for an answer with none.
 * - **Discovery and Made for you:** offline, the offline sentence and no request. Online, the
 *   instant mix of the song (the reporting call): songs play, an answer with none says "no songs",
 *   a failure says the failure sentence (the offline one if it made the app offline).
 * - **The rating filter** applies to the songs of Best of, the server's and the saved ones, as it
 *   always did; the instant mix is not filtered, as before.
 * - **The newest tap wins.** Every tap takes a number, and a result of an earlier tap that ends
 *   later is dropped: nothing starts and nothing is said for it. Held by the activity's view model,
 *   so it also holds when the Home view is made again.
 *
 * Each call returns the result as a LiveData that gets one value, when the tap is decided. The
 * result is already there when it needs no request (offline mixes), and a caller that shows
 * "starting" for a pending one can tell the two apart. Main thread only.
 *
 * @param isOffline the app's offline state now (`OfflineNotice.isOffline`), read at the tap and again
 *   when a request fails
 * @param instantMix the instant mix of a song, as the reporting `SongRepository.getInstantMixReporting`
 *   (the songs are posted, then the outcome is reported; a failed call posts nothing)
 * @param topSongs the top songs of an artist, as the reporting `ArtistRepository.getTopSongs`
 * @param savedTopSongs reads the top songs the artist page saved for an artist id on the active
 *   server, on the main thread: null when none are saved
 * @param keepRated the rating filter: a new list, the repository's list is never changed
 */
class HomeMixes(
    private val isOffline: BooleanSupplier,
    private val instantMix: BiFunction<Child, Consumer<Boolean>, LiveData<List<Child>>>,
    private val topSongs: BiFunction<ArtistID3, Consumer<Boolean>, LiveData<List<Child>>>,
    private val savedTopSongs: BiConsumer<String, Consumer<List<Child>?>>,
    private val keepRated: UnaryOperator<List<Child>>,
) {
    // The number of the tap that came last.
    private var latestTap = 0

    /** The instant mix of [track]: Discovery and Made for you. */
    fun startMix(track: Child): LiveData<MixStart> {
        val tap = ++latestTap
        val result = MutableLiveData<MixStart>()
        if (isOffline.asBoolean) {
            result.value = MixStart.Say(R.string.home_mix_offline)
            return result
        }

        ask(instantMix, track) { failed, songs ->
            end(tap, result, when {
                failed -> MixStart.Say(whenFailed(R.string.home_mix_failed))
                songs.isEmpty() -> MixStart.Say(R.string.home_mix_no_songs)
                else -> MixStart.Play(songs)
            })
        }
        return result
    }

    /** The top songs of [artist]: Best of. */
    fun startBestOf(artist: ArtistID3): LiveData<MixStart> {
        val tap = ++latestTap
        val result = MutableLiveData<MixStart>()
        if (isOffline.asBoolean) {
            readSaved(artist) { saved ->
                end(tap, result, if (saved.isNotEmpty()) MixStart.Play(saved) else MixStart.Say(R.string.home_mix_offline))
            }
            return result
        }

        ask(topSongs, artist) { failed, answer ->
            val songs: List<Child> = if (failed) emptyList() else keepRated.apply(answer)
            if (songs.isNotEmpty()) {
                end(tap, result, MixStart.Play(songs))
            } else {
                // The server could not give songs: the copy the artist page saved is the next best thing.
                readSaved(artist) { saved ->
                    end(tap, result, when {
                        saved.isNotEmpty() -> MixStart.Play(saved)
                        failed -> MixStart.Say(whenFailed(R.string.home_best_of_failed))
                        else -> MixStart.Say(R.string.home_best_of_no_songs)
                    })
                }
            }
        }
        return result
    }

    private fun end(tap: Int, result: MutableLiveData<MixStart>, start: MixStart) {
        if (tap == latestTap) result.value = start
    }

    /** A failed request may have made the app offline (the reachability check runs before the failure is reported): then that is the reason. */
    @StringRes
    private fun whenFailed(@StringRes failure: Int): Int = if (isOffline.asBoolean) R.string.home_mix_offline else failure

    /** Sends a request and calls [done] once with whether it failed and the songs it posted (none when it failed). */
    private fun <T> ask(
        request: BiFunction<T, Consumer<Boolean>, LiveData<List<Child>>>,
        argument: T,
        done: (failed: Boolean, songs: List<Child>) -> Unit,
    ) {
        var live: LiveData<List<Child>>? = null
        var early: Boolean? = null // the request ended before it returned
        val onOutcome = Consumer<Boolean> { failed ->
            val answered = live
            if (answered == null) early = failed else done(failed, answered.value.orEmpty())
        }
        val started = request.apply(argument, onOutcome)
        live = started
        early?.let { done(it, started.value.orEmpty()) }
    }

    /** The saved top songs of [artist] to play: the first [SAVED_COUNT], rating filter applied. Empty when none are saved. */
    private fun readSaved(artist: ArtistID3, then: (List<Child>) -> Unit) {
        val id = artist.id
        if (id == null) {
            then(emptyList())
            return
        }
        savedTopSongs.accept(id, Consumer { saved ->
            then(if (saved.isNullOrEmpty()) emptyList() else keepRated.apply(saved.take(SAVED_COUNT)))
        })
    }

    companion object {
        /** How many saved top songs Best of plays: what it asks of the server. */
        const val SAVED_COUNT = 10
    }
}
