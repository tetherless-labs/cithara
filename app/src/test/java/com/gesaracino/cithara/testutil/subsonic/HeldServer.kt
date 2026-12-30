package com.gesaracino.cithara.testutil.subsonic

import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.base.ApiResponse
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import okio.BufferedSink
import retrofit2.Call
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Every read whose list only the HTTP cache keeps: the six of [CachedList] and the two similar-songs reads, which have
 * no refresh form.
 */
enum class HeldRead(private val list: CachedList?) {
    PODCASTS(CachedList.PODCASTS), NEWEST_PODCASTS(CachedList.NEWEST_PODCASTS), SHARES(CachedList.SHARES),
    MUSIC_FOLDERS(CachedList.MUSIC_FOLDERS), INDEXES(CachedList.INDEXES), MUSIC_DIRECTORY(CachedList.MUSIC_DIRECTORY),
    SIMILAR_SONGS(null), SIMILAR_SONGS_2(null);

    val hasRefresh get() = list != null

    /** The read of an opened screen or of a reconnect; [refresh]: of a pull, a Retry or a read after a change. */
    fun call(server: Subsonic, refresh: Boolean): Call<ApiResponse> = when {
        list != null -> list.call(server, refresh)
        this == SIMILAR_SONGS -> server.browsingClient.getSimilarSongs("s1", 10)
        else -> server.browsingClient.getSimilarSongs2("ar1", 10)
    }

    private val container get() = if (this == SIMILAR_SONGS) "similarSongs" else "similarSongs2"

    /** A successful answer whose one entry is named [mark]. */
    fun answer(mark: String): String = list?.answer(mark)
        ?: """{"subsonic-response":{"status":"ok","version":"1.16.1","$container":{"song":[{"id":"$mark"}]}}}"""

    /** The mark of the answer in [body], "status-..." for an answer that is not ok, null without a list. */
    fun mark(body: ApiResponse?): String? = when {
        body == null -> null
        body.subsonicResponse.status != "ok" -> "status-" + body.subsonicResponse.status
        list != null -> list.mark(body)
        this == SIMILAR_SONGS -> body.subsonicResponse.similarSongs?.songs?.singleOrNull()?.id
        else -> body.subsonicResponse.similarSongs2?.songs?.singleOrNull()?.id
    }

    /**
     * What the cache alone answers, for a device without a network: the mark, "none" (nothing is kept), or
     * "kept-without-list(code)" (the kept answer names no entry: a failure, or an empty list).
     */
    fun stored(server: Subsonic): String {
        val response = call(server, refresh = false).execute()
        check(response.raw().networkResponse == null) { "the answer came from the server" }
        if (response.code() == 504) return "none"
        return mark(response.body()) ?: "kept-without-list(${response.code()})"
    }
}

/** One planned answer: the server says when the request [arrived], and holds the headers, then half of the body. */
@OptIn(ExperimentalOkHttpApi::class)
class Planned(
    private val body: String,
    private val code: Int = 200,
    private val headers: Map<String, String> = emptyMap(),
    private val holdBody: Boolean = false,
    private val cut: Boolean = false,
    private val cutHeldBody: Boolean = false,
) {
    val arrived = CountDownLatch(1)
    val halfSent = CountDownLatch(1)
    private val headersMayGo = CountDownLatch(1)
    private val restMayGo = CountDownLatch(1)

    fun answer() = headersMayGo.countDown()
    fun finishBody() = restMayGo.countDown()

    fun response(): MockResponse {
        arrived.countDown()
        check(headersMayGo.await(20, TimeUnit.SECONDS)) { "never released" }
        val answer = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json")
        headers.forEach { (name, value) -> answer.addHeader(name, value) }
        when {
            code == 304 -> Unit
            cut -> answer.body(body).socketPolicy(SocketPolicy.DisconnectDuringResponseBody)
            holdBody -> (if (cutHeldBody) answer.socketPolicy(SocketPolicy.DisconnectAtEnd) else answer).body(held())
            else -> answer.body(body)
        }
        return answer.build()
    }

    /** Half of the body, then the rest when the test lets it go; [cutHeldBody] announces more than is sent. */
    private fun held() = object : MockResponseBody {
        override val contentLength = body.toByteArray().size.toLong() + if (cutHeldBody) 10 else 0
        override fun writeTo(sink: BufferedSink) {
            val bytes = body.toByteArray()
            sink.write(bytes, 0, bytes.size / 2)
            sink.flush()
            halfSent.countDown()
            check(restMayGo.await(20, TimeUnit.SECONDS)) { "body never finished" }
            sink.write(bytes, bytes.size / 2, bytes.size - bytes.size / 2)
            sink.flush()
        }
    }
}

/** Gives each request the next planned answer. */
@OptIn(ExperimentalOkHttpApi::class)
class HeldDispatcher : Dispatcher() {
    val plan = LinkedBlockingQueue<Planned>()
    override fun dispatch(request: RecordedRequest): MockResponse =
        checkNotNull(plan.poll(5, TimeUnit.SECONDS)) { "no answer planned" }.response()
}

/** A request on a thread of its own: what the caller got, or "failed". */
class Running(call: Call<ApiResponse>, read: HeldRead) {
    private val result = CompletableFuture<String>()

    init {
        Thread {
            try {
                val response = call.execute()
                result.complete(read.mark(response.body()) ?: "no-list(${response.code()})")
            } catch (e: java.io.IOException) {
                result.complete("failed")
            } catch (e: Throwable) {
                result.completeExceptionally(e)
            }
        }.start()
    }

    fun await(): String = result.get(20, TimeUnit.SECONDS)
}
