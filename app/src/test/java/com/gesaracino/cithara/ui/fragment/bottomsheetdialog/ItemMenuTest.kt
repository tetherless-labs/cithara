package com.gesaracino.cithara.ui.fragment.bottomsheetdialog

import androidx.fragment.app.FragmentActivity
import android.content.ClipboardManager
import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.util.AssetLinkUtil
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric

/** What the item menus do the same way: fill the header, join a subtitle, copy a link. */
@RunWith(AndroidJUnit4::class)
class ItemMenuTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    @Test
    fun subtitleJoinsWhatIsThereWithAMiddleDot() {
        assertEquals("Artist · Album", ItemMenu.join("Artist", "Album"))
        assertEquals("Artist", ItemMenu.join("Artist", null))
        assertEquals("Album", ItemMenu.join("", "Album"))
        assertEquals("Artist · 1999", ItemMenu.join(" Artist ", "1999"))
        assertEquals("", ItemMenu.join(null, null))
    }

    @Test
    fun headerShowsTheTitleTheSubtitleAndTheHeartOnlyWhereItemCanBeLiked() {
        val header = LayoutInflater.from(context).inflate(R.layout.view_item_menu_header, null)

        ItemMenu.bindHeader(header, "Title", "Artist · Album", true)
        assertEquals("Title", header.findViewById<TextView>(R.id.item_menu_title).text.toString())
        assertEquals("Artist · Album", header.findViewById<TextView>(R.id.item_menu_subtitle).text.toString())
        assertEquals(View.VISIBLE, header.findViewById<View>(R.id.item_menu_subtitle).visibility)
        assertEquals(View.VISIBLE, header.findViewById<View>(R.id.button_favorite).visibility)

        ItemMenu.bindHeader(header, "Title", "", false)
        assertEquals(View.GONE, header.findViewById<View>(R.id.item_menu_subtitle).visibility)
        assertEquals(View.GONE, header.findViewById<View>(R.id.button_favorite).visibility)
    }

    @Test
    fun copyLinkPutsTheAssetLinkOnTheClipboardAndClosesTheSheet() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val sheet = mock<BottomSheetDialogFragment>()
        whenever(sheet.activity).thenReturn(activity)
        val row = View(activity)

        ItemMenu.bindCopyLink(sheet, row, AssetLinkUtil.TYPE_SONG, "abc123")
        row.performClick()

        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals("cithara://asset/song/abc123", clipboard.primaryClip!!.getItemAt(0).text.toString())
        verify(sheet).dismiss()
    }

    @Test
    fun copyLinkGoesAwayWithoutAnId() {
        val sheet = mock<BottomSheetDialogFragment>()
        val row = View(context)

        ItemMenu.bindCopyLink(sheet, row, AssetLinkUtil.TYPE_PLAYLIST, null)

        assertEquals(View.GONE, row.visibility)
    }
}
