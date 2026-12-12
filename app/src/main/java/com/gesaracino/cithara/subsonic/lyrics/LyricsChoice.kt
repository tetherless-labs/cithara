package com.gesaracino.cithara.subsonic.lyrics

import com.gesaracino.cithara.subsonic.models.LyricsList
import com.gesaracino.cithara.subsonic.models.StructuredLyrics
import java.util.Locale
import java.util.MissingResourceException

/** One line ready to show: its text, trimmed, and when it starts in the song, offset already applied. */
class LyricLine(val text: String, val startMs: Long?)

/** The variant of a lyrics list that is shown, with its usable lines. */
class ChosenLyrics(val variant: StructuredLyrics, val lines: List<LyricLine>, val synced: Boolean)

/**
 * Chooses which `structuredLyrics` variant of a `getLyricsBySongId` answer is shown, and reads its
 * lines safely. Pure: nothing here touches the network, the player or the screen.
 *
 * Choice (F-25, OS-LYRICS-001): among the variants that have something to show, a synced variant
 * first; among those (or among all when none is synced) the first whose `lang` is the device
 * language; otherwise the first. A variant "has something to show" when at least one of its lines
 * has a non-blank text. A variant flagged synced whose lines carry no `start` at all cannot be
 * followed, so it counts as unsynced.
 *
 * Offset (OS-LYRICS-002): `Responses/structuredLyrics.md` at specification commit dfbfccf says
 * "The offset to apply to all lyric timing, in milliseconds, including both `line.start` and
 * `line.end`. Positive means lyrics appear sooner, negative means later. If not included, the
 * offset must be assumed to be 0". A line shown sooner is reached at an earlier playback position,
 * so the playback position at which a line is current is `start - offset`.
 *
 * Bad lines: a line without `value` (a required field, so a non-conformant server) is skipped:
 * there is nothing to show. A line with an empty `value` is kept (an empty line of the song). In a
 * synced variant a line without `start` is kept, so no text is lost, but it has no time: it is
 * never the current line by itself and a tap on it seeks nowhere.
 */
object LyricsChoice {

    /** The variant to show and its lines, or null when the list has nothing to show (use `getLyrics` then). */
    @JvmStatic
    @JvmOverloads
    fun choose(lyricsList: LyricsList?, device: Locale = Locale.getDefault()): ChosenLyrics? =
        choose(lyricsList?.structuredLyrics, device)

    @JvmStatic
    @JvmOverloads
    fun choose(variants: List<StructuredLyrics?>?, device: Locale = Locale.getDefault()): ChosenLyrics? {
        val usable = variants.orEmpty().mapNotNull { it?.let(::read) }
        if (usable.isEmpty()) return null
        val pool = usable.filter { it.synced }.ifEmpty { usable }
        return pool.firstOrNull { speaks(it.variant.lang, device) } ?: pool.first()
    }

    /** Index of the line current at [positionMs] of the song: the last line started, the first line before any. */
    @JvmStatic
    fun currentLineIndex(lines: List<LyricLine>, positionMs: Long): Int {
        var current = 0
        for ((i, line) in lines.withIndex()) {
            val start = line.startMs ?: continue
            if (start > positionMs) break
            current = i
        }
        return current
    }

    private fun read(variant: StructuredLyrics): ChosenLyrics? {
        val texts = variant.line.orEmpty().filterNotNull().filter { it.value != null }
        if (texts.none { !it.value.isNullOrBlank() }) return null
        val synced = variant.synced && texts.any { it.start != null }
        val offset = variant.offset.toLong()
        val lines = texts.map { line ->
            LyricLine(line.value.orEmpty().trim(), if (synced) line.start?.let { it.toLong() - offset } else null)
        }
        return ChosenLyrics(variant, lines, synced)
    }

    /** True when [lang] (ISO 639-1, 639-2/T or 639-2/B, maybe with a region) is the language of [device]. */
    internal fun speaks(lang: String?, device: Locale): Boolean {
        val code = lang?.trim()?.lowercase(Locale.ROOT)?.substringBefore('-')?.substringBefore('_').orEmpty()
        // `xxx` and `und` mean no language (Endpoints/getLyricsBySongId.md, "Special notes about the lang field").
        if (code.isEmpty() || code == "xxx" || code == "und") return false
        val wanted = BIBLIOGRAPHIC_TO_TERMINOLOGY[code] ?: code
        return wanted == device.language.lowercase(Locale.ROOT) || wanted == iso3(device)
    }

    private fun iso3(locale: Locale): String? =
        try {
            locale.isO3Language.lowercase(Locale.ROOT)
        } catch (e: MissingResourceException) {
            null
        }

    // The 639-2/B codes that differ from the 639-2/T code that Java reports; tagged files use either.
    private val BIBLIOGRAPHIC_TO_TERMINOLOGY = mapOf(
        "alb" to "sqi", "arm" to "hye", "baq" to "eus", "bur" to "mya", "chi" to "zho",
        "cze" to "ces", "dut" to "nld", "fre" to "fra", "geo" to "kat", "ger" to "deu",
        "gre" to "ell", "ice" to "isl", "mac" to "mkd", "mao" to "mri", "may" to "msa",
        "per" to "fas", "rum" to "ron", "slo" to "slk", "tib" to "bod", "wel" to "cym",
    )
}
