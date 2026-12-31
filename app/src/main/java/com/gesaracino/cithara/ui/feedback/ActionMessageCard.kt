package com.gesaracino.cithara.ui.feedback

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import com.gesaracino.cithara.R
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors

/** A compact, accessible inline message with optional actions. Rebinds clear every stale action. */
class ActionMessageCard @JvmOverloads constructor(
    context: Context,
    attrs: android.util.AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {
    data class Action(val label: CharSequence, val onClick: Runnable)

    private val titleView = TextView(context).apply {
        id = R.id.action_message_title
        setTextAppearance(R.style.ActionMessageCardTitle)
    }
    private val messageView = TextView(context).apply {
        id = R.id.action_message_description
        setTextAppearance(R.style.ActionMessageCardMessage)
    }
    private val actionViews = listOf(
        MaterialButton(context).apply {
            id = R.id.action_message_primary
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnError))
            backgroundTintList = android.content.res.ColorStateList.valueOf(
                MaterialColors.getColor(this, com.google.android.material.R.attr.colorError)
            )
        },
        MaterialButton(context).apply { id = R.id.action_message_secondary },
        MaterialButton(context).apply { id = R.id.action_message_tertiary }
    )
    private val actionsContainer = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.END
    }

    init {
        orientation = VERTICAL
        setPadding(dp(12), dp(12), dp(12), dp(8))
        ViewCompat.setAccessibilityHeading(titleView, true)
        setBackgroundResource(R.drawable.bg_player_error_card)
        addView(titleView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(messageView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(2)
        })
        addView(actionsContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4)
        })
        actionViews.forEachIndexed { index, button ->
            if (index > 0) button.setTextColor(
                MaterialColors.getColor(button, com.google.android.material.R.attr.colorOnErrorContainer)
            )
            if (index > 0) {
                button.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
                button.strokeWidth = 0
            }
            button.minHeight = dp(48)
            button.isAllCaps = false
            button.setSingleLine(false)
            button.visibility = GONE
            actionsContainer.addView(button, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        visibility = GONE
    }

    @JvmOverloads
    fun bind(
        title: CharSequence,
        message: CharSequence? = null,
        primary: Action? = null,
        secondary: Action? = null,
        tertiary: Action? = null,
        // The actions are choices: none of them is stressed more than the others.
        equalActions: Boolean = false
    ) {
        stressPrimary(!equalActions)
        titleView.text = title
        messageView.text = message
        messageView.visibility = if (message.isNullOrEmpty()) GONE else VISIBLE
        listOf(primary, secondary, tertiary).forEachIndexed { index, action ->
            val button = actionViews[index]
            button.setOnClickListener(null)
            if (action == null) {
                button.visibility = GONE
            } else {
                button.text = action.label
                button.setOnClickListener { action.onClick.run() }
                button.visibility = VISIBLE
            }
        }
        visibility = VISIBLE
    }

    /** The primary action is filled in the error colour, or looks like the other two. */
    private fun stressPrimary(stressed: Boolean) {
        val primary = actionViews.first()
        primary.setTextColor(
            MaterialColors.getColor(
                primary,
                if (stressed) com.google.android.material.R.attr.colorOnError
                else com.google.android.material.R.attr.colorOnErrorContainer
            )
        )
        primary.backgroundTintList = android.content.res.ColorStateList.valueOf(
            if (stressed) MaterialColors.getColor(primary, com.google.android.material.R.attr.colorError)
            else android.graphics.Color.TRANSPARENT
        )
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
    ).toInt()
}
