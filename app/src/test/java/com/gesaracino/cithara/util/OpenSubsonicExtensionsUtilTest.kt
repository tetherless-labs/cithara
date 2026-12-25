package com.gesaracino.cithara.util

import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.models.OpenSubsonicExtension
import com.gesaracino.cithara.subsonic.profile.LegacyOpenSubsonicFlags
import com.gesaracino.cithara.subsonic.profile.ProfileFetch
import com.gesaracino.cithara.subsonic.profile.ProfileFetcher
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileRefresher
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * EXT-001 (OS-EXT-001, OS-EXT-003, F-08, F-17). The extension checks answer from the active
 * server's profile and compare versions.
 *
 * FU-19: `ActiveServer` stays bound to the first Robolectric test's preferences, so these tests are
 * plain JVM tests that never touch it. They call the util's overloads that take the store and the
 * server id (or the profile) explicitly, over a `FakeSharedPreferences` the test owns. The
 * production entry points differ only by `ServerProfileStore()` and `ActiveServer.current()`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OpenSubsonicExtensionsUtilTest {
    private lateinit var store: ServerProfileStore

    @Before
    fun setUp() {
        store = ServerProfileStore(FakeSharedPreferences())
    }

    private fun profile(vararg extensions: Pair<String, List<Int>>) =
        ServerProfile(openSubsonic = true, extensions = mapOf(*extensions), refreshedAt = 1L)

    private fun supports(serverId: String?, name: String, version: Int) =
        OpenSubsonicExtensionsUtil.supports(store, serverId, name, version)

    // ---- versions

    @Test
    fun songLyricsV1IsSupportedForV1AndNotForV2() {
        store.put("a", profile("songLyrics" to listOf(1)))

        assertTrue(supports("a", "songLyrics", 1))
        assertFalse(supports("a", "songLyrics", 2))
    }

    @Test
    fun aServerThatListsSeveralVersionsSupportsEachOfThem() {
        store.put("a", profile("songLyrics" to listOf(1, 2)))

        assertTrue(supports("a", "songLyrics", 1))
        assertTrue(supports("a", "songLyrics", 2))
        assertFalse(supports("a", "songLyrics", 3))
    }

    @Test
    fun aServerThatListsOnlyV2DoesNotSupportV1() {
        store.put("a", profile("songLyrics" to listOf(2)))

        assertFalse(supports("a", "songLyrics", 1))
        assertFalse(OpenSubsonicExtensionsUtil.supports(store.get("a"), "songLyrics", 1))
    }

    @Test
    fun anExtensionListedWithoutVersionsIsNotSupported() {
        store.put("a", profile("songLyrics" to emptyList()))

        assertFalse(supports("a", "songLyrics", 1))
    }

    @Test
    fun theNameIsMatchedExactly() {
        store.put("a", profile("songLyrics" to listOf(1)))

        assertFalse(supports("a", "songlyrics", 1))
        assertFalse(supports("a", "formPost", 1))
        assertFalse(supports("a", "", 1))
        assertFalse(supports("a", "  ", 1))
    }

    @Test
    fun aNullNameOrProfileSupportsNothing() {
        assertFalse(OpenSubsonicExtensionsUtil.supports(profile("songLyrics" to listOf(1)), null, 1))
        assertFalse(OpenSubsonicExtensionsUtil.supports(null as ServerProfile?, "songLyrics", 1))
    }

    // ---- no profile, wrong server

    @Test
    fun noProfileGivesFalse() {
        assertFalse(supports("a", "songLyrics", 1))
        assertFalse(supports("a", "transcodeOffset", 1))
    }

    @Test
    fun noActiveServerGivesFalse() {
        store.put("a", profile("songLyrics" to listOf(1)))

        assertFalse(supports(null, "songLyrics", 1))
    }

    @Test
    fun aProfileBelongsToItsOwnServer() {
        store.put("a", profile("songLyrics" to listOf(1)))
        store.put("b", profile("transcodeOffset" to listOf(1)))

        assertTrue(supports("a", "songLyrics", 1))
        assertFalse(supports("a", "transcodeOffset", 1))
        assertFalse(supports("b", "songLyrics", 1))
        assertTrue(supports("b", "transcodeOffset", 1))
    }

    @Test
    fun aProfileThatCannotBeReadGivesFalse() {
        val prefs = FakeSharedPreferences()
        prefs.edit().putString("a", "{not json").commit()

        assertFalse(OpenSubsonicExtensionsUtil.supports(ServerProfileStore(prefs), "a", "songLyrics", 1))
    }

    // ---- the entries of the stored list

    @Test
    fun anEntryWithoutANameIsIgnoredAndTheOthersStillCount() {
        val prefs = FakeSharedPreferences()
        prefs.edit().putString(
            "a",
            """{"openSubsonic":true,"refreshedAt":1,"extensions":{"":[1],"transcodeOffset":[1],"songLyrics":null}}""",
        ).commit()
        val readStore = ServerProfileStore(prefs)

        assertTrue(OpenSubsonicExtensionsUtil.supports(readStore, "a", "transcodeOffset", 1))
        assertFalse(OpenSubsonicExtensionsUtil.supports(readStore, "a", "", 1))
        assertFalse(OpenSubsonicExtensionsUtil.supports(readStore, "a", "songLyrics", 1))
    }

    // ---- the profile the refresher fills

    private class FakeFetcher(var next: ProfileFetch) : ProfileFetcher {
        override suspend fun fetch(server: Server): ProfileFetch = next
    }

    private class NoLegacy : LegacyOpenSubsonicFlags {
        override fun write(openSubsonic: Boolean, extensions: List<OpenSubsonicExtension>) = Unit

        override fun clear() = Unit
    }

    private class TestDispatchers(dispatcher: CoroutineDispatcher) : DispatcherProvider {
        override val main = dispatcher
        override val default = dispatcher
        override val io = dispatcher
    }

    private fun extension(name: String?, vararg versions: Int) = OpenSubsonicExtension().also {
        it.name = name
        it.versions = versions.toList()
    }

    private fun answer(vararg extensions: OpenSubsonicExtension) = ProfileFetch.Answer(
        type = "navidrome",
        serverVersion = "0.64.2",
        apiVersion = "1.16.1",
        openSubsonic = true,
        extensions = extensions.toList(),
    )

    // advanceUntilIdle does not run the tasks of backgroundScope, so step the clock instead.
    private fun TestScope.settle() {
        advanceTimeBy(10)
        runCurrent()
    }

    // Was "a failed refresh means no extensions": a failure says nothing about the server, so the known ones stay.
    @Test
    fun theChecksFollowTheProfileTheRefresherStoresAndAFailedRefreshKeepsTheExtensions() = runTest {
        val server = Server(
            serverId = "a",
            serverName = "Server a",
            username = "tester",
            password = "pw-a",
            address = "https://a.example.test",            timestamp = 0L,
            isLowSecurity = false,
            clientCert = null,
        )
        val fetcher = FakeFetcher(
            answer(extension("songLyrics", 1), extension("transcodeOffset", 1), extension(null, 1)),
        )
        val active = MutableStateFlow<String?>("a")
        val refresher = ServerProfileRefresher(
            activeServerId = active,
            servers = { server },
            fetcher = fetcher,
            store = store,
            legacy = NoLegacy(),
            scope = backgroundScope,
            dispatchers = TestDispatchers(StandardTestDispatcher(testScheduler)),
            clock = { 1_700_000_000_000L },
            debounceMillis = 0L,
            changes = ServerChangeCounter(backgroundScope),
            reconnects = MutableStateFlow(0L),
        )

        // Before the first refresh of a server the profile is empty.
        assertFalse(supports("a", "songLyrics", 1))

        refresher.start()
        settle()

        assertTrue(supports("a", "songLyrics", 1))
        assertFalse(supports("a", "songLyrics", 2))
        assertTrue(supports("a", "transcodeOffset", 1))
        assertFalse(supports("a", "formPost", 1))

        // The next change of the active server refreshes again; this time the server does not answer.
        fetcher.next = ProfileFetch.Failed
        active.value = null
        settle()
        active.value = "a"
        settle()

        assertTrue(supports("a", "songLyrics", 1))
        assertTrue(supports("a", "transcodeOffset", 1))
    }
}
