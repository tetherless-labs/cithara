package com.gesaracino.cithara.util

import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cithara's asset links use the `cithara://` scheme, and the manifest opens exactly those. Links
 * using the predecessor scheme remain unclaimed. Runs on the JVM with Robolectric, which reads the
 * merged manifest's intent filters.
 */
@RunWith(AndroidJUnit4::class)
class AssetLinkSchemeTest {

    private fun opensInMainActivity(link: String): Boolean {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .setPackage(context.packageName)
        return context.packageManager.queryIntentActivities(intent, 0)
            .any { it.activityInfo.name.endsWith(".ui.activity.MainActivity") }
    }

    @Test
    fun linksUseTheCitharaScheme() {
        assertEquals("cithara://asset/album/al-1", AssetLinkUtil.buildLink(AssetLinkUtil.TYPE_ALBUM, "al-1"))
    }

    @Test
    fun theManifestOpensCitharaLinks() {
        assertTrue(opensInMainActivity(AssetLinkUtil.buildLink(AssetLinkUtil.TYPE_SONG, "s-1")!!))
    }

    @Test
    fun predecessorLinksAreNotOpenedOrParsed() {
        assertFalse(opensInMainActivity("tempus://asset/song/s-1"))
        assertNull(AssetLinkUtil.parse(Uri.parse("tempus://asset/song/s-1")))
    }
}
