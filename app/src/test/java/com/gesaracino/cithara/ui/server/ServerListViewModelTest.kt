package com.gesaracino.cithara.ui.server

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.model.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class ServerListViewModelTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    /** Holds every check until the test answers it. */
    private class FakeChecker : ServerConnectionChecker {
        val pending = mutableListOf<Pair<Server, (ServerStatus) -> Unit>>()
        override fun check(server: Server, onResult: (ServerStatus) -> Unit) {
            pending += server to onResult
        }

        fun answer(index: Int, status: ServerStatus) = pending[index].second(status)
        val checkedIds get() = pending.map { it.first.serverId }
    }

    private val checker = FakeChecker()
    private val viewModel = ServerListViewModel(checker, { true }, 0L)

    private fun server(id: String, address: String = "http://$id.example.com", password: String = "pw") = Server(
        serverId = id, serverName = id, username = "user", password = password, address = address,
        timestamp = 0, isLowSecurity = false, clientCert = "", customHeaders = null,
    )

    private fun statuses() = viewModel.statuses.value!!

    // BKP-1: a server restored from a backup has no password; a check would send a sign-in with an empty one.
    @Test
    fun aServerWithNoPasswordSendsNothingAndAsksForThePassword() {
        viewModel.ensureChecked(listOf(server("a", password = ""), server("b")))

        assertEquals(listOf("b"), checker.checkedIds)
        assertEquals(ServerStatus.PasswordNeeded, statuses()["a"])
        assertEquals(ServerStatus.Checking, statuses()["b"])
    }

    @Test
    fun refreshAndRecheckSendNothingForAServerWithNoPassword() {
        val restored = server("a", password = "")
        viewModel.ensureChecked(listOf(restored))
        viewModel.refresh(listOf(restored))
        viewModel.recheck(restored)

        assertEquals(emptyList<String>(), checker.checkedIds)
        assertEquals(ServerStatus.PasswordNeeded, statuses()["a"])
    }

    @Test
    fun aServerWithNoPasswordIsNotAskedAgainWhenTheListComesAgainAndIsCheckedOnceItHasOne() {
        viewModel.ensureChecked(listOf(server("a", password = "")))
        viewModel.ensureChecked(listOf(server("a", password = "")))
        assertEquals(emptyList<String>(), checker.checkedIds)

        // The user typed the password in the form: the edit changes what a check depends on.
        viewModel.ensureChecked(listOf(server("a", password = "typed")))
        assertEquals(listOf("a"), checker.checkedIds)
        assertEquals(ServerStatus.Checking, statuses()["a"])
    }

    @Test
    fun aServerWithAPasswordIsCheckedAsBefore() {
        viewModel.ensureChecked(listOf(server("a", password = "pw")))
        assertEquals(listOf("a"), checker.checkedIds)
        checker.answer(0, ServerStatus.Online("Navidrome 0.64.2"))
        assertEquals(ServerStatus.Online("Navidrome 0.64.2"), statuses()["a"])
    }

    @Test
    fun everyServerIsCheckedOnceAndShowsCheckingMeanwhile() {
        viewModel.ensureChecked(listOf(server("a"), server("b")))

        assertEquals(listOf("a", "b"), checker.checkedIds)
        assertEquals(mapOf("a" to ServerStatus.Checking, "b" to ServerStatus.Checking), statuses())
    }

    @Test
    fun theAnswersArriveSideBySide() {
        viewModel.ensureChecked(listOf(server("a"), server("b")))

        checker.answer(1, ServerStatus.Unreachable())
        assertEquals(ServerStatus.Checking, statuses()["a"])
        assertEquals(ServerStatus.Unreachable(), statuses()["b"])

        checker.answer(0, ServerStatus.Online("Navidrome 0.64.2"))
        assertEquals(ServerStatus.Online("Navidrome 0.64.2"), statuses()["a"])
    }

    @Test
    fun aServerThatWasCheckedIsNotCheckedAgainWhenTheListComesAgain() {
        val servers = listOf(server("a"))
        viewModel.ensureChecked(servers)
        checker.answer(0, ServerStatus.WrongCredentials())

        // A rotation shows the list again.
        viewModel.ensureChecked(servers.map { it.copy() })

        assertEquals(1, checker.pending.size)
        assertEquals(ServerStatus.WrongCredentials(), statuses()["a"])
    }

    @Test
    fun aServerWhoseCredentialsWereEditedIsCheckedAgain() {
        viewModel.ensureChecked(listOf(server("a")))
        checker.answer(0, ServerStatus.WrongCredentials())

        viewModel.ensureChecked(listOf(server("a", password = "new")))

        assertEquals(2, checker.pending.size)
        assertEquals(ServerStatus.Checking, statuses()["a"])
    }

    @Test
    fun renamingAServerDoesNotCheckItAgain() {
        viewModel.ensureChecked(listOf(server("a")))
        viewModel.ensureChecked(listOf(server("a").copy(serverName = "Another name")))
        assertEquals(1, checker.pending.size)
    }

    @Test
    fun aNewServerIsCheckedAndADeletedOneForgotten() {
        viewModel.ensureChecked(listOf(server("a")))
        checker.answer(0, ServerStatus.Online(null))

        viewModel.ensureChecked(listOf(server("a"), server("b")))
        assertEquals(listOf("a", "b"), checker.checkedIds)

        viewModel.ensureChecked(listOf(server("b")))
        assertEquals(setOf("b"), statuses().keys)
    }

    @Test
    fun refreshChecksEveryServerAgain() {
        val servers = listOf(server("a"), server("b"))
        viewModel.ensureChecked(servers)
        checker.answer(0, ServerStatus.Online(null))
        checker.answer(1, ServerStatus.Online(null))

        viewModel.refresh(servers)

        assertEquals(listOf("a", "b", "a", "b"), checker.checkedIds)
        assertEquals(mapOf("a" to ServerStatus.Checking, "b" to ServerStatus.Checking), statuses())
    }

    @Test
    fun anAnswerOvertakenByANewerCheckIsDropped() {
        val a = server("a")
        viewModel.ensureChecked(listOf(a))
        viewModel.recheck(a)

        // The first check answers late, after the second started.
        checker.answer(0, ServerStatus.Unreachable())
        assertEquals(ServerStatus.Checking, statuses()["a"])

        checker.answer(1, ServerStatus.Online(null))
        assertEquals(ServerStatus.Online(null), statuses()["a"])
    }

    @Test
    fun theAnswerOfAServerThatWasDeletedIsDropped() {
        viewModel.ensureChecked(listOf(server("a"), server("b")))
        viewModel.ensureChecked(listOf(server("b")))

        checker.answer(0, ServerStatus.Online(null))

        assertEquals(setOf("b"), statuses().keys)
    }

    @Test
    fun aFailedSignInShowsItsErrorOnTheCard() {
        val a = server("a")
        viewModel.ensureChecked(listOf(a))
        checker.answer(0, ServerStatus.Online(null))

        viewModel.report(a, ServerStatus.WrongCredentials())

        assertEquals(ServerStatus.WrongCredentials(), statuses()["a"])
        // It is a result, not something to check again when the list comes back.
        viewModel.ensureChecked(listOf(a))
        assertEquals(1, checker.pending.size)
    }

    @Test
    fun oneSignInAtATime() {
        assertNull(viewModel.signingIn.value)
        viewModel.setSigningIn("a")
        assertEquals("a", viewModel.signingIn.value)
        viewModel.setSigningIn(null)
        assertNull(viewModel.signingIn.value)
    }
}
