package com.gesaracino.cithara.perf

import android.os.Bundle
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.library.album.albumPageCall
import com.gesaracino.cithara.library.album.fakeAlbum
import com.gesaracino.cithara.library.remote.LibraryApi
import com.gesaracino.cithara.library.album.scanCall
import com.gesaracino.cithara.subsonic.base.ApiResponse
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assume
import retrofit2.Call

/*
 * Support for the synthetic large-library performance tests (P7-T4, D-7). They are opt-in
 * (`-Pandroid.testInstrumentationRunnerArguments.perf=true`), instrumented only, and **never fail
 * on a budget miss**: a budget is a target, so a miss is a finding that is logged and reported.
 * They fail only on functional errors, such as a wrong row count. All data is fake and generated
 * on demand, in pages, so no 50 000-object list is ever held at once.
 */

internal const val PERF_TAG = "PerfBudget"

/** Skips the calling test unless the run was started with the `perf=true` instrumentation argument. */
internal fun assumePerfEnabled() {
    Assume.assumeTrue(
        "performance tests are opt-in: pass -Pandroid.testInstrumentationRunnerArguments.perf=true",
        InstrumentationRegistry.getArguments().getString("perf") == "true",
    )
}

/**
 * Reports one measurement: a `Log.i("PerfBudget", ...)` line (read it with `adb logcat -s PerfBudget`)
 * and an instrumentation status bundle (printed by `am instrument` as `INSTRUMENTATION_STATUS`).
 *
 * @param name the measurement, for example `catalogue_sync_50k`
 * @param measured the figures, already formatted as `key=value`
 * @param budgetMs the budget in milliseconds (or null), compared with [measuredMs]
 */
internal fun reportPerf(name: String, measured: String, measuredMs: Long? = null, budgetMs: Long? = null, extra: String = "") {
    val verdict = if (measuredMs != null && budgetMs != null) " budget_ms=$budgetMs within=${measuredMs <= budgetMs}" else ""
    val line = "$name $measured$verdict${if (extra.isEmpty()) "" else " $extra"}"
    Log.i(PERF_TAG, line)
    InstrumentationRegistry.getInstrumentation().sendStatus(
        0,
        Bundle().apply {
            putString("perf_$name", line)
            putString("stream", "\n$PERF_TAG $line")
        },
    )
}

/** Same as [reportPerf] for a size in megabytes. */
internal fun reportPerfMb(name: String, measured: String, megabytes: Double, budgetMb: Double) {
    val line = "$name $measured budget_mb=${"%.0f".format(budgetMb)} within=${megabytes <= budgetMb}"
    Log.i(PERF_TAG, line)
    InstrumentationRegistry.getInstrumentation().sendStatus(
        0,
        Bundle().apply {
            putString("perf_$name", line)
            putString("stream", "\n$PERF_TAG $line")
        },
    )
}

internal fun nanosToMs(nanos: Long): Long = nanos / 1_000_000

/** `min/median/max` of [values] (milliseconds, one decimal). */
internal fun minMedianMax(values: List<Long>): String {
    require(values.isNotEmpty())
    val sorted = values.sorted()
    fun ms(nanos: Long) = "%.1f".format(nanos / 1_000_000.0)
    return "${ms(sorted.first())}/${ms(sorted[sorted.size / 2])}/${ms(sorted.last())}"
}

/**
 * A server with [totalAlbums] albums, answered page by page from memory. Every page is generated
 * when it is requested (the generation time is counted in [generationNanos] and reported
 * separately), so the whole catalogue never exists as one list.
 */
internal class GeneratedCatalogueApi(
    private val totalAlbums: Int,
    private val token: String = "token-1",
) : LibraryApi {
    /** `System.nanoTime()` at the start of every `getAlbumList2` request, in order. */
    val requestStarts = CopyOnWriteArrayList<Long>()
    val offsets = CopyOnWriteArrayList<Int>()

    @Volatile
    var generationNanos = 0L
        private set

    override fun albumList2(type: String, size: Int, offset: Int, musicFolderId: String?): Call<ApiResponse> {
        requestStarts += System.nanoTime()
        offsets += offset
        val start = System.nanoTime()
        val page = (offset until minOf(offset + size, totalAlbums)).map { fakeAlbum(albumId(it)) }
        generationNanos += System.nanoTime() - start
        return albumPageCall(page)
    }

    override fun albumList2ByYear(fromYear: Int, toYear: Int, size: Int, musicFolderId: String?): Call<ApiResponse> = throw UnsupportedOperationException()
    override fun scanStatus(): Call<ApiResponse> = scanCall(scanning = false, lastScan = token)
    override fun album(id: String): Call<ApiResponse> = throw UnsupportedOperationException()
    override fun artists(musicFolderId: String?): Call<ApiResponse> = throw UnsupportedOperationException()
    override fun artist(id: String): Call<ApiResponse> = throw UnsupportedOperationException()
    override fun starred2(): Call<ApiResponse> = throw UnsupportedOperationException()

    companion object {
        fun albumId(index: Int) = "album-%06d".format(index)
    }
}
