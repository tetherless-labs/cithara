package com.gesaracino.cithara.util

/** How much the streaming cache takes, as the Settings row shows it. */
object StreamingCacheUsageText {
    private const val MIB = 1024L * 1024L

    /**
     * The number the row's summary puts before "MiB": "0" for an empty cache, "< 1" for a cache that
     * holds something but less than 1 MiB (whole MiB would show 0), else whole MiB, rounded down.
     */
    fun figure(bytes: Long): String =
        if (bytes in 1 until MIB) "< 1" else (maxOf(bytes, 0L) / MIB).toString()

    fun format(bytes: Long): String = "${figure(bytes)} MiB"
}
