package com.gesaracino.cithara.library.server

import android.content.SharedPreferences
import androidx.annotation.Keep
import androidx.lifecycle.LiveData
import androidx.lifecycle.asLiveData
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Exposes the active server id (the `server_id` preference) as a [StateFlow], a [LiveData] and a
 * plain getter, without touching any of the code that writes the preference.
 *
 * Behaviour contract:
 * - **Strong listener reference.** `SharedPreferences` holds its listeners weakly, so the
 *   [SharedPreferences.OnSharedPreferenceChangeListener] is kept in a field of this class. It is
 *   registered in `init` and lives as long as this observer. It is registered before the initial
 *   value is read, so no write can fall between the two and leave [serverId] stale.
 * - **The field must survive R8.** Nothing reads that field except [close], which the app never
 *   calls, so R8 treats it as write-only and removes it from release builds. The listener is then
 *   reachable only through the weak reference and is garbage-collected, and [serverId] stops
 *   updating (it stays `null` after a fresh sign-in). The field is therefore annotated with
 *   [Keep] (the AndroidX annotation ships the consumer rule that keeps annotated fields). Do not
 *   remove it. `LibraryListenerRetentionTest` guards it.
 * - **Which events update the flow.** The value is re-read and set when the changed key equals
 *   [key], or when the changed key is `null`. Android 11+ reports `Editor.clear()` with a `null`
 *   key. No code clears the preferences today, so this is defensive. Other keys are ignored.
 * - **Eventually consistent flow, exact [current].** `apply()` called from a background thread
 *   updates the in-memory preferences immediately but posts the listener callbacks to the main
 *   thread. [serverId] may therefore lag behind a write, while [current] reads the
 *   `SharedPreferences` directly and is always exact. Use [current] when the latest value is
 *   required right after a write.
 * - **De-duplication.** [StateFlow] already drops equal consecutive values, so no extra operator
 *   is applied.
 * - **[close].** Unregisters the listener. No emissions follow it.
 * - **Java.** Java callers use [asLiveData] and [current]. Nothing here is `suspend`, and the only
 *   `Flow` exposed is the [serverId] property.
 *
 * @param prefs the preferences that hold the server id.
 * @param key the preference key that holds the server id.
 */
class ServerIdObserver @JvmOverloads constructor(
    private val prefs: SharedPreferences,
    private val key: String = Preferences.SERVER_ID,
) {
    // The real initial value is read in `init`, after the listener is registered.
    private val _serverId = MutableStateFlow<String?>(null)

    /** The active server id, or `null` when there is none. Eventually consistent, see [current]. */
    val serverId: StateFlow<String?> = _serverId

    @field:Keep
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { sharedPrefs, changedKey ->
        if (changedKey == null || changedKey == key) {
            _serverId.value = sharedPrefs.getString(key, null)
        }
    }

    init {
        // Register first, then read: a write that lands between the two would otherwise be missed
        // and the flow would stay stale until the next change.
        prefs.registerOnSharedPreferenceChangeListener(listener)
        _serverId.value = prefs.getString(key, null)
    }

    /** The stored server id, read directly from the preferences. Always exact. */
    fun current(): String? = prefs.getString(key, null)

    /** [serverId] as a [LiveData], for Java callers. */
    fun asLiveData(): LiveData<String?> = serverId.asLiveData()

    /** Unregisters the preference listener. No further emissions follow. */
    fun close() {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }
}
