package com.gesaracino.cithara.testutil.network

import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.gesaracino.cithara.App
import com.gesaracino.cithara.glide.IPv6StringLoader
import com.gesaracino.cithara.subsonic.RetrofitClient
import okhttp3.OkHttpClient
import okhttp3.Request
import org.mockito.kotlin.mock

/** The HTTP clients as the app builds them, for a test that must change one limit or a name with `newBuilder()`. */
object AppClients {
    /** The client of the API requests of the server in use. */
    fun api(): OkHttpClient =
        RetrofitClient(App.getSubsonicClientInstance(false)).retrofit.callFactory() as OkHttpClient

    /** The client of the covers. */
    fun covers(): OkHttpClient {
        val loader = IPv6StringLoader.Factory().build(mock<MultiModelLoaderFactory>())
        return loader.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(loader) as OkHttpClient
    }

    /** A GET of [url] with [client]; the status code. */
    fun get(client: OkHttpClient, url: String): Int = AppRequests.onAnotherThread {
        client.newCall(Request.Builder().url(url).build()).execute().use { it.code }
    }
}
