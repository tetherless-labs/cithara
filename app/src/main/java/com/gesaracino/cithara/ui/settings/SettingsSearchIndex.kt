package com.gesaracino.cithara.ui.settings

import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import com.gesaracino.cithara.util.UIUtil

/**
 * One node of the Settings tree, reduced to what the search needs so the search can run, and be
 * tested, without Android. Pages and sections have children; a setting has none.
 */
data class SettingsNode(
    val title: String? = null,
    val summary: String? = null,
    val key: String? = null,
    val children: List<SettingsNode> = emptyList(),
    val isPage: Boolean = false,
    val isSection: Boolean = false,
) {
    companion object {
        const val PAGE_KEY_PREFIX = "page_"

        /** Reads the preference tree below [group]: every nested `page_*` screen is a page, every category a section. */
        @JvmStatic
        fun from(group: PreferenceGroup): SettingsNode = SettingsNode(
            title = group.title?.toString(),
            summary = safeSummary(group),
            key = group.key,
            children = (0 until group.preferenceCount).map { index ->
                val child = group.getPreference(index)
                if (child is PreferenceGroup) from(child) else leaf(child)
            },
            isPage = group is PreferenceScreen && group.key?.startsWith(PAGE_KEY_PREFIX) == true,
            isSection = group is PreferenceCategory,
        )

        private fun leaf(preference: Preference) = SettingsNode(
            title = preference.title?.toString(),
            summary = safeSummary(preference),
            key = preference.key,
        )

        /**
         * The summary of [preference], or null when reading it throws (a list holding a value it
         * does not offer): that row is then searched by its title only, and the search still opens.
         */
        private fun safeSummary(preference: Preference): String? =
            runCatching { preference.summary?.toString() }.getOrNull()
    }
}

/**
 * Every setting on every page, searchable by title or summary. The text is compared the way the
 * rest of the app searches, without case or accents ([UIUtil.normalizeForSearch]).
 */
class SettingsSearchIndex(
    root: SettingsNode,
    /** Says, for a row key, whether the page hides that row right now and why; the default keeps every row as visible. */
    private val hiddenRule: (String) -> HiddenRule? = { null },
    // Last, so a trailing lambda is still the normalizer.
    private val normalize: (String) -> String = { UIUtil.normalizeForSearch(it) },
) {
    /**
     * A setting a search can find, with where it lives. [key] is null for a row that has none.
     * [hiddenReason] is set when the page does not show the row at the moment (a string saying
     * when it does); a tap then goes to [scrollKey], the row that controls it, not to [key].
     */
    data class Entry(
        val key: String?,
        val title: String,
        val summary: String?,
        val pageKey: String,
        val pageTitle: String,
        val sectionTitle: String?,
        val hiddenReason: Int? = null,
        val controllingKey: String? = null,
    ) {
        /** The row to scroll to on the page: the setting itself, or its controlling row while it is hidden. */
        val scrollKey: String? get() = if (hiddenReason != null) controllingKey else key

        /** "Page › Section", or just the page for a setting that is in no section. */
        val breadcrumb: String
            get() = if (sectionTitle.isNullOrBlank()) pageTitle else "$pageTitle › $sectionTitle"
    }

    private class Indexed(val entry: Entry, val title: String, val summary: String)

    private val indexed: List<Indexed> = buildList { collectPages(root, this) }

    val entries: List<Entry> get() = indexed.map { it.entry }

    /** The settings whose title or summary contain [query], titles first. Nothing for an empty query. */
    fun search(query: String): List<Entry> {
        val needle = normalize(query).trim()
        if (needle.isEmpty()) return emptyList()
        val (inTitle, others) = indexed.partition { it.title.contains(needle) }
        return inTitle.map { it.entry } + others.filter { it.summary.contains(needle) }.map { it.entry }
    }

    private fun collectPages(node: SettingsNode, out: MutableList<Indexed>) {
        for (child in node.children) {
            if (child.isPage) {
                collectSettings(child, child, section = null, out = out)
            } else {
                collectPages(child, out)
            }
        }
    }

    private fun collectSettings(group: SettingsNode, page: SettingsNode, section: String?, out: MutableList<Indexed>) {
        for (child in group.children) {
            if (child.children.isNotEmpty() || child.isSection) {
                collectSettings(child, page, if (child.isSection) child.title else section, out)
                continue
            }
            val title = child.title
            if (title.isNullOrBlank()) continue
            val hidden = child.key?.let(hiddenRule)
            val entry = Entry(
                key = child.key,
                title = title,
                summary = child.summary,
                pageKey = page.key.orEmpty(),
                pageTitle = page.title.orEmpty(),
                sectionTitle = section,
                hiddenReason = hidden?.reason,
                controllingKey = hidden?.controllingKey,
            )
            out += Indexed(entry, normalize(title), normalize(child.summary.orEmpty()))
        }
    }
}
