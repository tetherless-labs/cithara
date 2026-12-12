package com.gesaracino.cithara.database.migration

import androidx.room.DeleteColumn
import androidx.room.migration.AutoMigrationSpec

/**
 * Spec of `@AutoMigration(from = 35, to = 36)`.
 *
 * The app now connects only to a server's primary address, so `server.local_address` is dropped.
 * Room rebuilds the table and copies every other column (id, name, username, password, address,
 * timestamp, low_security, client_cert, custom_headers) as it is.
 */
@DeleteColumn(tableName = "server", columnName = "local_address")
class Migration35To36Spec : AutoMigrationSpec
