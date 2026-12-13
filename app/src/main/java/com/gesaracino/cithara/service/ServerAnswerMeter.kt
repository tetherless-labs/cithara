package com.gesaracino.cithara.service

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter

/**
 * The bandwidth meter of the phone's player, with one addition: it remembers when playback data last
 * came from the network. A transfer that starts, or delivers bytes, is the server answering; the
 * recovery ([PlaybackRecovery]) moves the deadline of a wait on every answer, so a slow stream that
 * keeps delivering is never failed, and one that delivers nothing is.
 *
 * Everything else is delegated, so the player's bandwidth estimate is unchanged: the transfer
 * listener returned here forwards every callback to the delegate's. Only network transfers count
 * (`isNetwork`), never the streaming cache or a file. Written by loader threads, read by the main
 * thread, hence the volatile; the clock is injected ([SystemClock.elapsedRealtime] in production).
 */
@UnstableApi
class ServerAnswerMeter @JvmOverloads constructor(
    private val delegate: BandwidthMeter,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : BandwidthMeter {

    @Volatile
    private var answerAt = NONE

    /** When playback data last came from the network, null if it never did. */
    val lastAnswerAt: Long? get() = answerAt.takeIf { it != NONE }

    private val listener = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            delegate.transferListener?.onTransferInitializing(source, dataSpec, isNetwork)
        }

        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            if (isNetwork) answerAt = clock()
            delegate.transferListener?.onTransferStart(source, dataSpec, isNetwork)
        }

        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            if (isNetwork && bytesTransferred > 0) answerAt = clock()
            delegate.transferListener?.onBytesTransferred(source, dataSpec, isNetwork, bytesTransferred)
        }

        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            delegate.transferListener?.onTransferEnd(source, dataSpec, isNetwork)
        }
    }

    override fun getBitrateEstimate(): Long = delegate.bitrateEstimate

    override fun getTimeToFirstByteEstimateUs(): Long = delegate.timeToFirstByteEstimateUs

    override fun getTransferListener(): TransferListener = listener

    override fun addEventListener(eventHandler: Handler, eventListener: BandwidthMeter.EventListener) =
        delegate.addEventListener(eventHandler, eventListener)

    override fun removeEventListener(eventListener: BandwidthMeter.EventListener) =
        delegate.removeEventListener(eventListener)

    companion object {
        private const val NONE = Long.MIN_VALUE

        /** The meter of the app's players: the singleton bandwidth meter, observed. */
        @JvmStatic
        fun create(context: Context): ServerAnswerMeter =
            ServerAnswerMeter(DefaultBandwidthMeter.getSingletonInstance(context))
    }
}
