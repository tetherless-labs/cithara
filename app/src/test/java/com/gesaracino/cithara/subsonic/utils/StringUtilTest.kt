package com.gesaracino.cithara.subsonic.utils

import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import org.junit.Assert.assertEquals
import org.junit.Test
import java.security.MessageDigest

/** FU-27: the token is the md5 of the UTF-8 bytes of password + salt, whatever the platform charset. */
class StringUtilTest {

    private fun md5Hex(bytes: ByteArray) =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    @SpecRequirement("SUB-AUTH-002")
    @Test
    fun tokenOfANonAsciiPasswordIsTheMd5OfItsUtf8BytesPlusTheSalt() {
        val password = "cafè € 🎵 p&ss"
        val salt = "c19f3a"

        assertEquals(md5Hex((password + salt).toByteArray(Charsets.UTF_8)), StringUtil.tokenize(password + salt))
    }

    @SpecRequirement("SUB-AUTH-002")
    @Test
    fun tokenOfAnAsciiPasswordMatchesTheKnownSpecificationExample() {
        // Subsonic API documentation: password "sesame", salt "c19b2d" gives 26719a1196d2a940705a59634eb18eab.
        assertEquals("26719a1196d2a940705a59634eb18eab", StringUtil.tokenize("sesamec19b2d"))
    }
}
