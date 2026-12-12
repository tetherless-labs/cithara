package com.gesaracino.cithara.glide

import com.bumptech.glide.signature.ObjectKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoverArtCacheKeyTest {
    private val publicBase = "https://music.example.com/rest/"
    private val localBase = "http://192.168.1.5:4533/rest/"

    private fun url(
        base: String,
        id: String = "al-1_abc",
        size: Int? = 500,
        auth: String = "u=bob&s=salt1&t=token1"
    ): String = "${base}getCoverArt?$auth&v=1.16.1&c=Cithara" +
        (size?.let { "&size=$it" } ?: "") + "&id=$id"

    private fun key(url: String?, serverId: String? = "srv-1", base: String? = publicBase) =
        CoverArtCacheKey.coverArtCacheKey(url, serverId, base)

    @Test
    fun key_hasServerIdAndSize() {
        assertEquals("cover|srv-1|al-1_abc|500", key(url(publicBase)))
    }

    @Test
    fun sameKey_whenAuthChanges() {
        val before = key(url(publicBase, auth = "u=bob&s=salt1&t=token1"))
        val after = key(url(publicBase, auth = "u=bob&s=salt2&t=token2"))
        val plaintext = key(url(publicBase, auth = "u=bob&p=enc:70617373"))
        assertEquals(before, after)
        assertEquals(before, plaintext)
    }

    @Test
    fun sameKey_whenInUseAddressSwitches() {
        assertEquals(
            key(url(publicBase), base = publicBase),
            key(url(localBase), base = localBase)
        )
    }

    @Test
    fun sameKey_whenSchemeDiffers() {
        assertEquals(
            key(url(publicBase), base = publicBase),
            key(url("http://music.example.com/rest/"), base = "http://music.example.com/rest/")
        )
    }

    @Test
    fun differentKey_forDifferentServerIdIdOrSize() {
        val reference = key(url(publicBase))
        assertNotEquals(reference, key(url(publicBase), serverId = "srv-2"))
        assertNotEquals(reference, key(url(publicBase, id = "al-2_abc")))
        assertNotEquals(reference, key(url(publicBase, size = 300)))
    }

    @Test
    fun noSizeParameter_usesOrig() {
        assertEquals("cover|srv-1|al-1_abc|orig", key(url(publicBase, size = null)))
    }

    @Test
    fun subPathServer_isSupported() {
        val base = "https://example.com/navidrome/rest/"
        assertEquals("cover|srv-1|al-1_abc|500", key(url(base), base = base))
    }

    @Test
    fun nonCoverArtUrl_returnsNull() {
        assertNull(key("${publicBase}stream?u=bob&id=song1"))
        assertNull(key("${publicBase}getCoverArtX?u=bob&id=1"))
        assertNull(key("https://music.example.com/rest/ping"))
        assertNull(key("https://music.example.com/rest/getCoverArt/x?id=1"))
    }

    @Test
    fun missingOrEmptyId_returnsNull() {
        assertNull(key("${publicBase}getCoverArt?u=bob&size=500"))
        assertNull(key("${publicBase}getCoverArt?u=bob&size=500&id="))
    }

    @Test
    fun nullOrEmptyServerId_returnsNull() {
        assertNull(key(url(publicBase), serverId = null))
        assertNull(key(url(publicBase), serverId = ""))
    }

    @Test
    fun foreignHost_returnsNull() {
        assertNull(key(url("https://other.example.org/rest/"), base = publicBase))
        // the other address of the same server is foreign while it is not the one in use
        assertNull(key(url(localBase), base = publicBase))
    }

    @Test
    fun nullUrlOrBase_returnsNull() {
        assertNull(key(null))
        assertNull(key(url(publicBase), base = null))
        assertNull(key(url(publicBase), base = ""))
    }

    @Test
    fun unparseableUrl_returnsNull() {
        assertNull(key("not a url", base = "not a url"))
    }

    @Test
    fun loaderSourceKey_usesStableKeyWhenPresent_elseUrl() {
        val u = url(publicBase)
        assertEquals(ObjectKey("cover|srv-1|al-1_abc|500"), IPv6StringLoader.sourceKey(u, "cover|srv-1|al-1_abc|500"))
        assertEquals(ObjectKey(u), IPv6StringLoader.sourceKey(u, null))
    }
}
