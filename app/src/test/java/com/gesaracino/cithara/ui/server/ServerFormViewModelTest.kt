package com.gesaracino.cithara.ui.server

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.model.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test

class ServerFormViewModelTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private class FakeChecker : ServerConnectionChecker {
        val pending = mutableListOf<(ServerStatus) -> Unit>()
        override fun check(server: Server, onResult: (ServerStatus) -> Unit) {
            pending += onResult
        }
    }

    private val checker = FakeChecker()
    private var ids = 0
    private val viewModel = ServerFormViewModel(checker) { "id-${++ids}" }

    private val server = Server(
        serverId = "", serverName = "n", username = "u", password = "p", address = "http://h",
        timestamp = 0, isLowSecurity = false, clientCert = "", customHeaders = null,
    )

    @Test
    fun aNewServerKeepsItsIdWhateverHowManyTimesItIsAsked() {
        assertEquals("id-1", viewModel.idForNewServer())
        assertEquals("id-1", viewModel.idForNewServer())
    }

    @Test
    fun aTestRunsThenShowsItsResult() {
        assertEquals(ServerFormViewModel.Test.Idle, viewModel.test.value)

        viewModel.runTest(server)
        assertEquals(ServerFormViewModel.Test.Running, viewModel.test.value)

        checker.pending.single()(ServerStatus.Online("Navidrome 0.64.2"))
        assertEquals(ServerFormViewModel.Test.Done(ServerStatus.Online("Navidrome 0.64.2")), viewModel.test.value)
    }

    @Test
    fun editingTheFieldsDropsTheResultAndTheAnswerStillOnItsWay() {
        viewModel.runTest(server)
        viewModel.resetTest()
        assertEquals(ServerFormViewModel.Test.Idle, viewModel.test.value)

        checker.pending.single()(ServerStatus.Unreachable())

        assertEquals(ServerFormViewModel.Test.Idle, viewModel.test.value)
    }

    @Test
    fun aNewerTestWinsOverAnOlderAnswer() {
        viewModel.runTest(server)
        viewModel.runTest(server)

        checker.pending[0](ServerStatus.Unreachable())
        assertEquals(ServerFormViewModel.Test.Running, viewModel.test.value)

        checker.pending[1](ServerStatus.WrongCredentials())
        assertEquals(ServerFormViewModel.Test.Done(ServerStatus.WrongCredentials()), viewModel.test.value)
    }

    @Test
    fun resettingWithNothingToResetChangesNothing() {
        val before = viewModel.test.value
        viewModel.resetTest()
        assertSame(before, viewModel.test.value)
    }
}
