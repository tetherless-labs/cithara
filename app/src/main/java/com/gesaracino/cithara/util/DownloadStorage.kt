package com.gesaracino.cithara.util

import android.content.Context
import android.provider.DocumentsContract
import androidx.core.net.toUri

/**
 * Where downloads are kept: inside the app, or as music files in a folder the user picked. The
 * folder's address decides which one is in use, as the rest of the app already reads it; the
 * stored preference only mirrors it.
 */
object DownloadStorage {
    /** The Settings page that holds the storage row, and the row, for opening Settings on it. */
    const val SETTINGS_PAGE_KEY = "page_downloads"
    const val SETTINGS_ROW_KEY = "download_storage"

    /** Inside the app, on its primary storage. */
    const val INTERNAL = 0

    /** As music files in a folder the user picked. Always stored with the folder's address. */
    const val DIRECTORY = 2

    @JvmStatic
    fun isDirectory(directoryUri: String?): Boolean = !directoryUri.isNullOrEmpty()

    /** The choice in use, [INTERNAL] or [DIRECTORY]. */
    @JvmStatic
    fun current(directoryUri: String?): Int = if (isDirectory(directoryUri)) DIRECTORY else INTERNAL

    /**
     * The refresh button of the Downloads screen drops the downloads whose file is gone from the
     * folder, so there is nothing for it to do, and it is hidden, without a folder.
     */
    @JvmStatic
    fun refreshButtonVisible(directoryUri: String?): Boolean = isDirectory(directoryUri)

    /**
     * What to show for a folder: its path on the volume ("Music/Cithara"), or the whole address when
     * it is not one this can read.
     */
    @JvmStatic
    fun folderLabel(directoryUri: String): String {
        val documentId = runCatching { DocumentsContract.getTreeDocumentId(directoryUri.toUri()) }.getOrNull()
            ?: return directoryUri
        // "primary:Music/Cithara": the volume, then the path on it.
        val path = documentId.substringAfter(':', documentId).trim('/')
        return path.ifEmpty { directoryUri }
    }

    /** What to do with a storage the user just chose. */
    enum class Choice {
        /** It is the storage in use: delete nothing, only say so. */
        ALREADY_IN_USE,

        /** Nothing is downloaded, so there is nothing to lose: switch without asking. */
        SWITCH,

        /** Switching deletes downloads: ask first, naming how many. */
        CONFIRM,
    }

    /**
     * Decides what a chosen storage means. [newDirectoryUri] is the folder picked, or null for the
     * app's own storage; [downloadCount] is how many downloads a switch would delete. Re-picking the
     * folder in use (to grant access again, say) must never delete anything.
     */
    @JvmStatic
    fun decide(currentDirectoryUri: String?, newDirectoryUri: String?, downloadCount: Int): Choice = when {
        sameStorage(currentDirectoryUri, newDirectoryUri) -> Choice.ALREADY_IN_USE
        downloadCount > 0 -> Choice.CONFIRM
        else -> Choice.SWITCH
    }

    /** True when both name the same storage; an empty address means the app's own storage, as null does. */
    @JvmStatic
    fun sameStorage(currentDirectoryUri: String?, newDirectoryUri: String?): Boolean =
        currentDirectoryUri.orEmpty() == newDirectoryUri.orEmpty()

    /**
     * Changes where downloads are kept: removes what is downloaded now, from where it is kept now,
     * and then stores the new place. [newDirectoryUri] is the folder to use, or null for the app's
     * own storage. Blocks, so call it off the main thread.
     */
    @JvmStatic
    fun change(context: Context, newDirectoryUri: String?) {
        DownloadDeletion.deleteAll(context)
        Preferences.setDownloadDirectoryUri(newDirectoryUri)
        Preferences.setDownloadStoragePreference(current(newDirectoryUri))
        ExternalAudioReader.refreshCache()
    }
}
