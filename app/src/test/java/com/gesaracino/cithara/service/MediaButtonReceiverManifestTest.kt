package com.gesaracino.cithara.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * A headset, Bluetooth or car "play" button reaches the app through Media3's MediaButtonReceiver,
 * which starts the media service and resumes the saved queue (finding A6). Without the receiver in
 * the manifest the button does nothing once the app is closed.
 */
class MediaButtonReceiverManifestTest {

    private val manifest: Element = run {
        val file = listOf("src/main/AndroidManifest.xml", "app/src/main/AndroidManifest.xml")
            .map { File(it) }.first { it.isFile }
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }
            .newDocumentBuilder().parse(file).documentElement
    }

    private fun Element.attr(name: String): String = getAttribute("android:$name")

    private fun receivers(): List<Element> =
        manifest.getElementsByTagName("receiver").let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }

    @Test
    fun mediaButtonReceiver_isDeclaredForTheMediaButtonAction() {
        val receiver = receivers().firstOrNull { it.attr("name") == "androidx.media3.session.MediaButtonReceiver" }
        assertNotNull("MediaButtonReceiver must be declared", receiver)

        val actions = receiver!!.getElementsByTagName("action")
            .let { nodes -> (0 until nodes.length).map { (nodes.item(it) as Element).attr("name") } }
        assertEquals(listOf("android.intent.action.MEDIA_BUTTON"), actions)
    }

    @Test
    fun mediaButtonReceiver_isExported() {
        // The system sends the button press, so Media3 needs the receiver exported.
        val receiver = receivers().first { it.attr("name") == "androidx.media3.session.MediaButtonReceiver" }
        assertEquals("true", receiver.attr("exported"))
    }

    @Test
    fun theMediaServiceStaysFindableByTheReceiver() {
        // MediaButtonReceiver looks the service up by these actions.
        val service = manifest.getElementsByTagName("service")
            .let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }
            .first { it.attr("name") == ".service.MediaService" }
        val actions = service.getElementsByTagName("action")
            .let { nodes -> (0 until nodes.length).map { (nodes.item(it) as Element).attr("name") } }
        assertTrue(actions.contains("androidx.media3.session.MediaLibraryService"))
    }

    @Test
    fun bootCompletedPermissionIsKept() {
        // WorkManager reschedules its work after a restart.
        val permissions = manifest.getElementsByTagName("uses-permission")
            .let { nodes -> (0 until nodes.length).map { (nodes.item(it) as Element).attr("name") } }
        assertTrue(permissions.contains("android.permission.RECEIVE_BOOT_COMPLETED"))
    }
}
