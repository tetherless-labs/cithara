package com.gesaracino.cithara.viewmodel

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.repository.ListAnswer
import com.gesaracino.cithara.repository.ListOutcome
import com.gesaracino.cithara.repository.NoListReason
import com.gesaracino.cithara.ui.section.SectionState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.function.Consumer
import java.util.function.Function

/** The pull of a folder's page, against the load that opening the page sends. */
class FolderPagesPullTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private class Sent(val answer: Consumer<List<String>>, val outcome: Consumer<Boolean>) {
        fun come(vararg items: String) {
            answer.accept(items.toList())
            outcome.accept(false)
        }

        fun fail() = ListOutcome.report(outcome, ListAnswer.NONE, NoListReason.NoAnswer(FailureCause.OTHER))
    }

    private val loads = mutableListOf<Sent>()
    private val pulls = mutableListOf<Sent>()
    private val pages = FolderPages<List<String>>(
        MutableLiveData(false), 0L, Function { it },
        { _, answer, outcome -> loads += Sent(answer, outcome) },
    )
    private val from = FolderPages.Requester<List<String>> { _, answer, outcome -> pulls += Sent(answer, outcome) }
    private val pull = pages.puller("f", pullEnvironment(), from)
    private var state: SectionState? = null

    private fun open() {
        pages.state("f").observeForever { state = it }
        pages.load("f")
    }

    private fun shown() = pages.data("f").value

    @Test
    fun anOlderAnswerNeverReplacesThePullsAnswer() {
        open()
        pull.pull()
        pulls.single().come("new")
        loads.single().come("old")

        assertEquals(listOf("new"), shown())
    }

    @Test
    fun aLateFailureOfTheOlderLoadDoesNotMarkThePage() {
        open()
        pull.pull()
        pulls.single().come("new")
        loads.single().fail()

        assertEquals(SectionState.DATA, state)
    }

    @Test
    fun aFailedPullKeepsWhatIsShown() {
        open()
        loads.single().come("old")
        pull.pull()
        pulls.single().fail()

        assertEquals(listOf("old"), shown())
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
    }

    @Test
    fun aReconnectAsksNothingWhileThePullIsAskingAndAsksOnceAfterItFailed() {
        open()
        loads.single().fail()
        pull.pull()
        pages.onReconnects(1L)
        assertEquals("the pull asks", 1, loads.size)

        pulls.single().fail()
        pages.onReconnects(2L)
        assertEquals(2, loads.size)
    }
}
