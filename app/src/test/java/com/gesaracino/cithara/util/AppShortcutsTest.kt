package com.gesaracino.cithara.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppShortcutsTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun noShortcutIsPublishedAnyMore() {
        assertTrue(AppShortcuts.build(context).isEmpty())
    }

    @Test
    fun theIntroductionShortcutIsRetiredSoPinnedCopiesAreDisabled() {
        assertEquals(listOf("login_activity_shortcut"), AppShortcuts.RETIRED_IDS)
    }
}
