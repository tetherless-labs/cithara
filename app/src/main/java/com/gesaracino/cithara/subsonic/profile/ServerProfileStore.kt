package com.gesaracino.cithara.subsonic.profile

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.Keep
import androidx.core.content.edit
import com.gesaracino.cithara.App
import com.google.gson.Gson

/**
 * Keeps one [ServerProfile] per server id, as JSON, in its own SharedPreferences file
 * ([FILE_NAME]). The file is not `global_preferences`, so `SettingsBackup` (an explicit key map
 * over the default preferences) can never export it.
 *
 * What callers may assume:
 * - A single [get], [put] or [remove] is atomic and safe from any thread (SharedPreferences keeps
 *   its map in memory and a write is visible to every later read at once). Writes use `apply()`:
 *   the disk write is asynchronous, which is fine because a profile is rebuildable.
 * - [get] never throws. An unknown id, an empty value, malformed JSON or a value of another type
 *   gives [ServerProfile.EMPTY]; a JSON that lacks fields, or holds `null`, gives the safe value
 *   of each missing field.
 * - [put] replaces the whole profile (last writer wins). A caller that changes one field of the
 *   stored profile must use [update], which runs read, change and write under one lock, instead
 *   of `get` followed by `put`.
 * - Several instances over the same file are fine (they share the same preferences object); the
 *   [update] lock is shared by all of them.
 */
class ServerProfileStore @JvmOverloads constructor(
    private val preferences: SharedPreferences = App.getContext().getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE),
    private val gson: Gson = Gson(),
) {
    /** The profile of [serverId], or [ServerProfile.EMPTY] when nothing usable is stored. */
    fun get(serverId: String): ServerProfile {
        val json = try {
            preferences.getString(serverId, null)
        } catch (_: ClassCastException) {
            // The key holds a value of another type: not ours.
            null
        } ?: return ServerProfile.EMPTY
        return decode(json)
    }

    /** Stores [profile] for [serverId], replacing any earlier one. */
    fun put(serverId: String, profile: ServerProfile) {
        preferences.edit { putString(serverId, encode(profile)) }
    }

    /** Deletes the profile of [serverId]. Nothing happens for an unknown id. */
    fun remove(serverId: String) {
        preferences.edit { remove(serverId) }
    }

    /**
     * Changes the stored profile of [serverId] in one step: [change] receives the current profile
     * (empty when none) and returns the one to store, which is also returned. [change] must be
     * quick and must not call back into the store.
     */
    fun update(serverId: String, change: (ServerProfile) -> ServerProfile): ServerProfile =
        synchronized(LOCK) {
            change(get(serverId)).also { put(serverId, it) }
        }

    private fun encode(profile: ServerProfile): String = gson.toJson(
        StoredProfile(
            openSubsonic = profile.openSubsonic,
            type = profile.type,
            serverVersion = profile.serverVersion,
            apiVersion = profile.apiVersion,
            extensions = profile.extensions,
            unsupportedOperations = profile.unsupportedOperations.mapValues {
                StoredUnsupported(it.value.learntAt, it.value.serverVersion)
            },
            refreshedAt = profile.refreshedAt,
            supportedOperations = profile.supportedOperations.mapValues {
                StoredSupported(it.value.learntAt, it.value.serverVersion)
            },
        )
    )

    private fun decode(json: String): ServerProfile {
        val stored = try {
            gson.fromJson(json, StoredProfile::class.java)
        } catch (_: Exception) {
            // Malformed JSON, or JSON of another shape: treat the profile as unknown.
            null
        } ?: return ServerProfile.EMPTY

        return ServerProfile(
            openSubsonic = stored.openSubsonic ?: false,
            type = stored.type,
            serverVersion = stored.serverVersion,
            apiVersion = stored.apiVersion,
            extensions = stored.extensions.orEmpty()
                .filterKeys { it.isNotBlank() }
                .mapValues { (_, versions) -> versions.orEmpty().filterNotNull() },
            unsupportedOperations = buildMap {
                for ((operation, record) in stored.unsupportedOperations.orEmpty()) {
                    // A record without its time cannot be expired: leave it out, so the operation is tried again.
                    val learntAt = record?.learntAt ?: continue
                    if (operation.isNotBlank()) put(operation, UnsupportedOperation(learntAt, record.serverVersion))
                }
            },
            refreshedAt = stored.refreshedAt ?: 0L,
            supportedOperations = buildMap {
                for ((operation, record) in stored.supportedOperations.orEmpty()) {
                    // A record without its time is not proof: leave it out.
                    val learntAt = record?.learntAt ?: continue
                    if (operation.isNotBlank()) put(operation, SupportedOperation(learntAt, record.serverVersion))
                }
            },
        )
    }

    /**
     * The JSON shape. Every field is nullable and defaults to null: Gson fills what the JSON has
     * and leaves the rest, and [decode] turns the result into a [ServerProfile] with no nulls in
     * its non-null properties. Gson ignores Kotlin default values on a class without a no-argument
     * constructor, hence this separate class instead of serialising [ServerProfile] itself.
     */
    @Keep
    private class StoredProfile(
        val openSubsonic: Boolean? = null,
        val type: String? = null,
        val serverVersion: String? = null,
        val apiVersion: String? = null,
        val extensions: Map<String, List<Int?>?>? = null,
        val unsupportedOperations: Map<String, StoredUnsupported?>? = null,
        val refreshedAt: Long? = null,
        // Added later: a JSON written before it has none, and older code ignores it.
        val supportedOperations: Map<String, StoredSupported?>? = null,
    )

    @Keep
    private class StoredSupported(
        val learntAt: Long? = null,
        val serverVersion: String? = null,
    )

    @Keep
    private class StoredUnsupported(
        val learntAt: Long? = null,
        val serverVersion: String? = null,
    )

    companion object {
        /** The SharedPreferences file that holds every profile. Never `global_preferences`. */
        const val FILE_NAME = "server_profiles"

        private val LOCK = Any()
    }
}
