package com.gesaracino.cithara.ui.login

import android.content.Context
import android.os.Looper
import android.widget.EditText
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.offline.Download as StoredDownload
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.model.PendingPlay
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.ServerRepository
import com.gesaracino.cithara.service.DownloadHarness
import com.gesaracino.cithara.service.DownloadHarness.Seen
import com.gesaracino.cithara.service.DownloaderManager
import com.gesaracino.cithara.service.MediaManager
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.ui.offline.SignInAgain
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.FolderDownloadRequest
import com.gesaracino.cithara.util.FolderDownloads
import com.gesaracino.cithara.util.MappingUtil
import com.gesaracino.cithara.util.Preferences
import com.gesaracino.cithara.util.WaitingFolderWorkers
import java.util.concurrent.CountDownLatch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * Saving an edited server entry: what is asked before anything is written, and what stays on the phone afterwards.
 * The real server form, database, download manager and session against local servers.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
@OptIn(UnstableApi::class)
class ServerEditFlowTest {
    private val h = DownloadHarness()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val db get() = LibraryGraph.database
    private lateinit var work: WorkManager
    private lateinit var controller: ActivityController<LoginActivity>
    private val activity get() = controller.get()

    @Before
    fun setUp() {
        h.setUp()
        // A change is sent only by an app that is online.
        OfflineModeState().establish(online = true)
        PendingServerSignIn.take()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).setWorkerFactory(WaitingFolderWorkers()).build(),
        )
        work = WorkManager.getInstance(context)
        ShadowDialog.reset()
    }

    @After
    fun tearDown() {
        PendingServerSignIn.take()
        OfflineModeState().establish(online = true)
        h.tearDown()
    }

    // ---- another account

    @Test
    fun anotherAccountWithDownloadsIsSavedAsANewServerAndTheOldOneKeepsEverything() {
        val host = h.host("oldHost")
        val old = entry("S", host.address, "account1")
        finishedDownload(old, "42")
        host.hold = CountDownLatch(1)
        h.manager.maxParallelDownloads = 1
        h.download("S", "43")
        h.download("S", "45")
        h.until("43 to run and 45 to wait") {
            h.state("S", "43") == StoredDownload.STATE_DOWNLOADING && h.state("S", "45") == StoredDownload.STATE_QUEUED
        }
        queueFolderDownload("S", "44")
        h.io { db.favoriteDao().insert(Favorite(1L, "7", null, null, true, "S")) }
        val oldRows = rowsOf("S")
        val oldKeys = h.storedKeys()

        open("S")
        type(R.id.server_user_field, "listener-two")
        type(R.id.server_password_field, h.server("x", "http://x.test", "account2").password)
        save()
        assertQuestion(R.string.server_edit_other_account_title, positive = R.string.server_edit_save_as_new)
        press(AlertDialog.BUTTON_POSITIVE)
        awaitSaved()

        val (kept, added) = entries().let { all -> all.single { it.serverId == "S" } to all.single { it.serverId != "S" } }
        assertUnchanged(old, kept.serverId)
        assertEquals("listener-two", added.username)
        assertEquals("its downloads are unchanged", oldRows, rowsOf("S"))
        assertEquals("none for the new entry", emptyList<String>(), rowsOf(added.serverId))
        assertTrue("no file is gone", oldKeys == h.storedKeys())
        assertEquals("its like still waits", 1, h.io { db.serverMutationDao().countUnsent("S") })
        assertEquals("the folder download is still its own", setOf("44"), FolderDownloads.pendingSongIds(context, "S"))
        assertEquals(emptySet<String>(), FolderDownloads.pendingSongIds(context, added.serverId))
        assertEquals(StoredDownload.STATE_DOWNLOADING, h.state("S", "43"))
        assertEquals(StoredDownload.STATE_QUEUED, h.state("S", "45"))

        // The new account: a song with the same id is its own.
        h.signIn(added)
        assertFalse("not listed as downloaded", "42" in rowsOf(added.serverId).map { it.substringBefore(':') })
        val item = map("42")
        h.seen.clear()
        host.hold!!.countDown()
        heard(item)
        assertTrue("streamed with the new account: ${h.seen}", h.seen.any { it.operation == "stream" && it.id == "42" && it.user == "account2" })
        MediaManager.scrobble(item, true)
        h.until("the play of the new account") { playsOf(added.serverId) == listOf("42") }
        assertEquals("nothing recorded for the old account", emptyList<String>(), playsOf("S"))

        // The downloads that ran and waited end before the server goes.
        for (id in listOf("43", "45")) h.awaitState("S", id, StoredDownload.STATE_COMPLETED)

        // The old account still plays its download, with no server.
        host.down = true
        h.seen.clear()
        h.signIn(old)
        assertEquals("oldHost", heard(map("42")))
        // What waited for the account may go out at any moment from the sign-in on. Now it has, and nothing else did.
        h.io {
            LibraryGraph.favoriteOutboxProcessor.flush()
            LibraryGraph.outboxProcessor.run("S")
        }
        assertEquals("no request for audio", emptyList<Seen>(), h.seen.filter { it.operation == "stream" || it.operation == "download" })
        val itsOwn = Seen("oldHost", "7", "account1", "account1") to "star"
        val ofTheOther = Seen("oldHost", "42", "account2", "account2") to "scrobble"
        assertEquals("only changes that waited, each with its own account", emptyList<Any>(),
            h.seen.map { it to it.operation }.filterNot { it == itsOwn || it == ofTheOther })
    }

    @Test
    fun cancellingTheAccountQuestionChangesNothingAndKeepsWhatWasTyped() {
        val old = entry("S", h.host("oldHost").address, "account1")
        finishedDownload(old, "42")

        open("S")
        type(R.id.server_user_field, "listener-two")
        save()
        press(AlertDialog.BUTTON_NEGATIVE)

        assertUnchanged(old)
        assertFalse(activity.isFinishing)
        assertEquals("listener-two", text(R.id.server_user_field))
        assertEquals("listener-one", Preferences.getUser())

        // The form can be saved again, and asks again.
        ShadowDialog.reset()
        save()
        assertQuestion(R.string.server_edit_other_account_title, positive = R.string.server_edit_save_as_new)
    }

    @Test
    fun backAndATouchOutsideAreACancel() {
        val old = entry("S", h.host("oldHost").address, "account1")
        finishedDownload(old, "42")

        open("S")
        type(R.id.server_user_field, "listener-two")
        save()
        dialog().cancel()
        idle()

        assertUnchanged(old)
        assertTrue(view(R.id.server_save_button).isEnabled)
    }

    @Test
    fun aRotationWhileTheQuestionIsOpenWritesNothingAndTheFormCanBeSavedAgain() {
        val old = entry("S", h.host("oldHost").address, "account1")
        finishedDownload(old, "42")

        open("S")
        type(R.id.server_user_field, "listener-two")
        save()
        val before = dialog()
        controller.recreate()
        idle()

        assertFalse("the question of the old screen is gone", before.isShowing)
        assertUnchanged(old)
        assertEquals("listener-two", text(R.id.server_user_field))

        ShadowDialog.reset()
        save()
        press(AlertDialog.BUTTON_POSITIVE)
        awaitSaved()
        assertEquals(2, entries().size)
    }

    @Test
    fun anAccountThatIsAlreadySavedIsNotSavedTwice() {
        val host = h.host("oldHost")
        val old = entry("S", host.address, "account1")
        val other = h.server("T", host.address, "account2").also { h.insert(it) }
        finishedDownload(old, "42")

        open("S")
        type(R.id.server_user_field, "listener-two")
        save()
        press(AlertDialog.BUTTON_POSITIVE)
        h.until("the answer") { shown()?.title() == context.getString(R.string.server_edit_exists_title) }

        assertEquals(context.getString(R.string.server_edit_exists_message, other.serverName), shown()!!.message())
        press(AlertDialog.BUTTON_POSITIVE)
        assertEquals(setOf("S", "T"), entries().map { it.serverId }.toSet())
        assertUnchanged(old, "S")
        assertFalse(activity.isFinishing)
        assertTrue(view(R.id.server_save_button).isEnabled)
    }

    // ---- the same user name at another address

    @Test
    fun theSameLibraryAtANewAddressKeepsDownloadsAndSendsTheWaitingChangesThere() {
        val host = h.host("oldHost")
        val moved = h.host("newHost")
        val old = entry("S", host.address, "account1")
        finishedDownload(old, "42")
        h.queueHeld("S", "43")
        h.io {
            db.favoriteDao().insert(Favorite(1L, "7", null, null, true, "S"))
            db.pendingPlayDao().insert(PendingPlay(serverId = "S", songId = "8", playedAt = 1_000L))
            // Kept for the person to decide, so nothing sends or removes them while the test looks.
            db.outboxDao().put(change("playlist-tracks", "op-1"))
            db.outboxDao().put(change("play-queue-snapshot", "op-2"))
        }
        val keys = h.storedKeys()
        moved.down = true
        h.seen.clear()

        open("S")
        type(R.id.server_public_url_field, moved.address)
        save()
        assertQuestion(
            R.string.server_edit_same_library_title,
            positive = R.string.server_edit_same_library_confirm,
            neutral = R.string.server_edit_another_library,
        )
        assertTrue(dialog().message(), dialog().message().contains(
            context.resources.getQuantityString(R.plurals.server_edit_same_library_unsent, 4, 4),
        ))
        assertUnchanged(old)
        press(AlertDialog.BUTTON_POSITIVE)
        awaitSaved()

        assertEquals(listOf("S"), entries().map { it.serverId })
        assertEquals(moved.address, entries().single().address)
        assertEquals(moved.address, Preferences.getServer())
        assertEquals("every change is there once", 4, h.io { db.serverMutationDao().countUnsent("S") })
        assertEquals(listOf("op-1", "op-2"), h.io { db.outboxDao().forServer("S") }.map { it.operationId }.filter { it.startsWith("op-") })
        assertTrue("no file is gone", keys == h.storedKeys())
        h.until("the waiting download to follow") { h.request("S", "43").uri.toString().startsWith(moved.address) }

        h.until("a change to be sent to the new address") { h.seen.any { it.host == "newHost" && it.id != "43" } }
        assertTrue("with the entry's account: ${h.seen}", h.seen.all { it.user == "account1" && it.secret == "account1" })
        assertTrue("nothing to the old address: ${h.seen}", h.seen.none { it.host == "oldHost" })
        assertTrue("with the entry's account: ${h.aboutTheServer}", h.aboutTheServer.all { it.user == "account1" && it.secret == "account1" })

        h.seen.clear()
        assertEquals("oldHost", heard(map("42")))
        assertTrue(h.seen.none { it.id == "42" })
    }

    @Test
    fun anotherLibraryAtANewAddressIsSavedAsANewServer() {
        val host = h.host("oldHost")
        val moved = h.host("newHost")
        val old = entry("S", host.address, "account1")
        finishedDownload(old, "42")
        h.io { db.favoriteDao().insert(Favorite(1L, "7", null, null, true, "S")) }

        open("S")
        type(R.id.server_public_url_field, moved.address)
        save()
        press(AlertDialog.BUTTON_NEUTRAL)
        awaitSaved()

        val added = entries().single { it.serverId != "S" }
        assertEquals(moved.address, added.address)
        assertUnchanged(old, "S")
        assertEquals(1, h.io { db.serverMutationDao().countUnsent("S") })
        assertEquals(0, h.io { db.serverMutationDao().countUnsent(added.serverId) })
        assertEquals(listOf("42:1"), rowsOf("S").map { it.substringBeforeLast(':') })
        assertEquals("the session stays on the old entry", "S", Preferences.getServerId())
        assertEquals(host.address, Preferences.getServer())
    }

    @Test
    fun saveAndSignInAnswersTheServerListWithTheNewEntry() {
        val old = entry("S", h.host("oldHost").address, "account1")
        finishedDownload(old, "42")

        open("S")
        type(R.id.server_public_url_field, h.host("newHost").address)
        save(signIn = true)
        press(AlertDialog.BUTTON_NEUTRAL)
        awaitSaved()

        val result = shadowOf(activity).resultIntent
        assertEquals(entries().single { it.serverId != "S" }.serverId, result.getStringExtra(LoginActivity.RESULT_SERVER_ID))
        assertTrue(result.getBooleanExtra(LoginActivity.RESULT_SIGN_IN, false))
        assertUnchanged(old, "S")
    }

    /** Opened from the app in use there is no list waiting: the main screen is asked to sign in to the new entry. */
    @Test
    fun saveAndSignInFromTheAppInUseAsksForASignInToTheNewEntry() {
        val old = entry("S", h.host("oldHost").address, "account1")
        finishedDownload(old, "42")

        open("S", forResult = false)
        type(R.id.server_public_url_field, h.host("newHost").address)
        save(signIn = true)
        press(AlertDialog.BUTTON_NEUTRAL)
        awaitSaved()

        assertEquals(entries().single { it.serverId != "S" }.serverId, PendingServerSignIn.take())
        assertNull("asked once", PendingServerSignIn.take())
        assertUnchanged(old, "S")
        assertEquals("S", Preferences.getServerId())
    }

    @Test
    fun savingWithoutSigningInAsksForNoSignIn() {
        val old = entry("S", h.host("oldHost").address, "account1")
        finishedDownload(old, "42")

        open("S", forResult = false)
        type(R.id.server_public_url_field, h.host("newHost").address)
        save()
        press(AlertDialog.BUTTON_NEUTRAL)
        awaitSaved()

        assertNull(PendingServerSignIn.take())
        assertEquals("S", Preferences.getServerId())
    }

    @Test
    fun aDownloadWaitingForAFolderIsReasonEnoughToAsk() {
        val old = entry("S", h.host("oldHost").address, "account1")
        queueFolderDownload("S", "44")

        open("S")
        type(R.id.server_public_url_field, h.host("newHost").address)
        save()

        assertQuestion(
            R.string.server_edit_same_library_title,
            positive = R.string.server_edit_same_library_confirm,
            neutral = R.string.server_edit_another_library,
        )
        assertUnchanged(old)
    }

    @Test
    fun unsentChangesAloneAreReasonEnoughToAskAboutANewAddress() {
        entry("S", h.host("oldHost").address, "account1")
        h.io { db.favoriteDao().insert(Favorite(1L, "7", null, null, true, "S")) }

        open("S")
        type(R.id.server_public_url_field, h.host("newHost").address)
        save()

        assertQuestion(
            R.string.server_edit_same_library_title,
            positive = R.string.server_edit_same_library_confirm,
            neutral = R.string.server_edit_another_library,
        )
    }

    @Test
    fun unsentChangesAloneKeepTheDiscardQuestionForAnotherAccount() {
        val old = entry("S", h.host("oldHost").address, "account1")
        h.io { db.favoriteDao().insert(Favorite(1L, "7", null, null, true, "S")) }

        open("S")
        type(R.id.server_user_field, "listener-two")
        save()
        assertQuestion(R.string.server_edit_discard_title, positive = R.string.server_edit_discard_confirm)
        assertEquals(context.resources.getQuantityString(R.plurals.unsent_changes_discarded, 1, 1), dialog().message())
        press(AlertDialog.BUTTON_NEGATIVE)

        assertUnchanged(old)
        assertEquals(1, h.io { db.serverMutationDao().countUnsent("S") })
    }

    /** Also not by a caller that says the person confirmed it: another account takes over nothing. */
    @Test
    fun aConfirmationNeverKeepsTheWaitingChangesForAnotherUserName() {
        val old = entry("S", h.host("oldHost").address, "account1")
        h.io {
            db.favoriteDao().insert(Favorite(1L, "7", null, null, true, "S"))
            db.outboxDao().put(change("playlist-tracks", "op-1"))
        }

        ServerRepository().update(old.copy(username = "listener-two"), null, true, false)
        h.afterWrites()

        assertEquals(0, h.io { db.serverMutationDao().countUnsent("S") })
    }

    // ---- from the redirect sheet

    @Test
    fun anAddressTakenFromARedirectIsAskedAboutWhenThereAreDownloads() {
        val old = entry("S", h.host("oldHost").address, "account1")
        finishedDownload(old, "42")
        val target = h.host("newHost").address

        open("S", redirectOrigin = target)
        assertEquals("the form opens on the new address", target, text(R.id.server_public_url_field))
        save()

        assertQuestion(
            R.string.server_edit_same_library_title,
            positive = R.string.server_edit_same_library_confirm,
            neutral = R.string.server_edit_another_library,
        )
        assertUnchanged(old)
    }

    @Test
    fun anAddressTakenFromARedirectIsSavedAsItIsWhenThereAreNoDownloads() {
        entry("S", h.host("oldHost").address, "account1")
        h.io { db.favoriteDao().insert(Favorite(1L, "7", null, null, true, "S")) }
        val target = h.host("newHost").address

        open("S", redirectOrigin = target)
        save()
        awaitSaved()

        assertNull(shown())
        assertEquals(target, entries().single().address)
        assertEquals(1, h.io { db.serverMutationDao().countUnsent("S") })
    }

    // ---- turning encryption off

    @Test
    fun turningEncryptionOffIsAskedFirstAndCancelChangesNothing() {
        val port = h.host("oldHost").port
        val old = entry("S", "https://localhost:$port", "account1")
        h.queueHeld("S", "43")
        val request = h.request("S", "43").uri

        open("S")
        type(R.id.server_public_url_field, "http://localhost:$port")
        save()
        assertQuestion(R.string.server_edit_unencrypted_title, positive = R.string.server_edit_save)
        assertEquals(context.getString(R.string.server_edit_unencrypted), dialog().message())
        press(AlertDialog.BUTTON_NEGATIVE)

        assertUnchanged(old)
        assertTrue("the waiting request is unchanged", request == h.request("S", "43").uri)
        assertEquals("https://localhost:$port", Preferences.getServer())
    }

    @Test
    fun agreeingToNoEncryptionLetsTheWaitingDownloadFollow() {
        val port = h.host("oldHost").port
        entry("S", "https://localhost:$port", "account1")
        h.queueHeld("S", "43")

        open("S")
        type(R.id.server_public_url_field, "http://localhost:$port")
        save()
        press(AlertDialog.BUTTON_POSITIVE)
        awaitSaved()

        assertEquals("http://localhost:$port", entries().single().address)
        h.until("the waiting download to follow") { h.request("S", "43").uri.scheme == "http" }
    }

    @Test
    fun turningEncryptionOffIsAskedAlsoWithNothingOnThePhone() {
        val port = h.host("oldHost").port
        val old = h.server("S", "https://localhost:$port", "account1").also { h.insert(it) }

        open("S")
        type(R.id.server_public_url_field, "http://localhost:$port")
        save()

        assertQuestion(R.string.server_edit_unencrypted_title, positive = R.string.server_edit_save)
        assertUnchanged(old)
    }

    @Test
    fun aNewAddressWithoutEncryptionIsOneQuestionNamingBoth() {
        val port = h.host("oldHost").port
        val old = entry("S", "https://localhost:$port", "account1")
        h.queueHeld("S", "43")
        val request = h.request("S", "43").uri
        val target = h.host("newHost").address

        open("S")
        type(R.id.server_public_url_field, target)
        save()

        assertQuestion(
            R.string.server_edit_same_library_title,
            positive = R.string.server_edit_same_library_confirm,
            neutral = R.string.server_edit_another_library,
        )
        assertTrue(dialog().message().startsWith(context.getString(R.string.server_edit_unencrypted)))
        assertTrue(dialog().message().contains(context.getString(R.string.server_edit_same_library_message)))
        press(AlertDialog.BUTTON_NEGATIVE)
        assertUnchanged(old)
        assertTrue("the waiting request is unchanged", request == h.request("S", "43").uri)
    }

    // ---- nothing to ask

    @Test
    fun aNewPasswordOrNameAsksNothing() {
        val old = entry("S", h.host("oldHost").address, "account1")
        finishedDownload(old, "42")

        open("S")
        type(R.id.server_name_field, "Renamed")
        type(R.id.server_password_field, h.server("x", "http://x.test", "account1", "account1-newpw").password)
        save()
        awaitSaved()

        assertNull(shown())
        assertEquals(listOf("S" to "Renamed"), entries().map { it.serverId to it.serverName })
        assertEquals("oldHost", heard(map("42")))
    }

    @Test
    fun turningEncryptionOnAtTheSameAddressAsksNothing() {
        val port = h.host("oldHost").port
        entry("S", "http://localhost:$port", "account1")
        h.queueHeld("S", "43")
        h.io { db.favoriteDao().insert(Favorite(1L, "7", null, null, true, "S")) }

        open("S")
        type(R.id.server_public_url_field, "https://localhost:$port")
        save()
        awaitSaved()

        assertNull(shown())
        assertEquals(listOf("S" to "https://localhost:$port"), entries().map { it.serverId to it.address })
        assertEquals(1, h.io { db.serverMutationDao().countUnsent("S") })
    }

    @Test
    fun withNothingOnThePhoneAnEditIsSavedAsBefore() {
        entry("S", h.host("oldHost").address, "account1")
        val target = h.host("newHost").address

        open("S")
        type(R.id.server_public_url_field, target)
        type(R.id.server_user_field, "listener-two")
        save()
        awaitSaved()

        assertNull(shown())
        assertEquals(listOf(Triple("S", target, "listener-two")), entries().map { Triple(it.serverId, it.address, it.username) })
    }

    /** A count that fails may hide something: the question is asked. */
    @Test
    fun whenTheDownloadsCannotBeCountedTheQuestionIsAsked() {
        val old = entry("S", h.host("oldHost").address, "account1")
        val renameTo = { from: String, to: String -> h.io { db.openHelper.writableDatabase.execSQL("ALTER TABLE $from RENAME TO $to") } }

        open("S")
        type(R.id.server_user_field, "listener-two")
        renameTo("download", "download_unreadable")
        try {
            save()
            assertQuestion(R.string.server_edit_other_account_title, positive = R.string.server_edit_save_as_new)
            press(AlertDialog.BUTTON_NEGATIVE)
        } finally {
            renameTo("download_unreadable", "download")
        }
        assertUnchanged(old)
    }

    // ---- the pieces

    /** A saved entry that is signed in. */
    private fun entry(id: String, address: String, account: String): Server {
        val server = h.server(id, address, account)
        h.insert(server)
        h.signIn(server)
        return server
    }

    private fun finishedDownload(server: Server, songId: String) {
        h.run()
        h.download(server.serverId, songId)
        h.awaitState(server.serverId, songId, StoredDownload.STATE_COMPLETED)
    }

    private fun queueFolderDownload(serverId: String, songId: String) {
        val request = FolderDownloadRequest(h.song(songId), null, null, serverId)
        FolderDownloads.enqueueNow(work, context, listOf(request), false, DownloaderManager.getRemovalGeneration())
        h.until("the folder download to wait") { songId in FolderDownloads.pendingSongIds(context, serverId) }
    }

    private fun change(kind: String, operation: String) =
        OutboxEntry("S", operation, "1", kind, operation, "{}", 1L, 0L, 0, "review")

    private fun entries(): List<Server> = h.io { db.serverDao().getAllSync() }.sortedBy { it.serverId }

    /** Each download row as `song:state:address`, the address (which holds sign-in data) only as a number. */
    private fun rowsOf(serverId: String) =
        h.rows(serverId).map { "${it.id}:${it.downloadState}:${it.downloadUri.hashCode()}" }.sorted()

    private fun playsOf(serverId: String): List<String> = h.io {
        db.pendingPlayDao().getForServer(serverId).map { it.songId } +
            db.outboxDao().forServer(serverId).filter { it.kind == "play-report" }
                .map { org.json.JSONObject(it.payload).optString("songId") }
    }

    private fun assertUnchanged(expected: Server, id: String = expected.serverId) {
        idle()
        val stored = entries().single { it.serverId == id }
        assertEquals(
            listOf(expected.serverName, expected.username, expected.address, expected.password == stored.password),
            listOf(stored.serverName, stored.username, stored.address, true),
        )
    }

    private fun map(songId: String): MediaItem {
        MappingUtil.invalidateDownloadCache()
        return MappingUtil.mapMediaItem(h.song(songId))
    }

    /** The server whose bytes the player reads for [item]. */
    private fun heard(item: MediaItem): String {
        val source = DownloadUtil.getUpstreamDataSourceFactory(context).createDataSource()
        return try {
            source.open(DataSpec(item.localConfiguration!!.uri))
            val bytes = ByteArray(64)
            val read = source.read(bytes, 0, bytes.size)
            String(bytes, 0, read).substringAfter(" from ").substringBefore(' ')
        } finally {
            source.close()
        }
    }

    // ---- the form

    private fun open(serverId: String, redirectOrigin: String? = null, forResult: Boolean = true) {
        val intent = SignInAgain.editIntent(context, serverId, redirectOrigin)
            .putExtra(LoginActivity.EXTRA_FOR_RESULT, forResult)
        controller = Robolectric.buildActivity(LoginActivity::class.java, intent).setup()
        h.until("the form to show the entry") { text(R.id.server_user_field).isNotEmpty() }
    }

    private fun view(id: Int): android.view.View = activity.findViewById(id)

    private fun text(id: Int): String {
        idle()
        return activity.findViewById<EditText>(id)?.text?.toString().orEmpty()
    }

    private fun type(id: Int, value: String) = activity.findViewById<EditText>(id).setText(value)

    private fun save(signIn: Boolean = false) {
        val button = view(if (signIn) R.id.server_save_sign_in_button else R.id.server_save_button)
        assertTrue("the button can be pressed", button.isEnabled)
        button.performClick()
        h.until("a question or the save") { shown() != null || activity.isFinishing }
    }

    private fun awaitSaved() {
        h.until("the form to close") { activity.isFinishing }
        val done = CountDownLatch(1)
        ServerRepository.afterSaves { done.countDown() }
        h.until("the write") { done.count == 0L }
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun shown(): AlertDialog? = (ShadowDialog.getLatestDialog() as? AlertDialog)?.takeIf { it.isShowing }

    private fun dialog(): AlertDialog = checkNotNull(shown()) { "no question is shown" }

    private fun AlertDialog.title() = findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.text?.toString().orEmpty()

    private fun AlertDialog.message() = findViewById<TextView>(android.R.id.message)?.text?.toString().orEmpty()

    private fun assertQuestion(title: Int, positive: Int, neutral: Int? = null) {
        val dialog = dialog()
        assertEquals(context.getString(title), dialog.title())
        assertEquals(context.getString(positive), dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
        assertEquals(context.getString(android.R.string.cancel), dialog.getButton(AlertDialog.BUTTON_NEGATIVE).text.toString())
        val third = dialog.getButton(AlertDialog.BUTTON_NEUTRAL).text.toString()
        assertEquals(neutral?.let { context.getString(it) }.orEmpty(), third)
    }

    private fun press(button: Int) {
        dialog().getButton(button).performClick()
        idle()
    }
}
