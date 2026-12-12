package com.gesaracino.cithara.viewmodel

import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.asLiveData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Hides replayed rows from an earlier folder, including after the screen stops observing. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class FolderCatalogueState<T>(
    scope: CoroutineScope,
    private val initial: T,
    observe: (Flow<Unit>) -> Flow<T>,
) {
    private var generation = 0L
    private val reloads = MutableSharedFlow<Long>(
        replay = 1,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    ).apply { tryEmit(0L) }

    private val upstream = reloads.flatMapLatest { captured ->
        observe(flowOf(Unit)).map { captured to it }
    }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), 0L to initial).asLiveData()

    val value: MediatorLiveData<T> = MediatorLiveData<T>().apply {
        this.value = initial
        addSource(upstream) { (captured, state) ->
            if (captured == generation) this.value = state
        }
    }

    fun reload() { reloads.tryEmit(generation) }

    fun switchFolder() {
        generation++
        value.value = initial
        reload()
    }
}
