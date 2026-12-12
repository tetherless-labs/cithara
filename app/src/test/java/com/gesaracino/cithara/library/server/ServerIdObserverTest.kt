package com.gesaracino.cithara.library.server

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Observer
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.testutil.MainDispatcherRule
import com.gesaracino.cithara.util.Preferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class ServerIdObserverTest {

    @get:Rule(order = 0)
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    @get:Rule(order = 1)
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var prefs: FakeSharedPreferences
    private val observersToClose = mutableListOf<ServerIdObserver>()

    @Before
    fun setUp() {
        prefs = FakeSharedPreferences()
    }

    @After
    fun tearDown() {
        observersToClose.forEach { it.close() }
    }

    private fun newObserver(): ServerIdObserver =
        ServerIdObserver(prefs).also { observersToClose.add(it) }

    /** Observes [observer] as LiveData and returns the list of received values, in order. */
    private fun collect(observer: ServerIdObserver, block: () -> Unit): List<String?> {
        val received = mutableListOf<String?>()
        val liveDataObserver = Observer<String?> { received.add(it) }
        val liveData = observer.asLiveData()
        liveData.observeForever(liveDataObserver)
        try {
            block()
        } finally {
            liveData.removeObserver(liveDataObserver)
        }
        return received
    }

    @Test
    fun initialValueEqualsStoredValue() {
        prefs.edit().putString(Preferences.SERVER_ID, "server-1").apply()

        assertEquals("server-1", newObserver().serverId.value)
    }

    @Test
    fun initialValueIsNullWhenNothingStored() {
        assertNull(newObserver().serverId.value)
    }

    @Test
    fun changeEmitsNewValue() {
        val observer = newObserver()

        val received = collect(observer) {
            prefs.edit().putString(Preferences.SERVER_ID, "server-1").apply()
            prefs.edit().putString(Preferences.SERVER_ID, "server-2").apply()
        }

        assertEquals(listOf(null, "server-1", "server-2"), received)
        assertEquals("server-2", observer.serverId.value)
    }

    @Test
    fun settingKeyToNullEmitsNull() {
        prefs.edit().putString(Preferences.SERVER_ID, "server-1").apply()
        val observer = newObserver()

        val received = collect(observer) {
            prefs.edit().putString(Preferences.SERVER_ID, null).apply()
        }

        assertEquals(listOf("server-1", null), received)
        assertNull(observer.serverId.value)
    }

    @Test
    fun unrelatedKeyChangeDoesNotEmit() {
        prefs.edit().putString(Preferences.SERVER_ID, "server-1").apply()
        val observer = newObserver()

        val received = collect(observer) {
            prefs.edit().putString("some_other_key", "value").apply()
            prefs.edit().putBoolean(Preferences.UPNP_ENABLED, true).apply()
        }

        assertEquals(listOf<String?>("server-1"), received)
    }

    @Test
    fun clearWithNullKeyTriggersReread() {
        prefs.edit().putString(Preferences.SERVER_ID, "server-1").apply()
        val observer = newObserver()

        val received = collect(observer) {
            prefs.edit().clear().apply()
        }

        assertEquals(listOf("server-1", null), received)
        assertNull(observer.serverId.value)
    }

    @Test
    fun noEmissionsAfterClose() {
        prefs.edit().putString(Preferences.SERVER_ID, "server-1").apply()
        val observer = newObserver()

        val received = collect(observer) {
            observer.close()
            prefs.edit().putString(Preferences.SERVER_ID, "server-2").apply()
            prefs.edit().clear().apply()
        }

        assertEquals(listOf<String?>("server-1"), received)
        assertEquals("server-1", observer.serverId.value)
    }

    @Test
    fun currentEqualsStoredValueIncludingRightAfterWrite() {
        val observer = newObserver()
        assertNull(observer.current())

        prefs.edit().putString(Preferences.SERVER_ID, "server-1").commit()
        assertEquals("server-1", observer.current())

        prefs.edit().putString(Preferences.SERVER_ID, "server-2").apply()
        assertEquals("server-2", observer.current())

        prefs.edit().remove(Preferences.SERVER_ID).apply()
        assertNull(observer.current())
    }

    @Test
    fun currentIsExactAfterCloseWhileFlowIsStale() {
        val observer = newObserver()
        observer.close()

        prefs.edit().putString(Preferences.SERVER_ID, "server-1").apply()

        assertEquals("server-1", observer.current())
        assertNull(observer.serverId.value)
    }

    @Test
    fun customKeyIsHonoured() {
        val observer = ServerIdObserver(prefs, "custom_key").also { observersToClose.add(it) }

        val received = collect(observer) {
            prefs.edit().putString(Preferences.SERVER_ID, "ignored").apply()
            prefs.edit().putString("custom_key", "mine").apply()
        }

        assertEquals(listOf(null, "mine"), received)
    }
}
