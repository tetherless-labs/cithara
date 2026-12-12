package com.gesaracino.cithara.util

import com.gesaracino.cithara.testutil.FakeSharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * The keys of the retired local-address feature are removed once at start-up, so a user who was on
 * the local address when the app updated continues on the primary address. Nothing else is touched.
 */
class RetiredAddressKeysTest {
    private val retired = listOf("local_address", "in_use_server_address", "next_server_switch")

    @Test
    fun removesAllThreeRetiredKeysAndKeepsTheOthers() {
        val prefs = FakeSharedPreferences()
        prefs.edit()
            .putString("server", "https://music.example.org")
            .putString("user", "someone")
            .putString("local_address", "http://192.168.1.5:4533")
            .putString("in_use_server_address", "http://192.168.1.5:4533")
            .putLong("next_server_switch", 1L)
            .commit()

        Preferences.removeRetiredAddressKeys(prefs)

        for (key in retired) assertFalse(key, prefs.contains(key))
        assertEquals("https://music.example.org", prefs.getString("server", null))
        assertEquals("someone", prefs.getString("user", null))
    }

    @Test
    fun removesAKeyThatIsAloneAndIsHarmlessWhenRunAgain() {
        val prefs = FakeSharedPreferences()
        prefs.edit().putString("in_use_server_address", "http://192.168.1.5:4533").commit()

        Preferences.removeRetiredAddressKeys(prefs)
        Preferences.removeRetiredAddressKeys(prefs)

        assertFalse(prefs.contains("in_use_server_address"))
        assertEquals(emptyMap<String, Any>(), prefs.all)
    }

    @Test
    fun writesNothingWhenNoRetiredKeyIsPresent() {
        val prefs = FakeSharedPreferences()
        prefs.edit().putString("server", "https://music.example.org").commit()
        var changes = 0
        prefs.registerOnSharedPreferenceChangeListener { _, _ -> changes++ }

        Preferences.removeRetiredAddressKeys(prefs)

        assertEquals(0, changes)
        assertEquals("https://music.example.org", prefs.getString("server", null))
    }
}
