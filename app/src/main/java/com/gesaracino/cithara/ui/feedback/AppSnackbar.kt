package com.gesaracino.cithara.ui.feedback

import androidx.annotation.AttrRes
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The app's message bar in Compose, the twin of the Material snackbars of [ActionFeedback]: the
 * colors of `Widget.App.Snackbar` (the theme's surface, true black included, with the accent color
 * for the action) and the same durations. Compose's own bar has inverted colors and lasts 4 or 10 s.
 */
@Composable
fun AppSnackbar(data: SnackbarData) {
    val context = LocalContext.current
    val colors = remember(context) {
        fun attr(@AttrRes attr: Int, fallback: Color) =
            Color(MaterialColors.getColor(context, attr, fallback.toArgb()))
        Triple(
            attr(com.google.android.material.R.attr.colorSurfaceContainerHigh, Color(0xFFE9E7EF)),
            attr(com.google.android.material.R.attr.colorOnSurface, Color(0xFF1B1B21)),
            attr(com.google.android.material.R.attr.colorPrimary, Color(0xFF4A5B8C)),
        )
    }
    val (container, content, action) = colors
    Snackbar(
        snackbarData = data,
        containerColor = container,
        contentColor = content,
        actionColor = action,
        actionContentColor = action,
        dismissActionContentColor = content,
    )
}

/** How long a bar stays, as in [ActionFeedback]: 5 s with Undo, Material's long duration otherwise. Pure. */
fun barDurationMillis(isUndo: Boolean): Long =
    (if (isUndo) ActionFeedback.UNDO_DURATION_MS else ActionFeedback.BAR_DURATION_MS).toLong()

/**
 * The duration of a bar for this screen: [barDurationMillis], made longer when the accessibility
 * settings ask for more time to read or act (as a Material snackbar does).
 */
@Composable
fun rememberBarDuration(): (isUndo: Boolean, hasAction: Boolean) -> Long {
    val accessibility = LocalAccessibilityManager.current
    return remember(accessibility) {
        { isUndo, hasAction ->
            val base = barDurationMillis(isUndo)
            accessibility?.calculateRecommendedTimeoutMillis(
                base, containsIcons = false, containsText = true, containsControls = hasAction
            ) ?: base
        }
    }
}

/**
 * Shows [message] for [durationMillis], or until a new message takes its place or the action is
 * tapped: Compose has no duration in milliseconds, so the bar is indefinite and dismissed on time.
 */
suspend fun SnackbarHostState.showForMillis(message: String, actionLabel: String?, durationMillis: Long): SnackbarResult =
    coroutineScope {
        val timer = launch {
            delay(durationMillis)
            currentSnackbarData?.dismiss()
        }
        try {
            showSnackbar(message = message, actionLabel = actionLabel, duration = SnackbarDuration.Indefinite)
        } finally {
            timer.cancel()
        }
    }
