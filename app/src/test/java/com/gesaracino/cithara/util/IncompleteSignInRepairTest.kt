package com.gesaracino.cithara.util

import android.content.SharedPreferences
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** BS-000-741: which stored sign-in the start-up repair forgets, and what it leaves. */
class IncompleteSignInRepairTest {
    private val prefs = FakeSharedPreferences()
    private var writes = 0

    init {
        prefs.registerOnSharedPreferenceChangeListener { _: SharedPreferences, _: String? -> writes++ }
    }

    @Test
    fun aSecretWithoutAUserNameOrAServerAddressIsForgotten() {
        val incomplete = listOf(
            mapOf("password" to "p"),
            mapOf("token" to "t"),
            mapOf("password" to "", "server" to "http://s"),
            mapOf("password" to "p", "server" to "http://s"),
            mapOf("token" to "t", "salt" to "a", "user" to "u"),
            mapOf("password" to "p", "server" to "http://s", "user" to ""),
            mapOf("password" to "p", "server" to "http://s", "user" to "  "),
            mapOf("token" to "t", "user" to "u", "server" to ""),
            mapOf("token" to "t", "user" to "u", "server" to " "),
        )
        for (stored in incomplete) {
            store(stored + ("server_id" to "id") + ("other" to "kept"))
            prefs.edit().putBoolean("session_unverified", true).putBoolean("low_security", true).commit()

            assertTrue("$stored", IncompleteSignInRepair.repair(prefs))

            assertEquals(
                "$stored",
                mapOf("other" to "kept", "session_unverified" to false, "low_security" to false),
                prefs.all,
            )
        }
    }

    @Test
    fun aCompleteSignInOrNoSecretIsLeftAloneAndNothingIsWritten() {
        val untouched = listOf(
            emptyMap(),
            mapOf("server_id" to "id", "server" to "http://s", "user" to "u", "password" to "p"),
            mapOf("server" to "http://s", "user" to "u", "token" to "t", "salt" to "a"),
            // No server id is not treated as incomplete.
            mapOf("server" to "http://s", "user" to "u", "password" to "p"),
            mapOf("server_id" to "id", "server" to "http://s", "user" to "u"),
            mapOf("salt" to "a", "user" to "u"),
        )
        for (stored in untouched) {
            store(stored)
            writes = 0

            assertFalse("$stored", IncompleteSignInRepair.repair(prefs))

            assertEquals("$stored", 0, writes)
            assertEquals("$stored", stored, prefs.all)
        }
    }

    private fun store(values: Map<String, String>) {
        val editor = prefs.edit().clear()
        values.forEach { (key, value) -> editor.putString(key, value) }
        editor.commit()
    }
}
