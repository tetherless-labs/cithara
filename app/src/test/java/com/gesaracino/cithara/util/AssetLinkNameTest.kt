package com.gesaracino.cithara.util

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AOS-15: a link built where the item's name is known (the player's artist line, the track info)
 * carries it, so an artist link can open a minimal page when neither the server nor the phone has
 * the artist. The name is not part of the link's address, and a link from outside carries none.
 * Robolectric: `Uri` is an Android class.
 */
@RunWith(AndroidJUnit4::class)
class AssetLinkNameTest {
    @Test
    fun aLinkBuiltWithANameCarriesItAndKeepsItsAddress() {
        val link = AssetLinkUtil.buildAssetLink(AssetLinkUtil.TYPE_ARTIST, "ar-1", "Artist One")!!

        assertEquals("Artist One", link.name)
        assertEquals(AssetLinkUtil.TYPE_ARTIST, link.type)
        assertEquals("ar-1", link.id)
        assertEquals("cithara://asset/artist/ar-1", link.uri.toString())
    }

    @Test
    fun aBlankNameMeansNone() {
        for (name in listOf(null, "", "   ")) {
            assertNull(AssetLinkUtil.buildAssetLink(AssetLinkUtil.TYPE_ARTIST, "ar-1", name)!!.name)
        }
    }

    @Test
    fun aLinkWithoutAnIdIsStillNoLink() {
        assertNull(AssetLinkUtil.buildAssetLink(AssetLinkUtil.TYPE_ARTIST, null, "Artist One"))
        assertNull(AssetLinkUtil.buildAssetLink(AssetLinkUtil.TYPE_ARTIST, "", "Artist One"))
    }

    @Test
    fun aLinkFromOutsideCarriesNoName() {
        val link = AssetLinkUtil.parse(Uri.parse("cithara://asset/artist/ar-1"))

        assertNotNull(link)
        assertNull(link!!.name)
    }
}
