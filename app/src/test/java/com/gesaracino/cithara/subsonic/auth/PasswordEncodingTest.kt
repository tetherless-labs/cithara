package com.gesaracino.cithara.subsonic.auth

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PasswordEncodingTest {

    // Test strings only, never a real password.
    private val samples = listOf(
        "sesame",
        "",
        "è",
        "€",
        "🎵", // U+1F3B5, outside the BMP: a surrogate pair, 4 UTF-8 bytes
        "cafè € 🎵",
        "\u0001",
        "a\tb\nc\r\u0000\u001f\u007f",
        "&#+%",
        "p&ss#w+rd%41 =?/",
    )

    private fun decode(encoded: String): ByteArray {
        assertTrue(encoded.startsWith("enc:"))
        val hex = encoded.removePrefix("enc:")
        assertEquals(0, hex.length % 2)
        return ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    @Test
    fun specificationExample() {
        assertEquals("enc:736573616d65", PasswordEncoding.hex("sesame"))
    }

    @Test
    fun emptyPasswordIsJustThePrefix() {
        assertEquals("enc:", PasswordEncoding.hex(""))
    }

    @Test
    fun accentedLetterIsTwoUtf8Bytes() {
        assertEquals("enc:c3a8", PasswordEncoding.hex("è"))
    }

    @Test
    fun euroSignIsThreeUtf8Bytes() {
        assertEquals("enc:e282ac", PasswordEncoding.hex("€"))
    }

    @Test
    fun emojiOutsideTheBmpIsFourUtf8Bytes() {
        assertEquals("enc:f09f8eb5", PasswordEncoding.hex("🎵"))
    }

    @Test
    fun controlCharactersKeepTheirLeadingZero() {
        assertEquals("enc:01", PasswordEncoding.hex("\u0001"))
        assertEquals("enc:09", PasswordEncoding.hex("\t"))
        assertEquals("enc:0a", PasswordEncoding.hex("\n"))
        assertEquals("enc:0d0a00", PasswordEncoding.hex("\r\n\u0000"))
    }

    @Test
    fun urlSpecialCharactersAreEncodedAsPlainBytes() {
        assertEquals("enc:26232b25", PasswordEncoding.hex("&#+%"))
    }

    @Test
    fun hexDigitsAreLowerCaseAndTwoPerByte() {
        for (sample in samples) {
            val hex = PasswordEncoding.hex(sample).removePrefix("enc:")
            assertEquals(sample.toByteArray(Charsets.UTF_8).size * 2, hex.length)
            assertTrue(hex.all { it in '0'..'9' || it in 'a'..'f' })
        }
    }

    @Test
    fun roundTripGivesTheOriginalUtf8Bytes() {
        for (sample in samples) {
            val decoded = decode(PasswordEncoding.hex(sample))
            assertArrayEquals(sample.toByteArray(Charsets.UTF_8), decoded)
            assertEquals(sample, String(decoded, Charsets.UTF_8))
        }
    }
}
