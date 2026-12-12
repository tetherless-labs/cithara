package com.gesaracino.cithara.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.core.content.ContextCompat

/**
 * Reports whether the screen is on. [start] reports the current state at once, then every change
 * until [stop]. Both are idempotent. Main thread only.
 */
class ScreenWatcher(
    context: Context,
    private val onChange: (interactive: Boolean) -> Unit,
) {
    private val appContext: Context = context.applicationContext
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> onChange(true)
                Intent.ACTION_SCREEN_OFF -> onChange(false)
            }
        }
    }

    fun start() {
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        registered = true
        // Read after registering, so a change between the two cannot be missed.
        onChange(isInteractive())
    }

    fun stop() {
        if (!registered) return
        registered = false
        try {
            appContext.unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
            // Already gone.
        }
    }

    private fun isInteractive(): Boolean =
        appContext.getSystemService(PowerManager::class.java)?.isInteractive ?: true
}
