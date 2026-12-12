package com.gesaracino.cithara.ui.purchase

import com.gesaracino.cithara.util.AccessState

/** The one line of the About page's status row. Exactly one applies at a time. */
internal enum class PlayStatusLine { UNLOCKED, TRIAL, LOCKED, PENDING }

/** The page agrees with the lock because it reads the same [AccessState] the lock does. */
internal fun statusLine(state: AccessState, purchasePending: Boolean): PlayStatusLine = when {
    state == AccessState.Unlocked -> PlayStatusLine.UNLOCKED
    purchasePending -> PlayStatusLine.PENDING
    state == AccessState.Locked -> PlayStatusLine.LOCKED
    else -> PlayStatusLine.TRIAL
}
