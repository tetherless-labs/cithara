package com.gesaracino.cithara.database

import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import org.junit.Assert.assertTrue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Reads the current value of a LiveData. With `InstantTaskExecutorRule` the observer runs on the
 * calling thread, and Room delivers the query result from its own executor, so wait for it.
 */
/**
 * Upper bound of every wait on background work in the shared tests. These tests run on the JVM and
 * on an Android 7 emulator under load, where a wait that takes well under a second on a quiet
 * machine can take ten times as long. It is only an upper bound: a test returns as soon as the
 * condition holds, so a healthy run is not slower, and the assertions after the wait are unchanged.
 */
internal const val DEVICE_WAIT_MILLIS = 30_000L
internal const val DEVICE_WAIT_SECONDS = 30L

internal fun <T> LiveData<T>.getOrAwaitValue(timeoutSeconds: Long = DEVICE_WAIT_SECONDS): T {
    var value: T? = null
    val latch = CountDownLatch(1)
    val observer = Observer<T> {
        value = it
        latch.countDown()
    }
    observeForever(observer)
    try {
        assertTrue(
            "LiveData did not emit within $timeoutSeconds seconds",
            latch.await(timeoutSeconds, TimeUnit.SECONDS)
        )
    } finally {
        removeObserver(observer)
    }
    @Suppress("UNCHECKED_CAST")
    return value as T
}
