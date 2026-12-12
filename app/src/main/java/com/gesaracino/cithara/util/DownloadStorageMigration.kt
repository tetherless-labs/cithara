package com.gesaracino.cithara.util

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.repository.DownloadRepository
import java.io.File

/**
 * Download storage used to offer a second choice, the device's SD card, stored as 1. It is gone,
 * and what was downloaded there is removed once, at the first start that finds the old value: the
 * SD card folder, every download the download manager knows and every row of the download table.
 * The stored value then becomes the app's own storage, so this runs once.
 */
object DownloadStorageMigration {
    private const val TAG = "DownloadStorageMigration"

    /** What the removed choice stored. Nothing else reads or writes it. */
    private const val SD_CARD = 1

    /** The folder inside the SD card's app folder where its downloads were kept. */
    private const val SD_CARD_DOWNLOADS = "downloads"

    @JvmStatic
    fun isNeeded(storedPreference: Int): Boolean = storedPreference == SD_CARD

    /**
     * Runs [cleanUp] and then stores the app's own storage through [store], if [storedPreference] is
     * the removed choice. Returns whether it did. The new value is stored last, so a start that
     * ends before the clean-up does is retried at the next one.
     */
    @JvmStatic
    fun migrate(storedPreference: Int, cleanUp: Runnable, store: (Int) -> Unit): Boolean {
        if (!isNeeded(storedPreference)) return false
        cleanUp.run()
        store(DownloadStorage.INTERNAL)
        return true
    }

    /**
     * Call at start-up, before anything uses the download manager, which opens the folder the
     * preference points to. Blocks for as long as the removal takes, which only happens once.
     */
    @JvmStatic
    fun runIfNeeded(context: Context) {
        migrate(
            Preferences.getDownloadStoragePreference(),
            { removeSdCardDownloads(context) },
            Preferences::setDownloadStoragePreference,
        )
    }

    // A step that fails is logged and the others still run, as the value is stored whatever happens:
    // keeping it would try again at every start.
    @OptIn(UnstableApi::class)
    private fun removeSdCardDownloads(context: Context) {
        runCatching {
            val sdCard = context.getExternalFilesDirs(null).getOrNull(1)
            if (sdCard != null) File(sdCard, SD_CARD_DOWNLOADS).deleteRecursively()
        }.onFailure { Log.w(TAG, "SD card downloads not deleted", it) }

        runCatching { DownloadUtil.removeAllDownloadRecords(context) }
            .onFailure { Log.w(TAG, "Downloads not forgotten", it) }

        runCatching { DownloadRepository().deleteAll() }
            .onFailure { Log.w(TAG, "Download rows not deleted", it) }
    }
}
