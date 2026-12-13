package com.gesaracino.cithara.service

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock

/** What counts as the server answering (the deadline of a wait moves on it), and that nothing else changes. */
@RunWith(AndroidJUnit4::class)
class ServerAnswerMeterTest {

    private class Recorder : BandwidthMeter {
        val calls = mutableListOf<String>()
        override fun getBitrateEstimate() = 1234L
        override fun getTimeToFirstByteEstimateUs() = 5678L
        override fun getTransferListener(): TransferListener = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) { calls += "init:$isNetwork" }
            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) { calls += "start:$isNetwork" }
            override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) { calls += "bytes:$isNetwork:$bytesTransferred" }
            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) { calls += "end:$isNetwork" }
        }
        override fun addEventListener(eventHandler: android.os.Handler, eventListener: BandwidthMeter.EventListener) { calls += "add" }
        override fun removeEventListener(eventListener: BandwidthMeter.EventListener) { calls += "remove" }
    }

    private var now = 500L
    private val delegate = Recorder()
    private val meter = ServerAnswerMeter(delegate) { now }
    private val source = mock<DataSource>()
    private val spec = DataSpec(Uri.parse("http://server/stream"))

    @Test
    fun noAnswerYet() {
        assertNull(meter.lastAnswerAt)
    }

    @Test
    fun aNetworkTransferThatStartsIsAnAnswer() {
        meter.transferListener.onTransferStart(source, spec, true)
        assertEquals(500L, meter.lastAnswerAt)
    }

    @Test
    fun networkBytesMoveTheAnswer() {
        meter.transferListener.onTransferStart(source, spec, true)
        now = 900
        meter.transferListener.onBytesTransferred(source, spec, true, 16_000)
        assertEquals(900L, meter.lastAnswerAt)
    }

    @Test
    fun zeroBytesAndOtherEventsAreNotAnAnswer() {
        meter.transferListener.onTransferInitializing(source, spec, true)
        meter.transferListener.onBytesTransferred(source, spec, true, 0)
        meter.transferListener.onTransferEnd(source, spec, true)
        assertNull(meter.lastAnswerAt)
    }

    @Test
    fun theCacheAndFilesAreNotTheServer() {
        meter.transferListener.onTransferStart(source, spec, false)
        meter.transferListener.onBytesTransferred(source, spec, false, 16_000)
        assertNull(meter.lastAnswerAt)
    }

    @Test
    fun everyCallbackIsForwardedToTheDelegate() {
        val listener = meter.transferListener
        listener.onTransferInitializing(source, spec, true)
        listener.onTransferStart(source, spec, true)
        listener.onBytesTransferred(source, spec, true, 10)
        listener.onBytesTransferred(source, spec, false, 0)
        listener.onTransferEnd(source, spec, false)
        assertEquals(listOf("init:true", "start:true", "bytes:true:10", "bytes:false:0", "end:false"), delegate.calls)
    }

    @Test
    fun theRestIsDelegated() {
        assertEquals(1234L, meter.bitrateEstimate)
        assertEquals(5678L, meter.timeToFirstByteEstimateUs)
        val eventListener = BandwidthMeter.EventListener { _, _, _ -> }
        meter.addEventListener(android.os.Handler(android.os.Looper.getMainLooper()), eventListener)
        meter.removeEventListener(eventListener)
        assertEquals(listOf("add", "remove"), delegate.calls)
        assertSame("one listener for the whole life of the meter", meter.transferListener, meter.transferListener)
    }
}
