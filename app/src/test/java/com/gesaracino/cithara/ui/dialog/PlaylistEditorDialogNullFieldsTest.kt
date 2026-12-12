package com.gesaracino.cithara.ui.dialog

import android.content.ClipboardManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.models.Share
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * LIB-003 (F-17, SUB-SHARE-001): when sharing a playlist fails, the share the dialog is given is
 * null (or has no link): nothing is copied and nothing is thrown.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistEditorDialogNullFieldsTest {
    private val clipboard =
        ApplicationProvider.getApplicationContext<Context>().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    @Test
    fun aFailedShareCopiesNothingAndDoesNotThrow() {
        clipboard.clearPrimaryClip()

        PlaylistEditorDialog.copyShareUrl(clipboard, "Cithara", null)

        assertFalse(clipboard.hasPrimaryClip())
    }

    @Test
    fun aShareWithoutLinkCopiesNothing() {
        clipboard.clearPrimaryClip()

        PlaylistEditorDialog.copyShareUrl(clipboard, "Cithara", Share(id = "s1"))

        assertFalse(clipboard.hasPrimaryClip())
    }

    @Test
    fun aShareWithALinkCopiesIt() {
        PlaylistEditorDialog.copyShareUrl(clipboard, "Cithara", Share(url = "https://example.test/share/abc"))

        assertEquals("https://example.test/share/abc", clipboard.primaryClip!!.getItemAt(0).text.toString())
    }
}
