package com.gesaracino.cithara.testutil.network

import android.os.Looper
import com.bumptech.glide.Glide
import com.gesaracino.cithara.App
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Requests made with the app's own clients, waited for on the calling (main) thread. */
object AppRequests {
    /** Loads [url] with the app's image loader and its client; null when it arrived, the failure otherwise. */
    fun loadCover(url: String): Throwable? {
        val target = Glide.with(App.getContext()).asFile().load(url).submit()
        return try {
            onAnotherThread { target.get(30, TimeUnit.SECONDS) }
            null
        } catch (e: ExecutionException) {
            e.cause ?: e
        }
    }

    /** Runs [work] on another thread and keeps the main looper going until it ends. */
    fun <T> onAnotherThread(work: () -> T): T {
        val executor = Executors.newSingleThreadExecutor()
        try {
            val result = executor.submit<T> { work() }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
            while (!result.isDone) {
                check(System.nanoTime() < deadline) { "the request did not end" }
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            return result.get()
        } finally {
            executor.shutdownNow()
        }
    }
}
