package com.gesaracino.cithara.testutil

import android.content.SharedPreferences
import java.lang.ref.WeakReference

/**
 * In-memory [SharedPreferences] that, like the real implementation (`SharedPreferencesImpl`),
 * holds its change listeners **weakly**. A listener that nothing else references stops being
 * called once it is garbage-collected. Listeners are notified synchronously on `apply()` and
 * `commit()`, once per changed key; `clear()` notifies once with a `null` key.
 */
class WeakListenerSharedPreferences : SharedPreferences {
    private val data = linkedMapOf<String, Any>()
    private val listeners = mutableListOf<WeakReference<SharedPreferences.OnSharedPreferenceChangeListener>>()

    /** How many registered listeners are still alive. */
    val liveListenerCount: Int
        get() = listeners.count { it.get() != null }

    override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)

    override fun getString(key: String, defValue: String?): String? = data[key] as String? ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        (data[key] as Set<String>?)?.toMutableSet() ?: defValues

    override fun getInt(key: String, defValue: Int): Int = data[key] as Int? ?: defValue

    override fun getLong(key: String, defValue: Long): Long = data[key] as Long? ?: defValue

    override fun getFloat(key: String, defValue: Float): Float = data[key] as Float? ?: defValue

    override fun getBoolean(key: String, defValue: Boolean): Boolean = data[key] as Boolean? ?: defValue

    override fun contains(key: String): Boolean = data.containsKey(key)

    override fun edit(): SharedPreferences.Editor = Editor()

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener
    ) {
        listeners.add(WeakReference(listener))
    }

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener
    ) {
        listeners.removeAll { it.get() === listener || it.get() == null }
    }

    private fun notifyChanged(key: String?) {
        listeners.toList().forEach { it.get()?.onSharedPreferenceChanged(this, key) }
    }

    private inner class Editor : SharedPreferences.Editor {
        private val pending = linkedMapOf<String, Any?>()
        private var clearRequested = false

        override fun putString(key: String, value: String?) = put(key, value)
        override fun putStringSet(key: String, values: MutableSet<String>?) = put(key, values?.toSet())
        override fun putInt(key: String, value: Int) = put(key, value)
        override fun putLong(key: String, value: Long) = put(key, value)
        override fun putFloat(key: String, value: Float) = put(key, value)
        override fun putBoolean(key: String, value: Boolean) = put(key, value)
        override fun remove(key: String) = put(key, null)

        override fun clear(): SharedPreferences.Editor {
            clearRequested = true
            return this
        }

        override fun commit(): Boolean {
            flush()
            return true
        }

        override fun apply() = flush()

        private fun put(key: String, value: Any?): SharedPreferences.Editor {
            pending[key] = value
            return this
        }

        private fun flush() {
            val changed = mutableListOf<String?>()
            if (clearRequested) {
                data.clear()
                changed.add(null)
            }
            for ((key, value) in pending) {
                if (value == null) data.remove(key) else data[key] = value
                changed.add(key)
            }
            pending.clear()
            clearRequested = false
            changed.forEach { notifyChanged(it) }
        }
    }
}
