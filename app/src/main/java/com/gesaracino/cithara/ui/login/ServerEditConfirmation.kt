package com.gesaracino.cithara.ui.login

import com.gesaracino.cithara.library.server.ServerIdentity
import com.gesaracino.cithara.model.Server

/**
 * Saving a server that identifies another library deletes its unsent changes: ask first. An edit that fixes a
 * redirect (the new address is the redirect origin, or only the scheme changed) keeps the library and asks nothing
 * ([ServerIdentity.isSameLibraryAfterEdit]).
 */
object ServerEditConfirmation {
    @JvmStatic
    @JvmOverloads
    fun needed(old: Server, new: Server, unsent: Int, redirectOrigin: String? = null): Boolean =
        !ServerIdentity.isSameLibraryAfterEdit(old, new, redirectOrigin) && unsent > 0
}
