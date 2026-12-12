package com.gesaracino.cithara.service

import com.gesaracino.cithara.util.ConstantsAA

/**
 * What the car's root shows and what goes inside the Home / More node.
 *
 * @property rootIds ids of the root's children, in order
 * @property homeIds ids listed inside the Home / More node, in order (bundles are not expanded here)
 * @property homeIsHome true when that node is titled "Home", false when it is titled "More"
 */
data class AutoRootLayout(
    val rootIds: List<String>,
    val homeIds: List<String>,
    val homeIsHome: Boolean
) {
    companion object {
        const val DEFAULT_ROOT_CHILDREN_LIMIT = 4

        /**
         * @param allFunctions the sections a tab can be, in the order the tab pickers index them
         * @param tabIndexes the indexes chosen in Settings; -1 or out of range means "no tab"
         * @param rootChildrenLimit how many children the car accepts in the root (at most 0 means the default)
         */
        fun compute(
            allFunctions: List<String>,
            tabIndexes: List<Int>,
            rootChildrenLimit: Int
        ): AutoRootLayout {
            val limit = if (rootChildrenLimit <= 0) DEFAULT_ROOT_CHILDREN_LIMIT else rootChildrenLimit

            val chosen = tabIndexes
                .mapNotNull { allFunctions.getOrNull(it) }
                .distinct()

            val homeIsHome = tabIndexes.firstOrNull() == 0 || tabIndexes.all { it == -1 }

            // The car shows no more than `limit` children; Home / More must be one of them
            val visible = chosen.take(limit)
            val rootIds = when {
                chosen.isEmpty() -> listOf(ConstantsAA.HOME_ID)
                ConstantsAA.HOME_ID in visible -> visible
                else -> {
                    // Home is not a visible tab: More is the last child, so every section stays reachable
                    val tabs = chosen.filter { it != ConstantsAA.HOME_ID }
                    if (tabs.size < limit) tabs + ConstantsAA.HOME_ID
                    else tabs.take(limit - 1) + ConstantsAA.HOME_ID
                }
            }

            // Downloads first: it is the only section that works with no connectivity
            val homeIds = mutableListOf(ConstantsAA.DOWNLOADED_ID)
            allFunctions
                .filter { it != ConstantsAA.HOME_ID && it !in rootIds }
                .forEach { function ->
                    homeIds.add(function)
                    // the albums sorted by artist sit right after the artists list
                    if (function == ConstantsAA.ARTISTS_ID) homeIds.add(ConstantsAA.ARTISTS_BY_ALBUMS_ID)
                }
            if (ConstantsAA.ARTISTS_BY_ALBUMS_ID !in homeIds) homeIds.add(ConstantsAA.ARTISTS_BY_ALBUMS_ID)

            return AutoRootLayout(rootIds, homeIds, homeIsHome)
        }
    }
}
