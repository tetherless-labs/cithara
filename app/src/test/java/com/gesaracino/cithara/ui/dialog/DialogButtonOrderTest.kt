package com.gesaracino.cithara.ui.dialog

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** In a dialog with its own buttons the dismissing one (Cancel) is on the left of the confirming one. */
@RunWith(AndroidJUnit4::class)
class DialogButtonOrderTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun inflate(layout: Int): View = LayoutInflater.from(context).inflate(layout, null)

    private fun indexInParent(root: View, id: Int): Int {
        val view = root.findViewById<View>(id)
        assertNotNull("${context.resources.getResourceEntryName(id)} exists", view)
        return (view.parent as ViewGroup).indexOfChild(view)
    }

    @Test
    fun playlistChooserHasCancelBeforeCreate() {
        val root = inflate(R.layout.dialog_playlist_chooser)
        assertTrue(
            "Cancel is before Create",
            indexInParent(root, R.id.playlist_chooser_dialog_cancel_button) < indexInParent(root, R.id.playlist_chooser_dialog_create_button)
        )
    }

    @Test
    fun colorPickerHasCancelBeforeAccept() {
        val root = inflate(R.layout.dialog_color_picker)
        assertTrue(
            "Cancel is before Accept",
            indexInParent(root, R.id.btnCancel) < indexInParent(root, R.id.btnAccept)
        )
    }
}
