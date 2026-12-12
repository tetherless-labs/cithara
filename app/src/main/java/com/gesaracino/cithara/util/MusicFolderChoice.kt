package com.gesaracino.cithara.util

import com.gesaracino.cithara.subsonic.models.MusicFolder

/**
 * Keeps the stored music-library choice (per server) in step with the list of libraries the server
 * returns. Every place that receives the list calls [reconcile], so a library removed on the server
 * (or one the account lost access to) is dropped wherever the app happens to load the list first,
 * not only once the user opens Settings. Without it every request keeps sending the dead id and
 * Home and Library show nothing.
 */
object MusicFolderChoice {
    enum class Outcome {
        /** Nothing to do: no choice stored, no usable list, or the name already matched. */
        UNCHANGED,

        /** The stored library is not on the server any more: the choice went back to all libraries. */
        RESET,

        /** The stored library is in the list: its name was refreshed. */
        NAME_REFRESHED,
    }

    /**
     * Discarding a choice is permanent, so it takes positive evidence: a non-empty list that does not
     * contain the stored id. A missing or empty answer proves nothing (a server that offers no
     * libraries shows nothing either way) and changes nothing.
     *
     * On [Outcome.RESET] the id and the name are cleared and [onReset] runs, for the caller to tell
     * the view model (`MainViewModel.setActiveMusicFolderId(null)`) so Home and Library reload.
     */
    @JvmStatic
    fun reconcile(folders: List<MusicFolder>?, onReset: Runnable? = null): Outcome {
        val storedId = Preferences.getActiveMusicFolderId() ?: return Outcome.UNCHANGED
        val known = folders?.filter { it.id != null } ?: return Outcome.UNCHANGED

        val match = known.firstOrNull { it.id == storedId }
        if (match == null) {
            if (known.isEmpty()) return Outcome.UNCHANGED
            Preferences.setActiveMusicFolderId(null)
            Preferences.setActiveMusicFolderName(null)
            onReset?.run()
            return Outcome.RESET
        }

        // Keep the name current (a folder chosen before the name was kept, or renamed).
        val name = match.name ?: return Outcome.UNCHANGED
        if (name == Preferences.getActiveMusicFolderName()) return Outcome.UNCHANGED
        Preferences.setActiveMusicFolderName(name)
        return Outcome.NAME_REFRESHED
    }
}
