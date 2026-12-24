package com.gesaracino.cithara.e2e

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.e2e.support.E2eRule
import com.gesaracino.cithara.e2e.support.E2eSecrets
import com.gesaracino.cithara.e2e.support.E2eSkipCategory
import com.gesaracino.cithara.e2e.support.HeldDeliveryApi
import com.gesaracino.cithara.e2e.support.HeldDeliverySongs
import com.gesaracino.cithara.e2e.support.Provisioner
import com.gesaracino.cithara.e2e.support.StateReset
import com.gesaracino.cithara.e2e.support.awaitHeld
import com.gesaracino.cithara.e2e.support.reportE2e
import com.gesaracino.cithara.library.server.ServerIdentity
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.ResumeBookmarkSync
import com.gesaracino.cithara.repository.ServerRepository
import com.gesaracino.cithara.service.MediaService
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.util.Preferences
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call

/**
 * A resume position is saved in two steps: the preferences, then an outbox entry. The check ends the app's process between
 * the two, on a device, and looks at what a fresh start does with what is left.
 *
 * The state is made without a hook in the app: a test thread holds a write transaction on the app's database while the
 * production save is called. The first step only reads the database (write-ahead logging lets it) and writes the
 * preferences; the second step waits for the transaction. The host then ends the process
 * (`run-as <applicationId> kill <pid>`), so an instrumented test cannot do this alone:
 * `tools/api-compat/e2e-process-kill.sh <server> <serial> --scenario resume` drives the runs, starts the app normally between
 * them, and reads the stored state and the server from outside.
 *
 * | Phase (`e2eResumeKill`) | What it does and asserts |
 * |---|---|
 * | `step1` | two server entries, one signed in; an older position saved and delivered; then, under the held transaction, a newer one (stored, not queued) and a later one (still waiting behind it); waits to be killed |
 * | `verify` | after the normal starts that followed: the newer position is on the server and no entry is left; nothing for the other entry |
 * | `service` | the contrast: the same held state, then only the playback service is created again in the same process: the waiting second step survives and ends by itself |
 * | `cleanup` | removes the bookmarks and the app's state |
 *
 * Opt-in like every end-to-end class, and only through the script: without `e2eResumeKill` the tests skip (`not
 * applicable`). Not tagged `@OfflineSuite`.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class E2E024ResumeProcessEndTest {
    @get:Rule
    val e2e = E2eRule()

    private val provisioning = Provisioner()
    private val api = HeldDeliveryApi()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext

    @Test
    fun step1SaveWhileTheSecondStepCannotRunThenWaitForTheKill() {
        requirePhase("step1")
        requireBookmarks()
        val otherUser = argument(OTHER_USER)
        val otherSecret = argument(OTHER_SECRET)
        E2eSecrets.register(otherUser)
        E2eSecrets.register(otherSecret)
        val signedIn = provisioning.signIn(e2e.config)
        // A second saved entry, another account of the same server: not signed in.
        val other = Server(
            serverId = UUID.randomUUID().toString(), serverName = "Cithara E2E other", username = otherUser,
            password = otherSecret, address = signedIn.address, timestamp = System.currentTimeMillis(),
            isLowSecurity = signedIn.isLowSecurity, clientCert = null, customHeaders = null,
        )
        AppDatabase.getInstance().serverDao().insert(other)
        val song = api.song(HeldDeliverySongs.RATED).id
        deleteBookmark(signedIn, song)
        deleteBookmark(other, song)
        stateFile().writeText(JSONObject().put("a", signedIn.serverId).put("b", other.serverId).put("song", song).toString())

        // The other entry has a position of its own that waits. Made by hand: the app saves only for the signed-in one.
        Preferences.recoverResumeServerChange(other.serverId, ServerIdentity.fingerprint(other))
        Preferences.saveResumePointFor(other.serverId, song, OTHER_POSITION, "title", null, null, null, null, "music", DURATION, song)

        // An older position, saved and delivered the ordinary way.
        save(song, OLDER)
        awaitHeld("the older position on the server", 60) { bookmark(signedIn, song) == OLDER }
        awaitHeld("the older position to be acknowledged", 30) {
            bookmarkRows(signedIn.serverId).isEmpty() && point(signedIn.serverId, song)?.pending == false
        }

        check(AppDatabase.getInstance().openHelper.writableDatabase.isWriteAheadLoggingEnabled) {
            "the database is not in write-ahead logging mode: a read would wait for the held transaction"
        }
        hold()
        // The read the first step needs must not wait for the held transaction.
        val reader = Executors.newSingleThreadExecutor()
        reader.submit { checkNotNull(AppDatabase.getInstance().serverDao().getById(signedIn.serverId)) }.get(5, TimeUnit.SECONDS)
        reader.shutdown()

        save(song, NEWER)
        awaitHeld("the newer position in the preferences", 15) { point(signedIn.serverId, song)?.position == NEWER }
        // Queued behind the save: it runs only after the save has ended.
        val behind = ResumeBookmarkSync.local.enqueue(signedIn.serverId) {}
        // A later save while the second step of the earlier one waits.
        save(song, LATER)
        SystemClock.sleep(QUIET_MS)
        assertFalse("the save ended although the database is held", behind.isCompleted)
        assertEquals("a later save was stored while an earlier one waits", NEWER, point(signedIn.serverId, song)?.position)
        assertEquals(true, point(signedIn.serverId, song)?.pending)
        assertTrue("an entry exists although the second step cannot run", bookmarkRows(signedIn.serverId).isEmpty())
        assertTrue(bookmarkRows(other.serverId).isEmpty())

        reportE2e("resume", "resume-ready-to-kill")
        // The host terminates this process now; the instrumentation run ends with it. Reaching the end of the wait is a failure.
        SystemClock.sleep(KILL_WAIT_MS)
        throw AssertionError("the host did not terminate the process within $KILL_WAIT_MS ms: run this through tools/api-compat/e2e-process-kill.sh")
    }

    @Test
    fun verifyAfterTheNormalStarts() {
        requirePhase("verify")
        val state = JSONObject(stateFile().readText())
        val song = state.getString("song")
        val signedIn = provisioning.adopt()
        val other = server(state.getString("b"))

        awaitHeld("no bookmark entry to be left", 30) { bookmarkRows(signedIn.serverId).isEmpty() }
        assertEquals("the server's position", NEWER, bookmark(signedIn, song))
        assertNull("a position of the other account", bookmark(other, song))
        assertTrue(bookmarkRows(other.serverId).isEmpty())
        assertEquals(NEWER, point(signedIn.serverId, song)?.position)
        assertEquals(false, point(signedIn.serverId, song)?.pending)
        assertEquals("the other entry's own position still waits", OTHER_POSITION, point(other.serverId, song)?.position)
        assertEquals(true, point(other.serverId, song)?.pending)
        reportE2e("resume", "resume-verified")
    }

    /** Contrast to the end of the process: only the playback service is created again. */
    @Test
    fun serviceRecreationKeepsTheWaitingSecondStep() {
        requirePhase("service")
        val song = JSONObject(stateFile().readText()).getString("song")
        val signedIn = provisioning.adopt()
        val pid = Process.myPid()

        var browser = connect()
        awaitHeld("the playback service", 15) { serviceSince() != null }
        val firstService = serviceSince()!!

        val transaction = hold()
        save(song, AFTER_RECREATION)
        awaitHeld("the position in the preferences", 15) { point(signedIn.serverId, song)?.position == AFTER_RECREATION }
        val behind = ResumeBookmarkSync.local.enqueue(signedIn.serverId) {}

        release(browser)
        context.stopService(Intent(context, MediaService::class.java))
        awaitHeld("the playback service to be destroyed", 30) { serviceSince() == null }
        SystemClock.sleep(1_100)
        browser = connect()
        awaitHeld("a new playback service", 15) { serviceSince()?.let { it != firstService } == true }

        assertEquals("the same process", pid, Process.myPid())
        assertFalse("the save ended although the database is held", behind.isCompleted)
        assertTrue("an entry exists although the second step cannot run", bookmarkRows(signedIn.serverId).isEmpty())

        transaction.countDown()
        awaitHeld("the position on the server", 60) { bookmark(signedIn, song) == AFTER_RECREATION }
        awaitHeld("no bookmark entry to be left", 30) { bookmarkRows(signedIn.serverId).isEmpty() && behind.isCompleted }
        release(browser)
        reportE2e("resume", "resume-service-recreated")
    }

    @Test
    fun cleanUp() {
        requirePhase("cleanup")
        if (Preferences.getServerId() != null && stateFile().exists()) {
            val state = JSONObject(stateFile().readText())
            val song = state.getString("song")
            val signedIn = provisioning.adopt()
            val other = server(state.getString("b"))
            runCatching { deleteBookmark(signedIn, song) }
            runCatching { deleteBookmark(other, song) }
            runCatching { ServerRepository.DeleteThreadSafe(AppDatabase.getInstance().serverDao(), other).run() }
            runCatching { StateReset(provisioning).reset() }
            runCatching { provisioning.restore() }
        }
        stateFile().delete()
    }

    // ---- support --------------------------------------------------------------------------------------------------------------

    /** The production save, the one the playback service's saves end in. */
    private fun save(song: String, position: Long) = ResumeBookmarkSync.savePosition(
        song, position, "title", null, null, null, null, "music", DURATION, null,
    )

    /**
     * Holds a write transaction on the app's database, on a thread of its own, until the returned latch is counted down
     * (never, in the run that is killed). Nothing is written in it.
     */
    private fun hold(): CountDownLatch {
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        Thread({
            val database = AppDatabase.getInstance().openHelper.writableDatabase
            database.beginTransaction()
            try {
                held.countDown()
                release.await(KILL_WAIT_MS, TimeUnit.MILLISECONDS)
            } finally {
                database.endTransaction()
            }
        }, "e2e-held-transaction").start()
        check(held.await(10, TimeUnit.SECONDS)) { "no write transaction could be opened" }
        return release
    }

    private fun point(server: String, song: String) = Preferences.resumePointForBookmark(server, song, song)

    private fun bookmarkRows(server: String) =
        runBlocking { AppDatabase.getInstance().outboxDao().forServer(server) }.filter { it.kind.startsWith("bookmark") }

    private fun server(id: String): Server = checkNotNull(AppDatabase.getInstance().serverDao().getById(id)) { "no such entry" }

    private fun execute(call: Call<ApiResponse>): ApiResponse {
        val response = call.execute()
        check(response.isSuccessful) { "the server answered HTTP ${response.code()}" }
        return checkNotNull(response.body()) { "the server answered without a body" }
    }

    /** The server's saved position of [song] for the account of [server], or null. */
    private fun bookmark(server: Server, song: String): Long? {
        val answer = execute(App.getSubsonicClientInstance(server).bookmarksClient.getBookmarks()).subsonicResponse
        check(answer.error == null) { "the server refused the bookmark read: error ${answer.error?.code}" }
        return answer.bookmarks?.bookmarks.orEmpty().firstOrNull { it.entry?.id == song }?.position
    }

    private fun deleteBookmark(server: Server, song: String) {
        execute(App.getSubsonicClientInstance(server).bookmarksClient.deleteBookmark(song))
    }

    private fun connect(): MediaBrowser =
        MediaBrowser.Builder(context, SessionToken(context, ComponentName(context, MediaService::class.java))).buildAsync()
            .get(20, TimeUnit.SECONDS)

    private fun release(browser: MediaBrowser) = instrumentation.runOnMainSync { browser.release() }

    /** When the running playback service was created, or null when it is not running. */
    @Suppress("DEPRECATION") // getRunningServices still lists the app's own services.
    private fun serviceSince(): Long? =
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getRunningServices(Int.MAX_VALUE)
            .firstOrNull { it.service.className == MediaService::class.java.name }?.activeSince

    private fun argument(name: String): String {
        val value = InstrumentationRegistry.getArguments().getString(name)
        if (value.isNullOrBlank()) E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "the second account is missing ($name): the script passes it")
        return value
    }

    private fun requirePhase(phase: String) {
        if (InstrumentationRegistry.getArguments().getString(PHASE_ARGUMENT) != phase) {
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "the resume-position check runs through tools/api-compat/e2e-process-kill.sh ($PHASE_ARGUMENT=$phase)")
        }
    }

    private fun requireBookmarks() {
        for (operation in listOf("createBookmark", "getBookmarks", "deleteBookmark")) e2e.config.assumeOperationSupported(operation)
    }

    /** What the phases and the script share through the app's own data: the two entry ids and the song id. Ids only. */
    private fun stateFile() = File(context.filesDir, "resume-kill-state.json")

    private companion object {
        const val PHASE_ARGUMENT = "e2eResumeKill"
        const val OTHER_USER = "e2eOtherUser"
        const val OTHER_SECRET = "e2eOtherSecret"
        const val OLDER = 61_000L
        const val NEWER = 75_000L
        const val LATER = 90_000L
        const val AFTER_RECREATION = 120_000L
        const val OTHER_POSITION = 33_000L
        const val DURATION = 900_000L
        const val QUIET_MS = 3_000L
        const val KILL_WAIT_MS = 120_000L
    }
}
