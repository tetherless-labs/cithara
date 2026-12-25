package com.gesaracino.cithara.library.sync

import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.repository.ListAnswer
import org.junit.Assert.assertEquals
import org.junit.Test

class RefreshResultTest {
    @Test
    fun theMappingTable() {
        val table = listOf(
            SyncOutcome.Success to RefreshResult.DONE,
            SyncOutcome.Skipped("offline") to RefreshResult.OFFLINE,
            SyncOutcome.Skipped("fresh") to RefreshResult.DONE,
            SyncOutcome.Skipped("cooldown") to RefreshResult.DONE,
            SyncOutcome.Skipped("no-server") to RefreshResult.DONE,
            SyncOutcome.Skipped("server-changed") to RefreshResult.DONE,
            SyncOutcome.Skipped("network-only") to RefreshResult.DONE,
            SyncOutcome.Failed(RemoteError.Network) to RefreshResult.FAILED,
            SyncOutcome.Failed(RemoteError.Http(500)) to RefreshResult.FAILED,
            SyncOutcome.Failed(RemoteError.Http(503)) to RefreshResult.FAILED,
            SyncOutcome.Failed(RemoteError.Malformed) to RefreshResult.FAILED,
            SyncOutcome.Failed(RemoteError.Http(501)) to RefreshResult.FAILED,
        )
        for ((outcome, expected) in table) assertEquals(outcome.toString(), expected, RefreshResult.of(outcome))
    }

    @Test
    fun combiningPrefersFailedThenOfflineThenDone() {
        val d = RefreshResult.DONE
        val o = RefreshResult.OFFLINE
        val f = RefreshResult.FAILED
        assertEquals(f, RefreshResult.combine(listOf(d, o, f)))
        assertEquals(o, RefreshResult.combine(listOf(d, o, d)))
        assertEquals(d, RefreshResult.combine(listOf(d, d)))
        assertEquals(d, RefreshResult.combine(emptyList()))
    }

    @Test
    fun aPartThatGotNoListRanksAfterFailedAndOfflineAndBeforeDone() {
        val d = RefreshResult.DONE
        val n = RefreshResult.NO_LIST
        assertEquals(n, RefreshResult.combine(listOf(d, n, d)))
        assertEquals(RefreshResult.OFFLINE, RefreshResult.combine(listOf(n, RefreshResult.OFFLINE, d)))
        assertEquals(RefreshResult.FAILED, RefreshResult.combine(listOf(n, RefreshResult.OFFLINE, RefreshResult.FAILED)))
        assertEquals(d, RefreshResult.of(ListAnswer.LIST))
        assertEquals(n, RefreshResult.of(ListAnswer.NO_LIST))
        assertEquals(RefreshResult.FAILED, RefreshResult.of(ListAnswer.NONE))
    }

    @Test
    fun theCollectorTellsOnceWhenTheLastPartReports() {
        val told = mutableListOf<RefreshResult>()
        val collector = RefreshResult.Collector(3) { told += it }
        collector.add(RefreshResult.DONE)
        collector.add(RefreshResult.OFFLINE)
        assertEquals(emptyList<RefreshResult>(), told)
        collector.add(RefreshResult.DONE)
        collector.add(RefreshResult.FAILED)
        assertEquals(listOf(RefreshResult.OFFLINE), told)
    }

    @Test
    fun everyPartFailingWithHttp503TellsExactlyOneFailed() {
        val told = mutableListOf<RefreshResult>()
        val collector = RefreshResult.Collector(4) { told += it }
        val parts = List(4) { collector.part("p$it") }
        for (part in parts) part.accept(RefreshResult.of(SyncOutcome.Failed(RemoteError.Http(503))))
        // A late second report of a part changes nothing.
        parts[0].accept(RefreshResult.DONE)
        assertEquals(listOf(RefreshResult.FAILED), told)
    }

    @Test
    fun onePartFailingMakesTheWholePullFailed() {
        val told = mutableListOf<RefreshResult>()
        val collector = RefreshResult.Collector(3) { told += it }
        val parts = List(3) { collector.part("p$it") }
        parts[0].accept(RefreshResult.DONE)
        parts[1].accept(RefreshResult.FAILED)
        parts[2].accept(RefreshResult.DONE)
        assertEquals(listOf(RefreshResult.FAILED), told)
    }

    @Test
    fun everyPartSucceedingIsDone() {
        val told = mutableListOf<RefreshResult>()
        val collector = RefreshResult.Collector(2) { told += it }
        val parts = List(2) { collector.part("p$it") }
        parts[0].accept(RefreshResult.DONE)
        parts[1].accept(RefreshResult.DONE)
        assertEquals(listOf(RefreshResult.DONE), told)
    }

    @Test
    fun aPartThatReportsTwiceDoesNotEndThePullBeforeTheSlowerParts() {
        val told = mutableListOf<RefreshResult>()
        val collector = RefreshResult.Collector(2) { told += it }
        val fast = collector.part("fast")
        val slow = collector.part("slow")
        fast.accept(RefreshResult.DONE)
        fast.accept(RefreshResult.DONE)
        assertEquals(emptyList<RefreshResult>(), told)
        slow.accept(RefreshResult.FAILED)
        assertEquals(listOf(RefreshResult.FAILED), told)
    }

    @Test
    fun aCollectorWithNoPartsIsDoneAtOnce() {
        val told = mutableListOf<RefreshResult>()
        RefreshResult.Collector(0) { told += it }
        assertEquals(listOf(RefreshResult.DONE), told)
    }
}
