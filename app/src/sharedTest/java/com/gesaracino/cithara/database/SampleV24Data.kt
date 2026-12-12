package com.gesaracino.cithara.database

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Raw-SQL sample rows for a version 24 database, shared by the Room upgrade and migration tests.
 *
 * It writes with raw SQL on purpose, bypassing the entities, so the rows stay valid whatever the
 * current entity classes look like. All values are fake.
 */
object SampleV24Data {

    /** The only row of the `server` table, and the `chronology.server` of the `ch-1` and `ch-2` rows. */
    const val SERVER_ID = "srv-1"

    /** `chronology.server` of the row that `getLastPlayed(SERVER_ID, ...)` must filter out. */
    const val OTHER_SERVER_ID = "srv-other"

    /** Fills the main tables of a freshly created version 24 database. Does not close [db]. */
    fun insert(db: SupportSQLiteDatabase) {
        db.execSQL(
            "INSERT INTO server (id, server_name, username, password, address, local_address, timestamp, low_security) " +
                "VALUES ('$SERVER_ID', 'Test Server', 'test-user', 'test-pass', 'https://music.test.invalid', " +
                "'http://192.0.2.10:4533', 1700000000000, 1)"
        )

        db.execSQL(
            "INSERT INTO download (id, playlist_id, playlist_name, download_state, download_uri, is_dir, is_video, " +
                "title, album, artist, track, album_id, artist_id, album_artist, disc_number) " +
                "VALUES ('dl-1', 'pl-1', 'Road Trip', 1, 'content://test/dl-1', 0, 0, " +
                "'Song One', 'Album A', 'Artist A', 1, 'alb-1', 'art-1', 'Artist A', 1)"
        )
        db.execSQL(
            "INSERT INTO download (id, download_state, is_dir, is_video, title, album, artist, track, album_id, disc_number) " +
                "VALUES ('dl-2', 1, 0, 0, 'Song Two', 'Album A', 'Artist B', 2, 'alb-1', 1)"
        )
        // A failed download (state 0) that getAllSync() must not return.
        db.execSQL(
            "INSERT INTO download (id, download_state, is_dir, is_video, title) VALUES ('dl-failed', 0, 0, 0, 'Broken')"
        )

        db.execSQL(
            "INSERT INTO queue (id, track_order, last_play, playing_changed, stream_id, is_dir, is_video, " +
                "title, album, artist, duration, album_id, artist_id) " +
                "VALUES ('q-2', 1, 1700000002000, 1500, 'stream-2', 0, 0, 'Queued Two', 'Album Q', 'Artist Q', 200, 'alb-q', 'art-q')"
        )
        db.execSQL(
            "INSERT INTO queue (id, track_order, last_play, playing_changed, stream_id, is_dir, is_video, " +
                "title, album, artist, duration, album_id, artist_id) " +
                "VALUES ('q-1', 0, 1700000001000, 0, 'stream-1', 0, 0, 'Queued One', 'Album Q', 'Artist Q', 180, 'alb-q', 'art-q')"
        )

        db.execSQL(
            "INSERT INTO favorite (timestamp, songId, albumId, artistId, toStar) VALUES (1700000010000, 'song-9', NULL, NULL, 1)"
        )
        db.execSQL(
            "INSERT INTO favorite (timestamp, songId, albumId, artistId, toStar) VALUES (1700000020000, NULL, 'alb-9', NULL, 0)"
        )

        db.execSQL(
            "INSERT INTO chronology (id, timestamp, server, is_dir, is_video, title, album, artist, duration) " +
                "VALUES ('ch-1', 1700000030000, '$SERVER_ID', 0, 0, 'Played Old', 'Album C', 'Artist C', 150)"
        )
        db.execSQL(
            "INSERT INTO chronology (id, timestamp, server, is_dir, is_video, title, album, artist, duration) " +
                "VALUES ('ch-2', 1700000040000, '$SERVER_ID', 0, 0, 'Played New', 'Album C', 'Artist C', 160)"
        )
        // Another server: getLastPlayed('srv-1', ...) must filter it out.
        db.execSQL(
            "INSERT INTO chronology (id, timestamp, server, is_dir, is_video, title) " +
                "VALUES ('ch-other', 1700000050000, '$OTHER_SERVER_ID', 0, 0, 'Other Server')"
        )

        db.execSQL(
            "INSERT INTO playlist (id, name, duration, coverArt, comment, owner, isUniversal, songCount, created, changed, lastPlayed) " +
                "VALUES ('pl-1', 'Road Trip', 380, 'cover-1', 'a comment', 'test-user', 1, 2, 1700000100000, 1700000200000, 1700000300000)"
        )
        db.execSQL(
            "INSERT INTO playlist (id, name, duration, songCount, lastPlayed) VALUES ('pl-2', 'Empty', 0, 0, 0)"
        )

        db.execSQL(
            "INSERT INTO playlist_song (playlist_id, id, title, artist, album, track, cover_art_id, duration, album_id, artist_id) " +
                "VALUES ('pl-1', 'ps-1', 'Song One', 'Artist A', 'Album A', 1, 'cover-ps-1', 200, 'alb-1', 'art-1')"
        )
        db.execSQL(
            "INSERT INTO playlist_song (playlist_id, id, title, artist, album, track, cover_art_id, duration, album_id, artist_id) " +
                "VALUES ('pl-1', 'ps-2', 'Song Two', 'Artist B', 'Album A', 2, 'cover-ps-2', 180, 'alb-1', 'art-2')"
        )

        db.execSQL("INSERT INTO pinned_playlist (playlistId) VALUES ('pl-1')")
    }
}
