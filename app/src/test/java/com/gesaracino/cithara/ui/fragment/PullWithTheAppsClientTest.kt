package com.gesaracino.cithara.ui.fragment

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.models.MusicFolder
import com.gesaracino.cithara.util.Constants
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyStore
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketPolicy
import okhttp3.ConnectionPool
import okhttp3.ExperimentalOkHttpApi
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.util.ReflectionHelpers
import retrofit2.Retrofit
import java.lang.reflect.Proxy

/**
 * A pull with the HTTP client that the app builds: every failure here is the one that client gets from a real socket, a
 * real TLS handshake, a real name lookup or a real answer, and the words are read from the message bar.
 *
 * To make a request fail on the way, it is sent to another address than the server's: the app's own client, with its
 * interceptors, does the rest. Where the client's own clock is what fails a request, its limit is shortened, and only
 * that.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class PullWithTheAppsClientTest : RealScreenTest() {
    @get:Rule
    val specification = SpecificationRule()

    /** Where the request of an operation goes instead of the server; null: to the server. */
    @Volatile
    private var toward: (operation: String) -> HttpUrl? = { null }

    private var secure: MockWebServer? = null
    private val swallowing = mutableListOf<AutoCloseable>()

    @After
    fun closeTheOtherAddresses() {
        secure?.shutdown()
        swallowing.forEach { it.close() }
        // The library keeps its client, and with it the screens of this test, for the whole process.
        val factory = (LibraryGraph::class.java.getDeclaredField("remoteFactory\$delegate").apply { isAccessible = true }
            .get(null) as Lazy<*>).value!!
        val cache = factory.javaClass.getDeclaredField("cache").apply { isAccessible = true }.get(factory) as MutableMap<*, *>
        synchronized(cache) { cache.clear() }
    }

    // ---- the other addresses

    private fun address(scheme: String, host: String, port: Int) = "$scheme://$host:$port/".toHttpUrl()

    private fun refusing(): HttpUrl {
        val port = ServerSocket(0, 1, LOOPBACK).use { it.localPort }
        return address("http", "127.0.0.1", port)
    }

    /** A name that no resolver knows: the top level domain is reserved for that. */
    private fun unknownName() = address("http", "cithara-no-such-host.invalid", 4533)

    /** A TLS server whose certificate no authority signed. */
    private fun untrusted(): HttpUrl {
        val server = secure ?: MockWebServer().also {
            it.useHttps(selfSigned())
            it.start(LOOPBACK, 0)
            secure = it
        }
        return address("https", "127.0.0.1", server.port)
    }

    private fun selfSigned(): SSLSocketFactory {
        val file = File(App.getContext().filesDir, "untrusted.p12").apply { delete() }
        val pass = "synthetic"
        val keytool = ProcessBuilder(
            File(System.getProperty("java.home")!!, "bin/keytool").path, "-genkeypair", "-alias", "untrusted",
            "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=localhost", "-ext", "SAN=ip:127.0.0.1", "-validity", "2",
            "-storetype", "PKCS12", "-keystore", file.path, "-storepass", pass, "-keypass", pass,
        ).redirectErrorStream(true).start()
        keytool.inputStream.use { it.readBytes() }
        check(keytool.waitFor(60, TimeUnit.SECONDS) && keytool.exitValue() == 0) { "no certificate" }
        val store = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, pass.toCharArray()) } }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            .apply { init(store, pass.toCharArray()) }
        return SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }.socketFactory
    }

    /**
     * An address on this machine that swallows a connection attempt: a socket that listens and never accepts, with its
     * queue filled. The system then drops further attempts without a word, as a network does that leads nowhere.
     */
    private fun swallowingAddress(): HttpUrl {
        val listening = ServerSocket(0, 1, LOOPBACK).also { swallowing += it }
        var dropped = 0
        var attempts = 0
        while (dropped < 2) {
            check(attempts++ < 64) { "no address on this machine swallows a connection attempt" }
            val socket = Socket().also { swallowing += it }
            try {
                socket.connect(InetSocketAddress(LOOPBACK, listening.localPort), 500)
            } catch (e: SocketTimeoutException) {
                dropped++
            }
        }
        return address("http", "127.0.0.1", listening.localPort)
    }

    // ---- the app's own clients

    /** Changes each HTTP client that the screens and the library use, keeping all that the app built into it. */
    private fun changeTheAppsClients(change: OkHttpClient.Builder.() -> Unit) {
        val library = runBlocking(Dispatchers.IO) { LibraryGraph.remoteFactory.clientForServer(subsonic.serverId) }
        for (client in listOfNotNull(App.getSubsonicClientInstance(false), library)) {
            for ((api, serviceField) in servicesOf(client)) {
                val retrofit = retrofitOf(api, serviceField)
                val calls = Retrofit::class.java.getDeclaredField("callFactory").apply { isAccessible = true }
                calls.set(retrofit, (calls.get(retrofit) as OkHttpClient).newBuilder().apply(change).build())
                // Retrofit remembers the client for each method it has already called.
                (Retrofit::class.java.getDeclaredField("serviceMethodCache").apply { isAccessible = true }
                    .get(retrofit) as MutableMap<*, *>).clear()
            }
        }
    }

    private fun routeTheAppsClients(more: OkHttpClient.Builder.() -> Unit = {}) = changeTheAppsClients {
        // After the app's own interceptors: they see the request to the server.
        addInterceptor { chain ->
            val url = chain.request().url
            val other = toward(url.pathSegments.last().removeSuffix(".view"))
            val request = if (other == null) chain.request() else chain.request().newBuilder()
                .url(url.newBuilder().scheme(other.scheme).host(other.host).port(other.port).build()).build()
            chain.proceed(request)
        }
        // A connection that another test or an earlier pull left open would be used again.
        connectionPool(ConnectionPool())
        more()
    }

    // ---- the screens

    private var fragment = ""
    private var swipeId = 0

    private val root get() = all(activity.supportFragmentManager).single { it.javaClass.simpleName == fragment }.requireView()

    private val swipe: SwipeRefreshLayout get() = root.findViewById(swipeId)

    private fun open(destination: Int, arguments: Bundle, fragment: String, swipeId: Int) {
        this.fragment = fragment
        this.swipeId = swipeId
        server.mark = SAVED
        servicesOf(App.getSubsonicClientInstance(false)).forEach { (api, field) -> answerOnTheMainThread(api, field) }
        start()
        activity.navController.navigate(destination, arguments)
        quiet()
        server.forget()
        // From here the clock moves only when a test moves it: a turning spinner would else run past a message.
        ShadowChoreographer.setPaused(true)
    }

    private fun openPlaylists() = open(
        R.id.playlistCatalogueFragment,
        Bundle().apply { putString(Constants.PLAYLIST_ALL, Constants.PLAYLIST_ALL) },
        "PlaylistCatalogueFragment", R.id.playlist_catalogue_swipe_refresh,
    )

    private fun texts() = views(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }

    private fun assertShown(vararg names: String) {
        runCatching { server.await("the content") { after(100); names.all { it in texts() } } }
        names.forEach { assertTrue("'$it' is shown: ${texts()}", it in texts()) }
    }

    private fun gesture() {
        val layout = swipe
        layout.isRefreshing = true
        ReflectionHelpers.getField<SwipeRefreshLayout.OnRefreshListener>(layout, "mListener").onRefresh()
        idle()
    }

    private fun awaitBar() = server.await("the bar") {
        after(100)
        bars().isNotEmpty()
    }

    private fun assertOneBar(words: String) {
        assertEquals(listOf(words), bars())
        assertFalse("no spinner", swipe.isRefreshing)
    }

    /** The bar's time passes. */
    private fun barGone() {
        after(30_000)
        assertEquals(emptyList<String>(), bars())
    }

    private fun pullSays(words: String, vararg stays: String) {
        gesture()
        awaitBar()
        quiet()
        assertOneBar(words)
        assertShown(*stays)
    }

    // ---- BS-000-208: the words name the cause

    @Test
    fun withoutANetworkThePullSaysThereIsNoConnection() {
        openPlaylists()
        routeTheAppsClients()
        deviceNetwork(false)
        quiet()

        pullSays("No connection", "${SAVED}List")
        assertEquals("nothing is sent", emptyList<String>(), server.requests())
    }

    @Test
    fun aFailedTlsHandshakeSaysTheServerCannotBeConnectedSecurely() {
        openPlaylists()
        val other = untrusted()
        routeTheAppsClients()
        toward = { other }

        pullSays("Can't connect securely to the server", "${SAVED}List")
        assertEquals("the handshake failed: no request arrived", 0, secure!!.requestCount)
    }

    @Test
    fun anUnknownNameSaysTheServerCannotBeFound() {
        openPlaylists()
        val other = unknownName()
        routeTheAppsClients()
        toward = { other }

        pullSays("Can't find the server", "${SAVED}List")
    }

    @Test
    fun aRefusedConnectionSaysTheServerCannotBeReached() {
        openPlaylists()
        val other = refusing()
        routeTheAppsClients()
        toward = { other }

        pullSays("Can't reach the server", "${SAVED}List")
    }

    // ---- BS-005-017: the three seconds are not a network timeout

    /** The client is the app's own, unchanged, and the answer really comes later than three seconds. */
    @Test
    fun anAnswerThatComesAfterThreeSecondsIsNeitherCutOffNorAskedForAgain() {
        openPlaylists()
        server.mark = "Fresh "
        val never = CountDownLatch(1).also { latches += it }
        server.otherwise = {
            // Real time, on which a limit of the client of three seconds would end the request.
            if (it == "getPlaylists") never.await(3_500, TimeUnit.MILLISECONDS)
            null
        }
        val since = System.nanoTime()

        gesture()
        server.await("the request arrives") { "getPlaylists" in server.requests() }
        after(2_300)
        assertTrue("the spinner is on at 2.5 s", swipe.isRefreshing)
        after(600)
        assertFalse("the spinner is gone at 3.1 s", swipe.isRefreshing)

        runCatching { server.await("the answer on the screen") { after(16); "Fresh List" in texts() } }
        val waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - since)
        quiet()
        assertTrue("the late answer is used: ${texts()}; bar ${bars()}", "Fresh List" in texts())
        assertTrue("it came after $waited ms of real time", waited >= 3_500)
        assertEquals("asked once", listOf("getPlaylists"), server.requests().filter { it != "ping" })
        assertEquals(emptyList<String>(), bars())
    }

    // ---- BS-005-013: a server that cannot be connected to, known only after three seconds

    @Test
    fun aConnectionAttemptThatRunsOutAfterThreeSecondsSaysTheServerCannotBeReached() {
        openPlaylists()
        val other = swallowingAddress()
        // The app's client gives a connection attempt ten seconds; four are enough to be later than the spinner.
        routeTheAppsClients { connectTimeout(Duration.ofSeconds(4)) }
        toward = { other }

        assertKnownAfterThreeSeconds("Can't reach the server")
        assertShown("${SAVED}List")
    }

    /** The other side of the same rule: the connection is made, and nothing comes over it. */
    @Test
    fun aConnectionThatBringsNoAnswerInTimeSaysTheServerIsNotAnswering() {
        openPlaylists()
        // The app's client waits twenty seconds for data; here four, as long as the connection attempt above.
        routeTheAppsClients { readTimeout(Duration.ofSeconds(4)) }
        server.otherwise = {
            if (it == "ping") null else MockResponse.Builder().socketPolicy(SocketPolicy.NoResponse).build()
        }

        assertKnownAfterThreeSeconds("The server isn't answering")
        assertEquals("the request arrived", listOf("getPlaylists"), server.requests().filter { it != "ping" })
        assertShown("${SAVED}List")
    }

    /** At three seconds the spinner stops without a message; the message comes when the client gives the request up. */
    private fun assertKnownAfterThreeSeconds(words: String) {
        val since = System.nanoTime()
        gesture()
        after(2_300)
        assertTrue("the spinner is on at 2.5 s", swipe.isRefreshing)
        after(600)
        assertFalse("the spinner is gone at 3.1 s", swipe.isRefreshing)
        assertEquals("nothing is said while the request runs", emptyList<String>(), bars())
        awaitBar()
        val waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - since)
        quiet()
        assertOneBar(words)
        assertTrue("known only after three seconds, not after $waited ms", waited >= 3_000)
    }

    // ---- BS-000-208: the server answered

    @Test
    fun anErrorAnUnreadableAnswerOrAMissingListSaysCouldNotUpdate() {
        openPlaylists()
        routeTheAppsClients()
        val answers = listOf(
            "an error answer" to """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"x"}}}""",
            "an unreadable answer" to "[1]",
            "an answer without the list" to """{"subsonic-response":{"status":"ok","version":"1.16.1"}}""",
        )
        for ((case, body) in answers) {
            server.otherwise = {
                if (it != "getPlaylists") null else
                    MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()
            }
            server.forget()

            pullSays("Couldn't update", "${SAVED}List")

            assertTrue("$case: the server was asked", "getPlaylists" in server.requests())
            barGone()
        }
    }

    @Test
    fun aFolderDeletedOnTheServerSaysCouldNotUpdateAndKeepsItsContent() {
        open(
            R.id.directoryFragment, Bundle().apply { putString(Constants.MUSIC_DIRECTORY_ID, "d1") },
            "DirectoryFragment", R.id.directory_swipe_refresh,
        )
        assertShown("${SAVED}Song")
        server.otherwise = {
            if (it != "getMusicDirectory") null else MockResponse.Builder().addHeader("Content-Type", "application/json")
                .body("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":70,"message":"x"}}}""")
                .build()
        }

        gesture()
        server.await("the answer") { after(100); "Couldn't update" in texts() || bars().isNotEmpty() }
        quiet()

        assertTrue("the server was asked", "getMusicDirectory" in server.requests())
        assertFalse("no spinner", swipe.isRefreshing)
        // Said at least by the page itself, above what it keeps. The bar of a pull is the subject of the tests below.
        assertTrue("it is said: ${texts()}; bar ${bars()}", "Couldn't update" in texts() || "Couldn't update" in bars())
        assertTrue("nothing else is said in the bar: ${bars()}", bars().all { it == "Couldn't update" })
        assertShown("${SAVED}Song")
    }

    // ---- BS-000-208: a folder page whose folder the server no longer has

    private fun openFolder() = open(
        R.id.directoryFragment, Bundle().apply { putString(Constants.MUSIC_DIRECTORY_ID, "d1") },
        "DirectoryFragment", R.id.directory_swipe_refresh,
    )

    private fun openMusicFolder() = open(
        R.id.indexFragment, Bundle().apply { putParcelable(Constants.MUSIC_FOLDER_OBJECT, MusicFolder("1", "Music")) },
        "IndexFragment", R.id.index_swipe_refresh,
    )

    /** The server answers [operation] with "not found": the code 70 of the protocol, or a bare HTTP 404. */
    private fun answersGone(operation: String, asStatus: Boolean = false) {
        server.otherwise = {
            when {
                it.substringBefore('(') != operation -> null
                asStatus -> MockResponse.Builder().code(404).addHeader("Content-Type", "text/plain").body("error page").build()
                else -> MockResponse.Builder().addHeader("Content-Type", "application/json")
                    .body("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":70,"message":"x"}}}""")
                    .build()
            }
        }
    }

    private fun buttons() =
        inWindow(com.google.android.material.R.id.snackbar_action).map { (it as Button).text.toString() }

    private fun pullAndAwaitTheAnswer(operation: String) {
        server.forget()
        gesture()
        // Either shows that the answer arrived: today the app writes only a line in the page, a bar alone is as good.
        server.await("the answer") { after(100); "Couldn't update" in texts() || bars().isNotEmpty() }
        quiet()
        after(400)
        assertTrue("the server was asked", server.requests().any { it.startsWith(operation) })
        assertFalse("no spinner", swipe.isRefreshing)
    }

    /** The user leaves the page and comes back: it reads by itself. */
    private fun comeBack() {
        activity.navController.navigate(R.id.homeFragment)
        after(30_000)
        quiet()
        server.forget()
        activity.navController.navigateUp()
        after(1_000)
        quiet()
    }

    private fun rowOf(name: String): View {
        var row: View = views(root).filterIsInstance<TextView>().single { it.isShown && it.text.toString() == name }
        while (row.parent !is RecyclerView) row = row.parent as View
        assertTrue("'$name' is not dimmed or disabled", row.isEnabled && row.alpha == 1f)
        return row
    }

    /** The row that shows [name] answers a long press, as before the pull. */
    private fun assertUsable(name: String) {
        val row = rowOf(name)
        assertTrue("'$name' answers a long press", row.performLongClick())
    }

    @Test
    fun aPullOfAFolderAnsweredNotFoundByStatusKeepsItUsableWithOneBarAndTryAgain() {
        openFolder()
        assertShown("${SAVED}Song")
        answersGone("getMusicDirectory", asStatus = true)

        pullAndAwaitTheAnswer("getMusicDirectory")

        assertOneBar("Couldn't update")
        assertEquals(listOf("Try again"), buttons())
        assertShown("${SAVED}Song")
        barGone()

        comeBack()
        assertTrue("the page read by itself", server.requests().any { it.startsWith("getMusicDirectory") })
        assertEquals("quiet", emptyList<String>(), bars())
        assertShown("${SAVED}Song")
        assertUsable("${SAVED}Song")
    }

    @Test
    fun aPullOfADeletedFolderKeepsItUsable() {
        openFolder()
        assertShown("${SAVED}Song")
        answersGone("getMusicDirectory")

        pullAndAwaitTheAnswer("getMusicDirectory")

        assertShown("${SAVED}Song")
        assertUsable("${SAVED}Song")
    }

    @Test
    fun anAutomaticReadOfADeletedFolderIsQuietAndKeepsTheContent() {
        openFolder()
        assertShown("${SAVED}Song")
        answersGone("getMusicDirectory")

        comeBack()

        assertTrue("the page read by itself", server.requests().any { it.startsWith("getMusicDirectory") })
        assertEquals("quiet", emptyList<String>(), bars())
        assertFalse("no spinner", swipe.isRefreshing)
        assertShown("${SAVED}Song")
    }

    @Test
    fun anEmptyPageOfADeletedFolderSaysItInThePageWithRetryAndNoBar() {
        answersGone("getMusicDirectory")
        openFolder()

        pullAndAwaitTheAnswer("getMusicDirectory")

        assertTrue("said in the page: ${texts()}", "Couldn't update" in texts())
        assertTrue("Retry is offered", root.findViewById<View>(R.id.directory_empty_retry).isShown)
        assertEquals("no bar", emptyList<String>(), bars())
    }

    @Test
    @KnownDeviation(
        "BS-000-208",
        "deleted folder, pulled: bars and their buttons " +
            "expected:<\\[Couldn't update, Try again\\]> but was:<\\[\\]>",
    )
    fun aPullOfADeletedFolderShowsOneBarWithTryAgain() {
        openFolder()
        assertDeletedIsSaidInOneBar("getMusicDirectory", "${SAVED}Song", "deleted folder, pulled", ::assertUsable)
    }

    @Test
    @KnownDeviation(
        "BS-000-208",
        "deleted music folder, pulled: bars and their buttons " +
            "expected:<\\[Couldn't update, Try again\\]> but was:<\\[\\]>",
    )
    fun aPullOfADeletedMusicFolderShowsOneBarWithTryAgain() {
        openMusicFolder()
        assertDeletedIsSaidInOneBar("getIndexes", "${SAVED}Artist", "deleted music folder, pulled", ::assertOpens)
    }

    /** A row of a music folder answers a tap, not a long press: it opens the folder. */
    private fun assertOpens(name: String) {
        assertTrue("'$name' answers a tap", rowOf(name).performClick())
        quiet()
        assertEquals("'$name' opens", R.id.directoryFragment, activity.navController.currentDestination?.id)
    }

    private fun assertDeletedIsSaidInOneBar(
        operation: String,
        content: String,
        case: String,
        assertContentUsable: (String) -> Unit,
    ) {
        assertShown(content)
        answersGone(operation)

        pullAndAwaitTheAnswer(operation)

        // Read before the content is used: using it may open something over the page or leave it.
        val said = bars() + buttons()
        assertShown(content)
        assertContentUsable(content)
        assertEquals("$case: bars and their buttons", listOf("Couldn't update", "Try again"), said)
    }

    // ---- BS-000-208: the first that fits

    /** The five lists of the Library tab fail each in another way; the worst way is taken off one at a time. */
    @Test
    fun ofSeveralCausesTheFirstThatFitsIsSaid() {
        open(R.id.libraryFragment, Bundle(), "LibraryFragment", R.id.swipe_library_to_refresh)
        val certificate = untrusted()
        val name = unknownName()
        val refused = refusing()
        routeTheAppsClients()
        // Every other request, the check whether the server is there included, gets no answer.
        server.otherwise = { server.dropped() }
        val causes = linkedMapOf("getArtists" to certificate, "getGenres" to name, "getPlaylists" to refused)
        toward = { causes[it] }

        fun says(words: String) {
            server.forget()
            pullSays(words, "${SAVED}Album", "${SAVED}Artist", "${SAVED}Rock", "${SAVED}List")
            assertTrue("a connection was made too: ${server.requests()}", server.requests().any { it == "getMusicFolders" })
            barGone()
        }

        says("Can't connect securely to the server")
        causes.remove("getArtists")
        says("Can't find the server")
        causes.remove("getGenres")
        says("Can't reach the server")
        causes.remove("getPlaylists")
        says("The server isn't answering")
    }

    private companion object {
        const val SAVED = "Saved "
        val LOOPBACK: InetAddress = InetAddress.getByName("127.0.0.1")
    }
}

/** Every service of every client of one [client]: the object that holds it, and the name of its field. */
internal fun servicesOf(client: Any): List<Pair<Any, String>> =
    client.javaClass.methods.filter { it.parameterCount == 0 && it.name.endsWith("Client") }.flatMap { getter ->
        val api = getter.invoke(client)!!
        api.javaClass.declaredFields.filter { it.name.endsWith("Service") }.map { api to it.name }
    }

private fun retrofitOf(api: Any, serviceField: String): Retrofit {
    val service = api.javaClass.getDeclaredField(serviceField).apply { isAccessible = true }.get(api)!!
    val handler = Proxy.getInvocationHandler(service)
    return handler.javaClass.getDeclaredField("this\$0").apply { isAccessible = true }.get(handler) as Retrofit
}
