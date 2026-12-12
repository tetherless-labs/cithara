package com.gesaracino.cithara.library.favorites

import com.gesaracino.cithara.database.library.dao.PendingSongFavorite
import com.gesaracino.cithara.database.library.dao.SavedSongFavorite
import com.gesaracino.cithara.util.FavoriteRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class SavedSongFavoriteProjectionTest {
    @After fun reset() = FavoriteRegistry.clear()

    @Test fun acknowledgedMissingSongFollowsNextCompleteAnswer() {
        val record = FavoriteRegistry.set(FavoriteRegistry.Kind.SONG, "a", true)
        FavoriteRegistry.accept(record)
        assertEquals(mapOf("a" to true), projectSongFavorites(listOf("a"), emptyList(), emptyList(), true))
        val snapshot = FavoriteRegistry.snapshot()
        FavoriteRegistry.reconcile(snapshot, emptySet(), emptySet(), emptySet())
        assertEquals(mapOf("a" to false), projectSongFavorites(listOf("a"), emptyList(), emptyList(), true))
    }

    @Test fun missingRowsStayUnknownUntilCompleteAndPendingWins() {
        val ids = listOf("a", "b", "a")
        assertEquals(emptyMap<String, Boolean>(), projectSongFavorites(ids, emptyList(), emptyList(), false))
        assertEquals(mapOf("a" to false, "b" to false), projectSongFavorites(ids, emptyList(), emptyList(), true))
        assertEquals(mapOf("a" to true, "b" to false), projectSongFavorites(ids,
            listOf(SavedSongFavorite("a", 12)), listOf(PendingSongFavorite("b", false)), true))
        assertEquals(mapOf("a" to true), projectSongFavorites(ids, emptyList(), listOf(PendingSongFavorite("a", true)), false))
    }
}
