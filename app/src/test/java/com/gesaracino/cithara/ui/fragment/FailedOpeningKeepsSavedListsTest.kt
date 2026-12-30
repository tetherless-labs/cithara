package com.gesaracino.cithara.ui.fragment

import android.os.Bundle
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.viewpager2.widget.ViewPager2
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.models.MusicFolder
import com.gesaracino.cithara.subsonic.models.PodcastChannel
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.util.Constants
import mockwebserver3.MockResponse
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric

/**
 * BS-000-103: an automatic read that fails, over a list that the app keeps in the HTTP cache alone: the screen asks the
 * server, at a new opening or when the user comes back to it with the content on it, and a later opening without a
 * network must still show what was saved.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class FailedOpeningKeepsSavedListsTest : RealScreenTest() {
    @get:Rule
    val specification = SpecificationRule()

    private class Page(val name: String, val fragment: String, val shows: List<String>, val go: () -> Unit)

    private fun pages() = listOf(
        Page("Podcast tab", "HomeTabPodcastFragment", listOf("Show", "Episode")) {
            activity.navController.navigate(R.id.homeFragment)
            quiet()
            fragment("HomeFragment").requireView().findViewById<ViewPager2>(R.id.homeViewPager).setCurrentItem(1, false)
        },
        Page("Folder index", "IndexFragment", listOf("Artist")) {
            activity.navController.navigate(R.id.indexFragment, Bundle().apply {
                putParcelable(Constants.MUSIC_FOLDER_OBJECT, MusicFolder("1", "Music"))
            })
        },
        Page("Folder", "DirectoryFragment", listOf("Song")) {
            activity.navController.navigate(R.id.directoryFragment, Bundle().apply {
                putString(Constants.MUSIC_DIRECTORY_ID, "d1")
            })
        },
    )

    private fun fragment(name: String) = all(activity.supportFragmentManager).single { it.javaClass.simpleName == name }

    private fun texts(fragment: String) = views(fragment(fragment).requireView()).filterIsInstance<TextView>()
        .filter { it.isShown }.map { it.text.toString() }

    /** Whether the page shows the saved content, waited for as long as the harness waits for anything. */
    private fun shows(page: Page): Boolean {
        page.go()
        quiet()
        return runCatching {
            server.await("the content of ${page.name}") { after(100); page.shows.all { SAVED + it in texts(page.fragment) } }
        }.isSuccess
    }

    private fun openAnew() {
        controller?.pause()?.stop()?.destroy()
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        quiet()
    }

    // Each of the three pages loses what it had saved, after either failure.
    @Test
    @KnownDeviation("BS-000-103",
        "saved content deleted by a failed opening .*but was:<\\{" +
            "an error answer=\\[Podcast tab, Folder index, Folder\\], " +
            "an unreadable answer=\\[Podcast tab, Folder index, Folder\\]\\}>")
    fun aNewOpeningThatFailsDeletesNothingThatWasSaved() {
        servicesOf(App.getSubsonicClientInstance(false)).forEach { (api, field) -> answerOnTheMainThread(api, field) }
        server.mark = SAVED
        val failures = listOf(
            "an error answer" to """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"x"}}}""",
            "an unreadable answer" to "[1]",
        )
        val deleted = linkedMapOf<String, List<String>>()
        for ((case, body) in failures) {
            server.otherwise = { null }
            openAnew()
            pages().forEach { assertTrue("$case, ${it.name}: saved while the server answered", shows(it)) }

            server.otherwise = {
                if (it == "ping") null else
                    MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()
            }
            server.forget()
            openAnew()
            pages().forEach {
                it.go()
                quiet()
            }
            val asked = server.requests()
            assertTrue("$case: every list was asked for: $asked", asked.containsAll(LISTS))

            deviceNetwork(false)
            quiet()
            server.forget()
            openAnew()
            deleted[case] = pages().filterNot { shows(it) }.map { it.name }
            assertEquals("$case: nothing is read", emptyList<String>(), server.requests().filter { it != "ping" })
            deviceNetwork(true)
            quiet()
        }

        assertEquals(
            "saved content deleted by a failed opening",
            failures.associate { it.first to emptyList<String>() },
            deleted,
        )
    }

    /** The pages of [pages] but the Podcast tab, which has its own place, with the two other podcast pages. */
    private fun pagesKeptOver() = pages() + listOf(
        Page("Podcast catalogue", "PodcastChannelCatalogueFragment", listOf("Show")) {
            activity.navController.navigate(R.id.podcastChannelCatalogueFragment)
        },
        Page("Channel", "PodcastChannelPageFragment", listOf("Episode")) {
            activity.navController.navigate(R.id.podcastChannelPageFragment, Bundle().apply {
                putParcelable(Constants.PODCAST_CHANNEL_OBJECT, PodcastChannel(id = "ch1", title = "Show"))
            })
        },
    )

    /** To another screen and back, as with the back button: the page is shown again with what it had. */
    private fun leaveAndReturn() {
        activity.navController.navigate(R.id.libraryFragment)
        quiet()
        server.forget()
        activity.navController.navigateUp()
        quiet()
    }

    /** The reads of the lists that the server got, each with whether it may be kept: a pull or Retry sends none such. */
    private fun plainReads() = server.cacheable().map { it.substringBefore('(') }.filter { it in LISTS }.distinct()

    private fun showsNow(page: Page) = runCatching {
        server.await("the content of ${page.name}") { after(100); page.shows.all { SAVED + it in texts(page.fragment) } }
    }.isSuccess

    // Coming back to three of the pages sends a plain read over the content, and so does the network's return after it
    // failed. The content stays on the page; what was saved is gone.
    @Test
    @KnownDeviation(
        "BS-000-103",
        "saved content deleted by a failed read over visible content .*but was:<\\{" +
            "an error answer=\\[Folder index, Folder, Podcast catalogue\\], " +
            "an unreadable answer=\\[Folder index, Folder, Podcast catalogue\\]\\}>",
    )
    fun aFailedReadOverVisibleContentDeletesNothingThatWasSaved() {
        servicesOf(App.getSubsonicClientInstance(false)).forEach { (api, field) -> answerOnTheMainThread(api, field) }
        server.mark = SAVED
        val failures = listOf(
            "an error answer" to """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"x"}}}""",
            "an unreadable answer" to "[1]",
        )
        val deleted = linkedMapOf<String, List<String>>()
        for ((case, body) in failures) {
            val lost = mutableListOf<String>()
            for (page in pagesKeptOver()) {
                server.otherwise = { null }
                deviceNetwork(true)
                quiet()
                openAnew()
                assertTrue("$case, ${page.name}: saved while the server answered", shows(page))
                server.otherwise = {
                    if (it == "ping") null else
                        MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()
                }

                leaveAndReturn()
                val read = READ_ON_RETURN[page.name]
                assertEquals("$case, ${page.name}: plain reads on the return", listOfNotNull(read), plainReads())
                assertTrue("$case, ${page.name}: the content stays after the return", showsNow(page))

                server.forget()
                deviceNetwork(false)
                quiet()
                deviceNetwork(true)
                quiet()
                assertEquals("$case, ${page.name}: plain reads on the network's return", listOfNotNull(read), plainReads())
                assertTrue("$case, ${page.name}: the content stays after the network's return", showsNow(page))

                deviceNetwork(false)
                quiet()
                openAnew()
                if (!shows(page)) lost += page.name
            }
            deleted[case] = lost.filter { it in READ_ON_RETURN }
            assertEquals("$case: the pages that read nothing keep their content", emptyList<String>(), lost - READ_ON_RETURN.keys)
        }

        assertEquals(
            "saved content deleted by a failed read over visible content",
            failures.associate { it.first to emptyList<String>() },
            deleted,
        )
    }

    private companion object {
        const val SAVED = "Saved "
        val LISTS = listOf("getPodcasts", "getIndexes", "getMusicDirectory")

        /** What a page reads again when the user comes back to it; the Podcast tab and a channel's page read nothing. */
        val READ_ON_RETURN = mapOf(
            "Folder index" to "getIndexes",
            "Folder" to "getMusicDirectory",
            "Podcast catalogue" to "getPodcasts",
        )
    }
}
