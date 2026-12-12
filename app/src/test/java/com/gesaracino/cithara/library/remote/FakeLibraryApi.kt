package com.gesaracino.cithara.library.remote

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Timeout
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

/** Fake [Call] that answers [enqueue] synchronously with [response] or [failure], or never. */
class FakeCall(
    private val response: Response<ApiResponse>? = null,
    private val failure: Throwable? = null,
) : Call<ApiResponse> {
    var cancelCalls = 0
        private set
    private var executed = false

    override fun enqueue(callback: Callback<ApiResponse>) {
        executed = true
        when {
            failure != null -> callback.onFailure(this, failure)
            response != null -> callback.onResponse(this, response)
            // Neither: never calls back, so the request stays pending until cancelled.
        }
    }

    override fun execute(): Response<ApiResponse> = throw UnsupportedOperationException()
    override fun isExecuted(): Boolean = executed
    override fun cancel() {
        cancelCalls++
    }

    override fun isCanceled(): Boolean = cancelCalls > 0
    override fun clone(): Call<ApiResponse> = FakeCall(response, failure)
    override fun request(): Request = REQUEST
    override fun timeout(): Timeout = Timeout.NONE
}

/** Fake [LibraryApi] returning the same [call] for every request, and recording the arguments. */
class FakeLibraryApi(private val call: Call<ApiResponse>) : LibraryApi {
    var genreSyncCalls = 0
        private set
    var playlistSyncCalls = 0
        private set
    override fun genresForSync(): Call<ApiResponse> { genreSyncCalls++; return call }
    override fun playlistsForSync(): Call<ApiResponse> { playlistSyncCalls++; return call }
    override fun bookmarks() = call
    override fun createBookmark(id: String, position: Long) = call
    override fun deleteBookmark(id: String) = call
    var lastAlbumListArgs: List<Any?>? = null
        private set

    override fun albumList2(type: String, size: Int, offset: Int, musicFolderId: String?): Call<ApiResponse> {
        lastAlbumListArgs = listOf(type, size, offset, musicFolderId)
        return call
    }

    var lastAlbumListByYearArgs: List<Any?>? = null
        private set

    override fun albumList2ByYear(fromYear: Int, toYear: Int, size: Int, musicFolderId: String?): Call<ApiResponse> {
        lastAlbumListByYearArgs = listOf(fromYear, toYear, size, musicFolderId)
        return call
    }

    override fun album(id: String): Call<ApiResponse> = call
    override fun scanStatus(): Call<ApiResponse> = call

    var lastArtistsFolder: String? = null
        private set
    var lastArtistId: String? = null
        private set

    override fun artists(musicFolderId: String?): Call<ApiResponse> {
        lastArtistsFolder = musicFolderId
        return call
    }

    override fun artist(id: String): Call<ApiResponse> {
        lastArtistId = id
        return call
    }

    var starred2Calls = 0
        private set

    override fun starred2(): Call<ApiResponse> {
        starred2Calls++
        return call
    }
}

private val REQUEST: Request = Request.Builder().url("http://localhost/rest/test").build()

/** A raw OkHttp response, optionally marked as served by the network. */
fun rawResponse(code: Int = 200, fromNetwork: Boolean = true): okhttp3.Response {
    fun base() = okhttp3.Response.Builder()
        .request(REQUEST)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("test")
    val builder = base()
    if (fromNetwork) builder.networkResponse(base().build())
    return builder.build()
}

fun okApiResponse(configure: SubsonicResponse.() -> Unit = {}): ApiResponse =
    ApiResponse().apply {
        subsonicResponse = SubsonicResponse().apply {
            status = ResponseStatus.OK
            configure()
        }
    }

fun failedApiResponse(code: Int?): ApiResponse =
    ApiResponse().apply {
        subsonicResponse = SubsonicResponse().apply {
            status = ResponseStatus.FAILED
            error = com.gesaracino.cithara.subsonic.models.Error().also { it.code = code }
        }
    }

fun successCall(body: ApiResponse?, fromNetwork: Boolean = true): FakeCall =
    FakeCall(response = Response.success(body, rawResponse(200, fromNetwork)))

fun httpErrorCall(code: Int): FakeCall =
    FakeCall(
        response = Response.error(
            "{}".toResponseBody("application/json".toMediaType()),
            rawResponse(code),
        ),
    )
