package com.gesaracino.cithara.util

import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Directory
import java.util.function.BiConsumer
import java.util.function.Consumer

/**
 * Collects the songs of a folder and of every folder under it ("Play folder"). A sub-folder that
 * cannot be read does not stop the others: the collection ends with the songs it got and the count
 * of folders it could not read, so the caller can say so. Main thread only (answers arrive there).
 */
object FolderCollection {
    /** Reads one directory: calls `onResult` once, with the directory or null when the call failed. */
    fun interface Fetch {
        fun fetch(id: String, onResult: Consumer<Directory?>)
    }

    /**
     * @param onComplete called once, when every request has ended, with the songs (videos left
     *   out) and the number of directories that could not be read
     */
    @JvmStatic
    fun collect(rootId: String, fetch: Fetch, onComplete: BiConsumer<List<Child>, Int>) {
        val songs = ArrayList<Child>()
        var pending = 0
        var failed = 0

        fun visit(id: String) {
            pending++
            fetch.fetch(id) { directory ->
                if (directory == null) {
                    failed++
                } else {
                    for (child in directory.children.orEmpty()) {
                        if (child.isDir) visit(child.id) else if (!child.isVideo) songs.add(child)
                    }
                }
                pending--
                if (pending == 0) onComplete.accept(songs, failed)
            }
        }

        visit(rootId)
    }
}
