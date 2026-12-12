package com.gesaracino.cithara.util

import android.content.SharedPreferences
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.server.ActiveServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class ClearResumePointTest {

    /** Runs [block] against preferences that keep the resume points as one string, like the app. */
    private fun withResumePoints(initial: String?, block: (read: () -> String?) -> Unit) {
        var stored = initial
        val editor = mock<SharedPreferences.Editor>()
        whenever(editor.putString(anyString(), any())).thenAnswer {
            stored = it.getArgument<String?>(1)
            editor
        }
        whenever(editor.commit()).thenReturn(true)
        val prefs = mock<SharedPreferences>()
        whenever(prefs.getString(eq("resume_points"), any())).thenAnswer { stored }
        whenever(prefs.edit()).thenReturn(editor)
        val app = mock<App>()
        whenever(app.preferences).thenReturn(prefs)

        mockStatic(App::class.java).use { appStatic ->
            appStatic.`when`<App> { App.getInstance() }.thenReturn(app)
            mockStatic(ActiveServer::class.java).use { serverStatic ->
                serverStatic.`when`<String> { ActiveServer.current() }.thenReturn("server-a")
                block { stored }
            }
        }
    }

    @Test
    fun clearingAnExistingResumePointReturnsTrueAndRemovesIt() {
        withResumePoints(null) { read ->
            Preferences.saveResumePoint("song-1", 60_000L, "t", "a", "ar", null, null, "podcast", 0L)
            assertEquals(60_000L, Preferences.getResumePoint("song-1"))

            assertTrue(Preferences.clearResumePoint("song-1"))
            assertEquals(0L, Preferences.getResumePoint("song-1"))
            assertFalse(read()!!.contains("song-1"))
        }
    }

    @Test
    fun clearingAMissingResumePointReturnsFalse() {
        withResumePoints(null) {
            assertFalse(Preferences.clearResumePoint("song-1"))
        }
    }

    @Test
    fun clearingTwiceReturnsTrueOnlyTheFirstTime() {
        withResumePoints(null) {
            Preferences.saveResumePoint("song-1", 60_000L, null, null, null, null, null, "audiobook", 0L)

            assertTrue(Preferences.clearResumePoint("song-1"))
            assertFalse(Preferences.clearResumePoint("song-1"))
        }
    }
}
