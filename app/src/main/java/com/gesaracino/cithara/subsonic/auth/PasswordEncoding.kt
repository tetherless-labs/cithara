package com.gesaracino.cithara.subsonic.auth

/**
 * The hexadecimal password method of the Subsonic API: `p=enc:<hex of the password>`, for example
 * `sesame` becomes `enc:736573616d65`.
 *
 * The password is turned into UTF-8 bytes and every byte is written as two lower-case hex digits,
 * so a byte below 0x10 keeps its leading zero and a character outside ASCII becomes two to four
 * bytes. The old `MusicUtil.passwordHexEncoding` hex-encoded UTF-16 units without padding, which
 * gives a wrong value for control characters and for any non-ASCII character (finding F-32).
 */
object PasswordEncoding {

    private const val PREFIX = "enc:"
    private const val DIGITS = "0123456789abcdef"

    /** Returns `enc:` followed by the lower-case hex of the UTF-8 bytes of [password]. */
    @JvmStatic
    fun hex(password: String): String {
        val bytes = password.toByteArray(Charsets.UTF_8)
        val out = StringBuilder(PREFIX.length + bytes.size * 2).append(PREFIX)
        for (b in bytes) {
            val v = b.toInt() and 0xff
            out.append(DIGITS[v ushr 4]).append(DIGITS[v and 0x0f])
        }
        return out.toString()
    }
}
