package com.gesaracino.cithara.model

import com.gesaracino.cithara.util.Constants
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/**
 * Reads the Home layout the user saved (the rearrange dialog's list, in the preferences).
 *
 * A saved layout can name a section the app no longer has. The Radio stations section was removed
 * (AOS-12), and every layout saved before then still holds its entry, as would a copy of the
 * preferences restored by the system's own backup. Such an entry is dropped when the layout is read,
 * so the rearrange dialog does not list it and Home never looks for it. The layout is not rewritten:
 * the next save from the dialog writes it without the entry.
 */
object HomeSectorLayout {
    /** Sections that existed once: their saved entries are ignored. */
    private val RETIRED = setOf(Constants.HOME_SECTOR_RADIO_STATION)

    private val LIST_TYPE = object : TypeToken<List<HomeSector>>() {}.type

    /**
     * The saved layout without its retired sections, or null when none is saved (never customised,
     * or reset) or the saved text cannot be read.
     */
    @JvmStatic
    fun parse(saved: String?): List<HomeSector>? {
        if (saved == null || saved == "null") return null
        val sectors = runCatching { Gson().fromJson<List<HomeSector?>?>(saved, LIST_TYPE) }.getOrNull() ?: return null
        // Gson skips the constructors, so an entry may lack its id: it names no section.
        return sectors.filterNotNull().filter { entry ->
            val id: String? = entry.id
            id != null && id !in RETIRED
        }
    }
}
