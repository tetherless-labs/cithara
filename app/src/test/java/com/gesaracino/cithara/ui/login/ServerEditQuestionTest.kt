package com.gesaracino.cithara.ui.login

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.library.server.ServerIdentity
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.ui.login.ServerEditConfirmation.Decision
import com.gesaracino.cithara.ui.login.ServerEditConfirmation.Question
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Which question saving an edited server asks, for every kind of change and of what is on the phone. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ServerEditQuestionTest {
    private fun server(address: String = "https://music.example/app", user: String = "listener", name: String = "Home") =
        Server("id", name, user, "", address, 0L, false, null, null)

    private val stored = server()

    /** What is on the phone: nothing, downloads, unsent changes, both, and each count failed. */
    private val contents = listOf(0 to 0, 2 to 0, 0 to 3, 2 to 3, null to 0, 0 to null, null to null)

    private fun questions(edited: Server, redirectOrigin: String? = null, from: Server = stored): List<Question> =
        contents.map { (downloads, unsent) ->
            ServerEditConfirmation.decide(from, edited, redirectOrigin, downloads, unsent).question
        }

    private fun unencrypted(edited: Server, redirectOrigin: String? = null, from: Server = stored): Set<Boolean> =
        contents.map { (downloads, unsent) ->
            ServerEditConfirmation.decide(from, edited, redirectOrigin, downloads, unsent).unencrypted
        }.toSet()

    private val none = List(7) { Question.NONE }

    @Test
    fun aChangeThatKeepsTheAddressAndUserAsksNothing() {
        for (edited in listOf(stored, server(name = "Other"), server("https://MUSIC.example/app/"))) {
            assertEquals(none, questions(edited))
            assertEquals(setOf(false), unencrypted(edited))
        }
        val plain = server("http://music.example/app")
        assertEquals(none, questions(stored, from = plain))
        assertEquals(setOf(false), unencrypted(stored, from = plain))
    }

    @Test
    fun aNewAddressAsksWhetherItIsTheSameLibraryWhenThereMayBeSomething() {
        val expected = listOf(Question.NONE) + List(6) { Question.SAME_LIBRARY }
        for (address in listOf("https://other.example/app", "https://music.example:8443/app", "https://music.example/two")) {
            assertEquals(address, expected, questions(server(address)))
            assertEquals(setOf(false), unencrypted(server(address)))
        }
    }

    @Test
    fun anAddressTakenFromARedirectIsAskedAboutOnlyForDownloads() {
        val edited = server("https://other.example/app")
        val expected = listOf(
            Question.NONE, Question.SAME_LIBRARY, Question.NONE, Question.SAME_LIBRARY,
            Question.SAME_LIBRARY, Question.NONE, Question.SAME_LIBRARY,
        )
        assertEquals(expected, questions(edited, redirectOrigin = "https://other.example"))
    }

    @Test
    fun anotherUserNameIsNeverAskedWhetherItIsTheSameLibrary() {
        val expected = listOf(
            Question.NONE, Question.OTHER_ACCOUNT, Question.DISCARD, Question.OTHER_ACCOUNT,
            Question.OTHER_ACCOUNT, Question.DISCARD, Question.OTHER_ACCOUNT,
        )
        assertEquals(expected, questions(server(user = "someone")))
        assertEquals(expected, questions(server("https://other.example/app", user = "someone")))
        assertEquals(expected, questions(server("https://other.example/app", user = "someone"), "https://other.example"))
    }

    @Test
    fun turningEncryptionOffIsAlwaysAsked() {
        val scheme = server("HTTP://music.example/app")
        assertEquals(none, questions(scheme))
        assertEquals(setOf(true), unencrypted(scheme))
        assertTrue(ServerEditConfirmation.decide(stored, scheme, null, 0, 0).asks)

        val elsewhere = server("http://other.example/app")
        assertEquals(setOf(true), unencrypted(elsewhere))
        assertEquals(setOf(true), unencrypted(elsewhere, redirectOrigin = "http://other.example"))
        assertEquals(setOf(true), unencrypted(server("http://music.example/app", user = "someone")))
        assertEquals(List(6) { Question.SAME_LIBRARY }, questions(elsewhere).drop(1))
        assertFalse(Decision(Question.NONE, unencrypted = false).asks)
    }

    @Test
    fun aConfirmationKeepsTheLibraryOnlyForTheSameUserName() {
        val moved = server("https://other.example/app")
        val account = server("https://other.example/app", user = "someone")
        assertFalse(ServerIdentity.keepsLibrary(stored, moved, null, confirmed = false))
        assertTrue(ServerIdentity.keepsLibrary(stored, moved, null, confirmed = true))
        assertFalse(ServerIdentity.keepsLibrary(stored, account, null, confirmed = true))
        assertFalse(ServerIdentity.keepsLibrary(stored, server(user = "someone"), null, confirmed = true))
    }

    // ---- what is counted

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun dispatchers(dispatcher: kotlinx.coroutines.CoroutineDispatcher) = object : DispatcherProvider {
        override val main = dispatcher
        override val default = dispatcher
        override val io = dispatcher
    }

    private fun count(rows: () -> Int = { 0 }, folder: () -> Int = { 0 }, unsent: () -> Int = { 0 }): ServerEditCounts {
        var counted: ServerEditCounts? = null
        runTest {
            val source = ServerEditCounts.Source({ rows() }, { _, _ -> folder() }, { unsent() }, dispatchers(UnconfinedTestDispatcher(testScheduler)))
            counted = source.count(context, "id")
        }
        return counted!!
    }

    @Test
    fun downloadsWaitingForAFolderCountAsDownloads() {
        assertEquals(ServerEditCounts(5, 1), count(rows = { 2 }, folder = { 3 }, unsent = { 1 }))
        assertEquals(1, count(folder = { 1 }).downloads)
    }

    @Test
    fun aCountThatFailsIsUnknownAndNotZero() {
        val failure = { throw IllegalStateException("not read") }
        assertNull(count(rows = failure).downloads)
        assertNull(count(folder = failure).downloads)
        assertNull(count(unsent = failure).unsent)
        assertEquals(0, count(unsent = failure).downloads)
    }
}
