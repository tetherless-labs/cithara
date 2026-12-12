package com.gesaracino.cithara.util

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.models.MusicFolder
import com.gesaracino.cithara.util.MusicFolderChoice.Outcome
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MusicFolderChoiceTest {
    private var previousServer: String? = null

    @Before
    fun chooseLibrary2() {
        previousServer = Preferences.getServerId()
        Preferences.setServerId("choice-test-server")
        Preferences.setActiveMusicFolderId("2")
        Preferences.setActiveMusicFolderName("Old name")
    }

    @After
    fun restore() {
        Preferences.setActiveMusicFolderId(null)
        Preferences.setActiveMusicFolderName(null)
        Preferences.setServerId(previousServer)
    }

    @Test
    fun aListWithoutTheStoredIdResetsTheChoiceToAllLibraries() {
        var told = false

        val outcome = MusicFolderChoice.reconcile(listOf(MusicFolder("1", "Music")), { told = true })

        assertEquals(Outcome.RESET, outcome)
        assertTrue(told)
        assertNull(Preferences.getActiveMusicFolderId())
        assertNull(Preferences.getActiveMusicFolderName())
    }

    @Test
    fun anEmptyListChangesNothing() {
        var told = false

        val outcome = MusicFolderChoice.reconcile(emptyList(), { told = true })

        assertEquals(Outcome.UNCHANGED, outcome)
        assertFalse(told)
        assertEquals("2", Preferences.getActiveMusicFolderId())
        assertEquals("Old name", Preferences.getActiveMusicFolderName())
    }

    @Test
    fun noListChangesNothing() {
        assertEquals(Outcome.UNCHANGED, MusicFolderChoice.reconcile(null))
        assertEquals("2", Preferences.getActiveMusicFolderId())
    }

    @Test
    fun aListWithTheStoredIdRefreshesTheName() {
        var told = false

        val outcome = MusicFolderChoice.reconcile(listOf(MusicFolder("1", "Music"), MusicFolder("2", "Jazz")), { told = true })

        assertEquals(Outcome.NAME_REFRESHED, outcome)
        assertFalse(told)
        assertEquals("2", Preferences.getActiveMusicFolderId())
        assertEquals("Jazz", Preferences.getActiveMusicFolderName())
    }

    @Test
    fun withEveryLibraryChosenNothingHappens() {
        Preferences.setActiveMusicFolderId(null)

        assertEquals(Outcome.UNCHANGED, MusicFolderChoice.reconcile(listOf(MusicFolder("1", "Music"))))
    }

    @Test
    fun theToolbarNeverShowsTheId() {
        val generic = "Selected library"
        val gone = listOf(MusicFolder("1", "Music"))

        assertEquals("Jazz", MusicFolderUtil.displayName(listOf(MusicFolder("2", "Jazz")), "2", null, generic))
        assertEquals("Old name", MusicFolderUtil.displayName(gone, "2", "Old name", generic))
        assertEquals("Old name", MusicFolderUtil.displayName(null, "2", "Old name", generic))
        assertEquals(generic, MusicFolderUtil.displayName(null, "2", null, generic))
        assertEquals(generic, MusicFolderUtil.displayName(listOf(MusicFolder("2", null)), "2", null, generic))
        assertNull(MusicFolderUtil.displayName(gone, null, "Old name", generic))
    }
}
