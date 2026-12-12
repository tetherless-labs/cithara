package com.gesaracino.cithara.util

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import java.io.File

class AppAccessTest {
    private val context: Context = mock()

    @Test
    fun theFullAndLibreEditionsAreNeverLocked() {
        for (confirmed in listOf(false, true)) for (expired in listOf(false, true)) {
            assertSame(AccessState.Unlocked, decideAccess(false, confirmed, expired))
        }
    }

    @Test
    fun aConfirmedPurchaseUnlocksEvenAfterTheTrial() {
        assertSame(AccessState.Unlocked, decideAccess(true, unlockConfirmed = true, trialExpired = true))
        assertSame(AccessState.Unlocked, decideAccess(true, unlockConfirmed = true, trialExpired = false))
    }

    @Test
    fun anExpiredTrialWithoutPurchaseLocks() {
        assertSame(AccessState.Locked, decideAccess(true, unlockConfirmed = false, trialExpired = true))
    }

    @Test
    fun insideTheTrialItReportsTheTimeLeft() {
        assertEquals(
            AccessState.Trial(3, 5),
            decideAccess(true, unlockConfirmed = false, trialExpired = false, trialDaysLeft = 3, trialHoursLeft = 5),
        )
    }

    @Test
    fun onlyLockedRefusesPlaybackAndDownloads() {
        val allowed = listOf(AccessState.Unlocked, AccessState.Trial(1, 0))
        allowed.forEach {
            assertTrue(isPlaybackAllowed(it))
            assertTrue(isDownloadAllowed(it))
        }
        assertFalse(isPlaybackAllowed(AccessState.Locked))
        assertFalse(isDownloadAllowed(AccessState.Locked))
    }

    @Test
    fun aNonPlayFlavourIgnoresTheProviderAndIsUnlocked() {
        val locked = object : PlayAccessProvider {
            override fun state(context: Context) = AccessState.Locked
            override fun refresh(context: Context) = Unit
        }
        for (flavor in listOf("full", "libre")) {
            assertSame(AccessState.Unlocked, resolveAccess(flavor, locked, context))
            assertSame(AccessState.Unlocked, resolveAccess(flavor, null, context))
        }
    }

    @Test
    fun theProviderDecidesInThePlayFlavour() {
        val locked = object : PlayAccessProvider {
            override fun state(context: Context) = AccessState.Locked
            override fun refresh(context: Context) = Unit
        }
        assertSame(AccessState.Locked, resolveAccess("play", locked, context))
    }

    @Test
    fun aMissingOrFailingPlayClassDoesNotLockAnybody() {
        val failing = object : PlayAccessProvider {
            override fun state(context: Context): AccessState = throw IllegalStateException("boom")
            override fun refresh(context: Context) = Unit
        }
        assertSame(AccessState.Unlocked, resolveAccess("play", null, context))
        assertSame(AccessState.Unlocked, resolveAccess("play", failing, context))
    }

    @Test
    fun theDownloadEntryPointsAskTheAccessCheck() {
        val root = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
        val source = File(root, "src/main/java/com/gesaracino/cithara/util/DownloadUtil.java").readText()
        // download(...) is the one way to queue a download; downloadMissing refuses before it parks a batch.
        assertEquals(2, Regex("AppAccess\\.isDownloadAllowed\\(\\)").findAll(source).count())
        val download = source.substringAfter("public static int download(Context context, String serverId")
        assertTrue(download.substringBefore("return FolderDownloads.enqueue").contains("isDownloadAllowed"))
    }
}
