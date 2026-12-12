package com.gesaracino.cithara.core.coroutines

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Observer
import androidx.lifecycle.asLiveData
import com.gesaracino.cithara.testutil.MainDispatcherRule
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class FlowLiveDataBridgeTest {

    @get:Rule(order = 0)
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    @get:Rule(order = 1)
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun stateFlowDeliversInitialValueAndUpdatesInOrder() {
        val flow = MutableStateFlow(0)
        val received = mutableListOf<Int>()
        val observer = Observer<Int> { received.add(it) }
        val liveData = flow.asLiveData()

        liveData.observeForever(observer)
        try {
            assertEquals(listOf(0), received)

            flow.value = 1
            flow.value = 2
            flow.value = 3

            assertEquals(listOf(0, 1, 2, 3), received)
        } finally {
            liveData.removeObserver(observer)
        }
    }
}
