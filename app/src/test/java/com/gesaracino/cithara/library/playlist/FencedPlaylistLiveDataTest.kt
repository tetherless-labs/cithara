package com.gesaracino.cithara.library.playlist

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Observer
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.testutil.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FencedPlaylistLiveDataTest {
    @get:Rule val instant = InstantTaskExecutorRule()
    @get:Rule val main = MainDispatcherRule()

    @Test fun replacementClearsOldRowsAndResumesOnlyAfterPurge() = runTest(main.testDispatcher) {
        val changes = ServerChangeCounter(backgroundScope)
        var active: String? = "a"
        val source = MutableStateFlow(listOf(Playlist("old")))
        val live = FencedPlaylistLiveData("a", changes, { active }, backgroundScope, main.testDispatcher) { source }
        val seen = mutableListOf<List<String>>()
        val observer = Observer<List<Playlist>> { seen.add(it.map(Playlist::id)) }
        live.observeForever(observer)
        runCurrent()
        assertEquals(listOf("old"), seen.last())
        changes.beginPurge("a")
        source.value = listOf(Playlist("during"))
        runCurrent()
        assertEquals(emptyList<String>(), seen.last())
        source.value = listOf(Playlist("new"))
        changes.endPurge("a")
        runCurrent()
        assertEquals(listOf("new"), seen.last())
        active = "b"
        source.value = listOf(Playlist("wrong-server"))
        runCurrent()
        assertEquals(listOf("new"), seen.last())
        live.removeObserver(observer)
    }
}
