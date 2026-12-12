package com.gesaracino.cithara.util

import com.gesaracino.cithara.database.dao.ServerDao
import com.gesaracino.cithara.library.server.ServerIdentity
import com.gesaracino.cithara.library.server.ServerIds
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.ui.server.ServerAddress
import com.gesaracino.cithara.ui.server.ServerForm
import com.gesaracino.cithara.ui.server.ServerFormInput
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * The saved servers in a settings backup (the `servers` array of [SettingsBackup]), without anything
 * that signs in to them.
 *
 * A server is exported with its name, address, user name, sign-in method and custom headers. A
 * `localAddress` in an older backup is ignored on import: the app no longer has one. Never with
 * its password, token or salt, its client certificate (the alias of a key in this phone's key
 * store, which means nothing on another phone), its id, or anything the app learnt from it
 * (profile, library).
 *
 * Importing adds each server as a new one with a new id and an empty password: signing in to it
 * asks for the password first (see `ServerSignIn`). A server that is already saved is left alone.
 */
object ServerBackup {

    // A header whose name is exactly one of these, or contains one of the words below, can hold a login.
    private val CREDENTIAL_NAMES = setOf("authorization", "proxy-authorization", "cookie")
    // "pass" also matches `X-Bypass-Cache` and `X-Passthrough`; a lost harmless header is cheaper than a leaked password.
    private val CREDENTIAL_WORDS = listOf(
        "token", "key", "secret", "auth", "session", "pass", "pwd", "credential", "bearer",
    )
    // A value that is a login whatever the header is called.
    private val CREDENTIAL_VALUE_PREFIXES = listOf("basic ", "bearer ")

    /**
     * True when a header called [name] may hold a credential, so a backup leaves it out: `Authorization`,
     * `Proxy-Authorization` and `Cookie`, and every name that contains `token`, `key` (so `apikey` and
     * `api-key`), `secret`, `auth`, `session`, `pass` (so `password`), `pwd`, `credential` or `bearer`, in any
     * case (`X-Api-Key`, `X-Password`, `X-Credential`, `CF-Access-Client-Secret`, `X-Session-Id`, `X-Auth-User`).
     * Anything else is kept, for example `User-Agent`, `X-Forwarded-Proto` or `CF-Access-Client-Id`.
     */
    @JvmStatic
    fun isCredentialHeader(name: String): Boolean {
        val lower = name.trim().lowercase()
        return lower in CREDENTIAL_NAMES || CREDENTIAL_WORDS.any { it in lower }
    }

    /** True when the header [name] with [value] is a credential: by its name, or a value that starts with `Basic ` or `Bearer `. */
    @JvmStatic
    fun isCredentialHeader(name: String, value: String): Boolean {
        val lower = value.trim().lowercase()
        return isCredentialHeader(name) || CREDENTIAL_VALUE_PREFIXES.any { lower.startsWith(it) }
    }

    /**
     * The custom headers [raw] (one `Name: Value` per line, see [CustomHeaders]) without the ones that
     * [isCredentialHeader] names, in the same form, or null when none is left. Lines that are not
     * valid headers, and comments, are dropped too: a comment can hold anything.
     */
    @JvmStatic
    fun shareableHeaders(raw: String?): String? =
        CustomHeaders.parse(raw)
            .filter { (name, value) -> !isCredentialHeader(name, value) }
            .map { (name, value) -> "$name: $value" }
            .joinToString("\n")
            .ifEmpty { null }

    /** The `servers` array for [servers]: one object each, with the fields listed in the class comment. */
    fun toJson(servers: List<Server>): JsonArray {
        val array = JsonArray()
        for (server in servers) {
            array.add(JsonObject().apply {
                addProperty("name", server.serverName)
                addProperty("address", server.address)
                addProperty("username", server.username)
                addProperty("legacySignIn", server.isLowSecurity)
                shareableHeaders(server.customHeaders)?.let { addProperty("customHeaders", it) }
            })
        }
        return array
    }

    /**
     * The servers of a `servers` element, as saved servers with an id from [newId], [now] as their time
     * and no password. An entry that is not an object, has no valid address or no user name is skipped, as are
     * the fields of an entry that are of the wrong type. The headers are filtered again, as a file can be edited.
     */
    fun fromJson(element: JsonElement?, newId: () -> String, now: Long): List<Server> {
        val array = element?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        return array.mapNotNull { entry ->
            val obj = entry.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val address = obj.string("address")?.takeIf { ServerAddress.isValid(it) } ?: return@mapNotNull null
            val username = obj.string("username")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            ServerForm.toServer(
                ServerFormInput(
                    address = address,
                    username = username,
                    password = "",
                    name = obj.string("name").orEmpty(),
                    legacySignIn = obj.get("legacySignIn")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }
                        ?.asBoolean ?: false,
                    clientCert = "",
                    customHeaders = shareableHeaders(obj.string("customHeaders")).orEmpty(),
                ),
                newId(),
                now,
            )
        }
    }

    /**
     * What of [imported] is to be added next to [saved]: a server with the same normalised address and user
     * name as a saved one, or as one before it in the file, is left out (see [ServerIdentity.isSameLibrary]).
     */
    fun toAdd(imported: List<Server>, saved: List<Server>): List<Server> {
        val known = saved.toMutableList()
        val added = ArrayList<Server>()
        for (server in imported) {
            if (known.any { ServerIdentity.isSameLibrary(it, server) }) continue
            known += server
            added += server
        }
        return added
    }

    /** What [restore] did: [added] servers were saved, out of the [inFile] valid ones the file lists. */
    data class Restored(val added: Int, val inFile: Int)

    /**
     * Adds the servers of the backup in [json] to the saved ones. A file that is not a settings backup, or
     * has no valid `servers`, adds none. The saved servers and the one in use are not changed. Blocking: not
     * for the main thread.
     */
    @JvmStatic
    @JvmOverloads
    fun restore(
        json: String,
        dao: ServerDao,
        newId: () -> String = ServerIds::newId,
        now: Long = System.currentTimeMillis(),
    ): Restored {
        val listed = SettingsBackup.serversFromJson(json, newId, now)
        val add = toAdd(listed, dao.allSync)
        add.forEach { dao.insertNew(it) }
        return Restored(add.size, listed.size)
    }

    private fun JsonObject.string(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
}
