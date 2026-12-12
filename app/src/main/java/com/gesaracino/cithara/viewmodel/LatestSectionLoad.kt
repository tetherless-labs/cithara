package com.gesaracino.cithara.viewmodel

import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import java.util.function.Consumer
import java.util.function.Function

/** Ignores values and outcomes from requests superseded by a later request. Main thread only. */
class LatestSectionLoad<T>(private val data: MutableLiveData<T>, private val failed: MutableLiveData<Boolean>) {
    private var generation = 0L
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
}
