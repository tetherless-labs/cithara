package com.gesaracino.cithara.viewmodel

import android.content.SharedPreferences
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.Observer
import com.gesaracino.cithara.util.Preferences
import java.util.function.Consumer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify

class ContinueListeningLiveDataTest {
    @get:Rule val instant = InstantTaskExecutorRule()

    private fun point(id: String, position: Long) = Preferences.ResumePoint(
        id, position, id, null, null, null, null, "podcast", 1L,
    )

    @Test fun progressAndCompletionReloadLocallyAndOldReadsCannotWin() {
        val prefs = mock<SharedPreferences>()
        val servers = MutableLiveData<String?>("a")
        val tombstones = MutableLiveData(0)
        val counts = MutableLiveData(0)
        val starts = MutableLiveData(0)
        val ends = MutableLiveData(0)
        val pending = mutableListOf<Consumer<List<Preferences.ResumePoint>>>()
        val observed = ContinueListeningLiveData(prefs, servers, { "a" }, { tombstones },
            { pending += it }, counts, starts, ends)
        val observer = Observer<List<Preferences.ResumePoint>?> { }
        observed.observeForever(observer)
        val listener = argumentCaptor<SharedPreferences.OnSharedPreferenceChangeListener>()
        verify(prefs).registerOnSharedPreferenceChangeListener(listener.capture())

        val initial = pending.last()
        listener.firstValue.onSharedPreferenceChanged(prefs, "resume_points")
        val progress = pending.last()
        progress.accept(listOf(point("episode", 300)))
        initial.accept(emptyList())
        assertEquals(300L, observed.value!!.single().position)
        listener.firstValue.onSharedPreferenceChanged(prefs, "resume_points")
        val advanced = pending.last()
        advanced.accept(listOf(point("episode", 600)))
        progress.accept(listOf(point("episode", 300)))
        assertEquals(600L, observed.value!!.single().position)

        tombstones.value = 1
        val completion = pending.last()
        completion.accept(emptyList())
        advanced.accept(listOf(point("episode", 600)))
        assertTrue(observed.value!!.isEmpty())
        val count = pending.size
        listener.firstValue.onSharedPreferenceChanged(prefs, "unrelated")
        assertEquals(count, pending.size)
        observed.removeObserver(observer)
        verify(prefs).unregisterOnSharedPreferenceChangeListener(any())
    }

    @Test fun switchAndIdentityInvalidationDiscardEarlierCallbacks() {
        val prefs = mock<SharedPreferences>()
        var active: String? = "a"
        val servers = MutableLiveData<String?>(active)
        val tombstones = mutableMapOf("a" to MutableLiveData(0), "b" to MutableLiveData(0))
        val counts = MutableLiveData(0)
        val starts = MutableLiveData(0)
        val ends = MutableLiveData(0)
        val pending = mutableListOf<Consumer<List<Preferences.ResumePoint>>>()
        val observed = ContinueListeningLiveData(prefs, servers, { active }, { tombstones.getValue(it) },
            { pending += it }, counts, starts, ends)
        val observer = Observer<List<Preferences.ResumePoint>?> { }
        observed.observeForever(observer)
        val oldA = pending.last()
        active = "b"; servers.value = "b"
        val oldB = pending.last()
        active = "a"; servers.value = "a"
        val freshA = pending.last()
        oldA.accept(listOf(point("old-a", 1)))
        oldB.accept(listOf(point("b", 2)))
        assertNull(observed.value)
        freshA.accept(listOf(point("a", 3)))
        assertEquals("a", observed.value!!.single().id)
        starts.value = 1
        assertNull(observed.value)
        freshA.accept(listOf(point("old-a", 1)))
        assertNull(observed.value)
        pending.last().accept(emptyList())
        assertTrue(observed.value!!.isEmpty())
        observed.removeObserver(observer)
    }
}
