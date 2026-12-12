package com.gesaracino.cithara.database

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.database.library.entity.LibraryAlbumEntity
import com.gesaracino.cithara.database.library.entity.LibraryAlbumListEntryEntity
import com.gesaracino.cithara.database.library.entity.LibraryArtistEntity
import com.gesaracino.cithara.database.library.entity.LibraryArtistListEntryEntity
import com.gesaracino.cithara.database.library.entity.LibraryReplayGain
import com.gesaracino.cithara.database.library.entity.LibrarySongEntity
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Small builders for the library entities, so the tests only spell out the fields they care
 * about. All values are fake.
 */
internal object LibraryTestData {
    const val SERVER_A = "srv-a"
    const val SERVER_B = "srv-b"
    const val LIST_ALL = "catalogue|all"
    const val LIST_FOLDER = "catalogue|folder-1"
    const val LIST_ARTISTS = "artist_index|all"

    fun album(
        serverId: String,
        id: String,
        name: String? = "Album $id",
        artistId: String? = "art-$id",
        year: Int = 2001,
        starred: Long? = null,
        updatedAt: Long = 1_000L,
    ) = LibraryAlbumEntity(
        serverId = serverId,
        id = id,
        name = name,
        sortName = null,
        artist = "Artist $id",
        artistId = artistId,
        displayArtist = null,
        coverArtId = "cover-$id",
        songCount = 10,
        duration = 2_400,
        playCount = 3L,
        year = year,
        genre = "Test Genre",
        created = 1_700_000_000_000L,
        starred = starred,
        played = null,
        musicBrainzId = null,
        isCompilation = null,
        extrasJson = null,
        updatedAt = updatedAt,
    )

    fun entry(
        serverId: String,
        listKey: String,
        albumId: String,
        position: Int,
        generation: Long = 1L,
    ) = LibraryAlbumListEntryEntity(
        serverId = serverId,
        listKey = listKey,
        albumId = albumId,
        position = position,
        syncGeneration = generation,
    )

    fun artist(
        serverId: String,
        id: String,
        name: String? = "Artist $id",
        albumCount: Int = 3,
        starred: Long? = null,
        updatedAt: Long = 1_000L,
    ) = LibraryArtistEntity(
        serverId = serverId,
        id = id,
        name = name,
        coverArtId = "cover-$id",
        albumCount = albumCount,
        starred = starred,
        updatedAt = updatedAt,
    )

    fun artistEntry(
        serverId: String,
        listKey: String,
        artistId: String,
        position: Int,
        generation: Long = 1L,
    ) = LibraryArtistListEntryEntity(
        serverId = serverId,
        listKey = listKey,
        artistId = artistId,
        position = position,
        syncGeneration = generation,
    )

    fun song(
        serverId: String,
        id: String,
        albumId: String?,
        title: String? = "Song $id",
        track: Int? = 1,
        discNumber: Int? = 1,
        replayGain: LibraryReplayGain? = null,
        starred: Long? = null,
        updatedAt: Long = 1_000L,
    ) = LibrarySongEntity(
        serverId = serverId,
        id = id,
        parentId = albumId,
        isDir = false,
        title = title,
        album = "Album $albumId",
        artist = "Artist $albumId",
        track = track,
        year = 2001,
        genre = "Test Genre",
        coverArtId = "cover-$id",
        size = 4_000_000L,
        contentType = "audio/mpeg",
        suffix = "mp3",
        transcodedContentType = null,
        transcodedSuffix = null,
        duration = 200,
        bitrate = 320,
        samplingRate = 44_100,
        bitDepth = null,
        path = "test/$albumId/$id.mp3",
        isVideo = false,
        averageRating = null,
        playCount = null,
        discNumber = discNumber,
        created = null,
        starred = starred,
        albumId = albumId,
        artistId = "art-$albumId",
        type = "music",
        bookmarkPosition = null,
        originalWidth = null,
        originalHeight = null,
        albumArtist = null,
        replayGain = replayGain,
        updatedAt = updatedAt,
    )

    fun syncState(
        serverId: String,
        resource: String,
        scope: String,
        lastAttemptAt: Long? = null,
        lastSuccessAt: Long? = null,
        lastFullPassAt: Long? = null,
        lastError: String? = null,
        generation: Long = 0L,
        changeToken: String? = null,
    ) = LibrarySyncStateEntity(
        serverId = serverId,
        resource = resource,
        scope = scope,
        lastAttemptAt = lastAttemptAt,
        lastSuccessAt = lastSuccessAt,
        lastFullPassAt = lastFullPassAt,
        lastError = lastError,
        generation = generation,
        changeToken = changeToken,
    )
}

/** Counts the rows of [table] (optionally of one server) with a raw query. */
@OptIn(markerClass = [UnstableApi::class])
internal fun AppDatabase.countRows(table: String, serverId: String? = null): Int {
    val sql = if (serverId == null) {
        "SELECT COUNT(*) FROM $table"
    } else {
        "SELECT COUNT(*) FROM $table WHERE server_id = ?"
    }
    val args: Array<Any?>? = if (serverId == null) null else arrayOf(serverId)
    return query(sql, args).use { cursor ->
        cursor.moveToFirst()
        cursor.getInt(0)
    }
}

/**
 * Receives from the channel on a real dispatcher with a real-time limit (runTest would skip a
 * virtual-time timeout), until a value matching [predicate] arrives. Room may emit the same
 * content more than once for one write, so non-matching values are skipped.
 */
internal suspend fun <T> Channel<T>.receiveUntil(timeoutMillis: Long = DEVICE_WAIT_MILLIS, predicate: (T) -> Boolean): T =
    withContext(Dispatchers.Default) {
        withTimeout(timeoutMillis) {
            var value = receive()
            while (!predicate(value)) value = receive()
            value
        }
    }
