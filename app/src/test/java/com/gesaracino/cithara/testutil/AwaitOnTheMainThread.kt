package com.gesaracino.cithara.testutil

import android.os.Looper
import org.robolectric.Shadows.shadowOf

/** Runs what is posted to the main looper until [condition] holds, for an answer that comes from another thread. */
fun awaitOnTheMainThread(condition: () -> Boolean) {
    val deadline = System.nanoTime() + 10_000_000_000L
    while (true) {
        shadowOf(Looper.getMainLooper()).idle()
        if (condition()) return
        check(System.nanoTime() < deadline) { "Timed out waiting for the answer" }
        Thread.sleep(5)
    }
}
