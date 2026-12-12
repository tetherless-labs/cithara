package com.gesaracino.cithara.ui.dialog

import android.app.Dialog
import android.os.Bundle
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.purchase.PlayPurchaseLauncher
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * "Unlock Cithara": shown when the Play trial has ended and the person tries to play or download.
 * A fragment, so it survives a rotation and the fragment manager owns its window.
 */
class UnlockPromptDialog : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.unlock_prompt_title)
            .setMessage(R.string.unlock_prompt_message)
            .setPositiveButton(R.string.unlock_prompt_unlock) { _, _ ->
                activity?.let { PlayPurchaseLauncher.create()?.launch(it) }
            }
            .setNegativeButton(R.string.unlock_prompt_not_now, null)
            .create()

    companion object {
        const val TAG = "UnlockPromptDialog"

        @JvmStatic
        fun show(activity: FragmentActivity) {
            if (activity.isFinishing || activity.isDestroyed) return
            val manager = activity.supportFragmentManager
            // At most one at a time, however many taps or errors arrive; the tag finds the one that
            // is open, also after a rotation. A saved state cannot take a new fragment.
            if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
            UnlockPromptDialog().showNow(manager, TAG)
        }
    }
}
