package com.gesaracino.cithara.ui.fragment.bottomsheetdialog

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AlbumPlaylistActionTest {
    @get:Rule val instant = InstantTaskExecutorRule()

    @Test fun delayedTracksOpenChooserOnceAndEmptyTracksReportFailure() {
        val owner = TestOwner()
        val tracks = MutableLiveData<List<Child>>()
        val answers = mutableListOf<List<Child>>()
        AlbumPlaylistAction.run(tracks, owner) { answers.add(it) }
        assertEquals(0, answers.size)
        val songs = listOf(Child("track"))
        tracks.value = songs
        tracks.value = emptyList()
        assertEquals(listOf(songs), answers)

        val failed = MutableLiveData<List<Child>>()
        AlbumPlaylistAction.run(failed, owner) { answers.add(it) }
        failed.value = emptyList()
        assertEquals(emptyList<Child>(), answers.last())
    }

    @Test fun destroyedSheetDoesNotOpenChooser() {
        val owner = TestOwner()
        val tracks = MutableLiveData<List<Child>>()
        var opened = false
        AlbumPlaylistAction.run(tracks, owner) { opened = true }
        owner.registry.currentState = Lifecycle.State.DESTROYED
        tracks.value = listOf(Child("track"))
        assertEquals(false, opened)
    }

    private class TestOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = registry
    }
}
