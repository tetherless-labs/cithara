package com.gesaracino.cithara.ui.activity

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Signing out or switching server clears the account (credentials, server id, session flags, server
 * log) but none of the user's global preferences. `MainActivity.quit` needs the whole activity, and
 * what it calls ends more than a test can watch, so this is checked in the source, like the server
 * log audit.
 */
class SignOutKeepsPreferencesTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    // A function that is not found fails the test: what is not there would pass every "must not".
    private fun body(path: String, signature: String): String {
        val source = File(root, "src/main/java/com/gesaracino/cithara/$path").readText()
        assertTrue("$signature is in $path", source.contains(signature))
        return source.substringAfter(signature).substringBefore("\n    }")
            .lines().filterNot { it.trim().startsWith("//") }.joinToString("\n")
    }

    private val signOut: String get() = body("ui/server/SignedInSession.kt", "fun end(context: Context)")

    @Test
    fun signingOutEndsTheSession() {
        assertTrue(body("ui/activity/MainActivity.java", "public void quit()").contains("SignedInSession.end(this);"))
    }

    @Test
    fun noGlobalPreferenceIsReset() {
        for (setter in listOf(
            "setPlaybackSpeed", "setSkipSilenceMode", "setDataSavingMode",
            "setStarredSyncEnabled", "setStarredAlbumsSyncEnabled",
        )) {
            assertFalse("$setter must not run at sign-out", signOut.contains("Preferences.$setter("))
        }
    }

    @Test
    fun theAccountIsStillCleared() {
        for (call in listOf(
            "FavoriteRegistry.clear()", "Preferences.setServerId(null)", "Preferences.setToken(null)",
            "Preferences.setPassword(null)", "Preferences.setServer(null)", "Preferences.setUser(null)",
            "ServerLog.clear()",
        )) {
            assertTrue("$call must still run at sign-out", signOut.contains(call))
        }
    }
}
