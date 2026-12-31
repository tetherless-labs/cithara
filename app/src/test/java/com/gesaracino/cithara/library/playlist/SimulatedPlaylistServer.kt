@file:kotlin.OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.playlist

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import java.util.concurrent.CopyOnWriteArrayList

/**
 * One playlist, `p`, on a server that treats its visibility as a real one does. It is a simulation, not evidence about
 * a server. What each [Kind] does follows what was measured on the test servers (2026-12-31):
 * - Navidrome, Gonic and LMS leave the visibility alone on every write without `public`; Navidrome and Gonic leave the
 *   flag out of the answer for a private playlist;
 * - Nextcloud Music ignores the field and answers `public: false`;
 * - Ampache 8.4.0 makes the playlist private with every `updatePlaylist` without `public=true` (with
 *   `public=false` too), and public with every replacement of its songs (`createPlaylist` with `playlistId`).
 * The two servers that are none of the five were not measured: one keeps the visibility, one sets it as Ampache does.
 */
internal class SimulatedPlaylistServer(var kind: Kind) {
    enum class Kind(val type: String?) {
        AMPACHE("ampache"), NAVIDROME("navidrome"), GONIC("gonic"), LMS("lms"), NEXTCLOUD("nextcloud music"),
        /** A server that is none of the five and keeps the visibility. */
        OTHER("other"),
        /** A server that is none of the five and sets the visibility with every write, as Ampache does. */
        OTHER_SETTING("another");

        val setsVisibility get() = this == AMPACHE || this == OTHER_SETTING
    }

    private val web = MockWebServer()

    @Volatile var name = "Old"
    @Volatile var public = false
    val songs = CopyOnWriteArrayList(listOf("s1", "s2"))
    @Volatile var sendsType = true
    @Volatile var sendsFlag = true
    /** The server takes `public` and does nothing with it. */
    @Volatile var ignoresPublic = false
    @Volatile var deleted = false

    /** Every request, in order: the operation and what it says about the playlist. */
    val requests = CopyOnWriteArrayList<String>()
    /** The requests that change something. */
    val writes: List<String> get() = requests.filter { !it.startsWith("get") }

    /** Runs after the answer to a read was composed: what another client does between the read and the write. */
    @Volatile var afterRead: (() -> Unit)? = null
    /** Runs after a write was applied and before it is answered. */
    @Volatile var afterWrite: (() -> Unit)? = null
    /** Answers a write that was applied, when it gives an answer: the reply that is lost on the way. */
    @Volatile var replyAfterWrite: (() -> MockResponse?)? = null
    /** Answers a read instead of the playlist, when it gives an answer. */
    @Volatile var readAnswer: (() -> MockResponse?)? = null
    /** Answers a write instead of applying it, when it gives an answer. Gets the request's line. */
    @Volatile var writeAnswer: ((String) -> MockResponse?)? = null

    val url: String get() = web.url("/").toString().trimEnd('/')

    fun start() {
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer(request)
        }
        web.start()
    }

    fun stop() = web.shutdown()

    private fun answer(request: RecordedRequest): MockResponse {
        val url = request.requestUrl!!
        val operation = url.pathSegments.last().removeSuffix(".view")
        val line = StringBuilder(operation)
        for (key in listOf("name", "public", "songId", "songIdToAdd", "songIndexToRemove")) {
            val values = url.queryParameterValues(key)
            if (values.isNotEmpty()) line.append(" $key=${values.joinToString(",")}")
        }
        requests += line.toString()
        return when (operation) {
            "getPlaylist" -> readAnswer?.invoke() ?: read().also { afterRead?.invoke() }
            "updatePlaylist" -> writeAnswer?.invoke(line.toString()) ?: run {
                url.queryParameter("name")?.let { name = it }
                url.queryParameterValues("songIndexToRemove").map { it!!.toInt() }
                    .filter { kind != Kind.AMPACHE || it != 0 } // Ampache drops a parameter whose value is 0.
                    .sortedDescending().forEach { songs.removeAt(it) }
                url.queryParameterValues("songIdToAdd").forEach { songs.add(it!!) }
                val sent = url.queryParameter("public")
                if (!ignoresPublic) when {
                    kind.setsVisibility -> public = sent == "true"
                    kind == Kind.NEXTCLOUD -> Unit
                    else -> if (sent != null) public = sent == "true"
                }
                afterWrite?.invoke()
                replyAfterWrite?.invoke() ?: ok()
            }
            "createPlaylist" -> writeAnswer?.invoke(line.toString()) ?: run {
                if (url.queryParameter("playlistId") != null) {
                    songs.clear()
                    url.queryParameterValues("songId").forEach { songs.add(it!!) }
                    if (kind.setsVisibility) public = true
                }
                afterWrite?.invoke()
                replyAfterWrite?.invoke() ?: ok()
            }
            else -> ok()
        }
    }

    private fun read(): MockResponse {
        if (deleted) return failure(70)
        val entries = songs.joinToString(",") { """{"id":"$it","title":"$it"}""" }
        val flag = when {
            !sendsFlag -> ""
            kind == Kind.NEXTCLOUD -> ""","public":false"""
            (kind == Kind.NAVIDROME || kind == Kind.GONIC) && !public -> ""
            else -> ""","public":$public"""
        }
        return ok(""","playlist":{"id":"p","name":"$name","songCount":${songs.size}$flag,"entry":[$entries]}""")
    }

    fun ok(extra: String = ""): MockResponse {
        val type = kind.type.takeIf { sendsType }?.let { ""","type":"$it"""" }.orEmpty()
        return json("""{"subsonic-response":{"status":"ok","version":"1.16.1"$type$extra}}""")
    }

    fun failure(code: Int): MockResponse =
        json("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"no"}}}""")

    /** An HTTP answer with no Subsonic answer in it, as a gateway or a redirect gives. */
    fun status(code: Int): MockResponse = MockResponse.Builder().code(code).body("<html></html>").build()

    /** The request arrives and the connection ends without an answer. */
    fun noAnswer(): MockResponse = MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()

    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()
}
