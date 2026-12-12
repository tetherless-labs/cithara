package com.gesaracino.cithara.database

import com.gesaracino.cithara.util.Preferences

/** Helpers shared by the tests that read the playlist tables of a database migrated to v28. */
object PlaylistTestSupport {
    /**
     * The `server_id` the playlist rows of an old test database get when it is upgraded through
     * [AppDatabase.build]: the migration hook assigns the active server id of the app preferences,
     * and leaves `''` when there is none (v28, D-7). Read it before opening the database.
     */
    fun partitionAfterBuild(): String = Preferences.getServerId() ?: ""
}
