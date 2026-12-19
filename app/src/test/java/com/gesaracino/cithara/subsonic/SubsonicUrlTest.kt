package com.gesaracino.cithara.subsonic

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * API-004 (REM-002): [Subsonic.getUrl] must not remove the slash after the scheme for a host that
 * starts with "rest", and must stay byte-identical for every other address shape (download and
 * cover cache keys are built from it).
 */
class SubsonicUrlTest {
    private fun urlOf(address: String?): String =
        Subsonic(SubsonicPreferences().apply { serverUrl = address }).url

    /** The expression of the baseline (d81396d9), kept as the oracle for the characterization. */
    private fun baseline(address: String?): String =
        ("$address/rest/").replace("//rest", "/rest")

    @Test
    fun hostsStartingWithRestKeepTheSchemeSlashes() {
        assertEquals("http://rest.example:4533/rest/", urlOf("http://rest.example:4533"))
        assertEquals("https://restic.lan/rest/", urlOf("https://restic.lan/"))
        assertEquals("http://rest:80/rest/", urlOf("http://rest:80"))
    }

    @Test
    fun otherAddressShapesAreUnchanged() {
        val shapes = listOf(
            "http://host", "http://host/", "http://host//", "http://host///",
            "https://host/music", "https://host/music/", "https://host/music//",
            "http://host:4533", "http://host:4533/",
            "http://[::1]:4533", "http://[fd00::1]/", "http://[fd00::1]:4533/music/",
            "http://192.0.2.10:4533", "http://user:pass@host:4533/",
            "https://cloud.example/index.php/apps/music/subsonic",
            "https://cloud.example/index.php/apps/music/subsonic/",
            "http://host/rest", "http://host/rest/", "http://host/music/rest",
            "HTTP://HOST/", "host:4533", "host", "",
            " ", "  http://host/  ", null,
        )
        for (shape in shapes) assertEquals("shape: $shape", baseline(shape), urlOf(shape))
    }

    @Test
    fun expectedLiteralsForCommonShapes() {
        assertEquals("http://host/rest/", urlOf("http://host/"))
        assertEquals("https://host/music/rest/", urlOf("https://host/music/"))
        assertEquals("http://[::1]:4533/rest/", urlOf("http://[::1]:4533"))
    }
}
