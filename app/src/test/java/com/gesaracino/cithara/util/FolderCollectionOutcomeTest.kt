package com.gesaracino.cithara.util

import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Directory
import org.junit.Assert.assertEquals
import org.junit.Test

/** OUX-2.05: "Play folder" collects what it can and counts the directories it could not read. */
class FolderCollectionOutcomeTest {
    private fun dir(id: String) = Child(id).apply { isDir = true }
    private fun song(id: String, video: Boolean = false) = Child(id).apply { isVideo = video }

    /** A tree by id; an id that is not in the map fails. */
    private fun collect(tree: Map<String, List<Child>>): Pair<List<String>, Int> {
        var result: Pair<List<String>, Int>? = null
        var completions = 0
        FolderCollection.collect(
            "root",
            { id, onResult -> onResult.accept(tree[id]?.let { Directory(children = it, id = id) }) },
        ) { songs, failed ->
            completions++
            result = songs.map { it.id } to failed
        }
        assertEquals("completes once", 1, completions)
        return result!!
    }

    @Test
    fun allDirectoriesReadGivesEverySongAndNoFailure() {
        val (songs, failed) = collect(
            mapOf(
                "root" to listOf(song("a"), dir("sub"), song("v", video = true)),
                "sub" to listOf(song("b")),
            ),
        )
        assertEquals(listOf("a", "b"), songs.sorted())
        assertEquals(0, failed)
    }

    @Test
    fun oneFailingSubDirectoryCompletesWithTheCollectedSongsAndOneFailure() {
        val (songs, failed) = collect(
            mapOf(
                "root" to listOf(song("a"), dir("bad"), dir("good")),
                "good" to listOf(song("c")),
            ),
        )
        assertEquals(listOf("a", "c"), songs.sorted())
        assertEquals(1, failed)
    }

    @Test
    fun aFailingRootCompletesWithNothingAndOneFailure() {
        val (songs, failed) = collect(emptyMap())
        assertEquals(emptyList<String>(), songs)
        assertEquals(1, failed)
    }

    @Test
    fun answersThatArriveLaterStillCompleteOnce() {
        val waiting = ArrayDeque<Pair<String, java.util.function.Consumer<Directory?>>>()
        var done: Pair<Int, Int>? = null
        FolderCollection.collect("root", { id, onResult -> waiting.addLast(id to onResult) }) { songs, failed ->
            assertEquals(null, done)
            done = songs.size to failed
        }
        waiting.removeFirst().second.accept(Directory(children = listOf(dir("x"), dir("y"), song("s"))))
        assertEquals(null, done)
        waiting.removeFirst().second.accept(null)
        assertEquals(null, done)
        waiting.removeFirst().second.accept(Directory(children = listOf(song("t"))))
        assertEquals(2 to 1, done)
    }
}
