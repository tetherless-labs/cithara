package com.gesaracino.cithara.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * APP-ARCH-001 for the podcast view models that act on the server (ARCH-007): they call
 * `PodcastRepository` and never touch Retrofit or the wire response types. Checked in the sources.
 */
class PodcastViewModelBoundaryTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    private val viewModels = listOf(
        "PodcastViewModel",
        "PodcastChannelCatalogueViewModel",
        "PodcastChannelPageViewModel",
        "PodcastChannelEditorViewModel",
        "PodcastEpisodeBottomSheetViewModel",
        "PodcastChannelBottomSheetViewModel",
    )

    private fun source(name: String) =
        File(root, "src/main/java/com/gesaracino/cithara/viewmodel/$name.java").readText()

    /** The text without comments, so a word in a comment does not count as a use. */
    private fun code(text: String) = text.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("//.*"), "")

    @Test
    fun noneOfTheFourImportsRetrofitOrAWireResponse() {
        val wire = Regex("""import\s+(static\s+)?(retrofit2\.|com\.gesaracino\.cithara\.subsonic\.base\.ApiResponse\b|com\.gesaracino\.cithara\.subsonic\.models\.SubsonicResponse\b)""")
        for (name in viewModels) {
            val imports = wire.findAll(source(name)).map { it.value }.toList()
            assertTrue("$name imports $imports", imports.isEmpty())
        }
    }

    @Test
    fun noneOfTheFourNamesAWireTypeOrEnqueuesACall() {
        for (name in viewModels) {
            val text = code(source(name))
            for (word in listOf("ApiResponse", "SubsonicResponse", "Callback<", "Call<", ".enqueue(", "getSubsonicClientInstance")) {
                assertTrue("$name uses $word", !text.contains(word))
            }
        }
    }

    @Test
    fun theyReachTheServerThroughThePodcastRepository() {
        for (name in viewModels) {
            assertTrue("$name has no PodcastRepository", source(name).contains("import com.gesaracino.cithara.repository.PodcastRepository;"))
        }
    }

    @Test
    fun theRepositoryKeepsTheRetrofitCode() {
        val repository = File(root, "src/main/java/com/gesaracino/cithara/repository/PodcastRepository.java").readText()
        assertEquals(4, listOf("createPodcastChannel", "deletePodcastChannel", "deletePodcastEpisode", "downloadPodcastEpisode")
            .count { Regex("""public void $it\([^)]*ResultListener""").containsMatchIn(repository) })
    }
}
