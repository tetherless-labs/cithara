package com.gesaracino.cithara.library.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.UUID

class ServerIdsTest {

    @Test
    fun thousandIdsAreUnique() {
        val ids = List(1_000) { ServerIds.newId() }
        assertEquals(1_000, ids.toSet().size)
    }

    @Test
    fun noIdIsAPlainInteger() {
        repeat(1_000) {
            val id = ServerIds.newId()
            assertNull("id must not look like an integer: $id", id.toLongOrNull())
        }
    }

    @Test
    fun everyIdIsAValidUuid() {
        repeat(1_000) {
            val id = ServerIds.newId()
            assertEquals(id, UUID.fromString(id).toString())
        }
    }
}
