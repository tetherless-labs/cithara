package com.gesaracino.cithara.diagnostics

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException

/**
 * Reports to the server log the streams and Media3 downloads from the server in use that went
 * wrong when opened: an error status, no answer, or a text answer (a Subsonic error) where audio
 * was expected. Media3 reads with HttpURLConnection or OkHttp underneath; this sits above both.
 * Placed below the address resolution, so it sees the address actually used. A cancelled open
 * (a skip, a seek) is left out. With the log off it only reads the setting.
 */
@UnstableApi
class ServerLogDataSource(
    private val upstream: DataSource,
    private val sink: ServerEventSink = ServerLog,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) : DataSource {

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        if (!sink.isRecording()) return upstream.open(dataSpec)
        val url = dataSpec.uri.toString()
        val address = sink.addressLabel(url) ?: return upstream.open(dataSpec)

        val start = clock()
        val length = try {
            upstream.open(dataSpec)
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            ServerErrors.forHttpStatus(e.responseCode, e.responseMessage)?.let { sink.record(url, address, it, clock() - start) }
            throw e
        } catch (e: IOException) {
            ServerErrors.noAnswer(e)?.let { sink.record(url, address, it, clock() - start) }
            throw e
        }
        val type = upstream.responseHeaders.entries.firstOrNull { (it.key as String?)?.equals("Content-Type", ignoreCase = true) == true }?.value?.firstOrNull()
        if (ServerErrors.isTextAnswer(type)) {
            sink.record(url, address, "Answered with text instead of audio ($type): probably a Subsonic error", clock() - start)
        }
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = upstream.read(buffer, offset, length)

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() = upstream.close()

    /** Wraps every data source of [upstream]. */
    class Factory(private val upstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = ServerLogDataSource(upstream.createDataSource())
    }
}
