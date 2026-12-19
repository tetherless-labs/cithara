package com.gesaracino.cithara.service

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The cast context arrives asynchronously and can come after `onDestroy`, for instance when Media3 (1.10.0 and later)
 * stops at once a service the system restarted after a crash. A CastPlayer created then is never released and feeds
 * the released session. The success listener must do nothing once the service is destroyed.
 */
class CastPlayerAfterDestroySourceTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val source = File(root, "src/full/java/com/gesaracino/cithara/service/MediaService.kt").readText()

    @Test
    fun theCastSuccessListenerChecksDestroyedBeforeCreatingTheCastPlayer() {
        val body = source.substringAfter("private fun initializeCastPlayer()").substringBefore("override fun getMediaLibrarySessionCallback()")
        val check = body.indexOf("Lifecycle.State.DESTROYED")
        val create = body.indexOf("CastPlayer(")
        assertTrue("CastPlayer( not found", create >= 0)
        assertTrue("no Lifecycle.State.DESTROYED check in initializeCastPlayer", check >= 0)
        assertTrue("the DESTROYED check must come before CastPlayer(", check < create)
    }
}
