package com.gesaracino.cithara.util

import android.content.SharedPreferences
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.server.ActiveServer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * The preferences are modelled as the platform specifies them. `apply()` updates the process's view at
 * once and reaches the disk later, so a process killed before that loses it; `commit()` is on the disk when it returns.
 * "Killed" is the disk content. A finished item that has no bookmark is cleared by `clearResumePointFor`: the clear must
 * be on the disk when it returns, or the item is in Continue Listening again after a kill.
 */
class ResumeClearDurabilityTest {
    private val disk = mutableMapOf<String, String?>()
    private val memory = mutableMapOf<String, String?>()

    private fun <T> withPreferences(block: () -> T): T {
        val editor = mock<SharedPreferences.Editor>()
        val staged = mutableMapOf<String, String?>()
        whenever(editor.putString(anyString(), any())).thenAnswer { staged[it.getArgument(0)] = it.getArgument(1); editor }
        whenever(editor.commit()).thenAnswer { memory.putAll(staged); disk.putAll(staged); staged.clear(); true }
        // apply: visible to this process now, on the disk only after a flush the test never gives (the process is killed first)
        whenever(editor.apply()).thenAnswer { memory.putAll(staged); staged.clear(); Unit }
        val prefs = mock<SharedPreferences>()
        whenever(prefs.getString(anyString(), any())).thenAnswer { memory[it.getArgument<String>(0)] ?: it.getArgument(1) }
        whenever(prefs.edit()).thenReturn(editor)
        val app = mock<App>()
        whenever(app.preferences).thenReturn(prefs)
        return mockStatic(App::class.java).use { apps ->
            apps.`when`<App> { App.getInstance() }.thenReturn(app)
            mockStatic(ActiveServer::class.java).use { servers ->
                servers.`when`<String> { ActiveServer.current() }.thenReturn("a")
                block()
            }
        }
    }

    @Test fun aFinishedItemWithNoBookmarkIsNotInContinueListeningAfterAKill() = withPreferences {
        Preferences.saveResumePoint("episode", 100, null, null, null, null, null, "podcast", 0)
        assertTrue(disk["resume_points"]!!.contains("episode")) // the save is a commit
        assertTrue(Preferences.clearResumePointFor("a", "episode", null))
        assertTrue("the process sees it gone", Preferences.getContinueListeningFor("a").isEmpty())
        // The process is killed here: only the disk is left.
        assertFalse("the clear reached the disk", disk["resume_points"]!!.contains("episode"))
    }

    @Test fun anAbsentPointStillInvalidatesAndWritesNothing() = withPreferences {
        val before = Preferences.serverResumeInvalidation("a")
        assertFalse(Preferences.clearResumePointFor("a", "none", null))
        assertTrue(Preferences.serverResumeInvalidation("a") > before)
        assertNull(disk["resume_points"])
    }
}
