package com.gesaracino.cithara.ui.fragment

import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * BS-000-741: the app's own `App.onCreate` forgets an incomplete sign-in. Robolectric runs it before a test can set the
 * settings, so each application here stores them itself and then starts as the app does.
 */
@RunWith(AndroidJUnit4::class)
class IncompleteSignInAtProcessStartTest {
    abstract class StartsOn(private val stored: Map<String, String>) : App() {
        override fun onCreate() {
            val editor = PreferenceManager.getDefaultSharedPreferences(this).edit()
            stored.forEach { (key, value) -> editor.putString(key, value) }
            editor.commit()
            super.onCreate()
        }
    }

    class WithoutUser : StartsOn(mapOf("server_id" to "id", "server" to "http://127.0.0.1:1", "password" to "p"))

    class WithoutServer : StartsOn(mapOf("server_id" to "id", "user" to "u", "token" to "t", "salt" to "a"))

    @Test
    @Config(application = WithoutUser::class)
    fun aStartForgetsASignInWithoutAUserName() = nothingOfTheSignInIsLeft()

    @Test
    @Config(application = WithoutServer::class)
    fun aStartForgetsASignInWithoutAServerAddress() = nothingOfTheSignInIsLeft()

    private fun nothingOfTheSignInIsLeft() {
        val stored = App.getInstance().preferences.all.keys
        assertEquals(emptyList<String>(), listOf("server_id", "server", "user", "password", "token", "salt").filter { it in stored })
    }
}
