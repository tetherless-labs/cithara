package com.gesaracino.cithara.library.server

import java.util.UUID

/**
 * Generates primary keys for rows of the `server` table.
 *
 * Ids are random UUIDs, so a new server can never collide with, or overwrite, an existing row
 * (the old `row count + 1` scheme could, after a server was deleted). Existing ids are never
 * rewritten: they stay valid wherever they are referenced.
 */
object ServerIds {
    /** Returns a new random UUID string, for example `3f2b8c1e-...`. */
    @JvmStatic
    fun newId(): String = UUID.randomUUID().toString()
}
