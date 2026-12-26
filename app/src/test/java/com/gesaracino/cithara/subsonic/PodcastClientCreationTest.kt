package com.gesaracino.cithara.subsonic

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * A pull of the podcast lists asks for the client of one server from two threads at once. Both must get the same one:
 * each client opens its own HTTP cache on the same directory, and one that opens it while the other writes a list can
 * remove that list.
 */
@RunWith(AndroidJUnit4::class)
class PodcastClientCreationTest {
    @get:Rule
    val subsonic = SubsonicClientRule({ "http://127.0.0.1:1" })

    @Test
    fun twoThreadsThatAskAtOnceForThePodcastClientGetTheSameOne() {
        val threads = Executors.newFixedThreadPool(2)
        try {
            // Many new servers: that the two overlap is very likely each time, but not certain.
            repeat(50) {
                val server = subsonic.client()
                val together = CyclicBarrier(2)
                val (first, second) = List(2) {
                    threads.submit<Any> {
                        together.await(10, TimeUnit.SECONDS)
                        server.podcastClient
                    }
                }.map { it.get(10, TimeUnit.SECONDS) }
                assertSame(first, second)
            }
        } finally {
            threads.shutdownNow()
        }
    }
}
