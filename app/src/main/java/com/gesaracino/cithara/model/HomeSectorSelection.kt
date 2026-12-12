package com.gesaracino.cithara.model

/**
 * Which Home sections the user has switched on in the rearrange dialog.
 *
 * A section the user turned off keeps its entry in the saved list with `isVisible = false`, so the
 * entry being there is not enough: the flag decides. Without a saved list nothing was customised
 * and every section is on.
 */
object HomeSectorSelection {
    /** True when the section [id] is on: no saved list, or an entry for it that is visible. */
    @JvmStatic
    fun isEnabled(sectors: List<HomeSector>?, id: String): Boolean =
        sectors == null || sectors.any { it.id == id && it.isVisible }
}
