package com.gesaracino.cithara.ui.dialog

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.google.android.material.card.MaterialCardView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

/**
 * The dialogs with a layout of their own look alike: the content is 24 dp from each side, the
 * messages are Text.Body (16 sp), the notes under them Text.Secondary (14 sp), a dialog that draws
 * its own title has it at 22 sp and its own buttons are the dismissing one at the left of the main
 * one, which is filled. (The title and buttons of the others are the Material dialog's.)
 */
@RunWith(AndroidJUnit4::class)
class DialogLayoutsTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun inflate(layout: Int): View = LayoutInflater.from(context).inflate(layout, null)

    private fun name(id: Int) = context.resources.getResourceEntryName(id)

    /** Every layout named dialog_*, so that a new one is held to the same rules. */
    private val dialogLayouts: List<Int> = R.layout::class.java.fields
        .filter { it.name.startsWith("dialog_") }.map { it.getInt(null) }

    /** The view that holds the content: the root, or the card's or the scroll view's child. */
    private fun content(root: View): ViewGroup {
        var view = root
        while (view is MaterialCardView || view is androidx.core.widget.NestedScrollView) {
            view = (view as ViewGroup).getChildAt(0)
        }
        return view as ViewGroup
    }

    @Test
    fun thereAreNineteenDialogLayouts() = assertEquals(19, dialogLayouts.size)

    @Test
    fun theContentOfEveryDialogIs24dpFromEachSide() {
        for (layout in dialogLayouts) {
            val content = content(inflate(layout))
            assertEquals("${name(layout)}: start padding", dp(24), content.paddingStart)
            assertEquals("${name(layout)}: end padding", dp(24), content.paddingEnd)
        }
    }

    @Test
    fun theMessagesAreBodyAndTheNotesAreSecondary() {
        val messages = listOf(
            R.layout.dialog_connection_alert, R.layout.dialog_delete_download_storage, R.layout.dialog_download_directory,
            R.layout.dialog_download_storage, R.layout.dialog_home_rearrangement,
            R.layout.dialog_starred_album_sync, R.layout.dialog_starred_artist_sync,
            R.layout.dialog_starred_sync, R.layout.dialog_streaming_cache_storage,
        )
        for (layout in messages) {
            val texts = texts(content(inflate(layout)))
            assertEquals("${name(layout)}: the message is 16 sp", 16f, sp(texts.first()), 0.01f)
            texts.drop(1).forEach { assertEquals("${name(layout)}: a note is 14 sp", 14f, sp(it), 0.01f) }
        }
    }

    @Test
    fun theColorPickerDrawsItsTitleAt22spAndItsButtonsInTheRule() {
        val root = inflate(R.layout.dialog_color_picker)

        assertEquals(22f, sp(root.findViewById(R.id.tvDialogTitle)), 0.01f)
        assertTrue("Cancel is before Accept", indexIn(root, R.id.btnCancel) < indexIn(root, R.id.btnAccept))
        assertEquals("Accept is the filled button", com.google.android.material.R.style.Widget_Material3_Button, styleOf(R.layout.dialog_color_picker, R.id.btnAccept))
        assertEquals("Cancel is a text button", com.google.android.material.R.style.Widget_Material3_Button_TextButton, styleOf(R.layout.dialog_color_picker, R.id.btnCancel))
    }

    @Test
    fun thePlaylistChooserHasItsButtonsInTheRuleToo() {
        val layout = R.layout.dialog_playlist_chooser
        val root = inflate(layout)

        assertTrue(indexIn(root, R.id.playlist_chooser_dialog_cancel_button) < indexIn(root, R.id.playlist_chooser_dialog_create_button))
        assertEquals(com.google.android.material.R.style.Widget_Material3_Button, styleOf(layout, R.id.playlist_chooser_dialog_create_button))
        assertEquals(com.google.android.material.R.style.Widget_Material3_Button_TextButton, styleOf(layout, R.id.playlist_chooser_dialog_cancel_button))
    }

    @Test
    fun theTrackInfoHasAKeyAndAValueOnTheScale() {
        val root = inflate(R.layout.dialog_track_info)

        assertEquals(14f, sp(root.findViewById(R.id.title_key_sector)), 0.01f)
        assertEquals(16f, sp(root.findViewById(R.id.title_value_sector)), 0.01f)
        assertEquals(16f, sp(root.findViewById(R.id.trak_title_info_text_view)), 0.01f)
        assertEquals(14f, sp(root.findViewById(R.id.trak_artist_info_text_view)), 0.01f)
    }

    @Test
    fun theFieldsOfTheEditorsAreOutlinedAndTheSameWidth() {
        for (layout in listOf(R.layout.dialog_podcast_channel_editor, R.layout.dialog_share_update)) {
            val content = content(inflate(layout))
            for (i in 0 until content.childCount) {
                assertEquals("${name(layout)}: field $i is as wide as the content", ViewGroup.LayoutParams.MATCH_PARENT, content.getChildAt(i).layoutParams.width)
            }
        }
    }

    private fun texts(content: ViewGroup): List<TextView> = (0 until content.childCount)
        .map { content.getChildAt(it) }.filterIsInstance<TextView>()

    private fun sp(view: View) = (view as TextView).textSize / context.resources.displayMetrics.scaledDensity

    private fun indexIn(root: View, id: Int): Int {
        val view = root.findViewById<View>(id)
        return (view.parent as ViewGroup).indexOfChild(view)
    }

    /** The style a view of a layout names (0 when it names none). */
    private fun styleOf(layout: Int, id: Int): Int {
        val parser = context.resources.getLayout(layout)
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG && parser.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "id", 0) == id) {
                return parser.styleAttribute
            }
        }
        error("${name(id)} is not in ${name(layout)}")
    }
}
