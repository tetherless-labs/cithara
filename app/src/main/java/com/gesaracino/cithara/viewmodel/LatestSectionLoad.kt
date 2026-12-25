package com.gesaracino.cithara.viewmodel

import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.repository.ListAnswer
import com.gesaracino.cithara.repository.ListOutcome
import java.util.function.Consumer
import java.util.function.Function

/** Ignores values and outcomes from requests superseded by a later request. Main thread only. */
class LatestSectionLoad<T>(private val data: MutableLiveData<T>, private val failed: MutableLiveData<Boolean>) {
    private var generation = 0L
    // Requests of [loadList] that have not ended.
    private var running = 0

    /** True while a request sent by [loadList] has not ended. */
    val isBusy: Boolean get() = running > 0
    fun invalidate() { generation++ }
    fun load(owner: LifecycleOwner, start: Function<Consumer<Boolean>, LiveData<T>>) = load(owner, start, null)
    fun load(owner: LifecycleOwner, start: Function<Consumer<Boolean>, LiveData<T>>, accepted: Consumer<T>?) =
        load(owner, start, accepted, null)

    /**
     * Like the others; [onEnded] (a user refresh asking for the outcome) gets whether the request
     * failed, once, also when a later request superseded this one (then the section ignores it).
     */
    fun load(owner: LifecycleOwner, start: Function<Consumer<Boolean>, LiveData<T>>, accepted: Consumer<T>?, onEnded: Consumer<Boolean>?) {
        val mine = ++generation
        val source = start.apply(Consumer {
            if (mine == generation) failed.value = it
            onEnded?.accept(it)
        })
        source.observe(owner) { if (mine == generation) { data.value = it; accepted?.accept(it) } }
    }

    /**
     * As [load], for a podcast or share list, whose load tells "answered without a usable list" from "no answer"
     * ([ListOutcome]): [noList] is true after the former, and [onEnded] gets how the request ended.
     */
    fun loadList(owner: LifecycleOwner, start: Function<Consumer<Boolean>, LiveData<T>>, noList: MutableLiveData<Boolean>,
                 accepted: Consumer<T>?, onEnded: Consumer<ListAnswer>?) {
        val mine = ++generation
        running++
        val source = start.apply(ListOutcome { answer ->
            running--
            if (mine == generation) {
                noList.value = answer == ListAnswer.NO_LIST
                failed.value = answer != ListAnswer.LIST
            }
            onEnded?.accept(answer)
        })
        source.observe(owner) { if (mine == generation) { data.value = it; accepted?.accept(it) } }
    }
}
