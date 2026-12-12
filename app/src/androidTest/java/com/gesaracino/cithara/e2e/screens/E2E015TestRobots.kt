package com.gesaracino.cithara.e2e.screens

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.e2e.support.E2eRule
import com.gesaracino.cithara.e2e.support.E2eSkipCategory
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.util.DownloadUtil

/*
 * Helpers of the end-to-end suite of downloads and offline (E2E-015). They live in a file of their own: the shared
 * robots of E2E-004 belong to another task and are not edited here.
 *
 * - [Shell]: the shell of the instrumentation (a command is split at spaces, there is no pipe, no quoting).
 * - [ServerOutage] and [Airplane]: the two ways the suite takes the network away from the app. Neither needs the
 *   host: the emulator's `su` works from the shell user, so `iptables` can be called from the test itself. Both are
 *   undone in the test's `finally` (a rule left behind would hide the server from every later case).
 * - [DownloadStore]: what the app holds as downloaded (its own `download` table and Media3's download index), read
 *   in the app's process, the way the Downloads tab does.
 * - [OfflineRobot]: the toolbar's offline chip and its details sheet.
 *
 * Nothing here prints an address, a media item or a credential: a message names ids of views, counts and states.
 */

/** The shell of the instrumentation. A command is split at spaces by the platform: no pipes, no quotes. */
internal object Shell {
    fun run(command: String): String =
        Ui.device.executeShellCommand(if (command.startsWith("su ")) rootShellLine(command) else command)

    /** True when `su` works for the shell user (emulator images with a userdebug build). */
    fun hasRoot(): Boolean = run("su 0 id").contains("uid=0")
}

/**
 * The server is closed to the app and the device stays online: an iptables rule answers the app's connections to
 * the server's port with a reset (the app then marks the server unreachable). The rule is added at the head of
 * the output chain and removed with the same arguments; [stop] is safe to call twice.
 */
internal class ServerOutage(private val port: Int) {
    private val rule = "OUTPUT -d 10.0.2.2 -p tcp --dport $port -j REJECT --reject-with tcp-reset"

    val isBlocking: Boolean get() = listed()

    private fun listed(): Boolean = Shell.run("su 0 iptables -S OUTPUT").lines().any { it.contains("10.0.2.2") && it.contains("--dport $port") }

    fun start() {
        if (listed()) return
        Shell.run("su 0 iptables -I $rule")
        check(listed()) { "the rule that closes the server was not accepted by the device" }
    }

    fun stop() {
        var guard = 0
        while (listed() && guard++ < MAX_RULES) Shell.run("su 0 iptables -D $rule")
    }

    private companion object {
        const val MAX_RULES = 5
    }
}

/** The device's airplane mode, as the shell switches it (`cmd connectivity`). */
internal object Airplane {
    private val manager get() = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    /**
     * Airplane mode on. **Only on an emulator**: toggling a physical phone's network would cut its owner off (and the run
     * uninstalls the debug app), so any other device skips the case here, before anything is switched (P4-J-05).
     */
    fun enable() {
        requireEmulator()
        switch(true)
    }

    fun disable() = switch(false)

    /** True on an emulator: the hardware is `ranchu` or `goldfish`, or the kernel says it is QEMU (`ro.kernel.qemu` is 1). */
    fun isEmulator(): Boolean =
        Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish" || Shell.run("getprop ro.kernel.qemu").trim() == "1"

    /** Skips the case (recorded with its reason, as every skip of the suite) when the device is not an emulator. */
    fun requireEmulator() {
        if (!isEmulator()) {
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "airplane mode is only switched on an emulator, and this device is not one (hardware ${Build.HARDWARE})")
        }
    }

    /**
     * Android 11 and later have `cmd connectivity airplane-mode`. Before it (API 24 has no `cmd connectivity`) the setting is
     * written and the protected broadcast is sent, which the shell may not do on those versions but root may.
     */
    private fun switch(on: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Shell.run("cmd connectivity airplane-mode ${if (on) "enable" else "disable"}")
        } else {
            Shell.run("su 0 settings put global airplane_mode_on ${if (on) 1 else 0}")
            Shell.run("su 0 am broadcast -a android.intent.action.AIRPLANE_MODE --ez state $on")
        }
    }

    fun isOn(): Boolean = Shell.run("settings get global airplane_mode_on").trim() == "1"

    /** True when the device's default network is connected and validated (what Media3 and WorkManager wait for). */
    fun isValidated(): Boolean {
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** True when the device has no default network. */
    fun isDisconnected(): Boolean = manager.activeNetwork == null

    /** Waits until the device's network is validated again; returns false when it was not within [timeoutMs]. */
    fun awaitValidated(timeoutMs: Long = NETWORK_BACK_MS): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (!isOn() && isValidated()) return true
            Thread.sleep(POLL_MS)
        }
        return false
    }

    private const val POLL_MS = 500L
    const val NETWORK_BACK_MS = 60_000L
}

/**
 * What the app holds as downloaded, read in the app's process. Two stores: the `download` table (what the Downloads
 * tab lists: `download_state` 1 is complete) and Media3's download index (the bytes, and whether they are all there).
 */
@OptIn(UnstableApi::class)
internal object DownloadStore {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** The state of every row of the table (0 asked for, 1 complete), by song id. */
    fun rowStates(): Map<String, Int> =
        AppDatabase.getInstance().openHelper.readableDatabase.query("SELECT id, download_state FROM download").use { cursor ->
            buildMap { while (cursor.moveToNext()) put(cursor.getString(0), cursor.getInt(1)) }
        }

    /** The ids of the complete downloads (the Downloads tab's songs). */
    fun completedIds(): Set<String> = AppDatabase.getInstance().downloadDao().getAllSync(serverId()).map { it.id }.toSet()

    /** The active server's id: downloads are per server. */
    private fun serverId(): String = com.gesaracino.cithara.library.server.ActiveServer.current() ?: ""

    /** The row of this song on the active server, or null. */
    fun row(id: String): Download? = AppDatabase.getInstance().downloadDao().getOne(serverId(), id)

    /** Media3's own record of the song (state, bytes), or null when it has none. Its id is the server and the song. */
    fun media3(id: String): androidx.media3.exoplayer.offline.Download? =
        DownloadUtil.getDownloadManager(context).downloadIndex.getDownload(com.gesaracino.cithara.util.DownloadIds.requestId(serverId(), id))

    /** True when Media3 holds every byte of the song. */
    fun isStored(id: String): Boolean = media3(id)?.let {
        it.state == androidx.media3.exoplayer.offline.Download.STATE_COMPLETED && it.bytesDownloaded > 0
    } == true

    /** The bytes Media3 stored for the song, or -1 when it holds none. */
    fun bytesOf(id: String): Long = media3(id)?.takeIf { it.state == androidx.media3.exoplayer.offline.Download.STATE_COMPLETED }?.bytesDownloaded ?: -1L

    /** How many downloads Media3 knows in a state that is neither complete nor failed (queued, running, waiting). */
    fun inProgress(): Int = DownloadUtil.getDownloadManager(context).currentDownloads.size

    /**
     * Waits until every id in [ids] is complete in both stores (table row in state 1, Media3 completed with bytes).
     * Fails with the ids still missing (as a count, and which states) when [timeoutMs] runs out.
     */
    fun awaitComplete(ids: Collection<String>, timeoutMs: Long = DOWNLOAD_MS, what: String = "the downloads") {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var missing: List<String> = ids.toList()
        while (SystemClock.elapsedRealtime() < deadline) {
            val done = completedIds()
            missing = ids.filter { it !in done || !isStored(it) }
            if (missing.isEmpty()) return
            Thread.sleep(POLL_MS)
        }
        val states = missing.take(6).joinToString { id -> "${row(id)?.downloadState}/${media3(id)?.state}" }
        Ui.fail("timed out after $timeoutMs ms waiting for $what to complete: ${missing.size} of ${ids.size} not done (table/media3 states: $states)")
    }

    /** Waits until none of the [ids] has a row in the table any more. */
    fun awaitGone(ids: Collection<String>, timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS, what: String = "the downloads") {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (ids.none { row(it) != null }) return
            Thread.sleep(POLL_MS)
        }
        Ui.fail("timed out after $timeoutMs ms waiting for $what to be removed")
    }

    const val DOWNLOAD_MS = 120_000L
    private const val POLL_MS = 500L
}

/** The offline chip of the toolbar (Home, Library and Downloads) and the details sheet it opens. */
internal object OfflineRobot {
    private val chip get() = Ui.id("toolbar_offline_chip")

    fun isChipShown(): Boolean = Ui.isShown(chip)

    fun awaitChip(timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS) {
        Ui.await("the offline chip of the toolbar", chip, timeoutMs)
    }

    fun awaitChipGone(timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS) {
        Ui.awaitGone("the offline chip of the toolbar", chip, timeoutMs)
    }

    fun chipText(): String = Ui.textOf("the offline chip", chip)

    fun openSheet(): OfflineSheetRobot {
        Ui.tap("the offline chip", chip)
        return OfflineSheetRobot().waitForShown()
    }
}

/** The offline details sheet (`bottom_sheet_offline_details`). */
internal class OfflineSheetRobot {
    fun waitForShown(): OfflineSheetRobot {
        Ui.await("the offline details sheet", Ui.id("offline_title"))
        return this
    }

    fun isShown(): Boolean = Ui.isShown(Ui.id("offline_title"))

    fun title(): String = Ui.textOf("the title of the offline sheet", Ui.id("offline_title"))

    fun body(): String = Ui.textOf("the body of the offline sheet", Ui.id("offline_body"))

    fun network(): String = Ui.textOf("the network line of the offline sheet", Ui.id("offline_network"))

    fun tryAgain() {
        Ui.tap("Try again in the offline sheet", Ui.id("offline_try_again"))
    }

    /** The message under the button after a probe that found the server still away, or null. */
    fun retryResult(timeoutMs: Long = Ui.ACTION_TIMEOUT_MS): String? =
        if (Ui.appears(Ui.id("offline_retry_result"), timeoutMs)) Ui.textOf("the retry result", Ui.id("offline_retry_result")) else null

    fun awaitGone(timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS) {
        Ui.awaitGone("the offline details sheet", Ui.id("offline_title"), timeoutMs)
    }

    fun close() {
        Ui.back()
    }
}

/**
 * The system folder picker (`ACTION_OPEN_DOCUMENT_TREE`, DocumentsUI) and a folder on the emulator's shared storage that
 * the test makes with the shell: the picker lists it at the top of the storage root, one tap opens it, "Use this folder"
 * picks it and the system's "Allow access" dialog confirms.
 */
internal object FolderPicker {
    private const val DOCUMENTS_UI = "com.android.documentsui"

    /** A folder of the shared storage made by the shell; its name is the case's. */
    fun make(name: String) {
        Shell.run("mkdir /sdcard/$name")
    }

    fun remove(name: String) {
        Shell.run("rm -r /sdcard/$name")
    }

    /** Clicks [view]; when the system's screen redrew under it, looks it up again with [again] (three tries). A view that left is a click done. */
    private fun clickOf(view: androidx.test.uiautomator.UiObject2, again: () -> androidx.test.uiautomator.UiObject2?) {
        var current: androidx.test.uiautomator.UiObject2? = view
        repeat(3) {
            try {
                current?.click()
                return
            } catch (_: androidx.test.uiautomator.StaleObjectException) {
                current = again() ?: return
            }
        }
        Ui.fail("the folder picker kept changing under the robot")
    }

    /** The files of the folder as `name to size`, read through the shell (the app's own writes are SAF). */
    fun files(name: String): Map<String, Long> {
        val line = Regex("^\\S+\\s+\\d+\\s+\\S+\\s+\\S+\\s+(\\d+)\\s+\\S+\\s+\\S+\\s+(.+)$")
        return Shell.run("ls -l /sdcard/$name").lines().mapNotNull { line.find(it.trim()) }.associate { it.groupValues[2] to it.groupValues[1].toLong() }
    }

    /**
     * Android 7's picker: menu "Show internal storage" (when it is not shown yet; the menu then reads "Hide internal storage"),
     * then the roots drawer, then the storage root (the one root that has a "free" summary; "Recent" has none).
     */
    private fun openInternalStorage() {
        val storageRoot = By.pkg(DOCUMENTS_UI).res("android:id/summary").text(java.util.regex.Pattern.compile("(?i).*free.*"))
        Ui.tap("the picker's roots button", By.pkg(DOCUMENTS_UI).desc("Show roots"))
        if (!Ui.appears(storageRoot, Ui.ACTION_TIMEOUT_MS / 2)) {
            // Not listed: close the drawer and choose "Show internal storage", the second entry of the menu ("New folder" is the
            // first). The menu is a popup window that UI Automator does not read on this version, so the entry is tapped by its
            // place: the menu opens over the toolbar and its entries are 48 dp high.
            // The drawer is closed by a tap beside it (Back would leave the picker when the drawer is not open).
            Ui.device.click(Ui.device.displayWidth - 20, Ui.device.displayHeight / 2)
            Ui.device.waitForIdle()
            val more = Ui.await("the picker's menu button", By.pkg(DOCUMENTS_UI).desc("More options"))
            more.click()
            val bounds = more.visibleBounds
            val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
            Ui.device.waitForIdle()
            Ui.device.click(bounds.centerX() - (100 * density).toInt(), bounds.centerY() + (48 * density).toInt())
            Ui.tap("the picker's roots button", By.pkg(DOCUMENTS_UI).desc("Show roots"))
        }
        Ui.tap("the internal storage root", storageRoot)
    }

    /**
     * With the picker open: opens [folder], picks it and allows access. Fails (with what the picker shows) when the folder
     * is not in the list or a button is missing.
     */
    fun pick(folder: String) {
        val inPicker = By.pkg(DOCUMENTS_UI)
        Ui.device.wait(androidx.test.uiautomator.Until.hasObject(inPicker), Ui.SCREEN_TIMEOUT_MS)
        var row = Ui.device.wait(androidx.test.uiautomator.Until.findObject(By.pkg(DOCUMENTS_UI).text(folder)), Ui.GLANCE_TIMEOUT_MS * 2)
        if (row == null && Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            // The picker of Android 7 opens on "Recent" and lists no storage until "Show internal storage" is chosen in its menu.
            openInternalStorage()
            row = Ui.device.wait(androidx.test.uiautomator.Until.findObject(By.pkg(DOCUMENTS_UI).text(folder)), Ui.SCREEN_TIMEOUT_MS)
        }
        if (row == null) Ui.fail("the folder picker does not list the case's folder")
        clickOf(row) { Ui.device.findObject(By.pkg(DOCUMENTS_UI).text(folder)) }
        val usePattern = java.util.regex.Pattern.compile("(?i)use this folder|select")
        val use = Ui.device.wait(androidx.test.uiautomator.Until.findObject(By.pkg(DOCUMENTS_UI).text(usePattern)), Ui.SCREEN_TIMEOUT_MS)
            ?: Ui.fail("the folder picker has no button to use the folder")
        clickOf(use) { Ui.device.findObject(By.pkg(DOCUMENTS_UI).text(usePattern)) }
        // Android 11 and later ask once more; older versions do not.
        Ui.device.wait(androidx.test.uiautomator.Until.findObject(By.pkg(DOCUMENTS_UI).res("android:id/button1")), Ui.ACTION_TIMEOUT_MS)?.let { allow ->
            clickOf(allow) { Ui.device.findObject(By.pkg(DOCUMENTS_UI).res("android:id/button1")) }
        }
        Ui.device.wait(androidx.test.uiautomator.Until.gone(By.pkg(DOCUMENTS_UI)), Ui.SCREEN_TIMEOUT_MS)
    }
}

/** A snackbar or toast of the app that carries this text. */
internal fun textShown(text: String, timeoutMs: Long = Ui.GLANCE_TIMEOUT_MS): Boolean =
    Ui.appears(By.pkg(Ui.packageName).text(text), timeoutMs)

/** The selector of any view of the app with this text. */
internal fun appText(text: String): BySelector = By.pkg(Ui.packageName).text(text)

/** Menu entries and buttons of the download flows (resource ids of the app). */
internal object DownloadEntries {
    /** In an open song menu: the Download row. */
    fun tapSongDownload() = Ui.tap("Download in the song menu", Ui.id("download_text_view"))

    /** In an open album menu: the Download row. */
    fun tapAlbumDownload() = Ui.tap("Download in the album menu", Ui.id("download_all_text_view"))

    /** In an open artist menu: the Download row. */
    fun tapArtistDownload() = Ui.tap("Download in the artist menu", Ui.id("download_all_text_view"))

    /** In an open playlist menu: the Download all row. */
    fun tapPlaylistDownloadAll() = Ui.tap("Download all in the playlist menu", Ui.id("download_all_row"))

    /** In an open playlist menu: the Keep synced row. */
    fun tapKeepSynced() = Ui.tap("Keep synced in the playlist menu", Ui.id("keep_synced_row"))

    /** True when the Keep synced switch of the open playlist menu is on. */
    fun keepSyncedOn(): Boolean = Ui.isChecked("the Keep synced switch", Ui.id("keep_synced_switch"))

    /** The three dots of the artist page (a button of the page, not of the toolbar). */
    fun openArtistMenu() = Ui.tap("the menu of the artist page", Ui.id("button_more_options"))

    /** The toolbar's three dots of an album or playlist page. */
    fun openPageMenu() = Ui.tap("the menu of the page", Ui.id("action_more_options"))

    /** The text the app shows after a request for [count] songs ("Downloading 3 songs"). */
    fun startedMessage(count: Int): String =
        InstrumentationRegistry.getInstrumentation().targetContext.resources.getQuantityString(R.plurals.songs_download_started, count, count)
}
