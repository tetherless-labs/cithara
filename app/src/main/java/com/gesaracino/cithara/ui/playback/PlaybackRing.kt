package com.gesaracino.cithara.ui.playback

import android.view.View
import android.view.accessibility.AccessibilityEvent
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.gesaracino.cithara.util.MotionPreference

/**
 * The loading ring around a play button. It spins while animations are on; with "Remove
 * animations" it is a full, still ring.
 */
object PlaybackRing {
    @JvmStatic
    fun show(ring: CircularProgressIndicator, visible: Boolean) {
        if (!visible) {
            ring.visibility = View.GONE
            return
        }
        if (MotionPreference.animationsEnabled(ring.context)) {
            ring.isIndeterminate = true
        } else {
            ring.isIndeterminate = false
            ring.setProgressCompat(100, false)
        }
        ring.visibility = View.VISIBLE
    }
}

/**
 * Gives a play button another spoken name while the song loads ("Loading, tap to pause"). The
 * name is applied when the screen reader asks for it, so the player's own updates of the button's
 * description (the full player's controls set it on every state change) cannot undo it.
 */
class LoadingDescription(private val button: View) : AccessibilityDelegateCompat() {
    private var loadingText: String? = null

    init {
        ViewCompat.setAccessibilityDelegate(button, this)
    }

    /** [text] while loading, or null once the button speaks for itself again. */
    fun set(text: String?) {
        if (loadingText == text) return
        loadingText = text
        button.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }

    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
        super.onInitializeAccessibilityNodeInfo(host, info)
        loadingText?.let { info.contentDescription = it }
    }
}
