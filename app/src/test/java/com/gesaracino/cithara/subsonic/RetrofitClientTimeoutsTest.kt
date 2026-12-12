package com.gesaracino.cithara.subsonic

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** REQ-011 (REM-101): the client built by [RetrofitClient] has the connect, read, write and call timeouts of the plan. */
@RunWith(AndroidJUnit4::class)
class RetrofitClientTimeoutsTest {
    @get:Rule
    val subsonic = SubsonicClientRule({ "http://127.0.0.1:1" })

    @Test
    fun builtClientHasTheApiTimeouts() {
        val http = RetrofitClient(subsonic.client()).retrofit.callFactory() as OkHttpClient
        assertEquals(10_000, http.connectTimeoutMillis)
        assertEquals(20_000, http.readTimeoutMillis)
        assertEquals(20_000, http.writeTimeoutMillis)
        assertEquals(120_000, http.callTimeoutMillis)
    }
}
