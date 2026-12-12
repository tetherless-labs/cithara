package com.gesaracino.cithara.viewmodel

import androidx.annotation.StringRes
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.R
import com.gesaracino.cithara.subsonic.models.Child
import java.util.function.BiFunction
import java.util.function.BooleanSupplier
import java.util.function.Consumer

/** What the player's Instant mix chip ends in: songs to insert after the playing one, or the reason nothing was added. */
sealed interface InstantMixResult {
    /** Insert [songs] (never empty) right after the playing song, then say "Added [count] songs to the queue". */
    data class Insert(val songs: List<Child>) : InstantMixResult {
        val count: Int get() = songs.size
    }

    /** Nothing was added: say [message] (a string resource). */
    data class Say(@StringRes val message: Int) : InstantMixResult
}

/**
 * What a tap on the player's Instant mix chip does (PMX-1). The song keeps playing and the mix
 * follows it: the screen only says "generating", inserts the songs and says how many, or says why
 * there are none; every decision is here.
 *
 * - **No offline shortcut.** The request is sent even when the app is offline (unlike the Home
 *   mixes): an answer also brings the app back online, and the reason for a failure is read after it.
 * - **A failure** says "offline" when the failure made the app offline, otherwise "failed". An
 *   answer with no songs says "no songs".
 * - **One mix at a time.** While one is being generated [start] starts nothing and returns null;
 *   the chip works again as soon as the request ended, answered or failed. Held by the player's
 *   view model, so it also holds when the player view is made again.
 *
 * [start] returns the result as a LiveData that gets one value when the request ends. A caller
 * whose view is gone has no observer, so it inserts nothing and says nothing. Main thread only.
 *
 * @param isOffline the app's offline state now (`OfflineNotice.isOffline`), read after a failure
 * @param instantMix the instant mix of a song, as the reporting `SongRepository.getInstantMixReporting`
 *   (the songs are posted, then the outcome is reported; a failed call posts nothing)
 */
class PlayerInstantMix(
    private val isOffline: BooleanSupplier,
    private val instantMix: BiFunction<Child, Consumer<Boolean>, LiveData<List<Child>>>,
) {
    /** True while a mix is being generated. */
    var isPending = false
        private set

    /** Starts the mix of [song]: its result, or null when one is already being generated (nothing starts). */
    fun start(song: Child): LiveData<InstantMixResult>? {
        if (isPending) return null
        isPending = true

        val result = MutableLiveData<InstantMixResult>()
        var live: LiveData<List<Child>>? = null
        var early: Boolean? = null // the request ended before it returned
        val end = { failed: Boolean, songs: List<Child> ->
            isPending = false
            result.value = decide(failed, songs, isOffline.asBoolean)
        }
        val started = instantMix.apply(song, Consumer { failed ->
            val answered = live
            if (answered == null) early = failed else end(failed, answered.value.orEmpty())
        })
        live = started
        early?.let { end(it, started.value.orEmpty()) }
        return result
    }

    companion object {
        /**
         * The decision, from whether the request [failed], the [songs] it answered with and whether
         * the app is [offline] now. Offline only matters after a failure: an answer proves the server is there.
         */
        @JvmStatic
        fun decide(failed: Boolean, songs: List<Child>, offline: Boolean): InstantMixResult = when {
            failed -> InstantMixResult.Say(if (offline) R.string.home_mix_offline else R.string.home_mix_failed)
            songs.isEmpty() -> InstantMixResult.Say(R.string.home_mix_no_songs)
            else -> InstantMixResult.Insert(songs)
        }
    }
}
