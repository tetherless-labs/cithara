package com.gesaracino.cithara.library.sync

import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.LibrarySyncRunner.RunResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class LibrarySyncRunnerTest {
    private val calls = mutableListOf<String>()
    private var active: String? = "s1"
    private var exists = true
    private val outcomes = mutableMapOf<String, () -> SyncOutcome>()

    private fun outcome(step: String): SyncOutcome = outcomes[step]?.invoke() ?: SyncOutcome.Success

    private fun runner() = LibrarySyncRunner(
        activeServerId = { active },
        serverExists = { calls += "exists:$it"; exists },
        flushOutbox = { calls += "flush"; outcome("flush") },
        syncStarred = { calls += "starred:$it"; outcome("starred") },
        syncAlbumCatalogue = { calls += "albums:$it"; outcome("albums") },
        syncArtistIndex = { calls += "artists:$it"; outcome("artists") },
        syncPlaylistCatalogue = { calls += "playlists:$it"; outcome("playlists") },
        syncGenreIndex = { calls += "genres:$it"; outcome("genres") },
    )

    private fun steps() = calls.filter { !it.startsWith("exists:") }

    @Test
    fun notActiveServerRunsNothing() = runTest {
        active = "other"
        assertEquals(RunResult.SKIPPED_NOT_ACTIVE, runner().run("s1"))
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun noActiveServerRunsNothing() = runTest {
        active = null
        assertEquals(RunResult.SKIPPED_NOT_ACTIVE, runner().run("s1"))
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun noServerRowRunsNoStep() = runTest {
        exists = false
        assertEquals(RunResult.SKIPPED_NO_SERVER, runner().run("s1"))
        assertEquals(emptyList<String>(), steps())
    }

    @Test
    fun stepsRunInOrderWithTheServerId() = runTest {
        assertEquals(RunResult.SUCCESS, runner().run("s1"))
        assertEquals(listOf("flush", "starred:s1", "albums:s1", "artists:s1", "playlists:s1", "genres:s1"), steps())
    }

    @Test
    fun failureInStepTwoStillRunsStepsThreeAndFour() = runTest {
        outcomes["starred"] = { SyncOutcome.Failed(RemoteError.Http(404)) }
        assertEquals(RunResult.SUCCESS, runner().run("s1"))
        assertEquals(listOf("flush", "starred:s1", "albums:s1", "artists:s1", "playlists:s1", "genres:s1"), steps())
    }

    @Test
    fun authInStepOneStopsTheRest() = runTest {
        outcomes["flush"] = { SyncOutcome.Failed(RemoteError.Subsonic(40)) }
        assertEquals(RunResult.STOPPED_AUTH, runner().run("s1"))
        assertEquals(listOf("flush"), steps())
    }

    @Test
    fun authInALaterStepStopsTheRemainingSteps() = runTest {
        outcomes["albums"] = { SyncOutcome.Failed(RemoteError.Subsonic(41)) }
        assertEquals(RunResult.STOPPED_AUTH, runner().run("s1"))
        assertEquals(listOf("flush", "starred:s1", "albums:s1"), steps())
    }

    @Test
    fun error50DoesNotStopTheBackgroundRun() = runTest {
        outcomes["albums"] = { SyncOutcome.Failed(RemoteError.Subsonic(50)) }
        assertEquals(RunResult.SUCCESS, runner().run("s1"))
        assertEquals(listOf("flush", "starred:s1", "albums:s1", "artists:s1", "playlists:s1", "genres:s1"), steps())
    }

    @Test
    fun authWinsOverAnEarlierRetryableFailure() = runTest {
        outcomes["flush"] = { SyncOutcome.Failed(RemoteError.Network) }
        outcomes["starred"] = { SyncOutcome.Failed(RemoteError.Subsonic(41)) }
        assertEquals(RunResult.STOPPED_AUTH, runner().run("s1"))
    }

    @Test
    fun retryableFailureInAnyStepGivesRetryAfterAllSteps() = runTest {
        val failures = listOf(
            "flush" to RemoteError.Network,
            "starred" to RemoteError.NotNetworkFresh,
            "albums" to RemoteError.Http(503),
            "artists" to RemoteError.Http(429),
            "playlists" to RemoteError.Network,
            "genres" to RemoteError.Http(503),
        )
        for ((step, error) in failures) {
            calls.clear()
            outcomes.clear()
            outcomes[step] = { SyncOutcome.Failed(error) }
            assertEquals(step, RunResult.RETRY, runner().run("s1"))
            assertEquals(step, listOf("flush", "starred:s1", "albums:s1", "artists:s1", "playlists:s1", "genres:s1"), steps())
        }
    }

    @Test
    fun authFromPlaylistStopsGenreAndGenreAuthStopsRun() = runTest {
        outcomes["playlists"] = { SyncOutcome.Failed(RemoteError.Subsonic(40)) }
        assertEquals(RunResult.STOPPED_AUTH, runner().run("s1"))
        assertEquals(listOf("flush", "starred:s1", "albums:s1", "artists:s1", "playlists:s1"), steps())
        calls.clear()
        outcomes.clear()
        outcomes["genres"] = { SyncOutcome.Failed(RemoteError.Subsonic(41)) }
        assertEquals(RunResult.STOPPED_AUTH, runner().run("s1"))
        assertEquals(listOf("flush", "starred:s1", "albums:s1", "artists:s1", "playlists:s1", "genres:s1"), steps())
    }

    @Test
    fun catalogueCooldownsRetryAndFreshSkipsSucceed() = runTest {
        for (step in listOf("playlists", "genres")) {
            calls.clear(); outcomes.clear()
            outcomes[step] = { SyncOutcome.Skipped("cooldown") }
            assertEquals(RunResult.RETRY, runner().run("s1"))
            assertEquals(6, steps().size)
        }
        outcomes.clear()
        outcomes["playlists"] = { SyncOutcome.Skipped("fresh") }
        outcomes["genres"] = { SyncOutcome.Skipped("fresh") }
        assertEquals(RunResult.SUCCESS, runner().run("s1"))
    }

    @Test
    fun nonRetryableNonAuthFailureGivesSuccessAfterAllSteps() = runTest {
        outcomes["flush"] = { SyncOutcome.Failed(RemoteError.Http(404)) }
        outcomes["albums"] = { SyncOutcome.Failed(RemoteError.Subsonic(70)) }
        outcomes["artists"] = { SyncOutcome.Failed(RemoteError.Malformed) }
        assertEquals(RunResult.SUCCESS, runner().run("s1"))
        assertEquals(listOf("flush", "starred:s1", "albums:s1", "artists:s1", "playlists:s1", "genres:s1"), steps())
    }

    @Test
    fun cooldownSkipGivesRetry() = runTest {
        outcomes["albums"] = { SyncOutcome.Skipped("cooldown") }
        assertEquals(RunResult.RETRY, runner().run("s1"))
        assertEquals(listOf("flush", "starred:s1", "albums:s1", "artists:s1", "playlists:s1", "genres:s1"), steps())
    }

    @Test
    fun otherSkipsAreNotRetried() = runTest {
        outcomes["flush"] = { SyncOutcome.Skipped("fresh") }
        outcomes["starred"] = { SyncOutcome.Skipped("network-only") }
        outcomes["albums"] = { SyncOutcome.Skipped("change-token") }
        outcomes["artists"] = { SyncOutcome.Skipped("no-server") }
        outcomes["playlists"] = { SyncOutcome.Skipped("fresh") }
        outcomes["genres"] = { SyncOutcome.Skipped("fresh") }
        assertEquals(RunResult.SUCCESS, runner().run("s1"))
    }

    @Test
    fun allSkippedOrSuccessGivesSuccess() = runTest {
        outcomes["flush"] = { SyncOutcome.Skipped("fresh") }
        outcomes["starred"] = { SyncOutcome.Success }
        outcomes["albums"] = { SyncOutcome.Skipped("fresh") }
        assertEquals(RunResult.SUCCESS, runner().run("s1"))
    }

    @Test
    fun exceptionInAStepIsMalformedAndLaterStepsStillRun() = runTest {
        outcomes["flush"] = { error("boom") }
        assertEquals(RunResult.SUCCESS, runner().run("s1"))
        assertEquals(listOf("flush", "starred:s1", "albums:s1", "artists:s1", "playlists:s1", "genres:s1"), steps())
    }

    @Test
    fun exceptionInTheLastStepDoesNotCrash() = runTest {
        outcomes["artists"] = { throw java.io.IOException("x") }
        assertEquals(RunResult.SUCCESS, runner().run("s1"))
    }

    @Test(expected = kotlinx.coroutines.CancellationException::class)
    fun cancellationIsNotSwallowed() = runTest {
        outcomes["starred"] = { throw kotlinx.coroutines.CancellationException("cancelled") }
        runner().run("s1")
    }
}
