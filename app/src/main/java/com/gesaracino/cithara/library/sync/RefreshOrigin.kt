package com.gesaracino.cithara.library.sync

/**
 * Who asked for a refresh, and with it what holds it back (ADR-006 006-2, ADR-005 005-1). The caller says it: a
 * forced pass is not by itself one the user asked for.
 */
enum class RefreshOrigin {
    /** The user asked (a pull). Held back only when the device has no network. */
    USER,

    /** The app on its own, forced or not. It waits while the app is offline (`OfflineMode.current()`). */
    AUTOMATIC,
    ;

    /** Whether a refresh of this origin is not sent now. */
    fun isHeldBack(hasNoNetwork: () -> Boolean, isOffline: () -> Boolean): Boolean =
        if (this == USER) hasNoNetwork() else isOffline()
}
