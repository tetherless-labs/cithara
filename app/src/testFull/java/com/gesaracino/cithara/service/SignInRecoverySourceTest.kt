package com.gesaracino.cithara.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The full service reloads the car's root when the status leaves SignInNeeded, from the existing status flow. */
class SignInRecoverySourceTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val source = File(root, "src/full/java/com/gesaracino/cithara/service/MediaService.kt").readText()

    @Test
    fun observeActiveServerReactsToLeavingSignInNeeded() {
        val body = source.substringAfter("private fun observeActiveServer()").substringBefore("override fun onDestroy()")
        assertTrue(body.contains("NetworkGraph.offlineMode.status"))
        assertTrue(body.contains("leftSignInNeeded(previous, current)"))
        assertTrue(body.contains("Dispatchers.Main.immediate"))
        // both reactions (call sites, not the definition) share the one reload: clear the replicated error, then reload the root
        assertEquals(2, Regex("""(?<!fun )reloadRootAfterSignInChange\(\)""").findAll(body).count())
        val reload = source.substringAfter("private fun reloadRootAfterSignInChange()").substringBefore("override fun onDestroy()")
        assertTrue(reload.contains("mediaLibrarySession.clearReplicatedLibraryError()"))
        assertTrue(reload.contains("notifyChildrenChanged(ConstantsAA.ROOT_ID, Int.MAX_VALUE, null)"))
    }

    @Test
    fun theJobIsCancelledInOnDestroy() {
        val destroy = source.substringAfter("override fun onDestroy()").substringBefore("override fun playerInitHook()")
        assertTrue(destroy.contains("signInJob?.cancel()"))
    }
}
