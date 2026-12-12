package com.gesaracino.cithara.ui.section

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Every place where the user picks one way to sort, group or filter a list shows which one is in
 * force when it opens. For the pop-up menus that means: the menu file keeps the choices in a
 * group that allows one checked item, the screen opens it through [ChoiceMenu.show] (which ticks
 * the active item first) and never with a bare `popup.show()`, and the Downloads button does not
 * carry the filter icon for what is a grouping. A new sort, filter or group menu has to follow the
 * same pattern or this fails.
 */
class ChoiceMenuAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val res = File(root, "src/main/res")

    private fun choiceMenus(): List<File> =
        File(res, "menu").listFiles { f ->
            f.extension == "xml" && (f.name.startsWith("sort_") || f.name.startsWith("filter_") || f.name == "download_popup_menu.xml")
        }!!.sortedBy { it.name }

    private fun sources(): List<File> =
        File(root, "src/main/java").walkTopDown().filter { it.isFile && (it.extension == "java" || it.extension == "kt") }.toList()

    private fun parse(file: File): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement

    private fun Element.children(tag: String): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>().filter { it.tagName == tag }

    private fun Element.singleChoice() = getAttribute("android:checkableBehavior") == "single"

    @Test
    fun theAuditFindsTheMenusOfTheAppsSortFilterAndGroupChoices() {
        val names = choiceMenus().map { it.name }

        assertTrue(names.containsAll(listOf(
            "download_popup_menu.xml",
            "filter_podcast_episode_popup_menu.xml",
            "filter_top_songs_popup_menu.xml",
            "sort_album_popup_menu.xml",
            "sort_artist_popup_menu.xml",
            "sort_genre_popup_menu.xml",
            "sort_horizontal_album_popup_menu.xml",
            "sort_horizontal_artist_popup_menu.xml",
            "sort_playlist_popup_menu.xml",
            "sort_song_popup_menu.xml",
        )))
    }

    @Test
    fun everyChoiceMenuKeepsItsChoicesInAGroupThatAllowsOneCheckedItem() {
        choiceMenus().forEach { file ->
            val menu = parse(file)
            val strays = menu.children("item").map { it.getAttribute("android:id") }
            val groups = menu.children("group")

            assertTrue("${file.name}: its items are not in a group: $strays", strays.isEmpty())
            assertTrue("${file.name} has no single-choice group", groups.any { it.singleChoice() })
            groups.filter { it.singleChoice() }.forEach { group ->
                assertTrue("${file.name}: a single-choice group with no items", group.children("item").isNotEmpty())
            }
        }
    }

    @Test
    fun anActionInAChoiceMenuIsNotCheckableAndSitsAfterTheChoices() {
        choiceMenus().forEach { file ->
            val groups = parse(file).children("group")
            val firstOther = groups.indexOfFirst { !it.singleChoice() }

            if (firstOther >= 0) {
                assertTrue(
                    "${file.name}: an action group comes before a choice group",
                    groups.drop(firstOther).none { it.singleChoice() }
                )
                groups.drop(firstOther).forEach { group ->
                    val checkable = group.getAttribute("android:checkableBehavior")
                    assertTrue("${file.name}: an action is checkable", checkable.isEmpty() || checkable == "none")
                    group.children("item").forEach {
                        assertFalse("${file.name}: ${it.getAttribute("android:id")} is checkable", it.hasAttribute("android:checkable"))
                    }
                }
            }
        }
    }

    @Test
    fun eachChoiceMenuIsOpenedThroughChoiceMenuShowAndNeverWithABarePopupShow() {
        choiceMenus().forEach { file ->
            val resource = "R.menu.${file.nameWithoutExtension}"
            val users = sources().filter { resource in it.readText() }

            assertTrue("$resource is not used by any screen", users.isNotEmpty())
            users.forEach { source ->
                val text = source.readText()
                assertTrue("${source.name} opens $resource without ChoiceMenu.show", "ChoiceMenu.show(" in text)
                assertFalse("${source.name} opens a pop-up with popup.show() and no tick", Regex("""\bpopup\.show\(\)""").containsMatchIn(text))
            }
        }
    }

    @Test
    fun theDownloadsButtonShowsAGroupingIconNotTheFilterOne() {
        val layout = File(res, "layout/fragment_download.xml").readText()
        val button = Regex("""<ImageButton[^>]*downloaded_group_by_image_view[^>]*>""").find(layout)?.value

        assertTrue("the group by button is not in fragment_download.xml", button != null)
        assertTrue(button!!.contains("@drawable/ic_group_by"))
        assertFalse(button.contains("ic_filter_list"))
        assertTrue(File(res, "drawable/ic_group_by.xml").isFile)
        assertEquals(1, Regex("downloaded_group_by_image_view").findAll(layout).count())
    }
}
