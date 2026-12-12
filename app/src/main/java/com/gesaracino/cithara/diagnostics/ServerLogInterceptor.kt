package com.gesaracino.cithara.diagnostics

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * Application interceptor that reports the requests to the server in use that went wrong to the
 * server log: an error status, a Subsonic `status="failed"` answer (it comes with HTTP 200), or no
 * answer at all. Answers from the HTTP cache (also the synthetic 504 of the offline interceptor)
 * and cancelled calls are not the server's and are left out. The response reaches the caller
 * untouched: the body is only peeked, and only for JSON or XML answers.
 *
 * With the log off it only reads the setting and passes the request on.
 */
class ServerLogInterceptor @JvmOverloads constructor(
    private val sink: ServerEventSink = ServerLog,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!sink.isRecording()) return chain.proceed(request)
        val url = request.url.toString()
        val address = sink.addressLabel(url) ?: return chain.proceed(request)

        val start = clock()
        val response = try {
            chain.proceed(request)
        } catch (e: IOException) {
            if (!chain.call().isCanceled()) {
                ServerErrors.noAnswer(e)?.let { sink.record(url, address, it, clock() - start) }
            }
            throw e
        }
        if (response.networkResponse == null) return response

        val result = ServerErrors.forHttpStatus(response.code, response.message) ?: subsonicFailure(response)
        if (result != null) sink.record(url, address, result, clock() - start)
        return response
    }

    // Navidrome puts "status" first, so a short peek tells; only a failed answer is read further.
    private fun subsonicFailure(response: Response): String? {
        val type = response.header("Content-Type") ?: response.body.contentType()?.toString()
        if (!ServerErrors.isTextAnswer(type)) return null
        return try {
            val start = response.peekBody(SHORT_PEEK).string()
            if (!start.contains("failed")) return null
            ServerErrors.subsonicFailure(response.peekBody(LONG_PEEK).string())
        } catch (e: IOException) {
            null
        }
    }

    private companion object {
        const val SHORT_PEEK = 512L
        const val LONG_PEEK = 8192L
    }
}
