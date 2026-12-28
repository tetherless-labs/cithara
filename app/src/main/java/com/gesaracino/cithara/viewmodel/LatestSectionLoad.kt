package com.gesaracino.cithara.viewmodel

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.Observer
import com.gesaracino.cithara.repository.ListAnswer
import com.gesaracino.cithara.repository.ListOutcome
import com.gesaracino.cithara.repository.NoListReason
import java.util.function.Consumer
import java.util.function.Function

/**
 * The loads of one section, main thread only. A request that replaces the ones before it (after a change: the default)
 * drops their answers. A mere read (opening, pull, Retry, reconnect) does not: an older read's answer is dropped only
 * once a newer one's was shown. Only the request sent last says whether the section failed.
 */
class LatestSectionLoad<T>(private val data: MutableLiveData<T>, private val failed: MutableLiveData<Boolean>) {
    private var sent = 0L
    // The request whose answer is shown, and the oldest request whose answer may still be.
    private var shown = 0L
    private var floor = 0L
    // Requests of [loadList] that have not ended.
    private var running = 0
    // The observers of the sources that may still deliver, by request.
    private val sources = HashMap<Long, Pair<LiveData<T>, Observer<T>>>()

    /** True while a request sent by [loadList] has not ended. */
    val isBusy: Boolean get() = running > 0

    /** What was asked for so far is out of date. */
    fun invalidate() { floor = ++sent + 1 }

    /** No more answers are wanted: the view model is cleared. */
    fun clear() {
        sources.values.forEach { (source, observer) -> source.removeObserver(observer) }
        sources.clear()
    }

    @JvmOverloads
    fun load(start: Function<Consumer<Boolean>, LiveData<T>>, accepted: Consumer<T>? = null, onEnded: Consumer<Boolean>? = null,
             replaces: Boolean = true) {
        val mine = next(replaces)
        val source = start.apply(Consumer {
            if (mine == sent) failed.value = it
            onEnded?.accept(it)
        })
        follow(mine, source, accepted)
    }

    /**
     * As [load], for a podcast or share list, whose load tells "answered without a usable list" from "no answer"
     * ([ListOutcome]): [noList] is true after the former, and [onEnded] gets how the request ended.
     */
    @JvmOverloads
    fun loadList(start: Function<Consumer<Boolean>, LiveData<T>>, noList: MutableLiveData<Boolean>, accepted: Consumer<T>?,
                 onEnded: Consumer<ListAnswer>?, why: Consumer<NoListReason>? = null, replaces: Boolean = false) {
        val mine = next(replaces)
        running++
        val source = start.apply(ListOutcome(why) { answer ->
            running--
            if (mine == sent) {
                noList.value = answer == ListAnswer.NO_LIST
                failed.value = answer != ListAnswer.LIST
            }
            onEnded?.accept(answer)
        })
        follow(mine, source, accepted)
    }

    private fun next(replaces: Boolean): Long = (++sent).also { if (replaces) floor = it }

    // Not bound to a view: the answer is the section's also when the view that asked for it is gone.
    private fun follow(mine: Long, source: LiveData<T>, accepted: Consumer<T>?) {
        val observer = Observer<T> { value ->
            if (mine < floor || mine < shown) return@Observer
            // A list load's source has no value until the server sent one.
            if (value == null) return@Observer
            shown = mine
            // An older request has nothing more to say.
            sources.keys.filter { it < mine }.forEach { key -> sources.remove(key)?.let { (s, o) -> s.removeObserver(o) } }
            data.value = value
            accepted?.accept(value)
        }
        sources[mine] = source to observer
        source.observeForever(observer)
    }
}
