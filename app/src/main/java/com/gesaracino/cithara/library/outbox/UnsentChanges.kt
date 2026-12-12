package com.gesaracino.cithara.library.outbox

import android.os.Handler
import android.os.Looper
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.outbox.ServerMutationDao
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.function.Consumer

/**
 * How many changes made on this phone have not reached a server yet (outbox rows, likes and
 * plays). Used to say what a sign-out, an identity edit or a delete would discard or keep.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class UnsentChanges(
    private val dao: () -> ServerMutationDao = { AppDatabase.getInstance().serverMutationDao() },
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
) {
    /** Counted on the I/O dispatcher, never on the caller's thread. */
    suspend fun count(serverId: String): Int = withContext(dispatchers.io) { dao().countUnsent(serverId) }

    /**
     * For Java screens: delivers the count on the main thread. The caller must check that its
     * screen is still there (`isAdded()`) before using it. A failed count reads as 0.
     */
    fun countAsync(serverId: String?, callback: Consumer<Int>) {
        if (serverId == null) {
            Handler(Looper.getMainLooper()).post { callback.accept(0) }
            return
        }
        AppCoroutines.applicationScope.launch {
            val n = try {
                count(serverId)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                0
            }
            withContext(dispatchers.main) { callback.accept(n) }
        }
    }

    companion object {
        @JvmField
        val shared = UnsentChanges()
    }
}
