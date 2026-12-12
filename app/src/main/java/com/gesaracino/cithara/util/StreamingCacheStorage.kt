package com.gesaracino.cithara.util

import android.content.Context
import java.io.File

/**
 * Where the streaming cache lives. The stored choice (the `streaming_cache_storage` setting) is
 * [INTERNAL] or [EXTERNAL], the second being a removable card. A card can be missing at any time,
 * so the stored choice is only what the user asked for: the cache is on the card while the card is
 * there, and internal while it is not. The stored value is never rewritten here, so the choice
 * holds when the card comes back.
 */
object StreamingCacheStorage {
    const val INTERNAL = 0
    const val EXTERNAL = 1

    /** The folder, inside the storage folder, that holds the cache's files. */
    const val CONTENT_DIRECTORY = "streaming_cache"

    /**
     * The size the evictor is given while the stored size is Disabled (0): the largest size the setting offers
     * (the last of `streaming_cache_size_values`; a test keeps the two equal), in MiB.
     */
    const val DISABLED_EVICTOR_MIB = 4096L

    /**
     * The evictor's limit in bytes. A cache that is first built while the size is Disabled (a read of what is
     * already cached builds it too) must not get a 0-byte limit: it would evict every span the moment a size is
     * chosen later in the same process. It must not get a small one either: the evictor would then trim songs
     * already cached under a bigger size chosen earlier. So Disabled gets the largest offered size, and a cache
     * opened only to read trims nothing. Disabled itself writes nothing (the player bypasses the cache).
     */
    @JvmStatic
    fun evictorBytes(sizeMib: Long): Long = (if (sizeMib > 0L) sizeMib else DISABLED_EVICTOR_MIB) * 1024L * 1024L

    /**
     * What the files under [directory] take on disk, in bytes. Reads the folder only: it never opens
     * the cache, so looking at the size cannot create it. A missing folder is 0. Call off the main thread.
     */
    @JvmStatic
    fun folderSize(directory: File?): Long {
        if (directory == null) return 0L
        return directory.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /** The card's app folder: the second entry of the volumes, when there is one that is not null. */
    @JvmStatic
    fun card(volumes: Array<out File?>?): File? = volumes?.getOrNull(1)

    /** Whether a card is there now. A phone that fails to answer has none. */
    @JvmStatic
    fun hasCard(context: Context): Boolean = try {
        context.getExternalFilesDirs(null).getOrNull(1) != null
    } catch (_: Exception) {
        false
    }

    /** The choice in force: [EXTERNAL] only while it is the stored one and a card is there. */
    @JvmStatic
    fun effective(stored: Int, hasCard: Boolean): Int = if (stored != INTERNAL && hasCard) EXTERNAL else INTERNAL

    /**
     * The folder the cache goes in. Internal is the first external-files folder of the app, as it
     * has always been, or the app's own files folder when that one is missing or not writable (some
     * ROMs cannot write to it).
     */
    @JvmStatic
    fun directory(volumes: Array<out File?>?, filesDir: File, stored: Int): File {
        val card = card(volumes)
        if (effective(stored, card != null) == EXTERNAL) return card!!
        val internal = volumes?.getOrNull(0)
        return if (internal == null || !internal.canWrite()) filesDir else internal
    }
}
