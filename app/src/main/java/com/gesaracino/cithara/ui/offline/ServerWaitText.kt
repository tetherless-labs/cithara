package com.gesaracino.cithara.ui.offline

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.database.AppDatabase
import java.util.concurrent.Executors
import java.util.function.Consumer

/**
 * What a tap says when its request has not been answered for a moment (Continue listening, an album's
 * Download) and nothing from the phone can do the job: the cause is the device (no network: the usual
 * offline text) or a server that does not answer yet (named, and the tap keeps waiting). Pure part:
 * [of]; [load] adds the live status and the server's name.
 */
object ServerWaitText {
    data class Text(@StringRes val res: Int, val takesName: Boolean)

    // Lazy: the pure part must work in a plain JVM test, where there is no main looper.
    private val executor by lazy { Executors.newSingleThreadExecutor() }
    private val main by lazy { Handler(Looper.getMainLooper()) }

    fun of(status: ConnectionStatus, serverName: String?): Text = when {
        status == ConnectionStatus.NoNetwork -> Text(R.string.action_needs_server_offline, false)
        serverName != null -> Text(R.string.server_not_answering_yet, true)
        else -> Text(R.string.server_not_answering_yet_no_name, false)
    }

    /** The text for right now, given to [onText] on the main thread. The server table is read off it. */
    @JvmStatic
    fun load(context: Context, onText: Consumer<CharSequence>) {
        val appContext = context.applicationContext
        executor.execute {
            val text = try {
                val name = activeServerNameNow()
                val of = of(NetworkGraph.offlineMode.currentStatus(), name)
                if (of.takesName) appContext.getString(of.res, name) else appContext.getString(of.res)
            } catch (e: RuntimeException) {
                appContext.getString(R.string.server_not_answering_yet_no_name)
            }
            main.post { onText.accept(text) }
        }
    }

    /** Reads the server table: off the main thread only. */
    @OptIn(markerClass = [UnstableApi::class])
    private fun activeServerNameNow(): String? =
        OfflineStatusChip.nameOf(AppDatabase.getInstance().serverDao().getAllSync())
}
