package com.gesaracino.cithara.service

import android.net.Uri
import android.provider.DocumentsContract
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.offline.Download
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.service.DownloadHarness.Seen
import com.gesaracino.cithara.subsonic.models.PodcastEpisode
import com.gesaracino.cithara.util.MappingUtil
import com.gesaracino.cithara.subsonic.media.FolderDocumentsProvider
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.ExternalAudioWriter
import com.gesaracino.cithara.util.FolderTransferOutcome
import com.gesaracino.cithara.util.MusicUtil
import com.gesaracino.cithara.util.Preferences
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * A download that waits, that failed or that is new never carries the sign-in data of one server or account to another
 * destination (ADR-004 004-5), and keeps working after an edit that keeps the library (ADR-011 011-2). The evidence is
 * what the local servers received.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
@OptIn(UnstableApi::class)
class DownloadCredentialDestinationTest {
    private val x = DownloadHarness()
    private val old by lazy { x.host("oldHost") }
    private val new by lazy { x.host("newHost") }
    private val other by lazy { x.host("otherHost") }

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Before
    fun setUp() {
        OfflineModeState().establish(online = true)
        x.setUp()
        x.recordRefusals()
    }

    @After
    fun tearDown() {
        x.restoreRefusalReporter()
        x.tearDown()
        // A redirect edit builds the connectivity monitor, which the process then keeps. Read by itself it finds no
        // network here, so it is left saying "online": what a later test gets when it never builds it.
        OfflineModeState().establish(online = true)
    }

    /** The entry "S" signed in at the old host as account 1. */
    private fun signedInEntry(customHeaders: String? = null): Server {
        val entry = x.server("S", old.address, customHeaders = customHeaders)
        x.insert(entry)
        x.signIn(entry)
        return entry
    }

    private val account1AtOld = Seen("oldHost", "42", "account1", "account1")

    // --- every single change of the server form ---

    private enum class Edit(val movesAddress: Boolean, val user: String, val secret: String) {
        ADDRESS(true, "account1", "account1"),
        USER(false, "account2", "account1"),
        PASSWORD(false, "account1", "account1-newpw"),
        ALL(true, "account2", "account2"),
        ADDRESS_AND_PASSWORD(true, "account1", "account1-newpw"),
    }

    private fun edited(edit: Edit) = x.server("S", if (edit.movesAddress) new.address else old.address, edit.user, edit.secret)

    private fun waitingThenEdit(edit: Edit, restart: Boolean = false): List<Seen> {
        signedInEntry()
        new
        x.queueHeld("S", "42")
        x.saveEditedForm(edited(edit))
        if (restart) x.processRestart()
        x.run()
        return x.seen.toList()
    }

    @Test
    fun waitingDownloadAfterAnAddressChange() = assertEquals(listOf(account1AtOld), waitingThenEdit(Edit.ADDRESS))

    @Test
    fun waitingDownloadAfterAUserNameChange() = assertEquals(listOf(account1AtOld), waitingThenEdit(Edit.USER))

    @Test
    fun waitingDownloadAfterAPasswordChange() =
        assertEquals(listOf(account1AtOld.copy(secret = "account1-newpw")), waitingThenEdit(Edit.PASSWORD))

    @Test
    fun waitingDownloadAfterAChangeOfEverything() = assertEquals(listOf(account1AtOld), waitingThenEdit(Edit.ALL))

    @Test
    fun waitingDownloadAfterAnAddressAndPasswordChange() =
        assertEquals(listOf(account1AtOld), waitingThenEdit(Edit.ADDRESS_AND_PASSWORD))

    @Test
    fun waitingDownloadAfterAChangeOfEverythingAndARestart() =
        assertEquals(listOf(account1AtOld), waitingThenEdit(Edit.ALL, restart = true))

    @Test
    fun waitingDownloadAfterAPasswordChangeAndARestart() =
        assertEquals(listOf(account1AtOld.copy(secret = "account1-newpw")), waitingThenEdit(Edit.PASSWORD, restart = true))

    /** A failed download, then the edit and everything that sends a failed download again. */
    private fun failedThenEdit(edit: Edit, restart: Boolean = false): List<Seen> {
        signedInEntry()
        new
        x.queueFailed(old, "S", "42")
        x.seen.clear()
        x.saveEditedForm(edited(edit))
        if (restart) x.processRestart()
        x.run()
        sendAgainEveryWay()
        return x.seen.toList()
    }

    /**
     * A sign-in's refresh, "Retry failed downloads", and the call the retry work and a counted reconnect make; then
     * whatever was queued by them runs.
     */
    private fun sendAgainEveryWay() {
        DownloadUtil.refreshDownloadCredentials(x.context)
        x.idle()
        DownloadUtil.retryFailedDownloadsByUser(x.context)
        x.idle()
        DownloadUtil.retryFailedDownloads(x.context)
        x.run()
    }

    private fun assertNotSentAgain(seen: List<Seen>) {
        assertEquals(emptyList<Seen>(), seen)
        assertEquals("stays in the list as failed", Download.STATE_FAILED, x.state("S", "42"))
        assertEquals(listOf("42"), x.rows("S").map { it.id })
    }

    @Test
    fun failedDownloadAfterAnAddressChange() = assertNotSentAgain(failedThenEdit(Edit.ADDRESS))

    @Test
    fun failedDownloadAfterAUserNameChange() = assertNotSentAgain(failedThenEdit(Edit.USER))

    @Test
    fun failedDownloadAfterAChangeOfEverything() = assertNotSentAgain(failedThenEdit(Edit.ALL))

    @Test
    fun failedDownloadAfterAnAddressAndPasswordChange() = assertNotSentAgain(failedThenEdit(Edit.ADDRESS_AND_PASSWORD))

    @Test
    fun failedDownloadAfterAChangeOfEverythingAndARestart() = assertNotSentAgain(failedThenEdit(Edit.ALL, restart = true))

    @Test
    fun failedDownloadAfterAPasswordChange() {
        val seen = failedThenEdit(Edit.PASSWORD)
        assertEquals(setOf(account1AtOld.copy(secret = "account1-newpw")), seen.toSet())
        assertEquals(Download.STATE_COMPLETED, x.state("S", "42"))
    }

    // --- a password change, in both orders of the two writes ---

    private fun passwordChange(save: (Server) -> Unit) {
        signedInEntry()
        x.queueHeld("S", "42")
        save(edited(Edit.PASSWORD))
        x.run()
        assertEquals(listOf(account1AtOld.copy(secret = "account1-newpw")), x.seen.toList())
        assertEquals(Download.STATE_COMPLETED, x.state("S", "42"))
    }

    @Test
    fun aPasswordChangeReachesTheWaitingDownloadWhenTheRowIsWrittenFirst() = passwordChange { x.saveRowThenSession(it) }

    @Test
    fun aPasswordChangeReachesTheWaitingDownloadWhenTheSessionIsUpdatedFirst() = passwordChange { x.saveSessionThenRow(it) }

    @Test
    fun aPasswordChangeReachesTheRefusedDownload() {
        signedInEntry()
        old.refused = setOf("account1")
        x.run()
        x.download("S", "42")
        x.until("refused") { x.state("S", "42") == Download.STATE_FAILED }
        x.seen.clear()
        x.saveEditedForm(edited(Edit.PASSWORD))
        x.idle()
        assertEquals(listOf(account1AtOld.copy(secret = "account1-newpw")), x.seen.toList())
        assertEquals(Download.STATE_COMPLETED, x.state("S", "42"))
    }

    // --- an entry that is not signed in ---

    /** "B" (account 1, old host) has a download; "A" (account 2, other host) is signed in and has its own. */
    private fun entryNotSignedIn(failed: Boolean, legacy: Boolean = false): Server {
        val b = x.server("B", old.address, legacy = legacy)
        val a = x.server("A", other.address, "account2")
        x.insert(b, a)
        x.signIn(b)
        if (failed) x.queueFailed(old, "B", "42") else x.queueHeld("B", "42")
        x.signIn(a)
        x.hold()
        x.download("A", "7")
        x.idle()
        x.seen.clear()
        return b
    }

    private val accountAAtItsHost = Seen("otherHost", "7", "account2", "account2")

    @Test
    fun aRedirectEditOfAnEntryNotSignedInSendsItsWaitingDownloadToTheNewAddress() {
        new
        entryNotSignedIn(failed = false)
        x.saveEditedForm(x.server("B", new.address, "account1", "account1-newpw"), new.address)
        x.run()
        assertEquals(setOf(Seen("newHost", "42", "account1", "account1-newpw"), accountAAtItsHost), x.seen.toSet())
    }

    @Test
    fun aRedirectEditOfAnEntryNotSignedInSendsItsFailedDownloadToTheNewAddress() {
        new
        entryNotSignedIn(failed = true)
        x.saveEditedForm(x.server("B", new.address), new.address)
        x.run()
        assertEquals(setOf(Seen("newHost", "42", "account1", "account1"), accountAAtItsHost), x.seen.toSet())
        assertEquals(Download.STATE_COMPLETED, x.state("B", "42"))
    }

    @Test
    fun aPasswordChangeOfAnEntryNotSignedInReachesItsWaitingDownload() {
        entryNotSignedIn(failed = false)
        x.saveEditedForm(x.server("B", old.address, "account1", "account1-newpw"))
        x.run()
        assertEquals(setOf(Seen("oldHost", "42", "account1", "account1-newpw"), accountAAtItsHost), x.seen.toSet())
    }

    @Test
    fun anEntryWithLegacySignInKeepsIt() {
        entryNotSignedIn(failed = false, legacy = true)
        x.saveEditedForm(x.server("B", old.address, "account1", "account1-newpw", legacy = true))
        x.run()
        assertEquals(
            setOf(Seen("oldHost", "42", "account1", "account1-newpw", legacy = true), accountAAtItsHost),
            x.seen.toSet(),
        )
    }

    @Test
    fun anEditThatLeavesNoPasswordChangesNothing() {
        new
        entryNotSignedIn(failed = false)
        x.saveEditedForm(x.server("B", new.address, "account1", null), new.address)
        x.run()
        assertEquals(setOf(account1AtOld, accountAAtItsHost), x.seen.toSet())
    }

    // --- an edit that keeps the library ---

    @Test
    fun aRedirectEditMovesTheDownloadAndTheSongPlaysFromThePhone() {
        signedInEntry()
        new
        x.queueHeld("S", "42")
        x.saveEditedForm(x.server("S", new.address), new.address)
        x.run()
        assertEquals(listOf(Seen("newHost", "42", "account1", "account1")), x.seen.toList())
        x.until("the row says downloaded") { x.rows("S").single().downloadState == 1 }

        x.seen.clear()
        // The address the player uses for a downloaded song is the row's, the first one.
        assertArrayEquals(x.content("newHost", "42"), storedSong("42"))
        assertEquals("no request: the file on the phone", emptyList<Seen>(), x.seen.toList())
    }

    @Test
    fun anAddressWrittenDifferentlyIsTheSameAddress() {
        signedInEntry()
        x.queueHeld("S", "42")
        x.saveRowThenSession(x.server("S", "HTTP://LOCALHOST:${old.port}/", "account1", "account1-newpw"))
        x.run()
        assertEquals(listOf(account1AtOld.copy(secret = "account1-newpw")), x.seen.toList())
    }

    @Test
    fun aChangeToHttpsRebuildsTheWaitingRequest() {
        signedInEntry()
        x.queueHeld("S", "42")
        val before = x.request("S", "42")
        x.saveEditedForm(x.server("S", "https://localhost:${old.port}", "account1", "account1-newpw"))
        val after = x.request("S", "42")
        assertEquals("https", after.uri.scheme)
        assertTrue("the new data", after.uri.getQueryParameter("t") != before.uri.getQueryParameter("t"))
        assertEquals("the key of the file stays", before.uri.toString(), after.customCacheKey)
    }

    @Test
    fun aChangeToPlainHttpNeverRebuildsAnHttpsRequest() {
        val secure = x.server("S", "https://localhost:${old.port}")
        x.insert(secure)
        x.signIn(secure)
        x.queueHeld("S", "42")
        val before = x.request("S", "42")
        x.saveEditedForm(x.server("S", old.address, "account1", "account1-newpw"))
        sendAgainEveryWay()
        assertTrue("the request is left exactly as it was", before.uri == x.request("S", "42").uri)
        // The server here speaks plain HTTP only, so a request still sent over https never reaches it. What may reach it
        // is the signed-in session's own call, which names no song.
        x.run()
        assertEquals(emptyList<Seen>(), x.seen.filter { it.id != null })
    }

    @Test
    fun twoSavedServersEachKeepTheirOwnData() {
        val a = x.server("A", old.address)
        val b = x.server("B", other.address, "account2")
        x.insert(a, b)
        x.signIn(a)
        x.queueHeld("A", "42")
        x.signIn(b)
        x.download("B", "7")
        x.idle()
        DownloadUtil.refreshDownloadCredentials(x.context)
        x.run()
        assertEquals(setOf(account1AtOld, accountAAtItsHost), x.seen.toSet())
    }

    // --- "Download" again on a song that waits or failed ---

    private val account1NewPassword get() = x.server("S", old.address, secret = "account1-newpw")

    /** Song 41 failed and song 42 waits, both built with the first password; then a sign-in with the new one. */
    private fun downloadAgainAfterASignInWithANewPassword(askAgain: () -> Unit) {
        signedInEntry()
        x.queueFailed(old, "S", "41")
        x.queueHeld("S", "42")
        x.signIn(account1NewPassword)
        old.refused = setOf("account1")
        x.seen.clear()
        askAgain()
        x.run()
        assertEquals(
            listOf("41", "42").map { account1AtOld.copy(id = it, secret = "account1-newpw") },
            x.seen.sortedBy { it.id },
        )
        for (id in listOf("41", "42")) {
            assertEquals(Download.STATE_COMPLETED, x.state("S", id))
            val request = x.request("S", id)
            assertTrue("$id keeps one key", x.rows("S").single { it.id == id }.downloadUri == request.customCacheKey)
        }
    }

    @Test
    fun downloadAgainAfterAPasswordChangeSendsOnlyTheNewPassword() = downloadAgainAfterASignInWithANewPassword {
        x.download("S", "41")
        x.download("S", "42")
    }

    @Test
    fun aListDownloadedAgainAfterAPasswordChangeSendsOnlyTheNewPassword() =
        downloadAgainAfterASignInWithANewPassword { x.downloadList("S", "41", "42") }

    /** The bytes the player reads for the downloaded song. */
    private fun storedSong(id: String): ByteArray {
        val source = DownloadUtil.getUpstreamDataSourceFactory(x.context).createDataSource()
        val length = source.open(DataSpec(MusicUtil.getDownloadUri(id)))
        val bytes = ByteArray(length.toInt())
        var read = 0
        while (read < bytes.size) read += source.read(bytes, read, bytes.size - read).also { check(it >= 0) }
        source.close()
        return bytes
    }

    /**
     * Song 42 broke off halfway, then the entry became another account at another address, and it is asked for again,
     * with the songs [before] it in the same request.
     */
    private fun downloadAgainAfterTheEntryBecameAnotherLibrary(before: List<String> = emptyList(), askAgain: () -> Unit) {
        signedInEntry()
        new
        old.cutOff = true
        x.run()
        x.download("S", "42")
        x.until("broken off") { x.state("S", "42") == Download.STATE_FAILED }
        x.idle()
        assertEquals("a part of the song is stored", 1, x.storedKeys().size)
        old.cutOff = false
        x.saveEditedForm(edited(Edit.ALL))
        x.seen.clear()

        askAgain()
        x.run()
        val songs = before + "42"
        assertEquals(songs.sorted().map { Seen("newHost", it, "account2", "account2") }, x.seen.sortedBy { it.id })
        x.until("the rows say downloaded") { x.rows("S").map { it.downloadState } == songs.map { 1 } }
        val keys = x.rows("S").associate { it.id to it.downloadUri }
        for (id in songs) {
            assertTrue("$id: row and file have one key", x.request("S", id).let { it.customCacheKey ?: it.uri.toString() } == keys[id])
        }
        assertEquals("nothing of the earlier address stays", keys.values.toSet(), x.storedKeys())
        x.seen.clear()
        assertArrayEquals(x.content("newHost", "42"), storedSong("42"))
        assertEquals("no request: the file on the phone", emptyList<Seen>(), x.seen.toList())

        DownloadUtil.removeDownloads(x.context, songs.map { x.song(it) })
        x.idle()
        x.until("the file is gone") { x.storedKeys().isEmpty() }
        assertEquals(0, x.rows("S").size)
    }

    @Test
    fun downloadAgainAfterAnEditToAnotherLibraryIsSentForTheAccountInUse() =
        downloadAgainAfterTheEntryBecameAnotherLibrary { x.download("S", "42") }

    @Test
    fun aListDownloadedAgainAfterAnEditToAnotherLibraryIsSentForTheAccountInUse() =
        downloadAgainAfterTheEntryBecameAnotherLibrary(before = listOf("41")) { x.downloadList("S", "41", "42") }

    /**
     * Two entries of the same account sign in the same way, so both build the same address. The song of the first is
     * on the phone, the same song of the second still waits, and then the second entry's address changes.
     */
    @Test
    fun askingAgainLeavesTheFinishedSongOfAnotherEntryWithTheSameAddress() {
        val first = x.server("A", old.address, legacy = true)
        val second = x.server("B", old.address, legacy = true)
        new
        x.insert(first, second)
        x.signIn(first)
        x.run()
        x.download("A", "42")
        x.idle()
        x.until("the first entry's row says downloaded") { x.rows("A").single().downloadState == 1 }
        val key = x.rows("A").single().downloadUri
        x.signIn(second)
        x.queueHeld("B", "42")
        assertTrue("both entries have one key", x.rows("B").single().downloadUri == key)

        x.saveEditedForm(x.server("B", new.address, legacy = true))
        x.download("B", "42")
        x.run()
        assertEquals(Download.STATE_COMPLETED, x.state("B", "42"))

        x.signIn(first)
        x.seen.clear()
        assertArrayEquals(x.content("oldHost", "42"), storedSong("42"))
        assertEquals("no request: the file on the phone", emptyList<Seen>(), x.seen.toList())
    }

    private fun episodeUri(): Uri {
        val episode = PodcastEpisode(id = "episode", streamId = "42", channelId = "channel")
        return MappingUtil.mapMediaItem(episode).requestMetadata.mediaUri ?: MappingUtil.mapMediaItem(episode).localConfiguration!!.uri
    }

    @Test
    fun aWaitingEpisodeIsNotPlayedFromAnEarlierAccount() {
        signedInEntry()
        new
        x.queueHeld("S", "42")
        x.saveEditedForm(edited(Edit.ALL))
        x.processRestart()
        x.hold()
        val uri = episodeUri()
        assertTrue("the address of the account in use", uri.port == new.port && uri.getQueryParameter("u") == "listener-two")
    }

    @Test
    fun aDownloadedSongKeepsItsStoredAddressWhoeverIsSignedIn() {
        signedInEntry()
        new
        x.run()
        x.download("S", "42")
        x.idle()
        x.until("the row says downloaded") { x.rows("S").single().downloadState == 1 }
        val stored = x.rows("S").single().downloadUri
        x.saveEditedForm(edited(Edit.ALL))
        assertTrue(MusicUtil.getDownloadUri("42").toString() == stored)
        x.processRestart()
        x.hold()
        assertTrue(episodeUri().toString() == stored)
    }

    // --- no saved entry, or one that cannot be read: nothing is sent and nobody is asked to sign in ---

    private fun assertAFailedDownloadStays(withoutEntry: (Server, () -> Unit) -> Unit) {
        val entry = signedInEntry()
        x.queueFailed(old, "S", "42")
        x.seen.clear()
        withoutEntry(entry) { sendAgainEveryWay() }
        assertNotSentAgain(x.seen.toList())
    }

    @Test
    fun aFailedDownloadWithNoSavedEntryIsNotSentAgain() = assertAFailedDownloadStays { entry, work ->
        x.deleteEntry(entry)
        work()
    }

    @Test
    fun aFailedDownloadWhoseEntryCannotBeReadIsNotSentAgain() =
        assertAFailedDownloadStays { _, work -> x.withUnreadableEntries(work) }

    private fun assertARefusalAsksNobodyToSignIn(withoutEntry: (Server, () -> Unit) -> Unit) {
        val entry = signedInEntry()
        x.queueHeld("S", "42")
        old.refused = setOf("account1")
        withoutEntry(entry) {
            x.run()
            x.until("refused") { x.state("S", "42") == Download.STATE_FAILED }
            x.afterWrites() // the refusal is judged on the writer thread, before this
        }
        assertEquals(emptyList<String>(), x.refusals.toList())
        assertEquals(listOf(account1AtOld), x.seen.toList())
    }

    @Test
    fun aRefusalWithNoSavedEntryAsksNobodyToSignIn() = assertARefusalAsksNobodyToSignIn { entry, work ->
        x.deleteEntry(entry)
        work()
    }

    @Test
    fun aRefusalWhoseEntryCannotBeReadAsksNobodyToSignIn() =
        assertARefusalAsksNobodyToSignIn { _, work -> x.withUnreadableEntries(work) }

    private fun assertAFolderDownloadWaits(withoutEntry: (Server, () -> Unit) -> Unit) {
        val folder = prepareFolder()
        val entry = signedInEntry()
        withoutEntry(entry) { assertEquals(FolderTransferOutcome.RETRY, transfer("S", "42")) }
        assertEquals(emptyList<Seen>(), x.seen.toList())
        assertEquals("no file", 0, folder.listFiles().orEmpty().size)
        assertEquals("no row", 0, x.rows("S").size)
    }

    @Test
    fun aFolderDownloadWithNoSavedEntryWaits() = assertAFolderDownloadWaits { entry, work ->
        x.deleteEntry(entry)
        work()
    }

    @Test
    fun aFolderDownloadWhoseEntryCannotBeReadWaits() =
        assertAFolderDownloadWaits { _, work -> x.withUnreadableEntries(work) }

    // --- a redirect answered by the server ---

    private fun redirectedDownload(echoQuery: Boolean, otherSignedIn: Boolean): List<Seen> {
        val entry = signedInEntry(customHeaders = "X-Harness: yes")
        x.queueHeld("S", "42")
        if (otherSignedIn) {
            val b = x.server("B", new.address, "account2")
            x.insert(b)
            x.signIn(b)
        }
        val target = "http://127.0.0.1:${other.port}/rest/download?"
        old.redirect = { query -> target + if (echoQuery) query else "id=42" }
        x.run()
        assertEquals(entry.username, "listener-one")
        return x.seen.filter { it.host == "otherHost" }
    }

    @Test
    fun aRedirectToAnotherHostGetsNothingTheLocationDoesNotCarry() =
        assertEquals(listOf(Seen("otherHost", "42", "none", "none")), redirectedDownload(echoQuery = false, otherSignedIn = false))

    @Test
    fun aRedirectWhileAnotherServerIsSignedInGetsNothingOfIt() =
        assertEquals(listOf(Seen("otherHost", "42", "none", "none")), redirectedDownload(echoQuery = false, otherSignedIn = true))

    /** A `Location` that carries the sign-in data to another origin is not followed (ADR-004 004-5). */
    @Test
    fun aRedirectThatCopiesTheQueryToAnotherHostIsNotFollowed() =
        assertEquals(emptyList<Seen>(), redirectedDownload(echoQuery = true, otherSignedIn = false))

    // --- while a switch of server is under way: the id is stored, the client is still the previous server's ---

    private val a by lazy { x.server("A", old.address) }
    private val b by lazy { x.server("B", new.address, "account2") }

    private val account2AtB = Seen("newHost", "42", "account2", "account2")

    private fun insideTheSwitchFromAToB(queueForB: () -> Unit) {
        x.insert(a, b)
        x.signIn(b)
        queueForB()
        x.signIn(a)
        x.seen.clear()
        x.storeServerId("B")
    }

    @Test
    fun aRefreshInsideTheSwitchSendsNothingOfThePreviousServer() {
        insideTheSwitchFromAToB { x.queueHeld("B", "42") }
        DownloadUtil.refreshDownloadCredentials(x.context)
        x.idle()
        x.signIn(b)
        x.run()
        assertEquals(listOf(account2AtB), x.seen.toList())
    }

    @Test
    fun aRetryInsideTheSwitchSendsNothingOfThePreviousServer() {
        insideTheSwitchFromAToB { x.queueFailed(new, "B", "42") }
        DownloadUtil.retryFailedDownloads(x.context)
        x.idle()
        assertEquals(listOf(account2AtB), x.seen.toList())
    }

    private fun prepareFolder(): File {
        val folder = temporaryFolder.newFolder("download-folder")
        FolderDocumentsProvider.folder = folder
        Robolectric.setupContentProvider(FolderDocumentsProvider::class.java, FolderDocumentsProvider.AUTHORITY)
        Preferences.setDownloadDirectoryUri(
            DocumentsContract.buildTreeDocumentUri(FolderDocumentsProvider.AUTHORITY, FolderDocumentsProvider.ROOT_ID).toString(),
        )
        return folder
    }

    /** What the folder download work of this server's song does, off the main thread. */
    private fun transfer(serverId: String, songId: String): FolderTransferOutcome {
        val executor = Executors.newSingleThreadExecutor()
        try {
            return executor.submit(
                Callable { ExternalAudioWriter.transfer(x.context, serverId, x.song(songId), null, null) { false } },
            ).get(60, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun aFolderDownloadInsideTheSwitchWaits() {
        val folder = prepareFolder()
        insideTheSwitchFromAToB { }
        assertEquals(FolderTransferOutcome.RETRY, transfer("B", "42"))
        assertEquals(emptyList<Seen>(), x.seen.toList())
        assertEquals("no file", 0, folder.listFiles().orEmpty().size)
        assertEquals("no row", 0, x.rows("B").size)

        x.signIn(b)
        assertEquals(FolderTransferOutcome.SAVED, transfer("B", "42"))
        assertEquals(listOf(account2AtB), x.seen.toList())
    }

    @Test
    fun aFolderDownloadWaitsUntilTheSessionFollowsAnEdit() {
        val folder = prepareFolder()
        signedInEntry()
        val edited = edited(Edit.ALL)
        com.gesaracino.cithara.repository.ServerRepository().update(edited)
        x.afterEdit()
        // The row is the new account's; the client is still the old one.
        assertEquals(FolderTransferOutcome.RETRY, transfer("S", "42"))
        assertEquals(emptyList<Seen>(), x.seen.toList())
        assertEquals("no file", 0, folder.listFiles().orEmpty().size)

        com.gesaracino.cithara.ui.server.EditedServerSession.applyIfSignedIn(edited)
        assertEquals(FolderTransferOutcome.SAVED, transfer("S", "42"))
        assertEquals(listOf(Seen("newHost", "42", "account2", "account2")), x.seen.toList())
    }

    // --- running, stale and concurrent ---

    @Test
    fun aRunningDownloadEndsAtTheOldServerWithTheOldData() {
        signedInEntry()
        new
        old.hold = CountDownLatch(1)
        x.run()
        x.download("S", "42")
        x.until("under way") { x.seen.isNotEmpty() }
        com.gesaracino.cithara.repository.ServerRepository().update(edited(Edit.ADDRESS_AND_PASSWORD), new.address)
        com.gesaracino.cithara.ui.server.EditedServerSession.applyIfSignedIn(edited(Edit.ADDRESS_AND_PASSWORD))
        val written = CountDownLatch(1)
        com.gesaracino.cithara.repository.ServerRepository().findById("") { written.countDown() }
        assertTrue(written.await(15, TimeUnit.SECONDS))
        old.hold!!.countDown()
        x.until("completed") { x.state("S", "42") == Download.STATE_COMPLETED }
        x.idle()
        assertEquals(listOf(account1AtOld), x.seen.toList())
    }

    @Test
    fun aRefusedRequestOfAnEarlierAccountIsNotSentAgainAndAsksNobodyToSignIn() {
        signedInEntry()
        new
        x.queueFailed(old, "S", "42")
        x.queueHeld("S", "43")
        old.refused = setOf("account1", "account1-newpw", "account2")
        x.saveEditedForm(edited(Edit.ALL))
        x.seen.clear()
        x.run() // the waiting one is sent once, with its own data, and refused
        x.until("refused") { x.state("S", "43") == Download.STATE_FAILED }
        repeat(2) { sendAgainEveryWay() } // what a sign-in of the account in use starts, twice

        assertEquals("the sign-in state is not told of these refusals", emptyList<String>(), x.refusals.toList())
        assertEquals(listOf(account1AtOld.copy(id = "43")), x.seen.toList())

        // Control: a refusal of the account in use still asks for the sign-in. Refusals are handled in order.
        new.refused = setOf("account2")
        x.download("S", "44")
        x.until("the refusal of the account in use") { x.refusals.isNotEmpty() }
        assertEquals(listOf("S"), x.refusals.toList())
    }

    @Test
    fun aRefusedRequestOfAnotherUserNameAsksNobodyToSignIn() {
        signedInEntry()
        x.queueHeld("S", "42")
        old.refused = setOf("account1")
        x.saveEditedForm(edited(Edit.USER))
        x.run()
        x.until("refused") { x.state("S", "42") == Download.STATE_FAILED }
        sendAgainEveryWay()
        assertEquals("the sign-in state is not told of this refusal", emptyList<String>(), x.refusals.toList())
        assertEquals(listOf(account1AtOld), x.seen.toList())

        x.download("S", "44")
        x.until("the refusal of the account in use") { x.refusals.isNotEmpty() }
        assertEquals("only the account in use's own", listOf("S"), x.refusals.toList())
    }

    @Test
    fun refreshesARetryAndAnEditInParallelPairEveryRequestCorrectly() {
        val s = signedInEntry()
        val b = x.server("B", other.address, "account2")
        x.insert(b)
        x.signIn(b)
        x.queueHeld("B", "7")
        x.signIn(s)
        x.queueFailed(old, "S", "1")
        x.queueHeld("S", "2")
        x.queueHeld("S", "3")
        x.queueHeld("S", "4")
        x.seen.clear()

        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(6)
        val tasks = List(5) { pool.submit { start.await(); repeat(3) { DownloadUtil.refreshDownloadCredentials(x.context) } } } +
            pool.submit { start.await(); DownloadUtil.retryFailedDownloads(x.context) }
        start.countDown()
        x.saveEditedForm(x.server("S", new.address, "account1", "account1-newpw"), new.address)
        x.until("the parallel work") { tasks.all { it.isDone } }
        tasks.forEach { it.get() }
        pool.shutdown()
        x.run()

        val allowed = setOf(
            Triple("oldHost", "account1", "account1"), // as it was built
            Triple("newHost", "account1", "account1-newpw"), // rebuilt from the saved entry
            Triple("otherHost", "account2", "account2"),
        )
        assertEquals(emptyList<Seen>(), x.seen.filterNot { Triple(it.host, it.user, it.secret) in allowed })
        for ((server, id) in listOf("S" to "1", "S" to "2", "S" to "3", "S" to "4", "B" to "7")) {
            assertEquals("$server $id", Download.STATE_COMPLETED, x.state(server, id))
        }
    }
}
