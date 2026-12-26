package com.gesaracino.cithara.testutil.subsonic

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.gesaracino.cithara.App
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.utils.CacheUtil
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import retrofit2.Call
import retrofit2.Response

/**
 * The lists that only the HTTP cache holds, each as the app reads it: the plain read of an opened screen, the refresh of a
 * pull, and an answer whose one entry is named [answer]'s mark, so that two answers can be told apart.
 */
enum class CachedList(val operation: String) {
    PODCASTS("getPodcasts") {
        override fun call(server: Subsonic, refresh: Boolean): Call<ApiResponse> =
            if (refresh) server.podcastClient.getPodcastsForRefresh(true, null)
            else server.podcastClient.getPodcasts(true, null)

        override fun members(mark: String) =
            """"podcasts":{"channel":[{"id":"ch-$mark","title":"$mark","episode":[]}]}"""

        override fun mark(response: ApiResponse) =
            response.subsonicResponse.podcasts?.channels?.singleOrNull()?.title
    },
    NEWEST_PODCASTS("getNewestPodcasts") {
        override fun call(server: Subsonic, refresh: Boolean): Call<ApiResponse> =
            if (refresh) server.podcastClient.getNewestPodcastsForRefresh(20)
            else server.podcastClient.getNewestPodcasts(20)

        override fun members(mark: String) = """"newestPodcasts":{"episode":[{"id":"$mark"}]}"""

        override fun mark(response: ApiResponse) =
            response.subsonicResponse.newestPodcasts?.episodes?.singleOrNull()?.id
    },
    SHARES("getShares") {
        override fun call(server: Subsonic, refresh: Boolean): Call<ApiResponse> =
            if (refresh) server.sharingClient.getSharesForRefresh() else server.sharingClient.getShares()

        override fun members(mark: String) = """"shares":{"share":[{"id":"$mark"}]}"""

        override fun mark(response: ApiResponse) = response.subsonicResponse.shares?.shares?.singleOrNull()?.id
    },
    MUSIC_FOLDERS("getMusicFolders") {
        override fun call(server: Subsonic, refresh: Boolean): Call<ApiResponse> =
            if (refresh) server.browsingClient.getMusicFoldersForRefresh() else server.browsingClient.getMusicFolders()

        override fun members(mark: String) = """"musicFolders":{"musicFolder":[{"id":"1","name":"$mark"}]}"""

        override fun mark(response: ApiResponse) =
            response.subsonicResponse.musicFolders?.musicFolders?.singleOrNull()?.name
    },
    INDEXES("getIndexes") {
        override fun call(server: Subsonic, refresh: Boolean): Call<ApiResponse> =
            if (refresh) server.browsingClient.getIndexesForRefresh("1", null)
            else server.browsingClient.getIndexes("1", null)

        override fun members(mark: String) = """"indexes":{"index":[{"name":"$mark"}]}"""

        override fun mark(response: ApiResponse) = response.subsonicResponse.indexes?.indices?.singleOrNull()?.name
    },
    MUSIC_DIRECTORY("getMusicDirectory") {
        override fun call(server: Subsonic, refresh: Boolean): Call<ApiResponse> =
            if (refresh) server.browsingClient.getMusicDirectoryForRefresh("d1")
            else server.browsingClient.getMusicDirectory("d1")

        override fun members(mark: String) = """"directory":{"id":"d1","name":"$mark","child":[]}"""

        override fun mark(response: ApiResponse) = response.subsonicResponse.directory?.name
    };

    abstract fun call(server: Subsonic, refresh: Boolean): Call<ApiResponse>

    abstract fun members(mark: String): String

    abstract fun mark(response: ApiResponse): String?

    /** A successful answer of this read, as the server sends it. */
    fun answer(mark: String): String = """{"subsonic-response":{"status":"ok","version":"1.16.1",${members(mark)}}}"""

    /** The mark in the answer that [server] reads from the server, as a refresh when [refresh]. */
    fun read(server: Subsonic, refresh: Boolean = false): String? = markOf(call(server, refresh).execute())

    /**
     * The mark in the answer that the HTTP cache gives [server] by itself, or null when it has none (the synthetic 504
     * of `only-if-cached`). The device must be offline ([isDeviceOnline]).
     */
    fun stored(server: Subsonic): String? {
        check(!CacheUtil.isConnected()) { "the device counts as online" }
        val response = call(server, refresh = false).execute()
        assertNull("the answer came from the server", response.raw().networkResponse)
        if (response.code() == 504) return null
        assertEquals(200, response.code())
        return checkNotNull(markOf(response)) { "the stored answer of $operation is not complete" }
    }

    /** The mark in the answer of [response], or null when it is not a successful answer of this list. */
    fun markOf(response: Response<ApiResponse>): String? = response.body()?.let { mark(it) }

    companion object {
        fun of(operation: String): CachedList? = values().firstOrNull { it.operation == operation }
    }
}

/** Answers every read of a [CachedList] with the list that carries the mark [mark] gives for the request. */
@OptIn(ExperimentalOkHttpApi::class)
open class CachedListDispatcher(private val mark: (RecordedRequest) -> String) : Dispatcher() {
    override fun dispatch(request: RecordedRequest): MockResponse {
        val list = checkNotNull(CachedList.of(request.requestUrl!!.pathSegments.last())) { "not a stored list" }
        return MockResponse.Builder().addHeader("Content-Type", "application/json").body(list.answer(mark(request))).build()
    }
}

/**
 * Gives the device a network that declares internet, or takes it away: what `CacheUtil.offlineInterceptor` asks.
 * `SubsonicClientRule` puts the previous state back.
 */
fun isDeviceOnline(online: Boolean) {
    val manager = App.getContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val capabilities = ShadowNetworkCapabilities.newInstance()
    if (online) shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
    shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
    assertEquals("the connectivity shadow did not change", online, CacheUtil.isConnected())
}
