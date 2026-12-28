package com.gesaracino.cithara.viewmodel

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.function.Consumer

class LatestSectionLoadTest {
    @get:Rule val rule = InstantTaskExecutorRule()

    @Test fun oldYearAndShareResultsAndFailuresCannotOverwriteNewResults() {
        listOf("year", "share").forEach { _ ->
            val data = MutableLiveData<String>()
            val failed = MutableLiveData<Boolean>()
            val load = LatestSectionLoad(data, failed)
            val responses = mutableListOf<MutableLiveData<String>>()
            val outcomes = mutableListOf<Consumer<Boolean>>()
            val start = java.util.function.Function<Consumer<Boolean>, androidx.lifecycle.LiveData<String>> { outcome ->
                outcomes += outcome
                MutableLiveData<String>().also { responses += it }
            }
            load.load(start)
            load.load(start)
            responses[1].value = "new"
            outcomes[1].accept(false)
            responses[0].value = "old"
            outcomes[0].accept(true)
            assertEquals("new", data.value)
            assertEquals(false, failed.value)
        }
    }
    @Test fun acceptedCallbackRunsAfterCurrentDataAndIgnoresSupersededResponses() {
        val data = MutableLiveData<String>()
        val load = LatestSectionLoad(data, MutableLiveData())
        val responses = mutableListOf<MutableLiveData<String>>()
        val accepted = mutableListOf<String>()
        val start = java.util.function.Function<Consumer<Boolean>, androidx.lifecycle.LiveData<String>> {
            MutableLiveData<String>().also { responses += it }
        }
        val onAccepted = Consumer<String> { accepted += "${data.value}:$it" }
        load.load(start, onAccepted)
        load.load(start, onAccepted)
        responses[0].value = "stale"
        responses[1].value = "fresh"
        assertEquals(listOf("fresh:fresh"), accepted)
    }

}
