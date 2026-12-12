package com.gesaracino.cithara.testutil

import android.content.SharedPreferences

/**
 * In-memory [SharedPreferences] for JVM unit tests (`PreferenceManager` cannot provide real
 * preferences there).
 *
 * - Listeners are notified synchronously on `apply()` and `commit()`, once per changed key. A
 *   `clear()` notifies once with a `null` key, as Android 11+ does.
 * - Writing a `null` string (or string set) behaves like `remove`, as on Android.
 * - Listeners are held strongly; the real implementation holds them weakly.
 */
class FakeSharedPreferences : SharedPreferences {
    private val data = linkedMapOf<String, Any>()
    private val listeners = linkedSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()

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

    override fun edit(): SharedPreferences.Editor = FakeEditor()

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener
    ) {
        listeners.add(listener)
    }

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener
    ) {
        listeners.remove(listener)
    }

    private fun notifyChanged(key: String?) {
        // Copy: a listener may register or unregister while being notified.
        listeners.toList().forEach { it.onSharedPreferenceChanged(this, key) }
    }

    private inner class FakeEditor : SharedPreferences.Editor {
        private val pending = linkedMapOf<String, Any?>()
        private var clearRequested = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor = put(key, value)

        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor =
            put(key, values?.toSet())

        override fun putInt(key: String, value: Int): SharedPreferences.Editor = put(key, value)

        override fun putLong(key: String, value: Long): SharedPreferences.Editor = put(key, value)

        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = put(key, value)

        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = put(key, value)

        override fun remove(key: String): SharedPreferences.Editor = put(key, null)

        override fun clear(): SharedPreferences.Editor {
            clearRequested = true
            return this
        }

        override fun commit(): Boolean {
            flush()
            return true
        }

        override fun apply() {
            flush()
        }

        private fun put(key: String, value: Any?): SharedPreferences.Editor {
            pending[key] = value
            return this
        }

        private fun flush() {
            val changedKeys = mutableListOf<String?>()
            if (clearRequested) {
                data.clear()
                changedKeys.add(null)
            }
            for ((key, value) in pending) {
                if (value == null) data.remove(key) else data[key] = value
                changedKeys.add(key)
            }
            pending.clear()
            clearRequested = false
            changedKeys.forEach { notifyChanged(it) }
        }
    }
}
