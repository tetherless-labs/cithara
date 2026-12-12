package com.gesaracino.cithara.ui.dialog

import com.gesaracino.cithara.subsonic.models.Share
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Date

/**
 * LIB-003 (F-17, SUB-SHARE-001): a share the server returns without `expires` (a share that never
 * expires) must not stop the edit dialog.
 */
class ShareUpdateDialogNullFieldsTest {
    @Test
    fun aShareWithoutExpiresHasNoExpirationAndDoesNotThrow() {
        assertNull(ShareUpdateDialog.expirationMillisOf(Share()))
    }

    @Test
    fun aShareWithExpiresKeepsItsExpiration() {
        assertEquals(1_700_000_000_000L, ShareUpdateDialog.expirationMillisOf(Share(expires = Date(1_700_000_000_000L))))
    }
}
