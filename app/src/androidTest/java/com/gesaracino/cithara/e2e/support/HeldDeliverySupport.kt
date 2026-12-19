package com.gesaracino.cithara.e2e.support

import android.os.SystemClock
import com.gesaracino.cithara.App
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import retrofit2.Call

/*
 * Shared by the end-to-end cases of REM-007 that hold a delivery on the fault proxy (E2E022HeldDeliveryTest, E2E023ProcessKillTest):
 * the app's own client as a server-side reader and writer of one song's star and rating, and a poll. Test-only; synthetic dataset
 * songs of tools/api-compat/dataset/spec.yaml; nothing here prints an address, a credential or an item title.
 */

/** The server side of a held-delivery case: the app's own client, signed in as the run's account by the [Provisioner]. */
internal class HeldDeliveryApi {
    private val client get() = App.getSubsonicClientInstance(false)

    private class Answer(val http: Int, val body: SubsonicResponse?) {
        val ok: Boolean get() = http in 200..299 && body?.status == ResponseStatus.OK
        fun shape(): String = "HTTP $http, status ${body?.status}, error code ${body?.error?.code}"
    }

    private fun call(call: Call<ApiResponse>): Answer {
        val response = try {
            call.execute()
        } catch (first: java.io.IOException) {
            Thread.sleep(2_000)
            call.clone().execute()
        }
        return Answer(response.code(), response.body()?.subsonicResponse)
    }

    private fun read(call: Call<ApiResponse>, what: String): SubsonicResponse {
        val answer = call(call)
        if (!answer.ok) throw AssertionError("$what failed: ${answer.shape()}")
        return answer.body!!
    }

    fun song(title: String): Child {
        val found = read(client.searchingClient.search3(title, 20, 0, 0, 0, 0, 0), "the song search").searchResult3?.songs
        return found?.firstOrNull { it.title == title } ?: throw AssertionError("the dataset song is not on the server")
    }

    fun songRating(id: String): Int? = read(client.browsingClient.getSong(id), "the song").song?.userRating

    fun setRating(id: String, rating: Int) {
        call(client.mediaAnnotationClient.setRating(id, rating))
    }

    fun isStarred(songId: String): Boolean =
        read(client.albumSongListClient.getStarred2(), "the starred items").starred2?.songs.orEmpty().any { it.id == songId }

    fun setStarred(songId: String, starred: Boolean) {
        val star = client.mediaAnnotationClient
        call(if (starred) star.star(songId, null, null) else star.unstar(songId, null, null))
    }

    fun deleteStationsNamed(name: String) {
        val radio = client.internetRadioClient
        read(radio.getInternetRadioStations(), "the station list").internetRadioStations?.internetRadioStations.orEmpty()
            .filter { it.name == name }.forEach { call(radio.deleteInternetRadioStation(it.id!!)) }
    }

    fun ping(): Boolean = call(client.systemClient.ping()).ok
}

/** Polls [condition] every 250 ms for [seconds] seconds (a throw counts as "not yet"); fails with [what]. */
internal fun awaitHeld(what: String, seconds: Long, condition: () -> Boolean) {
    val deadline = SystemClock.elapsedRealtime() + seconds * 1000
    while (true) {
        if (runCatching(condition).getOrDefault(false)) return
        if (SystemClock.elapsedRealtime() > deadline) throw AssertionError("timed out after $seconds s waiting for $what")
        Thread.sleep(250)
    }
}

/** The dataset songs the two classes use (not the ones the integration suites use, INTEG-025). */
internal object HeldDeliverySongs {
    const val RATED = "Closing Shift"
    const val LIKED = "Thaw"
}
