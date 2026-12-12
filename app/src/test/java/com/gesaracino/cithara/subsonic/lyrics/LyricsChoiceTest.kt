package com.gesaracino.cithara.subsonic.lyrics

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.LyricsList
import com.gesaracino.cithara.subsonic.utils.EmptyDateTypeAdapter
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date
import java.util.Locale

/**
 * LIB-006 (F-25, F-17): which variant of a `getLyricsBySongId` answer is shown, how its `offset`
 * moves the lines, when the screen falls back to `getLyrics`, and that a bad line never stops it.
 * The answers are parsed with the Gson setup of the app, as in `UserDataModelsParsingTest`.
 */
@SpecRequirement("OS-LYRICS-001", "OS-LYRICS-002")
class LyricsChoiceTest {

    private val gson: Gson = GsonBuilder()
        .registerTypeAdapter(Date::class.java, EmptyDateTypeAdapter())
        .setLenient()
        .create()

    private val english = Locale.ENGLISH

    private fun list(structuredLyrics: String): LyricsList = parseList(""""structuredLyrics":$structuredLyrics""")

    private fun parseList(members: String): LyricsList =
        gson.fromJson(
            """{"subsonic-response":{"status":"ok","version":"1.16.1","lyricsList":{$members}}}""",
            ApiResponse::class.java,
        ).subsonicResponse.lyricsList!!

    private fun synced(lang: String, vararg starts: Int, offset: Int? = null) =
        """{"lang":"$lang","synced":true,${offset?.let { "\"offset\":$it," } ?: ""}"line":[${
            starts.joinToString(",") { """{"start":$it,"value":"$lang $it"}""" }
        }]}"""

    private fun unsynced(lang: String, vararg texts: String) =
        """{"lang":"$lang","synced":false,"line":[${texts.joinToString(",") { """{"value":"$it"}""" }}]}"""

    private fun langOf(chosen: ChosenLyrics?) = chosen!!.variant.lang

    // ------------------------------------------------------------------ choice

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun aSyncedVariantIsChosenBeforeAnUnsyncedOneWhateverTheOrder() {
        val chosen = LyricsChoice.choose(list("[${unsynced("eng", "la")},${synced("deu", 0, 1000)}]"), english)

        assertEquals("deu", langOf(chosen))
        assertTrue(chosen!!.synced)
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun amongSyncedVariantsTheDeviceLanguageWins() {
        val variants = list("[${synced("fra", 0)},${synced("eng", 0)},${synced("deu", 0)}]")

        assertEquals("eng", langOf(LyricsChoice.choose(variants, english)))
        assertEquals("deu", langOf(LyricsChoice.choose(variants, Locale.GERMANY)))
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun aSyncedVariantInAnotherLanguageBeatsAnUnsyncedVariantInTheDeviceLanguage() {
        val chosen = LyricsChoice.choose(list("[${unsynced("eng", "la")},${synced("fra", 0)}]"), english)

        assertEquals("fra", langOf(chosen))
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun whenNoVariantIsSyncedTheDeviceLanguageWinsAmongTheUnsyncedOnes() {
        val chosen = LyricsChoice.choose(list("[${unsynced("fra", "a")},${unsynced("eng", "b")}]"), english)

        assertEquals("eng", langOf(chosen))
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun whenNoLanguageMatchesTheFirstOfTheBestKindIsChosen() {
        val variants = list("[${unsynced("fra", "a")},${synced("deu", 0)},${synced("spa", 0)}]")

        assertEquals("deu", langOf(LyricsChoice.choose(variants, english)))
        assertEquals("fra", langOf(LyricsChoice.choose(list("[${unsynced("fra", "a")},${unsynced("deu", "b")}]"), english)))
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun theLanguageIsMatchedInEveryIsoFormAndWithARegion() {
        fun pick(lang: String, device: Locale) =
            LyricsChoice.choose(list("[${synced("zzz", 0)},${synced(lang, 0)}]"), device)?.variant?.lang

        assertEquals("en", pick("en", english))
        assertEquals("EN", pick("EN", english))
        assertEquals("en-GB", pick("en-GB", english))
        assertEquals("en_US", pick("en_US", english))
        assertEquals("eng", pick("eng", Locale.UK))
        assertEquals("ger", pick("ger", Locale.GERMANY))
        assertEquals("deu", pick("deu", Locale.GERMAN))
        assertEquals("fre", pick("fre", Locale.FRENCH))
        assertEquals("de", pick("de", Locale.GERMAN))
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun unknownLanguageCodesNeverMatchTheDeviceLanguage() {
        assertFalse(LyricsChoice.speaks("xxx", english))
        assertFalse(LyricsChoice.speaks("und", english))
        assertFalse(LyricsChoice.speaks("", english))
        assertFalse(LyricsChoice.speaks(null, english))
        assertFalse(LyricsChoice.speaks("  ", english))
        assertFalse(LyricsChoice.speaks("de", english))
        assertFalse(LyricsChoice.speaks("ger", english))
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun aVariantWithoutLinesIsNeverChosenWhenAnotherHasSome() {
        val chosen = LyricsChoice.choose(
            list("""[{"lang":"eng","synced":true,"line":[]},{"lang":"fra","synced":false,"line":[{"value":"a"}]}]"""),
            english,
        )

        assertEquals("fra", langOf(chosen))
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun aVariantFlaggedSyncedWhoseLinesHaveNoStartCountsAsUnsynced() {
        val chosen = LyricsChoice.choose(
            list("""[{"lang":"eng","synced":true,"line":[{"value":"a"},{"value":"b"}]},{"lang":"fra","synced":true,"line":[{"start":0,"value":"c"}]}]"""),
            english,
        )

        // The French one can be followed; the English one cannot, so the French one is the synced choice.
        assertEquals("fra", langOf(chosen))
        assertTrue(chosen!!.synced)

        val alone = LyricsChoice.choose(list("""[{"lang":"eng","synced":true,"line":[{"value":"a"}]}]"""), english)!!
        assertFalse(alone.synced)
        assertEquals(listOf<Long?>(null), alone.lines.map { it.startMs })
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun theSpecificationExampleChoosesTheSyncedVariant() {
        val fixture = FixtureLoader.load("spec-dfbfccf/getLyricsBySongId/example.json")
        val list = gson.fromJson(fixture.response.body.utf8(), ApiResponse::class.java).subsonicResponse.lyricsList

        val chosen = LyricsChoice.choose(list, english)!!

        assertTrue(chosen.synced)
        assertEquals("eng", chosen.variant.lang)
        assertEquals(3, chosen.lines.size)
    }

    // ------------------------------------------------------------------ offset

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun aPositiveOffsetMakesTheLyricsAppearSooner() {
        // Specification: "Positive means lyrics appear sooner, negative means later."
        val chosen = LyricsChoice.choose(list("[${synced("eng", 1000, 2000, offset = 100)}]"), english)!!

        assertEquals(listOf<Long?>(900, 1900), chosen.lines.map { it.startMs })
        // At 900 ms the first line is already current; at 899 ms it is not (nothing is before it).
        assertEquals(0, LyricsChoice.currentLineIndex(chosen.lines, 900))
        assertEquals(0, LyricsChoice.currentLineIndex(chosen.lines, 1899))
        assertEquals(1, LyricsChoice.currentLineIndex(chosen.lines, 1900))
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun aNegativeOffsetMakesTheLyricsAppearLater() {
        val chosen = LyricsChoice.choose(list("[${synced("eng", 0, 2000, offset = -100)}]"), english)!!

        assertEquals(listOf<Long?>(100, 2100), chosen.lines.map { it.startMs })
        assertEquals(0, LyricsChoice.currentLineIndex(chosen.lines, 2099))
        assertEquals(1, LyricsChoice.currentLineIndex(chosen.lines, 2100))
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun noOffsetMeansZero() {
        val chosen = LyricsChoice.choose(list("[${synced("eng", 0, 2000)}]"), english)!!

        assertEquals(listOf<Long?>(0, 2000), chosen.lines.map { it.startMs })
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun onlyTheOffsetOfTheChosenVariantIsApplied() {
        val variants = list("[${unsynced("eng", "a")},${synced("fra", 1000, offset = 250)}]")

        assertEquals(listOf<Long?>(750), LyricsChoice.choose(variants, english)!!.lines.map { it.startMs })
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun theOffsetIsNotAppliedToUnsyncedLines() {
        val chosen = LyricsChoice.choose(
            list("""[{"lang":"eng","synced":false,"offset":500,"line":[{"start":1000,"value":"a"}]}]"""),
            english,
        )!!

        assertFalse(chosen.synced)
        assertNull(chosen.lines[0].startMs)
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun theCurrentLineIsTheFirstBeforeAnyStartAndTheLastAfterTheEnd() {
        val chosen = LyricsChoice.choose(list("[${synced("eng", 1000, 2000, 3000)}]"), english)!!

        assertEquals(0, LyricsChoice.currentLineIndex(chosen.lines, 0))
        assertEquals(2, LyricsChoice.currentLineIndex(chosen.lines, 999_999))
        assertEquals(0, LyricsChoice.currentLineIndex(emptyList(), 5))
    }

    // ------------------------------------------------------------------ fallback conditions (choose is null)

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun noListMeansNothingToShow() {
        assertNull(LyricsChoice.choose(null as LyricsList?, english))
        assertNull(LyricsChoice.choose(null as List<com.gesaracino.cithara.subsonic.models.StructuredLyrics?>?, english))
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun navidromeAnswerWithNoLyricsIsAnEmptyElementAndMeansNothingToShow() {
        // `"lyricsList": {}` (OPENSUBSONIC_EXTENSIONS.md, Navidrome).
        assertNull(LyricsChoice.choose(parseList(""), english))
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun gonicAnswerWithNoLyricsIsANullListAndMeansNothingToShow() {
        // `"structuredLyrics": null` (OPENSUBSONIC_EXTENSIONS.md, Gonic).
        assertNull(LyricsChoice.choose(list("null"), english))
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun anEmptyListMeansNothingToShow() {
        assertNull(LyricsChoice.choose(list("[]"), english))
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun variantsThatAreNullOrWithoutLinesMeanNothingToShow() {
        assertNull(LyricsChoice.choose(list("[null]"), english))
        assertNull(LyricsChoice.choose(list("""[{"lang":"eng","synced":true},{"lang":"fra","synced":false,"line":null}]"""), english))
        assertNull(LyricsChoice.choose(list("""[{"lang":"eng","synced":true,"line":[]},{"lang":"fra","line":[null]}]"""), english))
    }

    @Test
    @SpecRequirement("OS-LYRICS-001", "OS-LYRICS-002")
    fun variantsWhoseLinesAreAllWithoutTextMeanNothingToShow() {
        val noText = """[{"lang":"eng","synced":true,"line":[{"start":0},{"start":1000,"value":null},{"start":2000,"value":"  "}]}]"""

        assertNull(LyricsChoice.choose(list(noText), english))
    }

    // ------------------------------------------------------------------ bad lines

    @Test
    @SpecRequirement("OS-LYRICS-002")
    fun aLineWithoutValueOrWithANullValueIsSkippedAndTheOthersAreKept() {
        val chosen = LyricsChoice.choose(
            list("""[{"lang":"eng","synced":true,"line":[{"start":0,"value":"one"},{"start":1000},{"start":2000,"value":null},{"start":3000,"value":"four"}]}]"""),
            english,
        )!!

        assertEquals(listOf("one", "four"), chosen.lines.map { it.text })
        assertEquals(listOf<Long?>(0, 3000), chosen.lines.map { it.startMs })
    }

    @Test
    @SpecRequirement("OS-LYRICS-002")
    fun anEmptyTextIsAKeptLineAndTheTextIsTrimmed() {
        val chosen = LyricsChoice.choose(
            list("""[{"lang":"eng","synced":false,"line":[{"value":"  la  "},{"value":""},{"value":"li"}]}]"""),
            english,
        )!!

        assertEquals(listOf("la", "", "li"), chosen.lines.map { it.text })
    }

    @Test
    @SpecRequirement("OS-LYRICS-002")
    fun aSyncedLineWithoutStartIsKeptButNeverTheCurrentLineByItself() {
        val chosen = LyricsChoice.choose(
            list("""[{"lang":"eng","synced":true,"line":[{"start":0,"value":"one"},{"value":"untimed"},{"start":4000,"value":"three"}]}]"""),
            english,
        )!!

        assertEquals(listOf("one", "untimed", "three"), chosen.lines.map { it.text })
        assertEquals(listOf<Long?>(0, null, 4000), chosen.lines.map { it.startMs })
        assertEquals(0, LyricsChoice.currentLineIndex(chosen.lines, 2000))
        assertEquals(2, LyricsChoice.currentLineIndex(chosen.lines, 4000))
    }

    @Test
    @SpecRequirement("OS-LYRICS-002")
    fun aNullStartAndAMissingStartAreTheSame() {
        val chosen = LyricsChoice.choose(
            list("""[{"lang":"eng","synced":true,"line":[{"start":0,"value":"one"},{"start":null,"value":"two"}]}]"""),
            english,
        )!!

        assertEquals(listOf<Long?>(0, null), chosen.lines.map { it.startMs })
    }

    @Test
    @SpecRequirement("OS-LYRICS-002")
    fun aVariantWithAMissingOrNullOffsetOrLangIsStillChosen() {
        val chosen = LyricsChoice.choose(
            list("""[{"lang":null,"offset":null,"synced":true,"line":[{"start":500,"value":"a"}]}]"""),
            english,
        )!!

        assertNull(chosen.variant.lang)
        assertEquals(listOf<Long?>(500), chosen.lines.map { it.startMs })
    }

    // ------------------------------------------------------------------ the three servers' shapes

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun lmsDisplayFieldsNamedArtistAndTitleAreIgnoredWithoutAnError() {
        // LMS names the display fields `artist` and `title` (OPENSUBSONIC_EXTENSIONS.md): unknown here.
        val chosen = LyricsChoice.choose(
            list("""[{"artist":"A","title":"T","lang":"xxx","synced":true,"line":[{"start":0,"value":"la"}]}]"""),
            english,
        )!!

        assertNull(chosen.variant.displayArtist)
        assertNull(chosen.variant.displayTitle)
        assertEquals(listOf("la"), chosen.lines.map { it.text })
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun theChosenVariantIsTheVariantObjectOfTheAnswer() {
        val answer = list("[${unsynced("eng", "a")}]")

        assertSame(answer.structuredLyrics!![0], LyricsChoice.choose(answer, english)!!.variant)
        assertNotNull(LyricsChoice.choose(answer))
    }
}
