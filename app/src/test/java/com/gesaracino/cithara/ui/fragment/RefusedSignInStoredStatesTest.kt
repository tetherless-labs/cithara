package com.gesaracino.cithara.ui.fragment

import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** BS-000-741: what a process that ends while a refused sign-in is being cleared would find stored. */
@RunWith(AndroidJUnit4::class)
class RefusedSignInStoredStatesTest {
    @get:Rule
    val subsonic = SubsonicClientRule.forUrl("http://127.0.0.1:1")

    private val prefs: SharedPreferences get() = App.getInstance().preferences
    private var unverifiedBefore: Boolean? = null

    @After
    fun putBack() {
        prefs.edit().apply {
            unverifiedBefore?.let { putBoolean(UNVERIFIED, it) } ?: remove(UNVERIFIED)
        }.commit()
    }

    @Test
    fun noStoredStateHasASecretWithoutItsUserNameAndServerAddress() {
        unverifiedBefore = prefs.all[UNVERIFIED] as Boolean?
        subsonic.signIn()
        prefs.edit().putString("token", "a-token").putString("salt", "a-salt").putString("client_cert", "a-certificate")
            .putString("custom_headers", "a: header").putBoolean("low_security", true).putBoolean(UNVERIFIED, true).commit()

        val states = mutableListOf<Map<String, Any?>>()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { stored, _ -> states += stored.all }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        try {
            LoginFragment::class.java.getDeclaredMethod("resetServerPreference").apply { isAccessible = true }
                .invoke(LoginFragment())
        } finally {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }

        assertTrue("something was written", states.isNotEmpty())
        states.forEachIndexed { step, stored ->
            if ("password" in stored || "token" in stored) {
                assertTrue("write $step holds a secret without user name or server: ${stored.keys}", "user" in stored && "server" in stored)
            }
        }
        val after = prefs.all
        assertEquals(
            emptyList<String>(),
            listOf("server_id", "server", "user", "password", "token", "salt", "client_cert", "custom_headers").filter { it in after },
        )
        assertEquals(false, after["low_security"])
        assertEquals(false, after[UNVERIFIED])
    }

    private companion object {
        const val UNVERIFIED = "session_unverified"
    }
}
