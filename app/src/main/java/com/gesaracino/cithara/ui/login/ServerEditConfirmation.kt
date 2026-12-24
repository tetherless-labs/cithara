package com.gesaracino.cithara.ui.login

import com.gesaracino.cithara.library.server.ServerIdentity
import com.gesaracino.cithara.model.Server

/**
 * What saving an edited server entry asks before anything is written. An edit can point the entry at another library:
 * its downloads and unsent changes must not pass to it unnoticed (ADR-004 004-1). An edit that fixes a redirect (the
 * new address is the redirect origin, or only the scheme changed) keeps the library
 * ([ServerIdentity.isSameLibraryAfterEdit]).
 */
object ServerEditConfirmation {
    enum class Question {
        /** The entry is saved as edited. */
        NONE,

        /** A new address: the person says whether it is the same library (the entry is kept) or another (a new entry). */
        SAME_LIBRARY,

        /** Another user name with downloads on the phone: saved as a new entry. */
        OTHER_ACCOUNT,

        /** Another user name with only unsent changes: saving over the entry deletes them. */
        DISCARD,
    }

    /** [unencrypted]: the address goes from `https` to `http`, which is agreed to in the same dialog. */
    data class Decision(val question: Question, val unencrypted: Boolean) {
        val asks: Boolean get() = question != Question.NONE || unencrypted
    }

    /**
     * [downloads] counts the downloads of the entry, finished or waiting, and [unsent] its changes that have not
     * reached the server. Null means the count failed: there may be some.
     */
    @JvmStatic
    fun decide(stored: Server, edited: Server, redirectOrigin: String?, downloads: Int?, unsent: Int?): Decision {
        val mayHaveDownloads = downloads != 0
        val question = when {
            stored.username != edited.username -> when {
                mayHaveDownloads -> Question.OTHER_ACCOUNT
                needed(stored, edited, unsent ?: 1, redirectOrigin) -> Question.DISCARD
                else -> Question.NONE
            }
            ServerIdentity.isSameLibraryAfterEdit(stored, edited) -> Question.NONE
            // The address the server redirects to: the unsent changes follow it as they are, the downloads are asked about.
            ServerIdentity.isSameLibraryAfterEdit(stored, edited, redirectOrigin) ->
                if (mayHaveDownloads) Question.SAME_LIBRARY else Question.NONE
            mayHaveDownloads || unsent != 0 -> Question.SAME_LIBRARY
            else -> Question.NONE
        }
        val unencrypted = stored.address.trim().startsWith("https:", ignoreCase = true) &&
            edited.address.trim().startsWith("http:", ignoreCase = true)
        return Decision(question, unencrypted)
    }

    @JvmStatic
    @JvmOverloads
    fun needed(old: Server, new: Server, unsent: Int, redirectOrigin: String? = null): Boolean =
        !ServerIdentity.isSameLibraryAfterEdit(old, new, redirectOrigin) && unsent > 0
}
