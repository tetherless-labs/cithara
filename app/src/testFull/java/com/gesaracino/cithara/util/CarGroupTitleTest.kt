package com.gesaracino.cithara.util

import org.junit.Assert.assertEquals
import org.junit.Test

class CarGroupTitleTest {
    @Test fun lettersAreUppercased() {
        assertEquals("A", CarGroupTitle.of("abbey road"))
        assertEquals("Z", CarGroupTitle.of("Zeppelin"))
    }

    @Test fun accentsAreStripped() {
        assertEquals("E", CarGroupTitle.of("Édith Piaf"))
        assertEquals("A", CarGroupTitle.of("Ågren"))
        assertEquals("N", CarGroupTitle.of("ñandú"))
        assertEquals("O", CarGroupTitle.of("Özdemir"))
    }

    @Test fun leadingSpacesAreIgnored() {
        assertEquals("B", CarGroupTitle.of("   Blur"))
    }

    @Test fun digitsAndSymbolsGoUnderHash() {
        assertEquals("#", CarGroupTitle.of("1989"))
        assertEquals("#", CarGroupTitle.of("(What's the Story)"))
        assertEquals("#", CarGroupTitle.of("¿Quién?"))
        assertEquals("#", CarGroupTitle.of("!!!"))
    }

    @Test fun lettersOutsideLatinGoUnderHash() {
        assertEquals("#", CarGroupTitle.of("Ωmega"))
        assertEquals("#", CarGroupTitle.of("Борис"))
        assertEquals("#", CarGroupTitle.of("音楽"))
    }

    @Test fun emptyBlankAndNullGoUnderHash() {
        assertEquals("#", CarGroupTitle.of(""))
        assertEquals("#", CarGroupTitle.of("   "))
        assertEquals("#", CarGroupTitle.of(null))
    }

    @Test fun leadingArticleIsIgnoredForSortableNames() {
        assertEquals("G", CarGroupTitle.ofSortable("The Game", null))
        assertEquals("M", CarGroupTitle.ofSortable("El Mariachi", null))
        assertEquals("R", CarGroupTitle.ofSortable("A Rush of Blood", null))
        assertEquals("R", CarGroupTitle.ofSortable("a rush of blood", ""))
        assertEquals("M", CarGroupTitle.ofSortable("Les Misérables", null))
        assertEquals("S", CarGroupTitle.ofSortable("Los Sabandeños", null))
    }

    @Test fun articleNeedsASpaceAndMoreText() {
        assertEquals("T", CarGroupTitle.ofSortable("Theatre", null))
        assertEquals("T", CarGroupTitle.ofSortable("The", null))
        assertEquals("A", CarGroupTitle.ofSortable("A", null))
        assertEquals("T", CarGroupTitle.ofSortable("The ", null))
        assertEquals("L", CarGroupTitle.ofSortable("Lamb", null))
        assertEquals("O", CarGroupTitle.ofSortable("Oasis", null))
    }

    @Test fun onlyOneArticleIsRemoved() {
        assertEquals("The", CarGroupTitle.withoutLeadingArticle("The The"))
        assertEquals("T", CarGroupTitle.ofSortable("The The", null))
        assertEquals("Game", CarGroupTitle.withoutLeadingArticle("The Game"))
        assertEquals("Game", CarGroupTitle.withoutLeadingArticle("  the   Game "))
        assertEquals("Theatre", CarGroupTitle.withoutLeadingArticle("Theatre"))
        assertEquals("", CarGroupTitle.withoutLeadingArticle(null))
    }

    @Test fun sortNameWinsOverName() {
        assertEquals("B", CarGroupTitle.ofSortable("The Game", "Beta"))
        assertEquals("G", CarGroupTitle.ofSortable("The Game", "Game, The"))
    }

    @Test fun blankSortNameIsIgnored() {
        assertEquals("G", CarGroupTitle.ofSortable("The Game", "   "))
        assertEquals("G", CarGroupTitle.ofSortable("The Game", ""))
        assertEquals("G", CarGroupTitle.ofSortable("The Game", null))
    }

    @Test fun nullNameWithoutSortNameGoesUnderHash() {
        assertEquals("#", CarGroupTitle.ofSortable(null, null))
        assertEquals("#", CarGroupTitle.ofSortable("", null))
    }

    @Test fun germanEszettStartsWithS() {
        assertEquals("S", CarGroupTitle.of("ßtraße"))
    }
}
