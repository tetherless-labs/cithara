package com.gesaracino.cithara.service

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Message
import androidx.core.content.ContextCompat
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken

/**
 * Test-only: the logic of [RemoteControllerService], loaded in the `:remote` process by a class loader over the test and
 * the app APKs. Connects a public Media3 controller to the session whose token it is sent and sends every event the
 * controller is told back to the sender as one message with the same short string the in-process observers record.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class RemoteControllerCore(private val context: Context) : Handler.Callback {
    private var controller: MediaController? = null

    override fun handleMessage(msg: Message): Boolean {
        when (msg.what) {
            1 -> connect(msg) // MSG_CONNECT
            3 -> controller?.release() // MSG_RELEASE
        }
        return true
    }

    private fun connect(msg: Message) {
        val reply = msg.replyTo ?: return
        msg.data.classLoader = SessionToken::class.java.classLoader
        val token = SessionToken.fromBundle(msg.data.getBundle("token")!!) // KEY_TOKEN
        fun send(event: String) = reply.send(Message.obtain(null, 2).apply { data = Bundle().apply { putString("event", event) } })
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            val c = future.get()
            controller = c
            c.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) = send("state:$playbackState")
                override fun onPlayerError(error: PlaybackException) = send("onError:${error.message}/${error.errorCode}")
                override fun onPlayerErrorChanged(error: PlaybackException?) =
                    send(if (error == null) "changed:null" else "changed:${error.message}/${error.errorCode}")
            })
            send("connected")
        }, ContextCompat.getMainExecutor(context))
    }
}
