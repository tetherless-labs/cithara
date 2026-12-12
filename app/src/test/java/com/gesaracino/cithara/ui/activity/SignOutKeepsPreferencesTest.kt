package com.gesaracino.cithara.ui.activity

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Signing out or switching server clears the account (credentials, server id, session flags, server
 * log) but none of the user's global preferences. `resetUserSession` is private and needs the whole
 * activity, so this is checked in the source, like the server log audit.
 */
class SignOutKeepsPreferencesTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    private val signOut: String =
        File(root, "src/main/java/com/gesaracino/cithara/ui/activity/MainActivity.java").readText()
            .substringAfter("private void resetUserSession()").substringBefore("\n    }")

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
            "FavoriteRegistry.clear();", "Preferences.setServerId(null);", "Preferences.setToken(null);",
            "Preferences.setPassword(null);", "Preferences.setServer(null);", "Preferences.setUser(null);",
            "ServerLog.clear();",
        )) {
            assertTrue("$call must still run at sign-out", signOut.contains(call))
        }
    }
}
