package com.gesaracino.cithara.library.sync

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncKeyTest {
    @Test
    fun albumDetailNameMatchesTheSqlLiteral() {
        assertEquals("ALBUM_DETAIL", SyncResource.ALBUM_DETAIL.name)
    }

    @Test
    fun libraryAlbumDaoSqlUsesTheAlbumDetailLiteral() {
        val source = listOf(
            "src/main/java/com/gesaracino/cithara/database/library/dao/LibraryAlbumDao.kt",
            "app/src/main/java/com/gesaracino/cithara/database/library/dao/LibraryAlbumDao.kt",
        ).map(::File).first { it.exists() }.readText()
        assertTrue(source.contains("resource = '${SyncResource.ALBUM_DETAIL.name}'"))
    }

    @Test
    fun artistResourceNamesMatchTheSqlLiteral() {
        assertEquals("ARTIST_DETAIL", SyncResource.ARTIST_DETAIL.name)
        assertEquals("ARTIST_INDEX", SyncResource.ARTIST_INDEX.name)
    }

    @Test
    fun libraryArtistDaoSqlUsesTheArtistDetailLiteral() {
        val source = listOf(
            "src/main/java/com/gesaracino/cithara/database/library/dao/LibraryArtistDao.kt",
            "app/src/main/java/com/gesaracino/cithara/database/library/dao/LibraryArtistDao.kt",
        ).map(::File).first { it.exists() }.readText()
        assertTrue(source.contains("resource = '${SyncResource.ARTIST_DETAIL.name}'"))
    }

    @Test
    fun favoriteOutboxNameIsStable() {
        assertEquals("FAVORITE_OUTBOX", SyncResource.FAVORITE_OUTBOX.name)
    }

    @Test
    fun playOutboxNameIsStable() {
        assertEquals("PLAY_OUTBOX", SyncResource.PLAY_OUTBOX.name)
    }

    @Test
    fun starredNameIsStable() {
        assertEquals("STARRED", SyncResource.STARRED.name)
    }

    @Test
    fun folderScopeFallsBackToAll() {
        assertEquals("all", SyncScopes.folder(null))
        assertEquals("all", SyncScopes.ALL)
        assertEquals("f", SyncScopes.folder("f"))
    }
}
