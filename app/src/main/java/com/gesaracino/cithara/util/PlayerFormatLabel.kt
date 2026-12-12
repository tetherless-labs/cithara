package com.gesaracino.cithara.util

import java.util.Locale

/** The text of the format chip of the player: the file's format and bitrate, as in "MP3 · 32 kbps". */
object PlayerFormatLabel {
    private const val SEPARATOR = " · "

    // A short plain token like "mp3" or "flac" is a format name, shown in capitals. Anything else
    // ("Unknown format", "mp3 (Transcoding)") is already a sentence.
    private val FORMAT_NAME = Regex("[A-Za-z0-9]{1,6}")

    /** The format as the chip shows it: "mp3" becomes "MP3". */
    @JvmStatic
    fun extension(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        return if (FORMAT_NAME.matches(trimmed)) trimmed.uppercase(Locale.ROOT) else trimmed
    }

    /** "32 kbps", or null when the bitrate is unknown. */
    @JvmStatic
    fun bitrate(kbps: Int): String? = if (kbps > 0) "$kbps kbps" else null

    /** The chip's text: the format, then the bitrate when there is one and it is to be shown. */
    @JvmStatic
    fun build(extension: String?, bitrate: String?, showBitrate: Boolean): String {
        val parts = ArrayList<String>(2)
        if (!extension.isNullOrBlank()) parts.add(extension.trim())
        if (showBitrate && !bitrate.isNullOrBlank()) parts.add(bitrate.trim())
        return parts.joinToString(SEPARATOR)
    }
}
