package com.gesaracino.cithara.core.coroutines

import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Holds the one sanctioned scope for application-lifetime work.
 *
 * [applicationScope] is for work that must outlive a screen, for example library sync. Never use
 * `GlobalScope`: it has no owner, no exception handling and cannot be replaced in tests.
 *
 * - Lazy: the scope is created on first use, so nothing runs in `App.onCreate`.
 * - [SupervisorJob]: a failing child does not cancel its siblings or the scope.
 * - Uncaught exceptions are logged with `Log.e` and never crash the process.
 * - Test-replaceable: a component that needs a scope takes it as a constructor parameter
 *   defaulting to `AppCoroutines.applicationScope`, so tests pass a `TestScope` instead.
 *
 * Java callers use `AppCoroutines.getApplicationScope()`.
 */
object AppCoroutines {
    private const val TAG = "AppCoroutines"

    private val handler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Uncaught exception in applicationScope", throwable)
    }

    @JvmStatic
    val applicationScope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)
    }
}
