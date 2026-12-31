package com.gesaracino.cithara.ui.fragment

import android.content.Context
import android.icu.text.BreakIterator
import android.view.LayoutInflater
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.doOnPreDraw
import androidx.core.widget.TextViewCompat
import com.gesaracino.cithara.R
import com.gesaracino.cithara.databinding.DialogPlaylistPublishBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** "Make this playlist public?", asked before waiting edits make a playlist public that was not shown as public. */
object PlaylistPublishConfirmation {
    /**
     * A Material dialog with a content of its own: the title and the buttons of a Material dialog end in "..." when
     * they are long, and here every word counts. Cancel, Back and a tap outside close it and do nothing else.
     */
    @JvmStatic
    fun show(context: Context, playlistName: CharSequence, onConfirmed: Runnable): AlertDialog {
        val builder = MaterialAlertDialogBuilder(context)
        val content = DialogPlaylistPublishBinding.inflate(LayoutInflater.from(builder.context))
        content.playlistPublishMessage.text = context.getString(R.string.playlist_visibility_confirm_message, playlistName)
        ViewCompat.setAccessibilityHeading(content.playlistPublishTitle, true)
        val dialog = builder.setView(content.root).show()
        // The window's title, which is read out when the dialog opens. The dialog shows none of its own.
        dialog.setTitle(R.string.playlist_visibility_confirm_title)
        content.playlistPublishTitle.doOnPreDraw { content.playlistPublishTitle.fitItsLongestWord() }
        content.playlistPublishApplyButton.setOnClickListener {
            dialog.dismiss()
            onConfirmed.run()
        }
        content.playlistPublishCancelButton.setOnClickListener { dialog.dismiss() }
        return dialog
    }

    /** A word wider than the dialog would be broken in the middle: the title then takes the app's next smaller text style. */
    private fun TextView.fitItsLongestWord() {
        val words = BreakIterator.getLineInstance(resources.configuration.locales[0])
        words.setText(text.toString())
        var longest = 0f
        var start = words.first()
        var end = words.next()
        while (end != BreakIterator.DONE) {
            longest = maxOf(longest, paint.measureText(text.substring(start, end).trim()))
            start = end
            end = words.next()
        }
        val room = width - compoundPaddingLeft - compoundPaddingRight
        if (room > 0 && longest > room) TextViewCompat.setTextAppearance(this, R.style.Text_Body)
    }
}
