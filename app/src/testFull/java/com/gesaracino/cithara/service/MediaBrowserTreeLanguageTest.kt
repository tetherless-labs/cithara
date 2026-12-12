package com.gesaracino.cithara.service

import android.content.Context
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.repository.AutomotiveRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * REM-071 (F-031): the car browse tree is rebuilt on every root request, so its titles follow the
 * language chosen in Settings on Android 7-12, where the bare application context ignores it.
 */
@RunWith(AndroidJUnit4::class)
class MediaBrowserTreeLanguageTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun rootTitle(language: String): String {
        PreferenceManager.getDefaultSharedPreferences(context).edit().putString("language", language).commit()
        MediaBrowserTree.initialize(context, AutomotiveRepository())
        MediaBrowserTree.buildTree()
        return MediaBrowserTree.getRootItem().mediaMetadata.title.toString()
    }

    @After
    fun reset() {
        PreferenceManager.getDefaultSharedPreferences(context).edit().putString("language", "default").commit()
    }

    @Test
    @Config(sdk = [30])
    fun api30_chosenItalian_theRootTitleIsItalianThenEnglishAgain() {
        assertEquals("Cartella principale", rootTitle("it-IT"))
        assertEquals("Root folder", rootTitle("default"))
    }
}
