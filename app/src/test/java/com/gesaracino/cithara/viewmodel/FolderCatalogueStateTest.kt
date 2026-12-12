package com.gesaracino.cithara.viewmodel

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Observer
import com.gesaracino.cithara.testutil.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FolderCatalogueStateTest {
    @get:Rule(order = 0) val instant = InstantTaskExecutorRule()
    @get:Rule(order = 1) val main = MainDispatcherRule()

    @Test
    fun stoppedScreenNeverReplaysThePreviousFolder() = runTest(main.testDispatcher) {
        val answers = MutableSharedFlow<String>(extraBufferCapacity = 1)
        val state = FolderCatalogueState(backgroundScope, "loading") { reload ->
            reload.flatMapLatest { answers }
        }
        val first = mutableListOf<String>()
        val firstObserver = Observer<String> { first += it }
        state.value.observeForever(firstObserver)
        runCurrent()
        answers.emit("old folder")
        runCurrent()
        assertEquals("old folder", first.last())
        state.value.removeObserver(firstObserver)

        state.switchFolder()
        assertEquals("loading", state.value.value)
        val reopened = mutableListOf<String>()
        val reopenedObserver = Observer<String> { reopened += it }
        state.value.observeForever(reopenedObserver)
        runCurrent()
        assertFalse(reopened.contains("old folder"))
        answers.emit("new folder")
        runCurrent()
        assertEquals("new folder", reopened.last())
        state.value.removeObserver(reopenedObserver)
    }
}
