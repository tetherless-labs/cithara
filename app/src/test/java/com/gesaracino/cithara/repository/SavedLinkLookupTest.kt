package com.gesaracino.cithara.repository

import com.gesaracino.cithara.repository.AssetLookup.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.function.BiConsumer
import java.util.function.BooleanSupplier
import java.util.function.Consumer

/** The rule of the links to a song, a playlist and an album: see [SavedLinkLookup]. Fake data only. */
class SavedLinkLookupTest {
    private val item = "saved item"

    private class Run(
        offline: Boolean,
        private val server: AssetLookup<String>?,
        private val saved: String?,
        private val savedThrows: Boolean = false,
        private val savedDeliversTwice: Boolean = false,
    ) {
        var asked = 0
        var read = 0
        val delivered = mutableListOf<AssetLookup<String>>()
        val lookup = SavedLinkLookup<String>(
            BooleanSupplier { offline },
            BiConsumer { _, deliver ->
                asked++
                // A null server answer means: never answers (the callback is not called).
                server?.let { deliver.accept(it) }
            },
            BiConsumer { _, deliver: Consumer<String?> ->
                read++
                if (savedThrows) throw IllegalStateException("library not ready")
                deliver.accept(saved)
                if (savedDeliversTwice) deliver.accept(saved)
            },
        )

        fun run(id: String?): Run = apply { lookup.lookup(id) { delivered += it } }
    }

    @Test
    fun offlineUsesTheSavedItemAndNeverAsksTheServer() {
        val r = Run(offline = true, server = AssetLookup.found("server item"), saved = item).run("s1")

        assertEquals(0, r.asked)
        assertEquals(1, r.delivered.size)
        assertEquals(Status.FOUND, r.delivered[0].status)
        assertEquals(item, r.delivered[0].value)
    }

    @Test
    fun offlineWithNothingSavedIsUnreachableAndNeverAsksTheServer() {
        val r = Run(offline = true, server = AssetLookup.found("server item"), saved = null).run("s1")

        assertEquals(0, r.asked)
        assertEquals(listOf(Status.UNREACHABLE), r.delivered.map { it.status })
        assertNull(r.delivered[0].value)
    }

    @Test
    fun onlineTheServersItemIsUsedAndTheSavedOneIsNotRead() {
        val r = Run(offline = false, server = AssetLookup.found("server item"), saved = item).run("s1")

        assertEquals(1, r.asked)
        assertEquals(0, r.read)
        assertEquals("server item", r.delivered.single().value)
    }

    @Test
    fun onlineNotFoundIsDeliveredAsIsAndASavedCopyDoesNotContradictIt() {
        val r = Run(offline = false, server = AssetLookup.notFound(), saved = item).run("s1")

        assertEquals(listOf(Status.NOT_FOUND), r.delivered.map { it.status })
        assertEquals(0, r.read)
    }

    @Test
    fun onlineUnreachableFallsBackToTheSavedItem() {
        val r = Run(offline = false, server = AssetLookup.unreachable(), saved = item).run("s1")

        assertEquals(1, r.asked)
        assertEquals(Status.FOUND, r.delivered.single().status)
        assertEquals(item, r.delivered.single().value)
    }

    @Test
    fun onlineUnreachableWithNothingSavedIsUnreachable() {
        val r = Run(offline = false, server = AssetLookup.unreachable(), saved = null).run("s1")

        assertEquals(listOf(Status.UNREACHABLE), r.delivered.map { it.status })
    }

    @Test
    fun aBlankOrMissingIdAsksNothingReadsNothingAndIsUnreachable() {
        for (id in listOf(null, "", "   ")) {
            for (offline in listOf(true, false)) {
                val r = Run(offline = offline, server = AssetLookup.found("x"), saved = item).run(id)

                assertEquals(0, r.asked)
                assertEquals(0, r.read)
                assertEquals(listOf(Status.UNREACHABLE), r.delivered.map { it.status })
            }
        }
    }

    @Test
    fun aSavedReadThatThrowsCountsAsNothingSaved() {
        val offline = Run(offline = true, server = null, saved = item, savedThrows = true).run("s1")
        assertEquals(listOf(Status.UNREACHABLE), offline.delivered.map { it.status })

        val online = Run(offline = false, server = AssetLookup.unreachable(), saved = item, savedThrows = true).run("s1")
        assertEquals(listOf(Status.UNREACHABLE), online.delivered.map { it.status })
    }

    @Test
    fun exactlyOneOutcomeIsDeliveredEvenWhenTheSavedReadAnswersTwice() {
        val offline = Run(offline = true, server = null, saved = item, savedDeliversTwice = true).run("s1")
        assertEquals(1, offline.delivered.size)

        val online = Run(offline = false, server = AssetLookup.unreachable(), saved = item, savedDeliversTwice = true).run("s1")
        assertEquals(1, online.delivered.size)
    }

    @Test
    fun theSavedItemIsNotDeliveredUntilTheSavedReadAnswers() {
        var answer: Consumer<String?>? = null
        val delivered = mutableListOf<AssetLookup<String>>()
        val lookup = SavedLinkLookup<String>(
            BooleanSupplier { true },
            BiConsumer { _, _ -> throw AssertionError("the server must not be asked") },
            BiConsumer { _, deliver -> answer = deliver },
        )

        lookup.lookup("s1") { delivered += it }
        assertEquals(0, delivered.size)

        answer!!.accept(item)
        assertEquals(1, delivered.size)
        assertSame(Status.FOUND, delivered[0].status)
    }
}
